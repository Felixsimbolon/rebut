# Load test results

Everything below was measured on 2026-11-16 on one laptop. These are numbers for this machine and this
setup, not for production hardware. Each cell comes from one run unless it says otherwise; one run is weak
evidence, and the repeats in the first table show how far the same run can differ from itself.

## Method

**Machine.** Windows 10 laptop, Intel Core i7-4510U (2 cores, 4 threads), 10 GB of RAM. Docker Desktop (engine 29.9.3)
runs a VM with 4 CPUs, about 4.8 GB of RAM and 2 GB of swap.

**Everything on one machine.** The whole stack runs in that VM: Postgres, Kafka, RabbitMQ, the fake bank,
the three services and Prometheus. The load generator (Gatling 3.16.0) is a container in the same compose
network and calls the services by name (`order-service:8080`), so nothing goes through Docker Desktop's
port forwarding. It has a 1 GB limit, a 512 MB heap for the Gatling JVM and a 256 MB heap for Maven. Gatling
and the services compete for the same four CPUs.

**Stack settings.** `docker-compose.yml` plus `docker-compose.load.yml`: tickets are held for 2 minutes
(`INVENTORY_HOLDDURATION=2m`), every Spring service has a 512 MB container limit, the JVM flag is the image's
`-XX:MaxRAMPercentage=75` (in a container this small the JVM picks Serial GC; Prometheus shows the gc labels
`Copy` and `MarkSweepCompact`), and every connection pool is Spring Boot's default of 10. Kafka has 1 GB,
RabbitMQ 384 MB, Postgres 512 MB. Prometheus scrapes every 5 seconds and was running for diagnosis. Grafana was not started.

**Scenario.** `TicketRushSimulation`. Every buyer places an order for 1 to 4 tickets of one category with
5 buyers per ticket (200 buyers for 40 tickets, and so on), arriving evenly over 10 seconds. The buyer then
asks for the order once a second until it is held or sold out. A buyer whose order is held pays at once
(85% `tok_ok`, 8% `tok_decline`, 4% `tok_slow`, 3% `tok_no_reply`) and asks once a second until the
final result. A request that fails is not retried.

**Per run.** `load-tests/run.sh <buyers> <tickets> 10 [service]` runs the rush and then the three-promise
check (`VerifyLoadRunTest`), which waits for every order to settle and compares orders, holds, counters and
the bank's own records. Percentiles come from Gatling's report (`index.html`) and include failed requests.
"Place order" is the `POST /orders` request. "Order to held or sold out" is the buyer's whole wait from
placing the order until it was held or sold out; "pay to final result" is from paying until the final status.
Swapped pages are the growth of `pswpout` in the VM's `/proc/vmstat` from before the run until after the
promise check. Limit hits are the growth of the `max` counter in the container's `memory.events`. The
Prometheus numbers cover the time from the start of the Gatling container to the end of the simulation. Pending
connections and CPU are the highest of the 5 second samples, so a shorter peak can be missed. GC totals are the
growth of `jvm_gc_pause_seconds_sum`; "longest step" is the largest growth within one 5 second sample, an upper
bound on the longest single pause unless it is a single full collection.

**Clean run.** Under 1% of requests failed, fewer than 1,000 pages swapped out during the run, and the promise
check passed. A run that swapped was slowed by memory pressure, so it is shown but not used as a result.

**Code.** Branch `stage-5`. Runs 1 to 4, 3b and G1-a used `run.sh` as of commit `8b1c8ea`. The "limit hits"
column was added in `0a42c46` after the repeats differed unexplainably, so those older cells say "n/r" (not
recorded); 3c, G1-b and the memory runs used it. The crash runs used `64c97ea`, which adds the kill trigger
described below.

## Stepped runs, default settings

The stack was started fresh before run 1, so run 1 was the first traffic the JVMs saw (cold), and runs 2 to 4
followed on the same containers. Each repeat (3b, 3c) was made later, after Order was recreated without any
override and warmed up with a 200:40 run; 3c recreated all three Spring services.

