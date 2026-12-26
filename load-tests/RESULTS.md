# Load test results

Everything below was measured on 2026-11-16 (the section "Through the gateway" on 2026-11-17, in two rounds) on one laptop (later sections have their own dates; the section "The same series on a Google Cloud VM" is the exception and ran on a rented VM). These are numbers for this machine and this
setup, not for production hardware. Each cell comes from one run unless it says otherwise; one run is weak
evidence, and the repeats show how far the same run can differ from itself.

Four sets of runs are below. The first ("Runs on the 768 MB default") was made after the Order container limit
was raised from 512 MB to 768 MB (commit `20bb965`), with buyers calling Order directly. "Through the gateway" was made
after Stage 4, with buyers calling the gateway; its runs, in both rounds, are not clean. "Waiting room" (2026-11-17, six runs at 700:140 with and without the Stage 6 waiting room, through the gateway) follows it, and "Pattern A against Pattern B" (2026-11-23, eight runs, two of them with a kill) follows that. Everything after that ("old 512 MB
default") was measured before the 768 MB change, with Order at 512 MB, and is kept as history. The Method section
below describes the direct runs; "Through the gateway" lists where it differs.

## Method

**Machine.** Windows 10 laptop, Intel Core i7-4510U (2 cores, 4 threads), 10 GB of RAM. Docker Desktop (engine 29.9.3)
runs a VM with 4 CPUs, about 4.8 GB of RAM and 2 GB of swap.

**Everything on one machine.** The whole stack runs in that VM: Postgres, Kafka, RabbitMQ, the fake bank,
the three services and Prometheus. The load generator (Gatling 3.16.0) is a container in the same compose
network and calls the services by name (`order-service:8080`), so nothing goes through Docker Desktop's
port forwarding. It has a 1 GB limit, a 512 MB heap for the Gatling JVM and a 256 MB heap for Maven. Gatling
and the services compete for the same four CPUs.

**Stack settings.** `docker-compose.yml` plus `docker-compose.load.yml`: tickets are held for 2 minutes
(`INVENTORY_HOLDDURATION=2m`), every Spring service has a 512 MB container limit except Order, which has 768 MB
since commit `20bb965` (it was 512 MB in every run labelled "old 512 MB default" below), the JVM flag is the image's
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
described below. The 768 MB runs used the stack built from `20bb965` and `run.sh` unchanged since `64c97ea`. Their
Prometheus window runs from the "gatling started" line to the "gatling finished" line of `run.sh`, which is a few
seconds after the simulation ends; CPU is `process_cpu_usage` per service, GC is the growth of the summed
`jvm_gc_pause_seconds_sum`, and the Order heap sizes are `jvm_memory_committed_bytes{area="heap"}` at the end of the window.
Every run was made in one sitting on the same containers (the crash runs restart the killed service), with 20
seconds between runs, so the later runs had warm and long-lived JVMs.

## Runs on the 768 MB default

The stack was started from nothing (Docker Desktop had just been started; the VM had written 0 pages to swap) with
Order at 768 MB, and Prometheus was started afterwards. All runs below were made in this order on the same
containers, one after the other: a 200:40 warm-up, three at 700:140, three at 1000:200, then the three crash runs.
Nothing was recreated in between and no run was left out. The warm-up is not a result.

| Run | Buyers:tickets | Requests | Failed | Mean req/s | Swapped pages | Order limit hits | Clean |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Warm-up | 200:40 | 1,044 | 0% | 50 | 43 | 0 | not a result |
| A1 | 700:140 | 10,797 | 0% | 204 | 1 | 0 | yes by the rule, but slow (see below) |
| A2 | 700:140 | 4,689 | 0% | 223 | 0 | 0 | yes |
| A3 | 700:140 | 5,970 | 0% | 239 | 0 | 0 | yes |
| B1 | 1000:200 | 7,925 | 0% | 317 | 0 | 0 | yes |
| B2 | 1000:200 | 15,019 | 0% | 349 | 0 | 0 | yes |
| B3 | 1000:200 | 13,556 | 0% | 226 | 24,867 | 677 | no, swapped |

| Run | Place order p50 / p95 / p99 (ms) | Order to held or sold out p50 / p95 / p99 (ms) | Pay to final result p50 / p95 / p99 (ms) |
| --- | --- | --- | --- |
| Warm-up | 228 / 1,257 / 1,930 | 985 / 2,031 / 2,605 | 1,859 / 2,666 / 2,690 |
| A1 | 5,224 / 13,286 / 16,480 | 24,357 / 28,458 / 29,808 | 24,148 / 28,686 / 30,138 |
| A2 | 908 / 3,288 / 3,897 | 2,570 / 4,748 / 5,198 | 2,595 / 4,298 / 5,145 |
| A3 | 399 / 1,416 / 1,797 | 2,121 / 3,585 / 4,596 | 2,505 / 3,926 / 4,531 |
| B1 | 590 / 2,402 / 2,921 | 2,300 / 3,738 / 4,219 | 2,942 / 4,063 / 4,372 |
| B2 | 1,019 / 3,235 / 3,765 | 6,062 / 9,269 / 10,731 | 5,078 / 9,569 / 10,341 |
| B3 | 992 / 3,773 / 4,266 | 20,677 / 29,848 / 30,901 | 26,735 / 30,394 / 32,117 |

| Run | Final order statuses | Bank (charged / declined) | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Order outbox oldest (max) | CPU max, Order / Inventory / Payment |
| --- | --- | --- | --- | --- | --- | --- |
| Warm-up | 19 confirmed, 2 payment failed, 179 sold out | 19 / 2 | 0 | 0.36 s (0.13 s) | 0.4 s | 32% / 10% / 13% |
| A1 | 55 confirmed, 8 payment failed, 637 sold out | 55 / 8 | 562 | 5.78 s (2.79 s) | 5.2 s | 49% / 13% / 18% |
| A2 | 58 confirmed, 6 payment failed, 636 sold out | 58 / 6 | 15 | 0.35 s (0.13 s) | 0.3 s | 28% / 8% / 10% |
| A3 | 64 confirmed, 5 payment failed, 631 sold out | 64 / 5 | 0 | 0.54 s (0.21 s) | 0.2 s | 29% / 8% / 11% |
| B1 | 87 confirmed, 6 payment failed, 907 sold out | 87 / 6 | 8 | 0.48 s (0.14 s) | 0.2 s | 22% / 8% / 6% |
| B2 | 82 confirmed, 12 payment failed, 906 sold out | 82 / 12 | 226 | 2.19 s (0.48 s) | 0.1 s | 25% / 7% / 10% |
| B3 | 89 confirmed, 6 payment failed, 905 sold out | 89 / 6 | 243 | 5.97 s (2.54 s) | 0.3 s | 22% / 15% / 7% |

Every run passed the three-promise check (a failed check stops `run.sh` before it prints the swap line, and every
run printed it). Order's GC labels in Prometheus were `Copy` and `MarkSweepCompact`, so it was still on Serial GC.
Inventory and Payment never had a pending connection, and the highest GC total for either in these runs was 0.50 s.

Reading the runs:

- **The three 700 runs did not agree, and none of the difference came from swapping.** A1 was far slower than A2
  and A3 (place order p95 13.3 s against 3.3 and 1.4 s) with zero limit hits and one swapped page. It had the most
  waiting connections (562 against 15 and 0) and the longest GC steps (2.79 s). What made A1 different was not
  determined. It was the first 700 buyer rush after only the 200:40 warm-up, and Order's committed heap was
  244 MiB at the end of A1, 253 at the end of A2 and 259 at the end of A3, so a growing heap does not explain it. The
  rule above calls A1 clean, and the table keeps it.
- **768 MB was enough until it was not.** Order hit its limit 0 times in the warm-up, the three 700 runs and
  the first two 1000 runs, and 677 times during B3, which swapped 24,867 pages and had order to held p50 of
  20.7 s against 2.3 and 6.1 s in B1 and B2. Order's committed heap at the end of each run was 58 MiB (warm-up),
  244, 253, 259 (A1 to A3), 269, 337 (B1, B2) and 551 MiB (B3). The heap maximum Prometheus reports for Order is
  556.8 MiB. So over seven runs the JVM kept growing its heap until, in B3, it sat at its maximum, and the heap plus
  metaspace (70 MiB), code, thread stacks and buffers did not fit in 768 MB. After B3 the cgroup read
  `anon` 743 MiB of the 768 MiB limit and 99.7 MB in swap; it was still 119 MB in swap before the Order crash run
  and the limit counter had grown to 924. That B3 differs from B1 and B2 is a measured fact; that the committed heap is
  the cause is a reading of these counters, not something that was varied.
- **The VM as a whole was not out of memory.** After B3 and before the crash runs the VM reported about 2.0 GB
  available (`MemAvailable`) and 1.9 GB of swap free. Only Order's container was at its limit, so the stop condition "the VM is too
  full" did not apply and the crash runs were made without any change.
- **Compared with the old 512 MB runs at the same sizes**, the clean 768 MB runs are in the same range as the one
  clean 512 MB run at 700 (run 3: place order p95 3.0 s) and much faster than the two swapped 512 MB repeats at
  700 (9.5 and 15.3 s), but A1 is slower than all of them except the 3c repeat. Five of the six runs at 700 and 1000
  buyers did not swap and none of those five hit the limit; among the stepped runs at 512 MB, 3 of the 4 at those
  sizes swapped. These are small counts. The 768 MB setting did not make repeats agree with each other, and it did
  not prevent swapping in the long-lived JVM (B3).

### Crash runs on the 768 MB default

700:140, the same trigger as the old crash runs (a service is killed with SIGKILL once a quarter of the buyers
have placed an order, for Payment once 10 orders have started paying, and started again 5 seconds later). These ran
after B3, on the same containers, so Order started the first two of them already at its limit with 119 MB in swap.

| Run | Killed | Orders by status at the kill | Final order statuses | Bank (charged / declined) | Promise check |
| --- | --- | --- | --- | --- | --- |
| Crash-P2 | payment-service | 137 pending, 3 held, 34 paying, 16 confirming, 2 payment failed, 67 sold out | 56 confirmed, 5 payment failed, 639 sold out | 56 / 5 | passed |
| Crash-I2 | inventory-service | 200 pending, 15 held, 35 paying, 5 confirming, 3 payment failed, 7 sold out | 65 confirmed, 9 payment failed, 626 sold out | 65 / 9 | passed |
| Crash-O2 | order-service | 272 pending, 9 held, 12 paying, 32 confirming, 3 payment failed, 37 sold out | 53 confirmed, 2 expired, 4 payment failed, 351 sold out (410 orders for 700 buyers) | 53 / 4 | passed |

| Run | Killed at | Started again | Last order reached its final status | Seconds after "started again" until the last final status | Promise check reported settled | Requests failed | Swapped pages | Order limit hits during the run |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Crash-P2 | 1794846778 | +10 s | 1794846834 | 46 | 1794846862 | 0% | 2,897 | 116 |
| Crash-I2 | 1794846942 | +9 s | 1794847009 | 58 | 1794847036 | 0% | 1,352 | 37 |
| Crash-O2 | 1794847116 | +9 s | 1794847234 | 109 | 1794847264 | 69% | 3,734 | not comparable |

Times are seconds since 1970 as printed by `run.sh` (the last final status is `max(updated_at)` of the run's
category in Order's database, truncated to the second), as in the old crash table. Limit hits for Crash-P2 and
Crash-I2 are the growth of the counter from the line before to the line after the run; for Crash-O2 the restarted
container's counter started at 0 and read 0 afterwards. Order's other figures for these runs: pending connections
21, 78 and 150 (max), outbox oldest 1.0, 0.2 and 41.6 s, CPU max 19%, 24% and 63%; GC totals for Order were 1.04 s
(longest step 0.72 s) and 0.30 s (0.14 s) in the first two and are left out for Crash-O2, where Order's counters
restarted from zero. Place order p50 / p95 / p99 were 1,027 / 3,068 / 4,365, 742 / 2,346 / 2,706 and
2,499 / 7,939 / 8,718 ms.

- All three passed, and the bank was charged exactly for the confirmed orders each time. Order's records show 2 orders
  `EXPIRED` in Crash-O2 (the status means the hold ran out, see the README's status table); the old Order crash run
  had none. Why these two were not paid was not traced to a request. They ended in a final status and no money was held
  for them, which is what the check requires.
- In Crash-O2, 290 of the 700 place order requests failed (the service was down, and a failed request is not
  retried) and Order's database holds 410 orders, which is 700 minus 290.
- All three crash runs swapped (2,897, 1,352 and 3,734 pages), so by the rule above none is a clean run; the
  promise check is what these runs are for. In Crash-P2 and Crash-I2 Order was already at its limit when the run began.
  Crash-O2 started with a fresh Order process, yet 3,734 pages were swapped during it; whether those were swapped
  before the kill (the old process was already at its limit) or after the restart was not separated.
- One difference from the old crash table: the "started again" gap is 9 to 10 s here against 8 s there; the reason was not
  examined and the JVM's own start time is not timed on its own.

## Through the gateway

Two rounds. The first (G1 and G2) was made with the gateway as first built: 384 MB container, one 200 ms Redis timeout switching limiting off for 5 seconds, a 5 second read timeout. It is kept as history; the second round (G3 and G4, under "Second round" below) has the settings and fixes listed there.

Measured on 2026-11-17 on the same laptop, after Stage 4 added the gateway, Redis and the Notification service.
**Two runs were made and neither is a clean result: both swapped, and the gateway let most requests through
unchecked. A third run was not made** because the stop rule for this work said to stop when the VM swaps
persistently, and it did, from the first run on. What the runs do show is below; they are not a measurement of the
rate limit working, and they are not a fair comparison with the direct runs above.

**Method, where it differs from the runs above.**

- The stack was started from nothing (`docker compose down -v`, then `docker compose -f docker-compose.yml -f
  docker-compose.load.yml up --build --wait` and `up -d prometheus`; no Grafana). It has three more containers than
  before: the gateway (384 MB), Notification (384 MB) and Redis (128 MB, `maxmemory` 64 MB with `allkeys-lru`, no
  persistence). Order is at 768 MB and the other services at 512 MB as before. The Docker VM reports 4,999,728 kB of memory.
- Gatling calls the gateway (`http://gateway:8080`) for everything a buyer does. It still creates the category on
  Inventory directly. The only host ports in this stack are the gateway's and the ones `docker-compose.load.yml` opens
  for the promise check.
- The gateway uses its configured limits, which were not tuned: writes (`POST /orders`, `POST /orders/{id}/pay`) 5
  tokens refilled at 1 per 5 seconds, reads 20 tokens refilled at 5 per second, per `X-Buyer-Id`. Its connect timeout
  to a service is 2 seconds and its read timeout 5 seconds. Gatling's own request timeout is its default.
- 10 bots. Each has its own buyer id and, for 15 seconds from the start of the rush, sends `POST /orders` for the same
  category with a new idempotency key as soon as its previous request is answered, quantity 1. Bot requests have their
  own request name, `bot place order`, and their own error message. A normal buyer does not retry, and a 429 counts as a
  failed request for it. The limit is meant to bound what the bots can send and take.
- One warm-up at 200:40 (with the same 10 bots) came first and is not a result. Then two runs at 700:140, made 20
  seconds apart on the same containers. `load-tests/run.sh` as of commit `665a7bd`, started with `BOTS=10 BOT_SECONDS=15`.
- Beyond the tables above: the bot figures and the 429 counts are from Gatling's report (`bot place order` row and
  the Errors table; a normal buyer's 429 would read `status.find.is(202), found 429`). The gateway figures
  (`gateway_ratelimit_failopen_total`, decisions, CPU, GC) are from Prometheus over the same window as before. Redis
  memory is from `INFO memory` after the promise check, with the statistics reset just before the run. Notifications are
  rows in `notification_db` for the run's orders, compared with the rule in the e2e check (one row of the final status for
  `CONFIRMED`, `PAYMENT_FAILED`, `REFUNDED` and `EXPIRED`, none for `SOLD_OUT`).

| Run | Buyers:tickets | Requests | Failed | Mean req/s | Swapped pages | Gateway limit hits | Clean |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Warm-up | 200:40 + 10 bots | 1,060 | 0.85% | 41 | 1,676 | 0 | not a result |
| G1 | 700:140 + 10 bots | 1,136 | 53.4% | 42 | 6,231 | 245 | no, swapped and 53% failed |
| G2 | 700:140 + 10 bots | 1,336 | 31.5% | 21 | 29,876 | 1,018 | no, swapped and 31% failed |

Limit hits are the growth of the container's `memory.events` `max` counter during the run; Order, Inventory, Payment and
Notification had 0 in every run. The 248 requests in G2 that never reached the gateway are Gatling's own connect timeouts
(10 s) to the gateway, counted as failed.

| Run | Place order p50 / p95 / p99 (ms) | Order to held or sold out p50 / p95 / p99 (ms) | Pay to final result p50 / p95 / p99 (ms) |
| --- | --- | --- | --- |
| Warm-up | 4,478 / 7,508 / 8,252 | 12,110 / 16,855 / 18,384 | 2,988 / 4,726 / 4,748 |
| G1 | 6,965 / 12,890 / 14,297 | 9,599 / 16,082 / 17,116 | 10,209 / 13,958 / 15,261 |
| G2 | 10,024 / 16,721 / 17,412 | 14,017 / 18,348 / 18,959 | 13,612 / 17,766 / 30,257 |

Percentiles include failed requests, as in the tables above. The two group columns only cover buyers that got through:
in G1 142 of 700 buyers had a successful "order to held or sold out" and 3 of 42 a successful "pay to final result", in G2 314 of
700 and 27 of 53.

| Run | Final order statuses (bots included) | Bank (charged / declined) | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Order outbox oldest (max) | CPU max, Order / Inventory / Payment |
| --- | --- | --- | --- | --- | --- | --- |
| Warm-up | 14 confirmed, 5 expired, 1 payment failed, 216 sold out | 14 / 1 | not recorded | not recorded | not recorded | not recorded |
| G1 | 36 confirmed, 24 expired, 2 payment failed, 627 sold out | 36 / 2 | 150 | 1.46 s (0.59 s) | 1.0 s | 21% / 9% / 7% |
| G2 | 46 confirmed, 20 expired, 3 payment failed, 434 sold out | 46 / 3 | 46 | 0.46 s (0.13 s) | 0.3 s | 20% / 8% / 17% |

G1 and G2 have 689 and 503 orders for 700 buyers plus the bots: requests that failed before Order created an order are
not retried. The promise check, which includes the notification check, passed in all three runs.

What the gateway and the new services did:

| Run | Bot requests sent | Bot orders that got 202 | Bot 429s | Bot 500 / 504 | Normal-buyer 429s | Gateway decisions: allowed / limited / failed open | Gateway CPU max | Gateway GC pauses, total (longest 5 s step) | Gateway heap committed at end | Redis memory used / peak | Notifications sent / expected |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| G1 | 47 | 37 | 0 | 8 / 2 | 0 | 341 / 0 / 795 | 18% | 4.19 s (3.13 s) | 192 MiB | 1.50 MiB / 1.63 MiB | 62 / 62 |
| G2 | 48 | 39 | 1 | 5 / 3 | 0 | 266 / 1 / 821 | 28% | 2.94 s (1.42 s) | 275 MiB | 1.49 MiB / 1.63 MiB | 69 / 69 |

Bot orders in Order's database were 47 in G1 (13 `EXPIRED`, 34 `SOLD_OUT`) and 45 in G2 (16 `EXPIRED`, 29 `SOLD_OUT`),
so a request answered 500 or 504 could still have created an order. Notifications by kind: 36 `CONFIRMED`, 24 `EXPIRED` and 2
`PAYMENT_FAILED` in G1, and 46, 20 and 3 in G2; none `REFUNDED`. Redis held no keys at the end (the buckets had expired)
and evicted none. Gatling's failures by status (buyers and bots together) were 310 504s, 264 500s and 33 503s in G1, and 70 504s, 102 500s,
1 429 and 248 connect timeouts to the gateway in G2. A 503 means a service could not be reached within the gateway's 2 s
connect timeout.

Reading the runs:

- **The gateway container is what swapped.** Its `memory.events` `max` counter grew by 245 and 1,018 while Order,
  Inventory, Payment and Notification stayed at 0, and its cgroup held 156,635,136 bytes in swap after G2. The VM as a
  whole was not short: after G2 it reported about 1.6 GB available and 1.9 GB of swap free. The gateway's heap (Serial GC,
  maximum 288 MiB) had 192 MiB committed at the end of G1 and 275 MiB at the end of G2, so heap, metaspace, thread stacks
  and buffers did not fit 384 MB. This is the same pattern as Order at 512 MB earlier; that the heap is the cause is a reading of
  these counters, not something that was varied. The two options the stop rule named (a bigger WSL VM, or leaving Notification
  out of the run) would not have changed the gateway's own limit.
- **The rate limit did not work during these runs.** The gateway let 795 of its 1,136 requests through unchecked in G1 and
  821 of 1,088 in G2, because Redis commands timed out after the 200 ms command timeout while the gateway was paused (its longest 5 s
  step of GC was 3.13 s in G1) or swapping. After one failure the gateway skips Redis for 5 seconds, so one slow
  command turns the limit off for that long. Bots therefore got 0 and 1 429s, and sent only 47 and 48 requests in
  15 seconds across 10 bots: the loop was not tight because each bot request took a median of 1.6 s (G1) and 1.0 s (G2)
  and a 95th percentile of 13 and 16 s. How well the limit holds back a bot on a healthy gateway was not measured here.
- **No normal buyer got a 429**, in G1 or in G2, so no limit decision is waiting on that. The buyers' failures were 504
  (the gateway's 5 second read timeout, 310 and 70 times), 500 (the gateway logged 367 errors in this stack, 1 in
  the warm-up, 264 in G1 and 102 in G2, matching the 500s Gatling counted, and every one is `java.io.IOException: closed` while copying a
  response body; why it happens was not established), 503 in G1 and, in G2, Gatling's connect timeouts. At the same sizes the direct 768 MB runs had no
  failed requests at all, but they had no 5 second timeout either: place order p95 was 13.3 s in A1, which the gateway
  would have turned into a 504.
- **The tables are not comparable with the direct runs.** Place order p50 was 5,224, 908 and 399 ms in A1 to A3 against
  6,965 and 10,024 ms in G1 and G2, but G1 and G2 swapped, failed 53% and 31% of requests, and ran with the bots and
  three more containers. The bots also took tickets (13 and 16 of 140 were held by bots and expired), so final statuses differ too.
- **All promise checks and notification checks passed**, including with 31% to 53% of buyer requests failing:
  notifications sent equalled notifications expected in both runs (62 and 69).
- **What was not measured:** a third run, a clean run, the rate limit on a healthy gateway, a gateway with a larger container
  or lower heap fraction, a longer read timeout, and a gateway cold start (the first requests after the gateway starts met a 200 ms Redis
  timeout in the e2e runs, and the warm-up shows 8 504s and 1 500 on a cold stack).

### Second round: gateway at 512 MB with the fixes (G3, G4)

Measured later on 2026-11-17 on the same laptop. **Neither run is a clean result, and a third was not made.** G3 swapped
1,333 pages and failed 3.75% of requests; G4 swapped 20,318 pages and the gateway container hit its own limit 959 times.
Two runs in a row swapped, so the stop rule applied and the series ended at two runs. G1 and G2 above stay as history: they
were made with the old gateway settings listed below.

**What changed since G1 and G2, and in which commit.**

| Setting | G1, G2 | G3, G4 | Commit |
| --- | --- | --- | --- |
| Gateway container limit | 384 MB | 512 MB | `262fcc1` |
| Redis command timeout | 200 ms | 500 ms | `5cb1d36` |
| Failed Redis calls in a row before limiting is skipped | 1 | 3 (calls in flight together count as one) | `5cb1d36` |
| How long Redis is skipped | 5 s | 2 s | `5cb1d36` |
| Redis connection | opened by the first request | opened in the background at startup | `5cb1d36` |
| Response body cut off by the read timeout | 500, `IOException: closed` | 504 (timeout) or 502, nothing retried | `0f90cf4` |
| Gateway read timeout | 5 s | 30 s | `af078fc` |
| Actuator | on the public port 8080 | on management port 9081, not published (published only by the e2e and load overrides) | `5ede71a`, `ca55460` |

The timeout, failure count and skip interval are settings I chose, not measurements. Everything else is as in the method above:
the same 10 bots (their own buyer id, `POST /orders` with a new key in a loop for 15 seconds from the start of the rush,
quantity 1), the same limits (writes 5 tokens refilled at 1 per 5 seconds, reads 20 tokens refilled at 5 per second),
`load-tests/run.sh` started with `BOTS=10 BOT_SECONDS=15`, and the stack started from nothing with `down -v` and
`docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait` plus `up -d prometheus`. Two things
were different in how the series was run. The first 200:40 warm-up could not finish its promise check because the load
override did not yet publish the gateway's management port (fixed in `ca55460`, then the gateway was recreated); that
attempt is not listed. A second 200:40 warm-up followed on the same stack, and then G3 and G4 20 seconds apart. The
Prometheus figures are the growth of the counters between the "gatling started" and "gatling finished" lines of `run.sh`.

| Run | Buyers:tickets | Requests | Failed | Mean req/s | Swapped pages | Limit hits: gateway / Order, Inventory, Payment, Notification | Clean |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Warm-up | 200:40 + 10 bots | 813 | 26.1% (all 212 are bot 429s; buyers 0) | 48 | 611 | 0 / 0 | not a result |
| G3 | 700:140 + 10 bots | 1,947 | 3.75% (73, all 503; bots 0) | 61 | 1,333 | 0 / 0 | no, swapped and over 1% failed |
| G4 | 700:140 + 10 bots | 2,375 | 0.59% (14: 10 buyer 504s, 4 bot 429s) | 70 | 20,318 | 959 / 0 | no, swapped and the gateway hit its limit |

A bot 429 is a failed request in Gatling's report, so the warm-up's 26.1% is the limit working, not an error rate.

| Run | Place order p50 / p95 / p99 (ms) | Order to held or sold out p50 / p95 / p99 (ms) | Pay to final result p50 / p95 / p99 (ms) |
| --- | --- | --- | --- |
| Warm-up | 2,542 / 5,087 / 5,436 | 5,736 / 7,390 / 8,465 | 6,767 / 7,278 / 7,332 |
| G3 | 7,715 / 15,565 / 18,213 | 13,652 / 18,758 / 19,975 | 15,953 / 17,482 / 19,177 |
| G4 | 3,878 / 8,163 / 9,335 | 13,064 / 21,290 / 22,422 | 12,581 / 14,837 / 16,262 |

Percentiles include failed requests, as before. Successful "order to held or sold out" were 631 of 700 buyers in G3 and 690 of 700 in G4.

| Run | Final order statuses (bots included) | Bank (charged / declined) | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Order outbox oldest (max) | CPU max, Order / Inventory / Payment |
| --- | --- | --- | --- | --- | --- | --- |
| Warm-up | 12 confirmed, 10 expired, 1 payment failed, 247 sold out | 12 / 1 | 7 | 0.30 s (0.23 s) | 0.5 s | 16% / 8% / 8% |
| G3 | 52 confirmed, 18 expired, 4 payment failed, 630 sold out | 52 / 4 | 90 | 0.46 s (0.22 s) | 1.1 s | 23% / 7% / 11% |
| G4 | 50 confirmed, 15 expired, 6 payment failed, 686 sold out | 50 / 6 | 25 | 0.70 s (0.26 s) | 0.9 s | 18% / 7% / 6% |

G3 has 704 orders and G4 757 for 700 buyers plus the bots: requests that failed before Order created an order are not
retried, and bots add orders. The promise check passed in the warm-up, G3 and G4.

| Run | Bot requests | Bot 202 | Bot 429 | Normal-buyer 429s | Gateway decisions: allowed / limited / failed open | Gateway CPU max | Gateway GC pauses, total (longest 5 s step) | Gateway heap committed at end | Redis memory used / peak | Notifications sent / expected |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Warm-up | 282 | 70 | 212 | 0 | 599 / 212 / 2 | 24% | 0.79 s (0.39 s) | 83 MiB | not recorded | 23 / 23 |
| G3 | 59 | 59 | 0 | 0 | 1,913 / 0 / 34 | 22% | 4.76 s (1.65 s) | 204 MiB | 1.49 MiB / 1.80 MiB | 74 / 74 |
| G4 | 69 | 65 | 4 | 0 | 2,280 / 4 / 91 | 50% | 11.32 s (6.28 s) | 366 MiB | 1.51 MiB / 1.81 MiB | 71 / 71 |

Bot orders in Order's database: 59 in G3 (14 `EXPIRED`, 45 `SOLD_OUT`) and 65 in G4 (15 `EXPIRED`, 50 `SOLD_OUT`).
Notifications are the rows in `notification_db` whose kind equals the order's final status, compared with the number of
orders that ended `CONFIRMED`, `PAYMENT_FAILED`, `REFUNDED` or `EXPIRED`; by kind they were 52, 4 and 18 in G3 and 50, 6
and 15 in G4 (confirmed, payment failed, expired), none `REFUNDED`. Redis held no keys at the end of G3 and G4 and evicted none. In both runs the gateway counted
exactly the requests it decided on (1,913 + 34 = 1,947 and 2,280 + 4 + 91 = 2,375 against Gatling's request counts).

Reading the runs:

- **Fail open is down from about 70% of decisions to 1.7% and 3.8%.** G1 and G2 failed open for 795 of 1,136 and 821 of
  1,088 gateway requests; G3 and G4 for 34 of 1,947 and 91 of 2,375. The gateway log has no "failed N times in a row" line,
  so limiting was never switched off during the warm-up, G3 or G4; every fail-open was a single call that failed or timed out
  and let that one request through. The gateway log has 7 warnings of that kind (the warning is rate limited, so it does not
  count every one). This compares two sets of settings on one machine; which of the changes did most was not varied.
- **The limit held bots back when the gateway was fast and hardly mattered when it was slow.** In the warm-up the bots sent
  282 requests and 212 got a 429. In G3 and G4 they sent only 59 and 69, because each bot request took a median of 2.0 s
  and 1.8 s and a 95th percentile of 12.1 s and 6.8 s, so each bot was answered about 6 times in 15 seconds, within what
  the write bucket allows (5 at once and one more every 5 seconds). The bots got 0 and 4 429s. How much the limit takes off
  a bot on a gateway that is both healthy and under a full rush was therefore again not measured.
- **No normal buyer got a 429** in the warm-up, G3 or G4. No limit decision is waiting on that.
- **The 500s are gone.** The gateway never logged `IOException: closed` in G3 and G4 (0 lines; G1 and G2 had 264 and 102
  500s). The cause and the fix are in commit `0f90cf4`. With the 30 second read timeout the 504s of G1 and G2 (310 and 70)
  were 0 in G3 and 10 in G4.
- **G3's failures were 73 gateway 503s and G4's buyer failures were 10 gateway 504s; their cause was not established.**
  Prometheus counts all 73 503s on the gateway (55 on `POST /orders`, 14 on `GET /orders/{id}`, 4 on `POST /orders/{id}/pay`)
  and none on Order. The gateway answers 503 when it cannot reach a service, which includes its 2 second connect timeout.
  The gateway's own maximum for its 504s, read after the run, was about 6 s, well under the 30 second read timeout, so
  they were not the read timeout expiring. A gateway pause could explain both (the longest 5 second step of GC was 6.28 s
  in G4), but the exception was not logged, so that is a guess.
- **The gateway container is the one that swapped, and 512 MB is still too small for it after a few rushes.** In G4 its limit
  counter grew by 959 while the other four stayed at 0. After G4 its cgroup read `anon` 489 MiB of the 512 MiB limit with
  98 MiB in swap, its committed heap was 366 MiB against a maximum of 371 MiB, and its GC totalled 11.3 s (longest step
  6.3 s, CPU 50%). G3 had 0 limit hits but already swapped 1,333 pages, and the gateway's committed heap had grown from
  83 MiB (warm-up) to 204 MiB. The pattern matches Order at 768 MB in the direct runs: a long-lived Serial GC JVM grows its
  heap towards the 75% default maximum and the rest of the process no longer fits. The VM as a whole was not out of memory
  (after G4 it reported about 1.6 GB available and 1.9 GB of swap free). That the heap growth is the cause is a reading of
  these counters; neither the heap fraction nor a bigger limit was varied.
- **Comparison with the 768 MB direct runs (A1 to A3).** At the same 700:140 size the direct runs had 0% failed requests and
  place order p50 / p95 of 5,224 / 13,286 ms (A1), 908 / 3,288 (A2) and 399 / 1,416 (A3). Through the gateway place order was
  7,715 / 15,565 (G3) and 3,878 / 8,163 ms (G4); the order to held or sold out p50 was 13.7 s and 13.1 s against 24.4 s, 2.6 s
  and 2.1 s; and 3.75% and 0.59% of requests failed. G3 is in the range of A1, the slow direct run; G4 is better than A1 and
  worse than A2 and A3. These are not like for like: the gateway runs add three containers (gateway, Redis, Notification) and
  ten bots that take tickets (14 and 15 of 140 expired holds are bots'), and both swapped, while A2 and A3 did not. The direct
  runs themselves differed from each other by a factor of 4 to 9.5, so a difference of this size between two runs is
  not evidence that the gateway adds or does not add latency.
- **The promise check and the notification check passed in all three runs**, including the two that swapped (23, 74 and 71
  notifications sent, 23, 74 and 71 expected).
- **What was not measured:** a clean run through the gateway, a third run, the gateway with a lower heap fraction or a larger
  limit (the next thing to decide), the cause of the 503s and 504s above, and the rate limit against bots on a gateway that
  is healthy under a full rush.

## Waiting room

Measured on 2026-11-17 on the same laptop, after Stage 6 added the waiting room to the gateway and moved Redis to AOF persistence. Six runs at 700:140 with 10 bots, alternating three without the room and three with it (without, with, without, with, without, with), so drift over the sitting affects both kinds. **Only one of the six (on2) is clean by the rule below: the three without the room swapped, and two of the three with it failed more than 1% of the buyers' requests. Every run is listed.** One run per cell; three runs per arm is weak evidence.

### Method

**Stack.** Started from nothing (`docker compose down -v`, then `docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait` and `up -d prometheus`; no Grafana). Order 768 MB, gateway 512 MB, the others as in "Through the gateway". Differences from the gateway rounds above: Redis now runs with AOF (`appendfsync everysec`, 64 MB cap, `volatile-lru`; commit `96d2508`), and the simulation, `run.sh` and the new `report.sh` are the Stage 6 versions (`TicketRushSimulation` as of `bb293dd`, `run.sh` and `report.sh` as of `32b3650`).

**Fresh JVMs before every run (a procedure, not a configuration change).** Before each run, `docker compose ... up -d --force-recreate --wait order-service gateway`, then a 200:40 warm-up with the same 10 bots and no room, then 20 seconds' pause, then the measured run, then 20 seconds' pause. This was meant to reduce the known effect of heap growth over a long series (Order at 768 MB and the gateway at 512 MB both filled their containers after several runs on one JVM). The warm-ups are not results; one of the six warm-ups swapped (692 pages, the first) and none hit a container limit. The whole series, warm-ups included, took about 46 minutes (`22:25` to `23:11` local time), the same containers for Postgres, Kafka, RabbitMQ, Redis, Inventory, Payment, Notification and the fake bank throughout.

**Scenario.** As before (700 buyers, 140 tickets, ramp 10 s, 1 to 4 tickets each, `tok_ok` 85%, 1 s status polls, a failed request is not retried) plus 10 bots that send `POST /orders` in a loop for 15 seconds from the start, each with its own buyer id and no token. With the room (`WAITING_ROOM=1 ADMIT_RATE=40`), the simulation opens a room for the run's event on the gateway's management port with rate 40 per second (token window and abandon timeout at their defaults, 60 s and 30 s) and each buyer joins, polls `GET /events/{id}/queue/me` after the `pollAfterSeconds` it is told, and once ADMITTED places the order with its token and carries on as before. A buyer told SOLD_OUT in the queue stops and is counted as sold out, not as failed. Groups: "queue wait" (join until ADMITTED or SOLD_OUT), "order to held or sold out" (place order until held or sold out), "pay to final result", and "arrival to final outcome" around all of them. Place order is the request, as in the earlier tables, so its numbers cover only the buyers who got a token. Percentiles are Gatling's and include failed requests; they come from `index.html` through `load-tests/report.sh`.

**Clean run.** As before (under 1% of requests failed, under 1,000 pages swapped, promise check passed), applied to the buyers' requests. The bots' refusals (403, 429) are the room and the limit working and are not counted against a run. Each run's promise and notification check passed, and in every run notifications sent equalled notifications expected.

**Fairness.** `buyers.csv` (one line per buyer, copied to the run's `STATS_OUT`) holds the time of every step. A buyer "won" tickets if its order was `HELD` when first read; tickets won are the quantity of those orders. The gateway's join counter is not visible from outside, so the join sequence is the order in which the join answers came back and the arrival sequence is the order in which buyers started; quartile 1 is the first quarter of 700. Order's pending connections, GC and outbox figures are Prometheus over the window from the "gatling started" to the "gatling finished" line of `run.sh` (samples every 5 s, so a shorter peak can be missed; "longest step" is the largest growth of the summed GC pause time between two samples).

### The admission rate: 40 per second

Chosen before the runs from the Stage 5 tables above, and not changed afterwards. The question was: at what arrival rate did Order's pool of connections stay un-queued in a clean run? Arrival rate is buyers divided by the 10 s ramp, and each buyer also polls.

| Run (Stage 5 tables) | Arrival rate | Order pending connections (max) | Clean |
| --- | --- | --- | --- |
| 200:40 warm-up (768 MB) | 20 per second | 0 | yes |
| 400:80, run 2 (512 MB) | 40 per second | 14 | yes |
| 700:140, A2 and A3 (768 MB) | 70 per second | 15 and 0 | yes |
| 700:140, A1 (768 MB) | 70 per second | 562 | yes by the rule |
| 700:140, run 3 (512 MB) | 70 per second | 257 | yes |
| 1000:200, B1 and B2 (768 MB) | 100 per second | 8 and 226 | yes |

"Low" was taken as about the size of the pool (10), so the highest rate at which every clean run stayed low is 40 per second (14 waiting, one run, on the old 512 MB stack). At 70 per second two of the five clean runs stayed low and three did not (562, 257, and 15 and 0 for the others), and at 100 per second one of two did. So 40 per second is the highest rate with no clean run that queued at Order, and it rests on one run at that rate; 20 per second rests on two. These were runs at a fixed arrival rate with no waiting room, so the number says how fast new orders can arrive, not how fast a room should admit; it ignores that sold-out buyers stop and that the room adds its own load on the gateway.

### The six runs

| Run | Room | Requests | Failed, all | Failed, buyers only | Swapped pages | Limit hits (gateway; the other four 0) | Clean |
| --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | no | 3,584 | 5.19% (186) | 5.13% (182 of 3,547) | 20,926 | 567 | no, swapped and failed |
| on1 | yes | 2,187 | 7.96% (174) | 4.23% (89 of 2,102) | 347 | 0 | no, buyers failed 4.2% |
| off2 | no | 4,050 | 1.26% (51) | 1.16% (46 of 3,982) | 28,151 | 939 | no, swapped |
| on2 | yes | 3,215 | 2.46% (79) | 0.19% (6 of 3,142) | 1 | 0 | yes |
| off3 | no | 3,435 | 0.44% (15) | 0.44% (15 of 3,392) | 28,650 | 819 | no, swapped |
| on3 | yes | 2,753 | 4.03% (111) | 1.31% (35 of 2,677) | 0 | 0 | no, buyers failed 1.3% |

Failed, all, includes the bots' refusals: 85, 73 and 76 of the 85, 73 and 76 bot requests in the room runs (403 and 429). Without the room the bots' failed requests were 4 (503), 5 (429) and 0.

| Run | Place order p50 / p95 / p99 (ms) | Queue wait p50 / p95 (ms) | Order to held or sold out p50 / p95 (ms) | Pay to final result p50 / p95 (ms) | Arrival to final outcome p50 / p95 (ms) |
| --- | --- | --- | --- | --- | --- |
| off1 | 7,823 / 15,286 / 17,963 | | 18,630 / 28,510 | 18,829 / 22,160 | 20,867 / 30,993 |
| on1 | 4,495 / 7,089 / 7,884 | 5,303 / 8,098 | 7,902 / 9,282 | 4,620 / 6,128 | 6,355 / 14,848 |
| off2 | 7,515 / 14,924 / 17,206 | | 25,138 / 29,546 | 25,200 / 29,891 | 25,653 / 30,381 |
| on2 | 4,833 / 8,926 / 16,612 | 14,751 / 22,827 | 7,781 / 18,436 | 7,006 / 15,073 | 18,073 / 25,181 |
| off3 | 8,052 / 13,276 / 14,643 | | 20,819 / 30,098 | 25,083 / 30,322 | 21,867 / 33,865 |
| on3 | 4,605 / 7,953 / 10,617 | 7,244 / 12,515 | 7,928 / 10,819 | 6,965 / 11,298 | 8,989 / 18,494 |

Place order covers 700 buyers without the room and the 197, 261 and 238 buyers who got a token with it. The group columns count each buyer once, so "order to held or sold out" covers the same 700 and 197, 261 and 238 buyers, and "pay to final result" the 46, 52 and 52 (no room) and 57, 67 and 62 (room) whose order was held.

| Run | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Order heap committed (max) | Gateway GC pauses, total (longest 5 s step) | Gateway heap committed (max) | Order outbox oldest (max) |
| --- | --- | --- | --- | --- | --- | --- |
| off1 | 284 | 1.93 s (1.07 s) | 103 MiB | 9.69 s (2.53 s) | 247 MiB | 2.3 s |
| on1 | 0 | 0.41 s (0.19 s) | 50 MiB | 1.63 s (0.59 s) | 149 MiB | 1.1 s |
| off2 | 364 | 2.98 s (1.11 s) | 123 MiB | 7.46 s (1.69 s) | 246 MiB | 1.9 s |
| on2 | 0 | 0.31 s (0.09 s) | 46 MiB | 2.98 s (0.87 s) | 205 MiB | 0.4 s |
| off3 | 291 | 2.65 s (1.16 s) | 115 MiB | 8.39 s (1.09 s) | 246 MiB | 1.9 s |
| on3 | 7 | 0.25 s (0.07 s) | 54 MiB | 2.27 s (0.57 s) | 182 MiB | 0.2 s |

| Run | Final order statuses (bots included) | Bank (charged / declined) | Orders in Order's database | Notifications sent / expected |
| --- | --- | --- | --- | --- |
| off1 | 44 confirmed, 26 expired, 2 payment failed, 498 sold out | 44 / 2 | 570 | 72 / 72 |
| on1 | 50 confirmed, 7 payment failed, 113 sold out | 50 / 7 | 170 | 57 / 57 |
| off2 | 48 confirmed, 22 expired, 3 payment failed, 666 sold out | 48 / 3 | 739 | 73 / 73 |
| on2 | 59 confirmed, 8 payment failed, 194 sold out | 59 / 8 | 261 | 67 / 67 |
| off3 | 49 confirmed, 11 expired, 2 payment failed, 674 sold out | 49 / 2 | 736 | 62 / 62 |
| on3 | 57 confirmed, 5 payment failed, 173 sold out | 57 / 5 | 235 | 62 / 62 |

The promise check passed in all six. The expired orders without the room are mostly bots' holds, which nobody paid (see below).

| Run | Bot requests | Bot orders accepted (202) | Bot 403 | Bot 429 | Bot other failures | Bot orders in Order's database | Normal-buyer 429 / 403 | Gateway rate limit: let through without a decision | Waiting room: Redis calls that failed (503 to the buyer) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | 37 | 33 | 0 | 0 | 4 (503) | 33 | 0 / 0 | 396 | not applicable |
| on1 | 85 | 0 | 71 | 14 | 0 | 0 | 0 / 0 | 169 | 87 |
| off2 | 68 | 63 | 0 | 5 | 0 | 63 | 0 / 0 | 8 | not applicable |
| on2 | 73 | 0 | 71 | 2 | 0 | 0 | 0 / 0 | 386 | 7 |
| off3 | 43 | 43 | 0 | 0 | 0 | 43 | 0 / 0 | 254 | not applicable |
| on3 | 76 | 0 | 68 | 8 | 0 | 0 | 0 / 0 | 0 | 35 |

With the room no bot got an order in any of the three runs (Gatling's assertion on `bot place order` successes and the count in Order's database both said 0). The gateway counted 71, 71 and 68 tokens rejected, the same as the bots' 403s.

| Run | Buyers told SOLD_OUT in the queue | Buyers admitted who ordered | Buyers whose order was held | Buyers whose order said SOLD_OUT | Buyers who failed |
| --- | --- | --- | --- | --- | --- |
| off1 | not applicable | 700 tried | 46 | 472 | 182 |
| on1 | 441 | 197 | 57 | 113 | 89 (62 in the queue, 27 placing the order) |
| off2 | not applicable | 700 tried | 52 | 604 | 44 |
| on2 | 433 | 261 | 67 | 194 | 6 |
| off3 | not applicable | 700 tried | 52 | 634 | 14 |
| on3 | 430 | 238 | 62 | 173 | 35 (32 in the queue, 3 placing the order) |

Tickets won by quartile of the first-order outcome (share of the tickets whose order was held; no room by arrival quartile, room by join quartile, the arrival quartile gave 94.9%, 98.6% and 100.0% for the first quartile in on1 to on3 in the same way):

| Run | Q1 | Q2 | Q3 | Q4 |
| --- | --- | --- | --- | --- |
| off1 | 98.0% | 2.0% | 0% | 0% |
| off2 | 94.5% | 5.5% | 0% | 0% |
| off3 | 100% | 0% | 0% | 0% |
| on1 | 100% | 0% | 0% | 0% |
| on2 | 94.3% | 5.7% | 0% | 0% |
| on3 | 98.6% | 1.4% | 0% | 0% |

### What changed, and what the data does not show

- **Order.** Its pool never queued with the room (0, 0 and 7 waiting connections at most) and queued heavily without it (284, 364 and 291). GC pauses at Order were 0.25 to 0.41 s in total with the room and 1.93 to 2.98 s without, the longest step 0.07 to 0.19 s against 1.07 to 1.16 s, and the outbox lag 0.2 to 1.1 s against 1.9 to 2.3 s. Place order p50 was 4.5 to 4.8 s with the room against 7.5 to 8.1 s without, and p95 7.1 to 8.9 s against 13.3 to 15.3 s. Order's database held 170, 261 and 235 orders with the room and 570, 739 and 736 without (33, 63 and 43 of those bots'). **This does not separate two things the room did:** it spread the orders over time at 40 per second, and it turned away about 430 to 440 buyers per run with SOLD_OUT before they reached Order at all. The runs cannot say how much of Order's relief is the rate and how much is the early sold-out.
- **Buyers' total time.** Arrival to final outcome p50 was 6.4, 18.1 and 9.0 s with the room against 20.9, 25.7 and 21.9 s without, and p95 14.8, 25.2 and 18.5 s against 31.0, 30.4 and 33.9 s. Most of that difference is buyers learning "sold out" sooner: 430 to 440 of 700 are told in the queue, against waiting for Order to say so. The queue itself took p50 5.3, 14.8 and 7.2 s (on2 was far slower than the others; its join queue p95 was 16.4 s against 4.8 and 7.3 s, and why was not found). A buyer who is going to get a ticket was not measured on its own, and slightly more buyers had an order held with the room (57, 67 and 62 against 46, 52 and 52), so the room did not visibly cost winners time, but the runs were not designed to show that.
- **Failures.** Buyers' failed requests were 4.23%, 0.19% and 1.31% with the room and 5.13%, 1.16% and 0.44% without; the groups of runs overlap and there is no consistent winner. Without the room the failures were gateway 503s and 504s while Order was queued and the gateway was swapping (567, 939 and 819 limit hits). With the room they were 503s from the room itself failing closed because a Redis call took over its 500 ms timeout (87, 7 and 35 times; the buyers lost in the queue were 62, 6 and 32), plus 27 and 3 place order 503s in on1 and on3. A buyer whose queue poll fails is lost in this simulation (nothing retries), while a real client would repeat the poll after `Retry-After`; so the room's failure numbers are worse than what a retrying client would see, and the no-room ones are too. Why those Redis calls were slow was not found: Redis itself reported no delayed fsync and used about 2.6 MB of its 64 MB at its peak, and the gateway had GC steps of 0.57 to 0.87 s. Afterwards the room got its own Redis command timeout of 2 s (a setting, not measured; the rate limit keeps 500 ms), not yet re-measured.
- **The gateway container.** All three runs without the room swapped (20,926, 28,151 and 28,650 pages) and the gateway hit its 512 MB limit 567, 939 and 819 times, with 246 to 247 MiB of heap committed and 7.5 to 9.7 s of GC. None of the three with the room swapped (347, 1 and 0 pages, 0 limit hits, 149 to 205 MiB committed, 1.6 to 3.0 s of GC). Three against none is the pattern, but the mechanism was not tested: it may be that fewer requests were in flight at the gateway waiting on a queued Order, and it may be the early sold-out answers, or chance. Order's heap was 46 to 123 MiB at the end of every run, so recreating the two JVMs before every run did stop Order's heap from growing across the series.
- **Fairness.** Not shown. In all six runs the first quarter of the buyers (by arrival, or by join with the room) won 94% to 100% of the tickets, because 140 tickets are gone within about the first 2 seconds of a 10 second ramp whether or not there is a room. The share by quartile differs between runs without a room (98.0%, 94.5%, 100%) as much as between with and without. What the room guarantees, admission in join order and never above the rate, is shown by the e2e tests (see the README), not by these runs. The join order here is the order in which the join answers returned, which may differ slightly from the order Redis counted.
- **Bots.** With the room no bot order was accepted or created in any run (0 of 85, 73 and 76 requests; Order's database held 0 bot orders). Without it the bots got 33, 63 and 43 orders accepted, and held tickets that nobody paid: 26, 22 and 11 `EXPIRED` orders without the room against none with it, tickets that other buyers could not have in the meantime (over the whole series, warm-ups included, Order's database holds 66 expired bot orders and 18 expired buyer orders, so the expired orders are mostly the bots' unpaid holds; they were not matched run by run). The rate limit did not bother them either way (0, 5 and 0 429s without the room), as in the earlier rounds. With the room the gateway answers a bot with 403 before the request reaches Order, and it is the 403 and not the limit that stopped them.
- **A weak point seen in the metrics.** In every room run the admitter issued far more tokens than buyers who saw one: 400, 385 and 414 tokens (Prometheus) against 197, 261 and 238 buyers who read ADMITTED. The per-5-second series for on3 shows 254 tokens issued, then no change for 10 seconds, then 294 and 414. The reading that fits is that the room stopped admitting when Inventory's list showed no tickets, then admitted again when the list showed tickets (a declined payment gives its tickets back), and the admitter handed those tokens to buyers who had already been told SOLD_OUT, stopped polling and were still in the queue until the 30 s abandon timeout. This is a reading of the counters, not confirmed (the tokens' holders were not looked up), and no code was changed. The tokens wasted this way did no harm to the three promises. Afterwards the code was read and the mechanism is there: the status call that answered SOLD_OUT left the buyer queued and the admitter admits from the queue head once the flag lapses. A buyer told SOLD_OUT is now removed from the queue by that call, and `gateway_waitingroom_admitted_seen_total` next to `gateway_waitingroom_admitted_total` shows the gap; neither has been measured in a run yet.
- **Heap setting changed after these runs.** Order and the gateway now run with `-XX:MaxRAMPercentage=60` instead of 75 (the other services keep 75, mem_limit unchanged). Re-measured in a later round; no effect is claimed.
- **What the data does not show.** The room's effect on any one buyer's chance of getting a ticket; how a room behaves at a rate other than 40 (the rate was not tuned or compared); a clean run without the room on a gateway that does not swap, so how much of "without" is the gateway container and how much is Order; whether three runs per arm is enough (the three runs without the room agree on the pattern of swapping, but their failure rates went from 0.44% to 5.13%); how long it takes from the last ticket until a waiting buyer is told SOLD_OUT under load (the e2e test measures that, on an idle stack); Redis's cost with AOF at this load (peak 2.6 MB used, AOF file 8.2 MB after the series with no rewrite, no delayed fsync, no eviction, and no run without AOF to compare); and the room on a gateway with a bigger container.

## Pattern A against Pattern B (2026-11-23)

Measured on 2026-11-23 on the same laptop. Pattern A is Order as before. Pattern B is Order with the Redis stock counter in front of the order row (`docker-compose.stock-gate.yml`, see the README). Six runs at 700:140 with 10 bots, no waiting room, alternating A and B three times each (A1, B1, A2, B2, A3, B3), and then two B runs with a kill (further down). One run per cell, so this is weak evidence. **Only one of the six (B2) is clean by the rule below. All three A runs swapped, B1 swapped 14 pages over the limit, and B3 failed more than 1% of the buyers' requests. Every run is listed.**

### Method

**Stack.** `docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait` plus `up -d prometheus`, no Grafana, started once at 20:53 local time from images built from commit `10a6879`; all later runs used those images. Order 768 MB and gateway 512 MB, both with `MAX_RAM_PERCENTAGE=60`; the other services 75 (read from the containers). Docker Desktop engine 29.9.3, the Docker VM reports 4,999,732 kB of memory and 2 GB of swap. Pattern B is the same stack with `-f docker-compose.stock-gate.yml` added; its settings are the defaults in `application.yml` (`redis-timeout` 500 ms, `reconcile-interval` 5 s, 3 failures in a row to skip, 2 s retry), none tuned.

**Order of runs and what was recreated.** For every run, in this order: `up -d --force-recreate --wait order-service gateway` with that run's override (none for A, the stock gate file for B), then a 200:40 warm-up with the same 10 bots and the same override, 20 seconds' pause, the measured run, 15 seconds' pause (to read the counters below), 20 seconds' pause. The warm-ups are not results. Postgres, Kafka, RabbitMQ, Redis, Inventory, Payment, Notification and the fake bank were not recreated at any point, so their databases grew over the series. `EXTRA_COMPOSE` was set to the stock gate file for B so that `run.sh`'s kill and start commands use the same override. The series took from 21:02 to 21:54 for the six runs, warm-ups included.

**Scenario.** As in "Waiting room" but with no room: 700 buyers, 140 tickets, 10 s ramp, 1 to 4 tickets each, 85% `tok_ok`, polls once a second, a failed request is not retried, and 10 bots that send `POST /orders` in a loop for 20 seconds (`BOT_SECONDS` left at its default of 20, not the 15 of the room runs) with their own buyer ids. With the gate on, a buyer who is turned away gets a 409 with `orderStatus` SOLD_OUT; the simulation counts that as the buyer's final outcome `SOLD_OUT_AT_THE_DOOR`, not as a failure. The bots' requests are also counted as failed by the simulation when they get a 409 or a 429, so the "all requests" failure rate includes bots that were refused; the tables give buyers separately.

**Clean run.** Under 1% of the buyers' requests failed, fewer than 1,000 pages swapped out during the run, and the promise check passed. The promise check and the notification check passed in all six runs. Numbers come from Gatling's `index.html` through `load-tests/report.sh` (which had a bug: the "sold out at the door" line's newline was a real line break, so awk stopped and the report ended before its fairness and Prometheus parts; fixed in `c010e12` during the series, and A1's `report.txt` was regenerated from the same saved files with the fixed script, the other five ran with it), from `run.sh`'s own output, and from Order's `/actuator/prometheus` read before and after the measured run for the gate counters (the counters start at 0 when Order is recreated, so the warm-up is subtracted).

**Where the files are.** `load-tests/target/final-2026-11-23/` (not committed, `target/`): per run the Gatling report, `simulation.log`, `buyers.csv`, `report.txt`, `run.log`, the two metric snapshots and the counter reading.

### The six runs

| Run | Pattern | Requests, all | Failed, all | Buyers' requests | Failed, buyers only | Swapped pages | Gateway limit hits (the other four 0) | Clean |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| A1 | A | 2,894 | 0.48% (14) | 2,856 | 0.46% (13) | 4,360 | 199 | no, swapped |
| B1 | B | 1,447 | 1.52% (22) | 1,411 | 0% (0) | 1,014 | 0 | no, swapped (14 pages over) |
| A2 | A | 3,847 | 0.10% (4) | 3,796 | 0.11% (4) | 3,719 | 92 | no, swapped |
| B2 | B | 1,549 | 10.33% (160) | 1,359 | 0% (0) | 828 | 0 | yes |
| A3 | A | 2,926 | 0.14% (4) | 2,858 | 0.14% (4) | 5,075 | 401 | no, swapped |
| B3 | B | 1,403 | 20.60% (289) | 1,112 | 2.25% (25) | 0 | 0 | no, buyers failed 2.25% (Gatling exit 1) |

In the B runs "failed, all" is mostly the bots: 22 of 36 (all 409), 160 of 190 (111 times 429, 49 times 409) and 264 of 291 (211 times 429, 52 times 409, 1 time 504) bot requests. In the A runs the bots failed 1 of 38 (504), 0 of 51 and 0 of 68. The buyers' failures were gateway 504s and 503s: A1 13 (11 on the status poll, 2 on place order), A2 4, A3 4 (503), B3 25 (all 504: 20 on place order, 4 on the status poll, 1 on another check). Why B3 had 504s at the gateway with no swapping and no container limit hit was not found; the run's Order pending connections peaked at 14 and the gateway's longest GC step was 0.47 s.

| Run | Place order p50 / p95 / p99 (ms) | Order to held or sold out p50 / p95 (ms) | Pay to final result p50 / p95 (ms) | Arrival to final outcome p50 / p95 (ms) |
| --- | --- | --- | --- | --- |
| A1 | 9,463 / 20,775 / 22,116 | 24,947 / 28,576 | 17,136 / 20,150 | 25,528 / 29,715 |
| B1 | 8,344 / 16,932 / 20,405 | 11,834 / 24,628 | 11,146 / 14,902 | 12,270 / 26,340 |
| A2 | 7,275 / 13,941 / 15,905 | 19,233 / 29,527 | 25,036 / 27,235 | 21,049 / 32,551 |
| B2 | 5,164 / 10,591 / 12,245 | 6,704 / 12,718 | 4,534 / 12,147 | 6,902 / 16,076 |
| A3 | 5,381 / 12,272 / 17,567 | 18,384 / 22,754 | 21,304 / 24,164 | 19,139 / 24,002 |
| B3 | 4,832 / 7,257 / 8,235 | 5,241 / 8,176 | 9,125 / 10,098 | 5,585 / 13,489 |

Place order covers all 700 buyers in every run (a 409 is an answer). Percentiles are Gatling's and include failed requests. The B median was lower than the A median in each of the three pairs (A1 and B1, A2 and B2, A3 and B3), and the place order and order to held or sold out columns fell over the sitting in both patterns, so a pair is read against its neighbours and not alone; the B3 and A3 runs also differ in swapping (0 against 5,075 pages).

| Run | Orders in Order's database | Final order statuses (bots included) | Bank (charged / declined) | Notifications sent / expected | Bot orders in Order's database | Buyers whose order was held |
| --- | --- | --- | --- | --- | --- | --- |
| A1 | 735 | 47 confirmed, 13 expired, 5 payment failed, 670 sold out | 47 / 5 | 65 / 65 | 37 | 52 |
| B1 | 262 | 58 confirmed, 11 expired, 5 payment failed, 188 sold out | 58 / 5 | 74 / 74 | 14 | 63 |
| A2 | 747 | 53 confirmed, 16 expired, 678 sold out | 53 / 0 | 69 / 69 | 51 | 53 |
| B2 | 220 | 48 confirmed, 12 expired, 4 payment failed, 156 sold out | 48 / 4 | 64 / 64 | 30 | 52 |
| A3 | 765 | 51 confirmed, 11 expired, 2 payment failed, 701 sold out | 51 / 2 | 64 / 64 | 68 | 53 |
| B3 | 168 | 49 confirmed, 15 expired, 2 payment failed, 102 sold out | 49 / 2 | 66 / 66 | 27 | 52 |

| Run | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Order heap committed (max) | Gateway GC pauses, total (longest 5 s step) | Gateway heap committed (max) | Order outbox oldest (max) | Gateway rate limit let through without a decision |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A1 | 99 | 1.39 s (0.36 s) | 71 MiB | 6.02 s (1.45 s) | 199 MiB | 1.7 s | 483 |
| B1 | 59 | 0.90 s (0.29 s) | 85 MiB | 6.96 s (2.14 s) | 194 MiB | 5.3 s | 259 |
| A2 | 323 | 1.82 s (0.72 s) | 114 MiB | 6.53 s (3.23 s) | 194 MiB | 5.1 s | 277 |
| B2 | 126 | 1.12 s (0.51 s) | 101 MiB | 1.96 s (0.96 s) | 159 MiB | 3.4 s | 0 |
| A3 | 40 | 1.56 s (0.53 s) | 83 MiB | 5.34 s (1.21 s) | 199 MiB | 2.0 s | 0 |
| B3 | 14 | 0.41 s (0.18 s) | 69 MiB | 1.81 s (0.47 s) | 141 MiB | 1.4 s | 0 |

### What the gate did

| Run | Buyers turned away at the door (409, no order row) | Buyers told SOLD_OUT by Order | Gate: passed | Gate: let through, no counter yet | Gate: let through, Redis failed or timed out | Gate: turned away (bots included) | Gate: given back | Counter at the end | Inventory available at the end |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| B1 | 452 | 185 | 72 | 143 | 47 | 474 | 67 | 11 | 11 |
| B2 | 510 | 138 | 134 | 86 | 0 | 559 | 134 | 16 | 16 |
| B3 | 539 | 86 | 1 | 143 | 24 | 591 | 1 | 20 | 20 |

The gate's counters are Order's, over the measured run (read before and after, the warm-up subtracted), and include the bots. Passed plus the two let-through counts equal the orders in Order's database in each run (72 + 143 + 47 = 262, 134 + 86 + 0 = 220, 1 + 143 + 24 = 168), so every order row was either counted by the gate or let through uncounted, and the gate's turned-away answers wrote no row. "Counter at the end" is Redis `GET stock:category:<id>` and "Inventory available at the end" is `GET /admin/categories/<id>/available`, read 15 seconds after the promise check, which itself waits until every order has settled (50 to 85 seconds after the rush). **The counter was back at Inventory's available number in all three runs (11, 16 and 20).** This does not show that giving back alone keeps the counter right: the reconciliation job also ran in those minutes and changed counters (over the measured run: B1 raised 1, lowered 1, filled 1; B2 raised 2, lowered 1, filled 1; B3 raised 3, filled 1), and the runs cannot separate the job's corrections from the give backs. Give backs equalled passes in B2 and B3 and were 67 of 72 in B1.

### What the data shows and does not show

- **Order's database.** 168 to 262 orders with the gate against 735 to 765 without. That is the direct effect: 452, 510 and 539 of 700 buyers never reached Order's tables.
- **The gate was open for the first seconds.** In every B run 86 to 143 requests (bots included) passed because the category had no counter yet. Order fills a missing counter from Inventory at the next tick of the reconciliation job (every 5 s, a setting), and the first ticks happen after the first orders, so for the first seconds of the 10 second ramp the gate does nothing. Those buyers got orders. I did not measure how many seconds passed from the first order to the fill, or how many tickets were left at that moment.
- **Redis calls that failed or timed out.** 47 times in B1, 0 in B2, 24 in B3 (the buyer passed, the gate failed open). B1 was a run that also had the gateway's rate limit skipped 259 times. Why Redis was slow in those runs was not found.
- **Order's connection pool.** Peak pending connections were 59, 126 and 14 with the gate and 99, 323 and 40 without. The ranges overlap, and B is lower in each of the three pairs; with one run per cell and a drift over the sitting, this is a direction, not a size.
- **The gateway container.** A swapped in all three runs (3,719 to 5,075 pages) and the gateway hit its 512 MB limit 199, 92 and 401 times; B swapped 1,014, 828 and 0 pages with no limit hit. This is the same shape as the three-against-none of the waiting room runs, and as there, the mechanism was not tested (fewer requests in flight at the gateway is one reading, not checked; B3's 0 pages may be the gate or chance, three runs per arm cannot say).
- **Buyers.** Their total time was shorter with the gate in each pair (arrival to final outcome p50 12.3, 6.9 and 5.6 s against 25.5, 21.0 and 19.1 s), mostly buyers being told sold out sooner (452 to 539 at the door). Buyers whose order was held were 63, 52 and 52 with the gate against 52, 53 and 53 without, so winners did not visibly lose. B3 lost 25 buyers' requests to 504s while the others lost none, and why was not found.
- **Fairness.** Not shown, as in the waiting room runs: the first quarter of the buyers by arrival won 94.9% to 100% of the tickets with the gate and 94.8% to 100% without, because the tickets are gone in the first seconds of the ramp.
- **Bots.** Bot orders in Order's database were 14, 30 and 27 with the gate against 37, 51 and 68 without. The gate answered bots with 409 quickly and they sent more requests (36, 190 and 291 against 38, 51 and 68), which fits the rate limit giving them 429s in B2 and B3 (111 and 211) and never in the A runs. That reading was not tested.
- **Not measured.** A clean A run (all three swapped), so how much of the difference is the gateway container and how much is the gate; the cost of the gate's Redis calls on a buyer who passes; the length of time with no counter at the start; whether three runs per arm is enough.

### Pattern B with a kill

Two more B runs, 700:140 with 10 bots, each made like the six above (Order and gateway recreated with the stock gate file, 200:40 warm-up, 20 seconds' pause). `run.sh` killed the service with SIGKILL once the rush was under way and started it again after 5 seconds. Neither has an A run beside it, so they say what happened under B and not what B changed. **Neither is clean: buyers' requests failed 3.30% and 7.22%, both over 1%, and Gatling exited 1 in both. The promise check, the notification check and the bank check passed in both.**

**One run was thrown away and repeated once.** The first attempt to kill Order never killed it. `run.sh` kills after a quarter of the buyers (175) have an order row in Order's database, and with the gate on only 151 order rows existed when I looked, after the rush; the run waited for the trigger and never ended. I stopped it, added `KILL_AFTER_ORDERS` to `run.sh` (commit `67fcbed`) and repeated the run once with `KILL_AFTER_ORDERS=100`. The 100 is a setting I picked, not a measurement. The thrown-away run's warm-up and log are kept as `Bkillorder-aborted.*`.

| Run | Killed | Orders by status when it was killed | Killed at, started again at | Swapped pages |
| --- | --- | --- | --- | --- |
| Bkillredis | `redis` | 210 rows at the end; at the kill: 73 pending, 73 sold out, 21 held, 29 confirming, 6 paying, 6 confirmed, 2 payment failed | 1795445992, 1795446003 (11 s apart) | 400 |
| Bkillorder | `order-service` | 100 rows; at the kill: 37 sold out, 18 held, 25 paying, 4 confirming, 1 payment checking, 15 confirmed | 1795447392, 1795447402 (10 s apart) | 1,232 |

| Run | Requests, all | Failed, all | Failed, buyers only | Place order p50 / p95 / p99 (ms) | Arrival to final outcome p50 / p95 (ms) | Failed buyers' requests |
| --- | --- | --- | --- | --- | --- | --- |
| Bkillredis | 1,473 | 7.06% (104) | 3.30% (46 of 1,395) | 6,516 / 10,492 / 11,973 | 6,866 / 17,916 | 33 place order (504), 8 pay (504), 5 status poll (504) |
| Bkillorder | 1,019 | 9.91% (101) | 7.22% (70 of 970) | 8,319 / 15,283 / 16,769 | 9,261 / 17,689 | 34 place order (22 times 504, 12 times 503), 36 status poll (32 times 503, 4 times 504) |

| Run | Orders in Order's database | Final order statuses (bots included) | Bank (charged / declined) | Notifications sent / expected | Buyers turned away at the door | Counter at the end | Inventory available at the end |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Bkillredis | 210 | 41 confirmed, 21 expired, 3 payment failed, 145 sold out | 41 / 3 | 65 / 65 | 477 | 41 | 41 |
| Bkillorder | 100 | 43 confirmed, 18 expired, 2 payment failed, 37 sold out | 43 / 2 | 63 / 63 | 584 | 29 | 29 |

- **Redis killed.** The gate counted 104 requests let through for lack of a counter and 106 let through because Redis failed or timed out (over the measured run, warm-up subtracted), 0 passes and 528 turned away; 104 + 106 = 210, the orders in the database. The counter at the end equalled Inventory's available number (41). Over the run the reconciliation job raised counters 2 times, filled 1, and skipped 2 ticks because Redis was down. The gateway counted 222 rate limit decisions let through without a decision, and its room Redis failure counter rose by 9 although no room was open (what that counter counts here was not looked up). Buyers lost 46 requests to 504s; whether these came from the 11 seconds without Redis or from the gateway as in the other B runs (B3 had 25 504s with no kill) was not separated, and no A run was killed the same way.
- **Order killed.** The kill came 61 seconds after the Gatling container started (the container runs Maven first, and the time of the first buyer was not logged), Gatling finished 9 seconds after the kill, and the service was started again 1 second after Gatling finished; when it was ready again was not logged. 100 orders existed at the kill and none was created after it. 584 buyers were turned away at the door in the run, 34 place order requests and 36 status polls got 503 or 504, and 30 buyers lost the end of their "pay to final result" to a status poll that failed. The promise check afterwards still found every order settled with the bank agreeing (43 charged, 43 confirmed). The counter at the end equalled Inventory's available number (29). Order's gate counters after the restart start from 0 and read 4 given back and 3 counters raised.
- **What this does not show.** A kill at an early moment of the ramp (this one came after the 100th order row and Gatling ended 9 seconds later, so most buyers had already been answered); an A run with the same kills; whether the counter survived the Redis restart or was refilled by the reconciliation job (both give 41); a clean run.

### The waiting room again, on the current settings (stopped after four of six runs)

After the kill runs I started the six alternating runs of the "Waiting room" section again, now with the two waiting room fixes (a buyer told sold out leaves the queue; the room's own 2 s Redis timeout) and `MAX_RAM_PERCENTAGE=60` for Order and the gateway: off1, on1, off2, on2, off3, on3, where "off" is Pattern A with no room and "on" is Pattern A with `WAITING_ROOM=1 ADMIT_RATE=40`, 10 bots for 15 seconds (`BOT_SECONDS=15`), the same recreate, warm-up and pause procedure as above. **I stopped after the fourth run (on2), so there are two runs of "off" and one finished run of "on", and none of them is clean.** The stop was my call: on2's gateway stopped answering (below), and the 2.5 hour budget was close to used up.

| Run | Room | Requests | Failed, all | Failed, buyers only | Swapped pages | Gateway limit hits | Clean |
| --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | no | 5,551 | 0.04% (2) | 0.04% (2 of 5,513) | 5,369 | 38 | no, swapped |
| on1 | yes | 2,604 | 5.61% (146) | 1.56% (39 of 2,497) | 18 | 0 | no, buyers failed 1.56% |
| off2 | no | 2,614 | 26.21% (685) | 26.03% (671 of 2,578) | 3,756 | 0 | no, collapsed (below) |
| on2 | yes | not completed | | | not recorded | not recorded | no, the gateway stopped answering (below) |

| Run | Place order p50 / p95 / p99 (ms) | Queue wait p50 / p95 (ms) | Order to held or sold out p50 / p95 (ms) | Pay to final result p50 / p95 (ms) | Arrival to final outcome p50 / p95 (ms) |
| --- | --- | --- | --- | --- | --- |
| off1 | 7,592 / 16,994 / 18,776 | | 27,393 / 39,250 | 36,257 / 38,090 | 29,354 / 41,725 |
| on1 | 5,445 / 11,674 / 14,056 | 11,077 / 17,997 | 8,519 / 15,230 | 8,632 / 16,016 | 15,732 / 21,250 |
| off2 | 12,297 / 60,088 / 63,192 | | 51,038 / 85,533 | 117,541 / 125,043 | 54,224 / 107,339 |

on1's place order covers the 260 buyers who got a token; its "pay to final result" covers the 59 whose order was held (off1: 50, off2: 31).

| Run | Orders in Order's database | Final order statuses (bots included) | Bank | Notifications sent / expected | Bot orders in Order's database | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Gateway GC pauses, total (longest 5 s step) | Outbox oldest (max) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | 737 | 45 confirmed, 13 expired, 5 payment failed, 674 sold out | 45 charged, 5 declined | 63 / 63 | 38 | 322 | 3.36 s (1.28 s) | 6.45 s (1.85 s) | 1.8 s |
| on1 | 251 | 48 confirmed, 9 expired, 5 payment failed, 189 sold out | 48 charged, 5 declined | 62 / 62 | 0 | 0 | 0.27 s (0.07 s) | 2.90 s (1.25 s) | 0.8 s |
| off2 | 392 | 54 expired, 2 payment failed, 17 refunded, 319 sold out | 17 charged then refunded, 2 declined | 73 / 73 | 27 | 96 | 9.09 s (0.28 s) | 29.68 s (1.13 s) | 22.7 s |

The promise check and the notification check passed in off1, on1 and off2. It did not run for on2.

- **The excess admission tokens are gone in the one finished room run.** In on1 the gateway's `admitted_total` was 260 and `admitted_seen_total` (tokens a buyer read) was 260. In the earlier room runs the admitter issued 400, 385 and 414 tokens for 197, 261 and 238 buyers who saw one. The gateway also removed 418 buyers who had been told SOLD_OUT from the queue (`sold_out_removed_total`) and counted 70 tokens rejected, matching the 70 bot 403s; 37 more bot requests got 429. No bot got an order (0 bot orders in Order's database, against 38 in off1). One run is one run; whether the fix removed the cause for good was not tested beyond it.
- **No room 503s in on1.** The room's Redis failure and timeout counters stayed at 0; the 39 failed buyer requests were all gateway 504s (24 status polls, 9 place orders, 6 payments). The earlier room runs had 7 to 87 Redis failures. Why on1's 504s happened was not found, and the VM swapped only 18 pages in the run.
- **Order with and without the room.** Pending connections were 0 with the room and 322 without in the pair that finished (off1 and on1); orders in Order's database were 251 against 737. This is the same shape as before and carries the same caveat: the room spread arrivals out and also told 440 buyers SOLD_OUT in the queue, and the runs cannot separate the two.
- **off2 collapsed.** 487 of the 700 place order requests failed (503 and 504 answers, and 60 s request timeouts), no order was confirmed, 17 charged orders were refunded and the three promises still held. Order's pending connections peaked at only 96, no container hit its memory limit and the gateway's longest GC step was 1.13 s, so the earlier explanations (Order's pool, the gateway's memory limit) do not fit this run. The Prometheus series of both Order and the gateway have no samples for about a minute inside the run. Redis logged "Asynchronous AOF fsync is taking too long (disk is busy?)" at 22:48:40 local time, inside off2's window (about 22:46:02 to 22:50:23), and `aof_delayed_fsync` reads 1 afterwards. That one event fits in time; it was not tested as the cause, and the cause of the collapse was not found.
- **on2: the gateway stopped answering.** Prometheus saw the gateway up 46 s after the Gatling container started and down 106 s after and at every sample after that (samples a minute apart), its CPU use was about 1.6% in the last sample before, its Docker health check timed out, and all 710 requests Gatling sent (700 joins and 10 bots) ended in 60 s request timeouts. The container was still running (not restarted, 328 MiB of its 512 MiB in use), Redis answered PING, and the gateway logged nothing after a Rate limit store warning at 22:58:02, before the run started. A thread dump (SIGQUIT) was taken; I first read it as showing only platform threads, but it does list the virtual threads that were mounted on a carrier, and what it shows is in "Reading the on2 thread dump" below. The cause was not found, and one hang in one run does not say how often it happens. I stopped the series here and did not run off3 and on3. The thread dump and the gateway log are in `load-tests/target/final-2026-11-23/on2-gateway-*.txt`.
- **What this does not settle.** The room against no room on the current settings (two runs of one arm, one of the other, none clean); how often the gateway stops answering (once, in on2); whether the disk is slow on this laptop (the one Redis warning is the only trace).

### Reading the on2 thread dump, and a cold gateway burst that did not reproduce it (2026-11-24)

**What the dump shows** (`load-tests/target/final-2026-11-23/on2-gateway-threads.txt`):

- All four carrier threads (`ForkJoinPool-1-worker-1` to `-4`) carry a mounted virtual thread, and all four are blocked on a monitor: two wait for a class loading lock of the fat jar's class loader (`0xee080838`), two wait for the monitor of a `UrlNestedJarFile` (`0xf3431338`).
- The holder of the class loading lock is virtual thread #6957, and it is one of the two that wait for the jar monitor: its top frame is `NestedJarFile.hasEntry`, and it is loading a class for the first time from inside a native `defineClass1` frame while serving the 403 path (`Problems.problem`, `DefaultServerResponseBuilder.body`). So it holds one lock and waits for the other.
- No mounted thread holds the jar monitor. Its holder is a virtual thread that is not mounted, and a dump does not list those. Two readings fit and the dump cannot tell them apart: a lock-order inversion between a class loading lock and the jar monitor, or carrier starvation (the holder is runnable but all four carriers are taken by threads that wait for it).
- The other jar-loading waiter (#6959) was on the queue join path (`RoomStore.enter`), also loading a class for the first time. The dump therefore points at cold class loading in the fat jar under virtual threads, on two paths first used in that run. It does not prove that this was the cause.

**The cold burst.** To reproduce it I brought up the gateway and what it needs (Order, Inventory, Redis, Postgres, Kafka, RabbitMQ), opened a room on a fresh event, and recreated the gateway so its JVM was cold. Once its health check answered and after a pause of 3 s (so the room directory had been filled), a client container on the compose network sent a burst at the same moment, each request with its own buyer id. The method and scripts are in `load-tests/experiments/cold-gateway-burst/`. The client in the repository is a cleaned-up copy of the one I ran and was not run again after the copy.

| Burst | Tries | Tries with a request left unanswered after 60 s |
| --- | --- | --- |
| 300 x `POST /orders` without a token (the 403 path); answered 403 in 2.9 to 7.5 s | 10 | 0 |
| 600: 300 of those and 300 x `POST /events/{id}/queue` (the join path); 4.5 to 6.3 s | 10 | 0 |
| the 600 mix with `-Djdk.virtualThreadScheduler.parallelism=1 -Djdk.virtualThreadScheduler.maxPoolSize=1` | 3 | 0 |
| 1,000 mix with the container limited to half a CPU (`cpus: 0.5`), 40 s limit | 5 | 3 had unanswered requests, but every one of the five also had answers (the others got 200, 400, 403, 503 or 504), so it was a slow gateway, not a stopped one |

**It was not reproduced.** In the 23 tries without a CPU limit no request went unanswered. The three thread dumps from the half-CPU tries show no thread waiting to lock anything. Ten tries per setting is small evidence, and the real hang happened after about 770 s of a 700 buyer run with the VM under memory pressure, which this did not copy: no Order or Payment traffic, no swapping, and the first burst came right after the start and not after the warm-up run the load runs use. So I did not pick or commit a fix: none of the fixes I had in mind (loading the classes of the 403 and 503 bodies at start, turning virtual threads off for the gateway, a smaller scheduler setting) could be tested against a repro. The mechanism is a plausible reading of the dump and nothing more.

**Other services.** Inventory, Order, Payment, Notification, fake-bank and the demo set `spring.threads.virtual.enabled: true` and are built by the same Dockerfile into the same kind of Spring Boot fat jar, so they would have the same exposure if the reading is right. None of them has shown a hang; the gateway has more first-use code under a burst because of the room. Nothing was changed in them.

**off2.** Its 159 buyer requests that timed out at 60 s came with many 502, 503 and 504 answers, which a stopped gateway would not give; there is no thread dump for it, so this does not say whether it was the same thing and I am not claiming either.

## Stalls under load: memory limits against the VM, and a replay with a watchdog (2026-11-29)

Six failures had shown up only under load on this laptop and their causes were not found: the on2 gateway hang, the off2 collapse, the 504s in B3, Redis commands timing out at 500 ms in the first e2e run of 2026-11-28, a demo start of 65 s with `up --wait` exit 1, and a Grafana that never answered under tracing. One shared suspect was tested first: the compose memory limits add up to more than the Docker VM has, so the VM swaps and stalls. Then the on2 sequence was replayed with evidence capture. **Result in one line: the VM was not short of memory during the load runs and its stalls line up with CPU saturation, not with memory; the gateway hang did not happen again in six runs; no change to the stack was supported by the data, so none was committed.**

### Method

**Machine and stack.** As in "Method" above. The Docker VM reports 4,999,724 kB (4,882 MiB) of memory, 2 GiB of swap, 4 CPUs, kernel 6.18.58.1-microsoft-standard-WSL2. The stack was started from nothing (`down -v` first) with `docker-compose.yml` and `docker-compose.load.yml`, then `up -d prometheus`, from images built the hour before from the current sources (the gateway and Order code has not changed since 2026-11-24). Gatling ran as in `run.sh`.

**Limits against the VM.** The sums are `mem_limit` of every service of the files and profiles, read from `docker compose config` (saved in `load-tests/target/stall-2026-11-29/limit-sums.txt`).

**What ran beside every run** (`load-tests/experiments/stall-watch/`):

- `vm-sampler.sh`, in a privileged alpine container with the host's PID and cgroup namespaces, every 2 s: `/proc/pressure/memory`, `io` and `cpu` totals, `pswpin`, `pswpout`, `pgmajfault`, `MemAvailable`, `SwapFree`, and per container `memory.current`, `memory.events` (`high`, `max`, `oom`, `oom_kill`) and `memory.swap.current`. Reading every cgroup makes one loop take about 2.7 s, so a gap of more than 5 s between two samples means the container was not scheduled for about twice its normal time.
- `docker-stats-loop.sh`, a `docker stats --no-stream` every 5 s.
- `watchdog.sh`, every 5 s a probe from inside the gateway container of the management health endpoint (port 9081) and of the public port (8080), each with `curl -m 10`. When a probe fails, or the whole `docker exec` takes 10 s or more, it saves for the gateway and for Order `jcmd 1 Thread.print -e` and `jcmd 1 Thread.dump_to_file -format=json` (run from a privileged JDK container in the target's PID namespace, because the service images are JRE only and have no `jcmd`), the gateway's SIGQUIT dump from its log, the VM's pressure and vmstat files, `docker stats`, and Redis persistence and latency info. At most 3 captures per run.
- `series.sh` replays the sequence of 2026-11-23: for every run `up -d --force-recreate --wait order-service gateway`, a 200:40 warm-up with 10 bots for 15 s and no room, a 20 s pause, the measured run (700:140, ramp 10 s, `BOTS=10 BOT_SECONDS=15`, with the room `WAITING_ROOM=1 ADMIT_RATE=40`), a 20 s pause. Order: off1, on1, off2, on2, off3, on3, from 00:24 to 01:23 local time.

### Memory limits against the VM

| Files and profiles | Sum of `mem_limit` (MiB) | Against 4,882 MiB |
| --- | --- | --- |
| base file only | 5,376 | over by 494 |
| base + load override + Prometheus (the load run's stack) | 5,632 | over by 750 |
| the same plus the Gatling container (1 GiB limit) | 6,656 | over by 1,774 |
| base + demo profile | 5,888 | over by 1,006 |
| base + demo + observability (Prometheus and Grafana) | 6,400 | over by 1,518 |
| base + tracing file + observability (Tempo 512 MiB, Grafana, Prometheus) | 6,400 | over by 1,518 |
| the last one plus the demo | 6,912 | over by 2,030 |

By the limits the VM is oversubscribed in every case. A limit is a ceiling, not use. During the six measured runs the sum of `docker stats` memory over all containers, Gatling included, peaked at 3,340 to 3,406 MiB (5 s samples). The VM's `MemAvailable` did not go below 1,108 MiB in any measured run.

### The six runs

All rows are the measured run (700:140), one each. The promise check, the notification count and the Gatling report copy of `run.sh` did **not** run in any of them (a bug of mine, see Deviations), so there is no verdict on the three promises for these runs, and the Gatling numbers are those the simulation printed at its end. "Failed" counts include the 10 bots, whose 403, 409 and 429 answers Gatling counts as failed. "Place order failed" is the simulation's own percentage for that request (its assertion is under 1.0). The percentiles are over all requests.

| Run | Requests | Failed | Place order failed | p50 / p95 / p99 (ms) | Order pending connections (max) |
| --- | --- | --- | --- | --- | --- |
| off1 | 3,595 | 209 | 27.4% | 4,537 / 48,010 / 60,008 | 77 |
| on1 | 3,791 | 124 | 3.3% | 3,617 / 13,259 / 27,719 | 0 |
| off2 | 3,497 | 31 | 3.4% | 4,073 / 24,900 / 32,137 | 34 |
| on2 | 2,680 | 236 | 8.7% | 5,333 / 17,663 / 21,893 | 49 |
| off3 | 3,803 | 157 | 12.1% | 3,135 / 18,212 / 21,797 | 42 |
| on3 | 2,370 | 95 | 10.0% | 3,964 / 18,155 / 20,173 | 12 |

| Run | Pages swapped out (VM) | Lowest `MemAvailable` (MiB) | Memory stall `some` / `full`, max | I/O stall `some` / `full`, max | CPU stall `some`, mean | Samples more than 5 s apart (longest) | Gateway limit hits | Gateway health probes unanswered in 10 s |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | 4,109 | 1,172 | 17% / 11% | 37% / 16% | about 65% | 10 (6.6 s) | 94 | 1 of 50 |
| on1 | 2,672 | 1,142 | 9% / 4% | 20% / 5% | about 65% | 2 (5.6 s) | 195 | 0 of 20 |
| off2 | 2,836 | 1,144 | 3% / 1% | 24% / 8% | about 62% | 0 (3.7 s) | 212 | 0 of 18 |
| on2 | 572 | 1,173 | 4% / 2% | 26% / 8% | about 64% | 0 (4.9 s) | 97 | 0 of 14 |
| off3 | 1,006 | 1,108 | 3% / 2% | 33% / 7% | about 66% | 0 (4.5 s) | 122 | 0 of 19 |
| on3 | 3 | 1,182 | 4% / 3% | 28% / 8% | about 56% | 0 (3.8 s) | 0 | 0 of 15 |

The stall shares are the growth of the kernel's pressure totals over each sampling interval, so they are rough. The worst stretch was off1's warm-up: 31 samples more than 5 s apart over 608 s, the longest 19.8 s, and that 200:40 warm-up took 10 minutes (the other five warm-ups took 93 to 208 s). The first warm-up also compiles the simulation with Maven in the Gatling container, and the stack had just been started; I did not separate the two.

### Do the stalls line up with the failures?

- **Not with memory.** In the run that stalled most (off1) the memory stall was at most 17% (`full` 11%), at least 1,172 MiB was available, and the VM wrote 4,109 pages to swap and read back 63. off2 (place order failed 3.4%) and on1 (3.3%) swapped 2,836 and 2,672 pages, while on3 swapped 3 pages and failed 10.0%. Swapping does not order the runs by failures.
- **With CPU.** In the intervals with a gap over 5 s the CPU stall (`some`) read from 55% to over 100% in every one I looked at (the first 12 gaps of off1's warm-up: 55% to 103%; the 10 gaps of its measured run: 69% to 96%), against run means of 56% to 66%. The VM has 4 CPUs on a 2-core laptop, shared by Gatling, Maven, Postgres, Kafka and five JVMs, and the sampler and `docker exec` are scheduled like everything else. That fits a CPU-starved VM. It was not tested by lowering the load, so it is a reading of these counters.
- **Prometheus gap.** In off1 Prometheus has 509 of 523 one-second slots for the gateway and 514 for Order in the run's window (missing stretches of about 14 s and 9 s). The other five runs have none missing, or a few. This has the shape of the minute-long gap in off2 on 2026-11-23 but is much shorter. The cause of the longer one was not found and was not seen again.
- **The gateway's own limit.** The gateway container hit its 512 MiB limit 94 to 212 times in five of six runs, with at most 14 MiB of its pages in swap. The run with no hit (on3) failed 10.0% of place order and the run with the most hits (off2, 212) failed 3.4%, so hits and failures do not go together in this set. Why the gateway sits at its limit with a heap of 60% of 512 MiB was not looked into again.
- **Order's connection pool.** Pending connections peaked at 77, 34, 49, 42 and 12 in five runs; the one run with none (on1) had a place order failure of 3.3%. That is the earlier explanation (Order's pool of 10 queues under 700 buyers). It was not varied here.
- **off1's 60 s timeouts** (p99 60,008 ms) came while the gateway's public port answered within 6 s at every probe, so the gateway was not stopped.

### Reproducing the gateway hang

Six runs, three of them with the room (on1, on2, on3), in the sequence that hung. **The gateway answered every probe but one, and that one was answered at the next probe.** All five captures (three in off1, one each in on1 and on2) fired because the probe's `docker exec` took 10 s or longer on a CPU-saturated VM, not because the gateway did not answer: its health answered in 0.02 to 1.2 s in those probes. The dumps therefore show a busy gateway, not a hung one. The on2 capture (gateway at 95% CPU, 449 MiB of its 512 MiB) has one blocked thread, an `HttpClient` selector manager waiting for a selector lock, which is normal. The one real miss was in off1 (epoch second 1795887895): the management health probe timed out at 10 s while the public port answered in 1.2 s, and no dump was taken because the three captures of that run were already spent on slow-exec captures. So I have no dump of a hung gateway, and the on2 hang of 2026-11-23 was **not reproduced** (six runs, three with the room, after 23 cold-start bursts on 2026-11-24). Three room runs is small evidence; the original hang came once, about 770 s into one run.

`Thread.dump_to_file -format=json` works from a sidecar JDK container (about 7 s for the gateway) and listed 35 to 134 threads for the gateway. Whether it would list an unmounted virtual thread stuck on the jar monitor, which is what the on2 dump lacked, was not shown, because no hung state was captured.

### The other items

- **B3's 504s with no swap and no limit hits.** Not looked at again. This series had 503s and 504s in every run, including on3 with no limit hit and 3 swapped pages, so 504s do not need swap or a limit hit. What causes them was not found.
- **Redis commands timing out at 500 ms in the first e2e run (2026-11-28).** Not reproduced and not measured in this series (no timeout counter was read). The sampler shows a VM whose CPU stall passes 100% in places, which would delay a 500 ms Redis call like everything else. That is a reading, not a finding.
- **Demo start of 65 s.** On a stack that was already running and idle, `up -d --wait demo` took 44 s in all and the JVM logged "Started DemoApplication in 18.637 seconds"; the container's health log shows connection refused until then and the first probe after it passed. The 65 s was not reproduced and its cause was not found, and the demo's `start_period` of 60 s was not changed because the start fits on an idle machine. A cold start of the whole stack (`up -d --wait` from nothing, images built) took 4 min 41 s, the gateway being the last to become healthy.
- **Grafana.** Reproduced; cause not found. With the observability profile on the base stack (no tracing file), `up -d --wait grafana` exited 1 "unhealthy" in all four tries. During the last try the VM's load average read 54 and 30 minutes later (4 CPUs), with the CPU stall `some` at about 90% over the last minute and 202 MiB free (1.4 GiB available), although the containers were idle (the busiest were Kafka and Grafana).
  - Try 1, 256 MiB limit (the repository's setting): the container's memory sat exactly at its 268,435,456 byte limit, `memory.events` `max` read 79,394 and later 82,730, and Grafana had not listened after 5.5 minutes. Its log shows 728 database migrations taking 46.9 s and then the bundled plugins registering one every 1 to 12 s.
  - Try 2, same limit: unhealthy after 2 min 15 s, `max` 3,755.
  - Try 3, limit 512 MiB: listening after about 2.7 minutes, 228 limit hits at the end.
  - Try 4, limit 512 MiB and a health `start_period` of 180 s: unhealthy after 5 min 4 s with `max` 0; its log shows the migrations alone took about 2 min 40 s and the first plugin registered 60 s after "Loading plugins".

  So at 512 MiB Grafana started in 2.7 minutes once and not within 5 minutes another time, with no limit hit in the slow one. The memory limit is not shown to be the cause, and the larger limit and the longer start period were tried and **reverted, not committed**. The slow phases (SQLite migrations, plugin start) happened while the VM's CPU stall was high; whether the host starved the VM in those minutes was not measured. Grafana was not tried with the tracing file. Logs: `load-tests/target/stall-2026-11-29/grafana-*.log`.

### Fixes

None committed to the stack. Against the candidates in the brief:

- **Lower or rebalance memory limits or heap.** The data does not show the VM short of memory in the load runs (lowest `MemAvailable` 1,108 MiB, memory stall `full` at most 11%), and the failures do not follow swapping or the gateway's limit hits. The oversubscription on paper is real (6,656 MiB of limits for the load run against 4,882 MiB, 6,400 to 6,912 with the demo, Grafana and Tempo), and the one time the VM looked short of free memory (202 MiB free, 1.4 GiB available, load average 30 to 54, with the whole stack, demo and Grafana up) was not recorded with the sampler.
- **A warm-up of the gateway's cold paths.** No hung gateway was captured, so nothing points at class loading.
- **A longer `start_period` for the demo.** Not supported (44 s on an idle machine).
- **Grafana.** Tried and reverted, see above.

### What this does not settle

- Whether the VM's CPU stalls come from the host: the sampler sees only the VM's view, and the host's CPU was not logged during the series (the host read 73% processor load once, during the Grafana tries).
- Whether the gateway can still hang: six runs without a hang.
- The three-promise result of these six runs: the check did not run.
- Whether off1's long first warm-up and 19.8 s gaps came from the first Maven compile in the Gatling container or from the freshly started stack.
- Why Grafana is slow to start here, and what causes the 504s.

### Deviations from the plan

- **The host's `mvnw` step of `run.sh` failed in all twelve calls of `series.sh`** ("Could not find or load main class org.codehaus.plexus.classworlds.launcher.Launcher"). `series.sh` exported `MSYS_NO_PATHCONV=1` for its own `docker exec` paths, and that stopped Git Bash from converting the Maven wrapper's class path. `run.sh` then exited 1 before the promise check, the notification count, the bot-order count and the copy of the Gatling report. I found it only after the series. What remains is the Gatling console output in `load-tests/target/stall-2026-11-29/s1/*.run.log`. `series.sh` now runs `run.sh` with that variable unset; that change was not run again.
- The watchdog's "10 s or more" rule on the `docker exec` time fired on a busy VM and used up off1's three captures on slow probes; the one real miss had no dump.
- The first sampler start failed on a shell error, so the cold start of the whole stack has only the `docker stats` loop and no pressure files.
- `jcmd` is not in the service images; the dumps come from a JDK sidecar container in the target's PID namespace.
- The series stopped at six runs, the most the brief allowed. The Grafana tries used the stack after the series; no run with the tracing file was made.

Files: `load-tests/target/stall-2026-11-29/` (not committed, `target/`): `s1/` has `driver.log`, `*.run.log`, `vm.tsv`, `stats.txt`, `probes.log`, `analysis.txt` and the captures per run; also `limit-sums.txt`, `grafana-*.log` and `demo-start.log`.

## The same series on a Google Cloud VM (2026-11-29)

The six runs of the section above left failures on the laptop whose causes were not found: place order failing for 3.3% to 27.4% of the buyers, stalls, 504s. The same series (same labels, same procedure as `series.sh`) was run again the same day on a rented Linux VM, to ask whether those failures come with that laptop. **Result in one line: on the VM none of the buyers' requests failed in any of the six runs, the three promises held in all six runs and in all six warm-ups, and the sampler saw no memory pressure, almost no I/O pressure, no swap and no gap over 5 s; that supports "the remaining failures and stalls on the laptop come from the machine, not from a code defect that shows under this load", but it does not say which resource, and the on2 gateway hang, the 504s and the Redis 500 ms timeouts did not occur on the VM, so they were not reproduced and their causes are still not found.** Gatling's "All Requests" failure rate reads about 98% in every run; that is the bots, explained below. One series, one run per label.

### Method

**Machine.** From `host-info.txt` (taken at 06:12 UTC at the start of the series) and the method of the sections above.

| | Laptop (the section above) | Google Cloud VM |
| --- | --- | --- |
| CPU | Intel Core i7-4510U, 2 cores, 4 threads; the Docker VM had 4 CPUs | `n2-standard-8` in `asia-southeast2-a`: 8 vCPUs (4 cores, 2 threads each), Intel Xeon at 2.80 GHz (Cascade Lake), KVM |
| Memory | 10 GB of RAM; the Docker VM had 4,882 MiB and 2 GiB of swap | 32,088 MiB, no swap |
| Disk | the Docker Desktop VM's disk file on the laptop's C: drive (its type and speed were not recorded) | 100 GB `pd-ssd`, ext4 |
| OS and Docker | Windows 10, Docker Desktop (engine 29.9.3), kernel 6.18.58.1-microsoft-standard-WSL2 inside the VM | Ubuntu 24.04.5 LTS, kernel 7.0.0-1018-gcp, Docker Engine 29.10.1 on Linux (cgroup v2, systemd driver) |

**Same as the laptop series.** The compose files and so the container limits (gateway 512 MiB, Order 768 MiB, as `docker stats` shows them), images built from the sources, Gatling in a 1 GiB container on the same machine as the stack, the sampler, the docker stats loop and the watchdog, and the sequence of `series.sh`: for every label `up -d --force-recreate --wait order-service gateway`, a 200:40 warm-up with 10 bots for 15 s and no room, a pause, the measured 700:140 run (ramp 10 s, 10 bots for 15 s, the "on" labels with `WAITING_ROOM=1 ADMIT_RATE=40`), a pause, in the order off1, on1, off2, on2, off3, on3. The commit pushed to the VM was `361ecab` (`host-info.txt`). `git log` shows no commit after 2026-11-28 that touches the gateway, Order, Inventory, Payment, Notification, the two compose files or `load-tests/src`, so the services and the simulation are those of the laptop series. I did not check fake-bank or the Dockerfile, and I did not compare the images.

**Different from the laptop series.**

- **A smoke run first.** Before off1, a run of 40 buyers for 8 tickets (88 requests, none failed, `smoke.log`) filled the Maven cache of the Gatling container and showed the promise check works. So off1 started on a stack that had seen a little traffic; on the laptop it started on the freshly built stack.
- **The promise check ran.** On the laptop the host's Maven step of `run.sh` failed in all twelve calls (see "Deviations from the plan" above). On the VM `series.sh` runs `run.sh` without `MSYS_NO_PATHCONV` (commit `75bf1b2`), and the check, the notification count, the bot-order count and the copy of the Gatling report all ran, for the twelve runs and the smoke run.
- **Linux fixes to the scripts** (commit `fe10df9`): the cgroup path under systemd and the owner of the Gatling output.
- **Not started:** Grafana, and the tracing file. Prometheus ran, as on the laptop.

**Timing** (`timeline.txt`, `driver.log`). The stack from nothing (`down -v`, `up --build --wait`, Prometheus) took 157 s; the laptop's took 4 min 41 s. The series took 27 min 40 s, from 06:13:19 to 06:40:59 UTC; the laptop's took about an hour. The warm-ups took 130 or 131 s each, where the laptop's took 93 to 208 s except the first, which took 10 minutes. Gatling's "started" to "finished" lines are 22 or 23 s apart in every measured run.

### The three promises

**Held in all 12 runs of the series (6 measured, 6 warm-ups) and in the smoke run.** `promises.txt` has "PROMISES HELD" for all twelve and ends with "measured runs with the promise check passed: 6 of 6, without a result: 0". Notifications sent equalled notifications expected in every run. No run swapped a page (the `run.sh` line reads 0 in all twelve), no container limit hit was counted before or after any run, and Gatling's exit code was 0 in all twelve. The laptop series of the same day had no check; this is the first series of 2026-11-29 in which it ran.

| Run | Room | Orders in Order's database | Final order statuses (bots included) | Bank (charged / declined) | Notifications sent / expected | Bot orders in Order's database | Settled after |
| --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | no | 770 | 33 confirmed, 50 expired, 687 sold out | 33 / 0 | 83 / 83 | 70 | 98 s |
| on1 | yes | 200 | 56 confirmed, 4 payment failed, 140 sold out | 56 / 4 | 60 / 60 | 0 | 1 s |
| off2 | no | 770 | 39 confirmed, 50 expired, 1 payment failed, 680 sold out | 39 / 1 | 90 / 90 | 70 | 98 s |
| on2 | yes | 206 | 58 confirmed, 4 payment failed, 144 sold out | 58 / 4 | 62 / 62 | 0 | 1 s |
| off3 | no | 770 | 40 confirmed, 50 expired, 5 payment failed, 675 sold out | 40 / 5 | 95 / 95 | 70 | 99 s |
| on3 | yes | 204 | 57 confirmed, 5 payment failed, 142 sold out | 57 / 5 | 62 / 62 | 0 | 1 s |

The runs without the room settle after about 98 s, which fits the check waiting for holds nobody paid to expire (50 expired orders in each; the hold is 2 minutes); I did not trace which orders those were. With the room no bot got an order, as on 2026-11-17.

### The buyers

All rows are the measured run (700:140). "Buyers' requests" are all requests except `bot place order`. Percentiles are Gatling's, from `index.html` through `report.sh` (the `[report]` lines of each `<label>.run.log`).

| Run | Buyers' requests | Buyers' failed (429 / 403 / other) | Place order requests | Place order failed | Place order p50 / p95 / p99 (ms) | Arrival to final outcome p50 / p95 / p99 (ms) | Queue wait p50 / p95 / p99 (ms) |
| --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | 1,532 | 0 (0 / 0 / 0) | 700 | 0% | 21 / 52 / 72 | 37 / 105 / 257 | not applicable |
| on1 | 1,951 | 0 (0 / 0 / 0) | 200 | 0% | 45 / 107 / 184 | 29 / 256 / 306 | 23 / 116 / 143 |
| off2 | 1,480 | 0 (0 / 0 / 0) | 700 | 0% | 17 / 47 / 67 | 29 / 117 / 176 | not applicable |
| on2 | 2,021 | 0 (0 / 0 / 0) | 206 | 0% | 47 / 108 / 138 | 35 / 274 / 367 | 27 / 124 / 148 |
| off3 | 1,530 | 0 (0 / 0 / 0) | 700 | 0% | 17 / 44 / 67 | 29 / 122 / 189 | not applicable |
| on3 | 1,932 | 0 (0 / 0 / 0) | 204 | 0% | 44 / 81 / 92 | 21 / 242 / 348 | 19 / 92 / 123 |

Buyers' requests are the "All Requests" total minus the bot requests of the table in the next part. With the room, place order covers only the buyers who were admitted (200, 206 and 204 of 700); "arrival to final outcome" covers all 700. The simulation's assertions (under 1% failed for the buyers' place order, read order and pay requests) passed in all twelve runs. For scale only: on the laptop the same place order request failed 192 of 700, 8 of 242, 24 of 700, 16 of 184, 85 of 700 and 20 of 200 (off1 to on3, 27.4% to 3.3%; the Gatling output in `stall-2026-11-29/s1/*.run.log`), and in the 2026-11-17 laptop series (older code) the buyers' arrival to final outcome p50 was 6.4 to 25.7 s against 21 to 37 ms here. The 2026-11-29 laptop series has no `[report]` lines, so there is no like-for-like table of the buyers' groups for it.

| Run | Order pending connections (max) | Order GC pauses, total (longest 5 s step) | Order heap committed (max) | Gateway GC pauses, total (longest 5 s step) | Gateway heap committed (max) | Order outbox oldest (max) | Rate limit let through without a decision | Room Redis calls that failed |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | 0 | 0.05 s (0.02 s) | 45 MiB | 0.38 s (0.11 s) | 53 MiB | 0.06 s | 0 | 0 |
| on1 | 0 | 0.04 s (0.02 s) | 45 MiB | 0.39 s (0.21 s) | 53 MiB | 0.07 s | 0 | 0 |
| off2 | 0 | 0.05 s (0.02 s) | 46 MiB | 0.26 s (0.09 s) | 53 MiB | 0.10 s | 0 | 0 |
| on2 | 0 | 0.03 s (0.02 s) | 45 MiB | 0.52 s (0.17 s) | 53 MiB | 0.03 s | 0 | 0 |
| off3 | 0 | 0.06 s (0.02 s) | 45 MiB | 0.34 s (0.12 s) | 53 MiB | 0.12 s | 0 | 0 |
| on3 | 0 | 0.04 s (0.02 s) | 45 MiB | 0.54 s (0.16 s) | 52 MiB | 0.05 s | 0 | 0 |

These are the `[report] prometheus` lines of each run: a window of 23 or 24 s ending at the end of the simulation, samples every 5 s, so a shorter peak can be missed. Order's pool never queued, in the runs without the room too (the laptop's maxima, off1 to on3: 77, 0, 34, 49, 42 and 12). The room counters of the three room runs: joined 362, 368 and 346, admitted 200, 206 and 204, tokens rejected (403) 70 in each. The watchdog's probe every 5 s of the gateway's management and public ports was answered 300 of 300 times, the slowest `docker exec` took 1 s (`probes.log` of the six runs), and no capture was taken. The compose log taken at the end has no WARN or ERROR line from any of the six services (for Order and the gateway it holds only the last container, as they are recreated before each run).

### Why "All Requests" reads about 98% failed

| Run | All requests | Failed, all | Failed % | Bot requests | Bot 429 | Bot 403 | Bot orders accepted | Laptop's bot requests (same label) | Laptop's all requests |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | 98,883 | 97,281 | 98.38 | 97,351 | 97,281 | 0 | 70 | 10 | 3,595 |
| on1 | 98,861 | 96,910 | 98.03 | 96,910 | 96,840 | 70 | 0 | 70 | 3,791 |
| off2 | 104,244 | 102,694 | 98.51 | 102,764 | 102,694 | 0 | 70 | 33 | 3,497 |
| on2 | 106,945 | 104,924 | 98.11 | 104,924 | 104,854 | 70 | 0 | 101 | 2,680 |
| off3 | 107,367 | 105,767 | 98.51 | 105,837 | 105,767 | 0 | 70 | 24 | 3,803 |
| on3 | 98,355 | 96,423 | 98.04 | 96,423 | 96,353 | 70 | 0 | 75 | 2,370 |

**Do not read the 98% as the stack failing.** The 10 bots send `POST /orders` in a loop for 15 s, one request after the other. On the VM the gateway answered a bot in about 1 ms (`bot place order` p50 1 ms in every run), so each bot sent about ten thousand requests, and nearly all of them got `429` from the rate limit (with the room, 70 got `403` for having no token). Gatling counts a 429 and a 403 as failed, so they are all but a handful of the failed requests (the failures-by-message lines name only `bot order accepted, found 429` and `found 403`), and the buyers' own failures were 0. The simulation's assertions are on the buyers' requests, which is why the exit code was 0. The rate limit's write bucket holds 5 tokens and gives 1 back every 5 s (`gateway/src/main/resources/application.yml`); that fits the same 70 requests (7 per bot) getting through in each run, as accepted orders without the room and as 403 with it. I read the settings and did not test that.

**The request totals are therefore not comparable with the laptop's.** The laptop's 2,370 to 3,803 requests are mostly the buyers' own, because its bots sent only 10 to 101 requests per run (the table; from the Gatling output of `stall-2026-11-29/s1`). The VM's totals of about 98,000 to 107,000 come from bots that could send 96,353 to 105,837 requests each run. The percentiles over "All Requests" (p50 1 ms, p95 5 to 7 ms on the VM) are the bots' refusals, not the buyers'; use the buyers' table above. It also means the VM's gateway answered about 6,000 refusals per second beside the buyers (Gatling's mean of failed requests per second in `off1.run.log`: 6,080), more work for the rate limit than the laptop series gave it, with the buyers unaffected. The load was not the same load answered faster.

### The sampler

The sampler (`vm-sampler.sh`, every 2 s) and `analyze.py` ran as on the laptop; the figures are from `s1/analysis.txt`, except the last column. Every row is one measured run; the warm-ups are in the paragraph after the table.

| Run | Samples over | Samples more than 5 s apart (longest gap) | Memory stall `some` / `full`, max | I/O stall `some` / `full`, max | Pages swapped out / in | Lowest `MemAvailable` (MiB) | Container limit hits, swap in a container | CPU stall `some`, mean over the Gatling window (largest sample) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| off1 | 130 s | 0 (2.2 s) | 0% / 0% | 2% / 1% | 0 / 0 | 28,042 | none | 41% (66%) |
| on1 | 34 s | 0 (2.2 s) | 0% / 0% | 1% / 1% | 0 / 0 | 28,012 | none | 35% (70%) |
| off2 | 131 s | 0 (2.2 s) | 0% / 0% | 2% / 1% | 0 / 0 | 27,959 | none | 36% (67%) |
| on2 | 35 s | 0 (2.2 s) | 0% / 0% | 1% / 0% | 0 / 0 | 27,995 | none | 32% (68%) |
| off3 | 132 s | 0 (2.2 s) | 0% / 0% | 2% / 1% | 0 / 0 | 27,916 | none | 36% (65%) |
| on3 | 34 s | 0 (2.2 s) | 0% / 0% | 1% / 0% | 0 / 0 | 27,965 | none | 33% (69%) |

The six warm-ups look the same: no gap over 5 s (the longest 2.2 s), memory stall 0%, I/O stall at most 1% (`some` and `full`), no swap, no container limit hit, the lowest `MemAvailable` 27,981 MiB. Samples came about every 2.0 s (64 samples over 130 s); the laptop's loop took about 2.7 s, so a gap over 5 s means about the same thing in both.

For the laptop, from the section above: pages swapped out 3 to 4,109 per measured run, lowest `MemAvailable` 1,108 to 1,182 MiB, memory stall up to 17% (`full` 11%), I/O stall up to 37% (`full` 16%), up to 10 gaps over 5 s in a measured run (longest 6.6 s) and 31 in off1's warm-up (longest 19.8 s), the gateway container's limit hit 94 to 212 times in five of six runs, and one of 50 gateway health probes unanswered in 10 s.

**The CPU stall column is my own sum, not in `analysis.txt`.** It is the growth of the `cpu_some_us` total in `s1/vm.tsv` between the "gatling started" and "gatling finished" times of each run (9 to 11 intervals of about 2 s), divided by the elapsed time, done with `awk`. It is the same kind of figure as the laptop's "CPU stall `some`, mean about 56% to 66%", but the laptop's mean covers its whole measured-run sampling window, so the two are not like for like. **On the VM the CPU stall was not near zero during the rush:** 32% to 41% on average over the 22 or 23 s, and 65% to 70% in the largest sample of each run. Outside the rush the VM was nearly idle (a mean of 6.3% to 6.6% over the whole measured-run window of the three runs without the room, which includes the wait for the check). `docker stats` (5 s samples, `s1/stats.txt`, whole series) peaked at 478% CPU for the gateway, 392% for Gatling and 338% for Order, on a machine with 800%; these are the peaks of three containers, not a total.

### What this shows

- **On this VM the failures did not happen.** Six runs, three with the room and three without: no buyer's request failed, Order's pool never queued, and the sampler saw no gap, no swap, no limit hit and a machine with 28 GB free. On the laptop the same runs of the same code had 3.3% to 27.4% of place order failing.
- **The three promises held on the VM** in all twelve runs, with a bot flood of about 100,000 refused requests per run beside the buyers.
- **What differs between the machines,** all at once: CPU (8 vCPUs against 4 threads, with the Docker VM given 4), memory (32 GB with no swap against about 4.9 GB for the Docker VM with 2 GiB of swap), disk (`pd-ssd` against the Docker Desktop VM's disk file on C:), and OS (Docker Engine on Linux against Docker Desktop in a WSL2 VM). Gatling shared the machine with the stack in both cases; on the VM it used up to about 3.9 cores at its peak by `docker stats`.
- **So this supports** "the remaining failures and stalls on the laptop come from the machine, not from a code defect that shows under this load". It is one VM, one series and one run per label.
- **It does not say which resource.** The run that would separate memory from CPU, `n2-highcpu-8` (8 vCPUs, 8 GB), was **not run in this series**; it was run later the same day (the next subsection) and did not separate them either. The earlier reading of the laptop series (its stalls line up with CPU saturation, not memory) is neither confirmed nor contradicted here: the VM had more of both, and its CPU stall during the rush was not zero.
- **It does not show** the code cannot hang or fail under other loads. The bots' request volume was far higher than the laptop's (96,353 to 105,837 per run against 10 to 101), so the two series did not put the same load on the gateway.

### What was not reproduced

- **The on2 gateway hang of 2026-11-23:** not seen on the VM (all 300 probes answered, the three room runs finished, no capture was taken). Three room runs on a much faster machine cannot show the hang is gone. Its cause is still **not found**.
- **The 504s of B3:** none in the six runs (the buyers' failures were 0, and no WARN or ERROR line in the final logs). Cause **not found**.
- **Redis commands timing out at 500 ms** (the first e2e run of 2026-11-28): the rate limit let nothing through without a decision in the six runs, and the room had 0 Redis failures in the three room runs. Not reproduced; cause **not found**.
- **The off2 collapse of 2026-11-23, off1's 60 s timeouts and the 31 gaps of off1's laptop warm-up:** none seen on the VM. Their causes were not found either.
- **Grafana and the demo start:** not tried on the VM. Grafana was not started.

### What this does not settle

- Which resource on the laptop is the cause (CPU, memory, disk, Docker Desktop's VM). `n2-highcpu-8` was not run in this series (see the next subsection for the later run), and no run limited the VM's CPUs, memory or disk.
- Whether the laptop's host (the Windows side) starved the Docker VM: still not measured.
- Whether anything fails on the VM at a bigger rush; this series is 700 buyers for 140 tickets only.
- The spread between runs: one run per label. For example on2's arrival to final outcome p95 is 274 ms against 242 and 256 ms in on3 and on1, and I cannot say if that is noise.

### Cost and cleanup

The VM was deleted after the results were fetched, and the instances list and the disks list were empty afterwards (that listing is not saved in `target/`). No cost figure is given here, and none was looked up.

### Deviations from the plan

- The smoke run was added before the series, so off1 did not start on a freshly built stack.
- The CPU stall column is my own sum from `vm.tsv`, not a figure of the analysis script, and the laptop's equivalent covers a different window.
- The Prometheus windows are 23 or 24 s because the rushes are short; the laptop series' windows are not in the files I used.
- The watchdog's rule (a probe that fails or a `docker exec` of 10 s or more) never fired, so no thread dump or capture exists for the VM.
- The gateway's and Order's compose logs hold only the last container, so the log check above covers on3 for those two services and the whole series for the others.

Files: `load-tests/target/gcp-2026-11-29-0609/` and `load-tests/target/gcp-2026-11-29-0609.tar.gz` (not committed, `target/`): `host-info.txt`, `promises.txt`, `timeline.txt`, `startup.log`, `smoke.log`, `compose-logs.txt`, and in `s1/` `driver.log`, `analysis.txt`, `stats.txt`, `vm.tsv`, `<label>.run.log`, `<label>.warmup.log` and `<label>/` (the Gatling report, `report.txt`, `buyers.csv`, `probes.log`). The laptop's `load-tests/target/stall-2026-11-29/` is the comparison. The scripts and how to run them are in `load-tests/cloud/` (its `README.md`).

### The same series on `n2-highcpu-8` (8 vCPUs, about 7.9 GB), later on 2026-11-29

The last section says the run that would separate memory from CPU was not made. It was made afterwards, the same day: the same series on a VM with the same 8 vCPUs and a quarter of the memory. **Result in one line: nothing changed for the worse. None of the buyers' requests failed in any of the six runs, the three promises held in all six measured runs and in all six warm-ups, and the sampler saw no memory stall, at most 3% I/O stall, no swap and no gap over 5 s, with at least 3,972 MiB of memory still available. So 32 GB was not needed for these runs. It does not separate memory from CPU and disk, because 7.9 GB is still above the laptop's Docker VM of 4,882 MiB.** One series, one run per label.

**Machine** (`host-info.txt`, taken at 15:17 UTC): `n2-highcpu-8` in `asia-southeast2-a`, 8 vCPUs (4 cores, 2 threads each), Intel Xeon at 2.80 GHz (Cascade Lake), KVM; 7,932 MiB of memory (`free -m`; Docker reports 7.746 GiB), no swap; 100 GB `pd-ssd`, ext4; Ubuntu 24.04.5 LTS, kernel 7.0.0-1018-gcp, Docker Engine 29.10.1. Against the first VM only the machine type differs from what the files show: CPU model, vCPUs, disk type and size, OS, kernel and Docker are the same, and memory is 7,932 MiB instead of 32,088 MiB.

**Procedure.** The same labels and order (off1, on1, off2, on2, off3, on3), the same warm-up and measured run at 700:140, a smoke run first (40 buyers for 8 tickets, `smoke.log`) and the promise check after every run. The stack from nothing took 155 s (`timeline.txt`), the series 27 min 46 s, and Gatling's "started" to "finished" lines are 22 to 24 s apart. **The code is not the same as on the first VM.** This run was pushed at commit `ae38b7d` and the first at `361ecab`. Between them the storefront work touched the gateway (two new `GET` routes and a cancel route), Order (a buyer's order list, cancelling a held order, migration `V7`) and Inventory (catalog endpoints for events and categories); `git diff 361ecab ae38b7d` over the service folders shows it. I did not test whether that changes the numbers below, and the load simulation does not call those routes.

| Run | Promises | Buyers' requests | Buyers' failed | Arrival to final outcome p50 / p95 / p99 (ms) | Place order p50 / p95 / p99 (ms) | All Requests failed |
| --- | --- | --- | --- | --- | --- | --- |
| off1 | held | 1,545 | 0 | 46 / 111 / 246 | 26 / 54 / 75 | 98.27% |
| on1 | held | 1,828 | 0 | 19 / 256 / 299 | 35 / 105 / 136 | 98.12% |
| off2 | held | 1,575 | 0 | 41 / 136 / 260 | 23 / 58 / 78 | 98.27% |
| on2 | held | 1,932 | 0 | 15 / 165 / 227 | 31 / 68 / 78 | 98.31% |
| off3 | held | 1,500 | 0 | 45 / 153 / 202 | 24 / 62 / 80 | 98.47% |
| on3 | held | 1,991 | 0 | 16 / 210 / 286 | 31 / 59 / 67 | 97.95% |

"Promises" is `promises.txt`: "PROMISES HELD" in all twelve runs, "measured runs with the promise check passed: 6 of 6, without a result: 0"; notifications sent equalled notifications expected in every run, no run swapped a page, and Gatling's exit code was 0 in all twelve. "Buyers' requests" is my subtraction of the `bot place order` total from the `All Requests` total in each `[report]` block; the failed column agrees with the `[report] bots` line (`normal buyers: 429=0 403=0`). With the room, place order covers only the admitted buyers (215, 200 and 209 of 700). On the first VM the arrival to final outcome p50 was 21 to 37 ms and the p99 at most 367 ms.

**The 98% is the bots again.** The 10 bots sent 92,048 to 112,587 `POST /orders` per run, and the rate limit answered all but 70 of them with 429 (91,978, 95,250, 93,187, 112,517, 101,180 and 95,229 for off1 to on3; with the room the 70 that got through were refused with 403 for having no token, without it they were accepted orders). Gatling counts those as failed, so "All Requests" reads 97.95% to 98.47% failed while the buyers' own failures were 0. Read the buyers' columns, as for the first VM.

| Run | Samples more than 5 s apart (longest gap) | Memory stall `some` / `full`, max | I/O stall `some` / `full`, max | Pages swapped out / in | Lowest `MemAvailable` (MiB) | CPU stall `some`, mean over the Gatling window (largest sample) |
| --- | --- | --- | --- | --- | --- | --- |
| off1 | 0 (2.2 s) | 0% / 0% | 3% / 3% | 0 / 0 | 4,064 | 37% (72%) |
| on1 | 0 (2.2 s) | 0% / 0% | 2% / 1% | 0 / 0 | 4,029 | 36% (73%) |
| off2 | 0 (2.2 s) | 0% / 0% | 2% / 1% | 0 / 0 | 4,005 | 34% (69%) |
| on2 | 0 (2.2 s) | 0% / 0% | 2% / 1% | 0 / 0 | 3,977 | 31% (68%) |
| off3 | 0 (2.2 s) | 0% / 0% | 2% / 1% | 0 / 0 | 3,972 | 34% (75%) |
| on3 | 0 (2.2 s) | 0% / 0% | 1% / 1% | 0 / 0 | 3,993 | 32% (67%) |

The figures are those of `s1/analysis.txt`, except the last column, which is my own sum from `s1/vm.tsv` done as for the first VM: the growth of `cpu_some_us` between the "gatling started" and "gatling finished" times, divided by the elapsed time; the largest sample is the largest interval of about 2 s inside the window. The six warm-ups look the same: no gap over 5 s (longest 2.2 s), memory stall 0%, I/O stall at most 2% (`some`), no swap, no container limit hit, lowest `MemAvailable` 3,998 MiB. No container limit hit was reported for any measured run either. `docker stats` over the whole series peaked at 488% CPU for the gateway, 397% for Order and 394% for Gatling (machine: 800%). The laptop's lowest `MemAvailable` was 1,108 to 1,182 MiB; the first VM's was 27,916 MiB.

**What this shows.**

- **32 GB was not needed.** With a quarter of the memory and the same CPUs and disk type, the runs were as clean as on the 32 GB VM: no failed buyer request, the promises held, no memory stall, no swap, no sampler gap. The stack's compose limits add up to 5,632 MiB for the load run and 6,656 MiB with the Gatling container (the table in "Stalls under load"), which fit inside 7,932 MiB on paper.
- **Memory is still not fully separated from CPU and disk.** 7.9 GB is above the laptop's Docker VM of about 4.9 GB, the VM had no swap where the laptop's had 2 GiB, and the VM still had 8 vCPUs against the Docker VM's 4, a `pd-ssd` against a disk file on C:, and Docker on Linux against Docker Desktop. A run with the same CPUs and 4.9 GB or less, or with the laptop's CPUs and more memory, was not made. The CPU stall during the rush was not near zero here either (31% to 37% on average, 67% to 75% in the largest sample), as on the first VM (32% to 41%, 65% to 70%).
- **The same caveats as the first VM hold:** one series and one run per label, the on2 gateway hang, the 504s and the Redis 500 ms timeouts did not occur (the rate limit let nothing through without a decision and the room had 0 Redis failures in the three room runs), so their causes are still **not found**, and the code differs by the storefront commit.

The VM was deleted afterwards; the deletion is not recorded in the saved files. Files: `load-tests/target/gcp-2026-11-29-1515/` (not committed, `target/`), with the same layout as the first VM's directory.

## Final round on the laptop (2026-12-26)

Seven runs of the features added after the earlier series: numbered seats, event streams instead of polling, and the adaptive waiting room. **None is a clean run**: every run swapped more than 1,000 pages. The promise check passed in all seven, numbered seats included. The numbers say more about the laptop that day than about the features.

### Method

- **Stack.** `docker compose -f docker-compose.yml -f docker-compose.load.yml`, images built from `427d5e1` (the services did not change after it), started from nothing: every rebut image and volume had been removed from Docker Desktop before this round, so the Gatling container's Maven cache was empty too. Healthy on the first `up --wait` after 934 s.
- **Runs.** One 200:40 warm-up (not a result), then six at 700:140 with a 10 s ramp, one after the other on the same containers with 20 s between runs, by `load-tests/run.sh` with `STATS_OUT`. `room-poll` and `room-fixed` have the same settings, so the second is a repeat of the first.
- **Host.** The laptop has 4 logical CPUs and about 10 GB of RAM, of which Docker Desktop's VM takes about 4.9 GB. Other programs were running: in a sample taken earlier that day, VS Code held about 4.4 GB, Chrome 1.5 GB, Claude 1.2 GB and Edge 0.8 GB, and on 2026-12-25 another project's ML jobs had also been running. The host's idle CPU and free RAM were sampled for 5 seconds just before each run.

### The runs

| Run | Settings | Requests (failed) | Place order p50 / p95 (ms) | Queue wait p50 / p95 (ms) | Orders: confirmed / sold out / other | Swapped pages | Gateway limit hits | Host idle, free RAM |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| warm-up | 200:40 | 2,502 (0) | 29,736 / 33,560 | | 5 / 184 / 11 | 3,795 | 0 | 25.5%, 0.9 GB |
| general | | 1,927 (121, 6.28%) | 21,712 / 57,572 | | 50 / 590 / 16 | 3,260 | 74 | 23.1%, 1.09 GB |
| reserved | `RESERVED=1` | 2,868 (0) | 645 / 1,521 | | 56 / 289 / 355 | 1,201 | 29 | 83.2%, 0.75 GB |
| room-poll | `WAITING_ROOM=1 ADMIT_RATE=40` | 2,634 (0) | 1,161 / 2,270 | 863 / 2,226 | 53 / 328 / 5 | 2,144 | 80 | 62.5%, 0.74 GB |
| room-push | the same and `PUSH=1` | 3,889 (124, 3.19%) | 23,487 / 34,154 | 28,764 / 58,166 | 52 / 206 / 7 | 4,249 | 697 | 52.6%, 0.61 GB |
| room-fixed | as room-poll | 3,968 (1, 0.03%) | 1,926 / 5,196 | 1,565 / 4,511 | 53 / 362 / 6 | 3,017 | 274 | 15.6%, 1.22 GB |
| room-adaptive | room-poll and `ADAPTIVE=1` | 2,973 (0) | 3,737 / 7,215 | 1,768 / 8,435 | 57 / 157 / 10 | 1,466 | 0 | 29%, 0.85 GB |

"Other" orders are `PAYMENT_FAILED`, `EXPIRED` and `REFUNDED`, and in the reserved run 352 `FAILED` (348 `SEATS_TAKEN`, 4 `NO_ADJACENT_SEATS`), which is how a buyer who named seats someone else held is refused. In the general and room-push runs some buyers have no order at all, because their place order request failed. Gateway limit hits are the growth of `max` in the gateway container's `memory.events` (limit 512 MiB) during the run; Order, Inventory, Payment and Notification, the other services measured, did not hit theirs.

### The promises

The shared consistency check (`VerifyLoadRunTest`) passed after every run: the counters add up to the total with nothing left held, every order's hold and bank charge agree, every confirmed order has its tickets with one owner each, and the notifications sent match the outcomes (16 to 67 per run). For the reserved run it also checked the seats: no seat taken twice, every held or sold seat with its hold, and every hold with all its seats. No resale happens in a rush, so the fourth promise's check ran on no rows. No bot order was accepted (none of these runs had bots).

### What this shows

- **Run to run, the laptop moved the numbers more than the settings did.** room-poll and room-fixed are the same run, and their place order p50 differs by 765 ms; the general run's p50 was 21.7 s, against 0.65 s in the reserved run, which started 21 s after it ended, on the same containers.
- **The push run failed where the two polling runs with the same room did not.** It had 124 failed requests, 25 of them event streams answered 503 and 13 timeouts after 60 s, and the gateway hit its memory limit 697 times, against 80 and 274 in room-poll and room-fixed. Whether streams cost the gateway that memory, or the host was starved during that run, these runs do not separate.
- **Numbered seats held under a 700 buyer rush**, by the check above.

### What this does not settle

- Any comparison between the settings: one swapped run each, on a host shared with other work.
- Why the gateway sits near its limit: after the series it used 497 of 512 MiB while idle and had hit the limit 1,161 times since it started.
- Two of every service under load (`SCALE=1`) and the cloud run at scale were not run.

Files: `load-tests/target/final-2026-12-26/` (not committed, `target/`): per run the Gatling report, `simulation.log`, `buyers.csv`, `report.txt`, the run's log and the host sample.

## Old 512 MB default: stepped runs

Everything from here to "What limited it" was measured with Order at 512 MB, before commit `20bb965`.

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

## Old 512 MB default: experiments

Each changes one thing against the Order service at 512 MB (the old default) at 700:140. Before each, Order was recreated with the
override and a 200:40 run warmed it up, so the JVM was not cold. The Serial GC row for comparison is the clean
run 3 above, and the two swapped repeats 3b and 3c.

| Run | What changed | Failed | Swapped pages | Order limit hits | Place order p50 / p95 / p99 (ms) | Order to held or sold out p50 / p95 (ms) | Order GC pauses, total (longest 5 s step) |
| --- | --- | --- | --- | --- | --- | --- | --- |
| G1-a | Order on G1 (`order-g1.yml`), checked in Prometheus: gc label `G1 Young Generation` | 0% | 1 | n/r | 6,087 / 17,543 / 22,416 | 45,659 / 50,645 | 3.30 s over 39 pauses (0.65 s) |
| G1-b | same, recreated again | 0% | 0 | 0 | 1,705 / 8,215 / 10,702 | 16,051 / 20,374 | 1.26 s over 29 pauses (0.53 s) |
| Mem-a | Order container limit 768 MB instead of 512 MB (an override file, deleted in `20bb965` when 768 MB became the default), Serial GC | 0% | 0 | 0 | 1,644 / 6,211 / 8,437 | 13,509 / 16,842 | 3.45 s over 68 pauses (0.98 s) |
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
were one clean and two swapped; the direction is clear from the counters, the size of the effect on latency is not.
The default was then changed to 768 MB in commit `20bb965` and the runs were repeated; see "Runs on the 768 MB
default" above, where one of three 1000:200 runs still hit the limit.

## Old 512 MB default: crash runs under load

700:140 on the old 512 MB default stack. A service is killed with SIGKILL once a quarter of the buyers have placed an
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

Figures here are from the old 512 MB runs unless the bullet says 768 MB.

- **Order's database connections.** In the old 512 MB runs Order's pool of 10 connections had 9 or 10 in use in every run
  (`hikaricp_connections_active`; not read again for the 768 MB runs), and the number of requests waiting for a connection grew with the number of
  buyers: 14 at 400 buyers, 257 to 619 at 700 on the 512 MB stack, 700 at 1,000. At 768 MB the highest number
  waiting was 0, 15 and 562 in the three 700 runs and 8, 226 and 243 in the three 1000 runs, so it did not grow
  cleanly with the buyers there. Inventory and Payment never had one waiting. Every request the buyers send, including every status poll, goes to Order and reads its
  database, so Order is where requests queue. The pool size was not varied in this session, so what it costs
  is not measured here.
- **Memory of the Order container.** On the default 512 MB, the runs at 700 buyers or more swapped over 1,000
  pages in five of seven (4, 3b, 3c, Crash-P, and Crash-I barely); run 3 and Crash-O did not. The three slowest
  700 buyer runs (3b, 3c, Crash-P: place order p95 9.5, 15.3 and 10.6 s) swapped heavily, while run 3 and
  Crash-I (3.0 and 2.7 s) swapped little or nothing. The longest GC pause seen, 7.6 s, was a single full
  collection in run 4, which swapped; whether the swapping caused the pause was not tested. With 768 MB the
  counters were zero in the first five of six runs at 700 and 1000 buyers, but not in B3, after seven earlier
  runs on the same Order JVM, when its committed heap reached 551 MiB and the container hit its limit 677 times
  (see "Runs on the 768 MB default"). Whether a fresh Order JVM would also fill 768 MB at 1000 buyers was not tested
  (B1 and B2 followed other runs), and whether a lower heap fraction would avoid it was not tried.
- **GC pauses** are small when memory is not short: with Serial GC the total pause time in the window was 0.25
  to 3.7 s in the runs that did not swap, against 4.9 to 13.9 s in the four that swapped heavily (4, 3b, 3c,
  Crash-P).
- **CPU** was not saturated: the highest sample for any service was 71% (Order during
  the Order crash run, while it caught up after the restart), and typical peaks were 24% to 62% for Order and
  under 27% for the others. In the 768 MB runs the highest sample was 71% for Payment during its restart in
  Crash-P2, 63% for Order in Crash-O2, and otherwise 49% or less for any service. The host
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
BOTS=10 BOT_SECONDS=15 load-tests/run.sh 700 140 10   # 10 bots send POST /orders in a loop through the gateway
load-tests/run.sh 700 140 10 payment-service       # kill Payment during the rush
BOTS=10 BOT_SECONDS=15 WAITING_ROOM=1 ADMIT_RATE=40 STATS_OUT=target/room load-tests/run.sh 700 140 10   # behind a waiting room; report.txt and buyers.csv land in STATS_OUT
```

To run Pattern B (the Redis counter in front of Order, see the README), add `-f docker-compose.stock-gate.yml` to the compose commands above when the stack is started. It is a switch, not a measured setting. A against B is in "Pattern A against Pattern B (2026-11-23)" above; the simulation counts a buyer's 409 SOLD_OUT from the gate as the outcome `SOLD_OUT_AT_THE_DOOR`, and a bot's 409 as a failed request. To kill a service in a B run, set `EXTRA_COMPOSE` to the same file and, if fewer than a quarter of the buyers get an order row, `KILL_AFTER_ORDERS`.

To apply an experiment, recreate the service first, for example
`docker compose -f docker-compose.yml -f docker-compose.load.yml -f load-tests/experiments/order-g1.yml up -d --force-recreate --wait order-service`.