| Run | Buyers:tickets | Requests | Failed | Mean req/s | Swapped pages | Order limit hits | Clean |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 200:40 | 1,842 | 0% | 80 | 0 | n/r | yes (cold JVMs) |
| 2 | 400:80 | 2,288 | 0% | 120 | 37 | n/r | yes |
| 3 | 700:140 | 7,418 | 0% | 212 | 0 | n/r | yes |
| 4 | 1000:200 | 16,731 | 0% | 335 | 27,078 | n/r | no, swapped |
| 3b | 700:140, repeat | 12,358 | 0% | 193 | 26,461 | n/r | no, swapped |
| 3c | 700:140, repeat after recreating the services | 20,533 | 0% | 205 | 29,221 | 1,246 | no, swapped |

| Run | Place order p50 / p95 / p99 (ms) | Order to held or sold out p50 / p95 / p99 (ms) | Pay to final result p50 / p95 / p99 (ms) |
| --- | --- | --- | --- |
| 1 | 639 / 2,020 / 2,859 | 6,181 / 8,395 / 9,493 | 4,364 / 6,411 / 6,568 |
| 2 | 179 / 1,027 / 1,512 | 1,061 / 2,320 / 2,709 | 2,054 / 2,980 / 3,143 |
| 3 | 326 / 2,984 / 4,022 | 6,046 / 8,980 / 9,989 | 7,056 / 9,397 / 9,656 |
| 4 | 1,858 / 7,981 / 9,954 | 20,669 / 24,163 / 25,276 | 19,691 / 23,423 / 25,475 |
| 3b | 1,994 / 9,539 / 13,792 | 32,320 / 37,070 / 38,569 | 32,623 / 36,215 / 37,126 |
| 3c | 6,554 / 15,284 / 20,924 | 48,940 / 55,643 / 57,385 | 32,350 / 52,051 / 54,542 |

| Run | Final order statuses | Bank (charged / declined) | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Order outbox oldest (max) | CPU max, Order / Inventory / Payment |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 10 confirmed, 4 payment failed, 186 sold out | 10 / 4 | 123 | 0.55 s (0.16 s) | 3.8 s | 36% / 24% / 17% |
| 2 | 30 confirmed, 1 payment failed, 369 sold out | 30 / 1 | 14 | 0.25 s (0.14 s) | 0.4 s | 24% / 13% / 8% |
| 3 | 61 confirmed, 8 payment failed, 631 sold out | 61 / 8 | 257 | 2.46 s (1.10 s) | 0.8 s | 28% / 7% / 9% |
| 4 | 77 confirmed, 5 payment failed, 918 sold out | 77 / 5 | 700 | 13.9 s (7.6 s, one full GC) | 8.7 s | 41% / 8% / 9% |
| 3b | 55 confirmed, 5 payment failed, 640 sold out | 55 / 5 | 446 | 4.9 s (1.4 s) | 6.6 s | 62% / 7% / 8% |
| 3c | 52 confirmed, 5 payment failed, 643 sold out | 52 / 5 | 619 | 7.4 s (1.8 s) | 8.0 s | 45% / 19% / 13% |

Every run passed the three-promise check: no oversold ticket, every hold settled, every `CONFIRMED` order
charged at the bank and every other order without money held. Inventory and Payment never had a pending
connection and their GC pauses stayed under 0.8 s in total per run.

## Experiments

Each changes one thing against the default Order service at 700:140. Before each, Order was recreated with the
override and a 200:40 run warmed it up, so the JVM was not cold. The Serial GC row for comparison is the clean
run 3 above, and the two swapped repeats 3b and 3c.

| Run | What changed | Failed | Swapped pages | Order limit hits | Place order p50 / p95 / p99 (ms) | Order to held or sold out p50 / p95 (ms) | Order GC pauses, total (longest 5 s step) |
| --- | --- | --- | --- | --- | --- | --- | --- |
| G1-a | Order on G1 (`order-g1.yml`), checked in Prometheus: gc label `G1 Young Generation` | 0% | 1 | n/r | 6,087 / 17,543 / 22,416 | 45,659 / 50,645 | 3.30 s over 39 pauses (0.65 s) |
| G1-b | same, recreated again | 0% | 0 | 0 | 1,705 / 8,215 / 10,702 | 16,051 / 20,374 | 1.26 s over 29 pauses (0.53 s) |
| Mem-a | Order container limit 768 MB instead of 512 MB (`order-mem-768.yml`), Serial GC | 0% | 0 | 0 | 1,644 / 6,211 / 8,437 | 13,509 / 16,842 | 3.45 s over 68 pauses (0.98 s) |
| Mem-b | same, 1000:200 | 0% | 0 | 0 | 2,544 / 8,022 / 9,332 | 10,173 / 14,147 | 3.65 s over 40 pauses (1.54 s) |

| Run | Requests | Mean req/s | Order pending connections (max) | Final order statuses | Bank (charged / declined) |
| --- | --- | --- | --- | --- | --- |
| G1-a | 13,229 | 161 | 549 | 50 confirmed, 6 payment failed, 644 sold out | 50 / 6 |
| G1-b | 13,543 | 266 | 483 | 61 confirmed, 8 payment failed, 631 sold out | 61 / 8 |
| Mem-a | 13,111 | 279 | 502 | 61 confirmed, 9 payment failed, 630 sold out | 61 / 9 |
| Mem-b | 9,728 | 263 | 296 | 77 confirmed, 4 payment failed, 919 sold out | 77 / 4 |

**G1.** Pauses were shorter on G1 (the longest 5 second step was 0.5 to 0.65 s against 1.0 to 1.8 s on Serial
at the same size), but the total pause time was of the same order and the latency was not consistently
better: both G1 runs were slower than the one clean Serial run (place order p95 8.2 and 17.5 s against 3.0 s).
Against the two Serial runs that swapped (9.5 and 15.3 s), G1-b was faster and G1-a slower. Total pause time was
1.3 and 3.3 s on G1 against 2.5, 4.9 and 7.4 s on Serial. Two G1 runs and three Serial runs cannot separate the
GC from the run to run variation: the two G1 runs themselves differed by a factor of three in place order p50
(6.1 s and 1.7 s). The evidence does not show G1 to be clearly better at an unswapped size, so the default was not
changed.

**Order memory (not planned, added after the repeats disagreed).** The unexplained spread between the 700 repeats led to the discovery
that the Order container had hit its 512 MB limit more than a thousand times and had 100 to 120 MB of its own
pages in swap (`memory.events` `max` counter and `memory.swap.current` of its cgroup, read after run 3b). The
JVM's heap is 75% of 512 MB and the rest of the process (metaspace, thread stacks, buffers) does not fit. With
768 MB, 700 and 1000 buyers ran without a limit hit or a swapped page, one run each. At 512 MB the 700 runs
were one clean and two swapped; the direction is clear from the counters, the size of the effect on latency is not. This is a
setting to decide on, and the default was not changed.

## Crash runs under load

700:140 on the default stack. A service is killed with SIGKILL once a quarter of the buyers have placed an
order (for Payment, once 10 orders have started paying), and started again 5 seconds later. The promise
check then runs as usual. "Orders by status at the kill" is read from Order's database at that moment.

| Run | Killed | Orders by status at the kill | Final order statuses | Bank (charged / declined) | Promise check |
| --- | --- | --- | --- | --- | --- |
| Crash-P | payment-service | 475 pending, 5 held, 14 paying | 50 confirmed, 6 payment failed, 644 sold out | 50 / 6 | passed |
| Crash-I | inventory-service | 232 pending, 13 held, 32 paying, 13 confirming, 2 payment failed, 7 sold out | 67 confirmed, 6 payment failed, 627 sold out | 67 / 6 | passed |
| Crash-O | order-service | 224 pending, 1 held, 30 paying, 23 confirming, 1 payment failed, 34 sold out | 51 confirmed, 5 payment failed, 316 sold out (372 orders for 700 buyers) | 51 / 5 | passed |

| Run | Killed at | Started again | Last order reached its final status | Seconds after "started again" until the last final status | Promise check reported settled | Requests failed | Swapped pages |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Crash-P | 1794843590 | +8 s | 1794843669 | 71 | 1794843695 | 0% | 30,820 |
| Crash-I | 1794843740 | +8 s | 1794843819 | 71 | 1794843847 | 0% | 1,050 |
| Crash-O | 1794843898 | +8 s | 1794843953 | 47 | 1794843980 | 66% | 0 |

Times are seconds since 1970 as printed by `run.sh`, so that the arithmetic can be checked. "Started again"
is when `docker compose start` returned, 5 seconds of waiting plus the command; the JVM then needs time to
boot before the service answers, which was not timed separately. "Last order reached its final status" is the
latest `updated_at` among the category's orders in Order's database. It is not a recovery time on its own:
the backlog behind an overloaded Order service is in it too.

Reading the runs:

- All three passed. The orders that were in flight at the kill all ended `CONFIRMED`, `PAYMENT_FAILED` or
  `SOLD_OUT`, and the bank was charged exactly for the confirmed ones.
- Crash-O failed most requests, as expected: while Order was down, buyers' requests were refused and the
  simulation does not retry. 367 buyers got an order accepted, but Order's database holds 372: five orders were
  created whose answer never reached the buyer because the process died first.
- Crash-P and Crash-I swapped (30,820 and 1,050 pages) and Order's container hit its limit (1,047 and 163 times),
  so by the rule above they are not clean runs; the promise check is what these runs are for. Crash-O did
  not swap; its limit hits are not comparable, because the counter belongs to the restarted container.
- The service that was killed starts its metric counters from zero, so GC figures are left out of these runs.
- A first attempt at all three killed the service after a fixed delay and caught no work: the kill came before
  the first order existed (Order's database had no order older than the kill in the Payment and Inventory
  runs, and the Order run created none). Those runs passed the check on nothing, were discarded, and `run.sh`
  now waits for orders before killing.

## What limited it

- **Order's database connections.** Order's pool of 10 connections had 9 or 10 in use in every run
  (`hikaricp_connections_active`), and the number of requests waiting for a connection grew with the number of
  buyers: 14 at 400 buyers, 257 to 619 at 700 on the default stack, 700 at 1,000. Inventory and Payment never
  had one waiting. Every request the buyers send, including every status poll, goes to Order and reads its
  database, so Order is where requests queue. The pool size was not varied in this session, so what it costs
  is not measured here.
- **Memory of the Order container.** On the default 512 MB, the runs at 700 buyers or more swapped over 1,000
  pages in five of seven (4, 3b, 3c, Crash-P, and Crash-I barely); run 3 and Crash-O did not. The three slowest
  700 buyer runs (3b, 3c, Crash-P: place order p95 9.5, 15.3 and 10.6 s) swapped heavily, while run 3 and
  Crash-I (3.0 and 2.7 s) swapped little or nothing. The longest GC pause seen, 7.6 s, was a single full
  collection in run 4, which swapped; whether the swapping caused the pause was not tested. With 768 MB the
  counters were zero.
- **GC pauses** are small when memory is not short: with Serial GC the total pause time in the window was 0.25
  to 3.7 s in the runs that did not swap, against 4.9 to 13.9 s in the four that swapped heavily (4, 3b, 3c,
  Crash-P).
- **CPU** was not saturated: the highest sample for any service was 71% (Order during
  the Order crash run, while it caught up after the restart), and typical peaks were 24% to 62% for Order and
  under 27% for the others. The host
  has only four threads, shared with Gatling, so this says little about a bigger machine.
- **The outbox** in Order lagged up to 10 s in some runs (the oldest unpublished row), the same runs with
  the most waiting connections. Messages were late, never lost.

## Earlier runs that were not valid

Four runs made before this setup are not counted, but they shaped it. Reaching the services through Docker
Desktop's port forwarding inflated the response time Gatling saw: the median fell from 149 ms to 16 ms once
Gatling ran inside the compose network. One of those runs used a 30 second hold and ended with 266 payments
refused as too late, because buyers saw their tickets held after most of the hold had gone. At 1,000 buyers the Docker VM was swapping because the load generator alone had
a 1.5 GB limit; one run with Order on G1 looked far worse than Serial (a total of 440 s of pauses) and was
only a laptop out of memory. The load generator is therefore now 1 GB with small heaps, and each run
records the swapped pages. They all passed the promise check.

## Rerun it

```sh
docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait
docker compose -f docker-compose.yml -f docker-compose.load.yml up -d prometheus   # optional, for diagnosis
STATS_OUT=target/run-700 load-tests/run.sh 700 140 10
load-tests/run.sh 700 140 10 payment-service       # kill Payment during the rush
```

To apply an experiment, recreate the service first, for example
`docker compose -f docker-compose.yml -f docker-compose.load.yml -f load-tests/experiments/order-g1.yml up -d --force-recreate --wait order-service`.
