# Load, stress, soak and spike scenarios

No performance targets are decided. The p95, p99 and error-rate thresholds below are loose placeholders (marked TODO in
`UserJourneySimulation.java`), and no number in this file comes from a run. Nothing here says what the system can or
cannot handle; it says how to find out.

| Scenario | Question it answers | Simulation |
| --- | --- | --- |
| Spike | What happens when many buyers arrive at once for too few tickets? | `TicketRushSimulation` (run with `run.sh`, described in the README; `PUSH=1` holds event streams instead of polling) |
| Load | Does it hold at the expected rate? | `LoadSimulation` |
| Stress | At what rate do errors or latency start to climb? | `StressSimulation` |
| Soak | Does it stay the same over a long time? | `SoakSimulation` |

The spike is the existing ticket rush: all buyers arrive within seconds and fight over a category with far fewer
tickets than buyers. The other three share one buyer journey and differ only in how fast buyers arrive.

## Tickets and resale

No simulation sends, lists or resells a ticket, so these files say nothing about how resale behaves under load. A ticket is one row per unit of a confirmed order; a resale is a second saga that charges the buyer, moves the ticket and only then pays the seller, at a price capped by the face value (see "Tickets, transfer and resale" in the README). The consistency check run after a spike (`VerifyLoadRunTest`) now also checks that every confirmed order has one ticket per unit and no other order has any.

## The journey (load, stress, soak)

Each arriving user is one buyer with a new id: `GET /events`, `GET /events/{id}/categories`, `POST /orders` (1 or 2
tickets), polling `GET /orders/{id}` once a second until the tickets are held, `POST /orders/{id}/pay` with the
approved test card, and polling until the final status. Everything goes through the gateway. Users are injected as an
open model (a rate of arrivals, not a fixed number of users), so a slow system gets more users in flight at once
instead of fewer arrivals; that is what makes overload visible.

Seeding: `before()` of the simulation creates one event with two categories through Inventory's admin API
(`-DinventoryUrl`) and sizes the stock from the planned number of users (2 tickets per user, plus 25% and 100 spare), so
a run never meets an empty category. A sold-out answer counts as a failure: it means the stock was too small. It is done
in the simulation and not in a script so one command is enough and ids cannot go stale. Override the stock with
`-Dtickets=<total across both categories>`. The ids are written to `load-tests/target/<scenario>-run.properties`.
Each run adds an event, so `GET /events` grows from run to run; remove old events or reset the stack when comparing.

Every arrival rate ramps up in stages; nothing starts at full rate.

## Properties

All are system properties, passed as extra arguments to the runner. Defaults are small enough for a laptop; they are
starting points, not recommendations.

Shared:

| Property | Default | Meaning |
| --- | --- | --- |
| `gatewayUrl` | `http://gateway:8080` | Where users send requests (set by the runner) |
| `inventoryUrl` | `http://localhost:8081` | Where the event is seeded (set by the runner) |
| `tickets` | sized from the users | Total stock across the two categories |
| `p95Ms` | 10000 | TODO placeholder, not a target: fail if the 95th percentile of all requests is above this |
| `p99Ms` | 20000 | TODO placeholder, not a target: same for the 99th percentile |
| `maxErrorPercent` | 5 | TODO placeholder, not a target: fail if more percent of requests failed |

Load: `startRate` 1, `targetRate` 5 (users per second), `rampStages` 3, `rampSeconds` 60, `holdSeconds` 300.
The ramp is split into `rampStages` linear ramps from `startRate` to `targetRate`, then the target is held.

Stress: `startRate` 2, `stepRate` 2, `levels` 5, `levelSeconds` 60, `rampSeconds` 15. Level n holds
`startRate + stepRate * (n-1)` users per second, with a ramp to the next level in between. Choose `startRate` at or
below the load target and the top level well above it. The thresholds may be crossed here on purpose; the run's value is
in the report, not in the exit code.

Soak: `rate` 2 (users per second), `rampSeconds` 60, `soakMinutes` 30.

The gateway limits requests per buyer id (`X-Buyer-Id`), and every user here is a new buyer, so the limiter does not
cap the arrival rate. A rate that is too high for the laptop shows up as latency or failures in the services, or in the
load generator itself; check the generator's own CPU, since a starved generator makes the numbers worse than the system.

## Running

Start the stack as for the rush (without the observability profile if memory is tight):

```sh
docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait
```

Then, with the optional `STATS_OUT=<dir>` to keep the report:

```sh
load-tests/run-scenario.sh load
load-tests/run-scenario.sh stress
load-tests/run-scenario.sh soak
load-tests/run-scenario.sh load -DtargetRate=8 -DholdSeconds=600   # any property can be overridden
```

Short check that each scenario runs (about a minute each, enough to see it works, not to measure anything):

```sh
load-tests/run-scenario.sh load   -DtargetRate=3 -DrampSeconds=15 -DholdSeconds=15
load-tests/run-scenario.sh stress -DstartRate=2 -DstepRate=2 -Dlevels=3 -DlevelSeconds=10 -DrampSeconds=5
load-tests/run-scenario.sh soak   -Drate=2 -DrampSeconds=10 -DsoakMinutes=1
```

The spike is run as before: `load-tests/run.sh 700 140 10`. Unlike that script, `run-scenario.sh` does not check the three
promises afterwards. With `RESERVED=1`, `run.sh` rushes numbered seats instead (the script says how); that variant ran once on
2026-12-26, swapped, and kept the promises (see `RESULTS.md`, "Final round on the laptop").

The runner exits non-zero when a threshold is crossed. Gatling's report (`index.html`) has the response-time
percentiles, requests per second, errors and the response time over time chart.

## With two of every service

`SCALE=1` makes `run.sh` and `run-scenario.sh` call the load balancer. Start the stack with both scale files, so that
the instances have the base file's memory limits:

```sh
docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.scale.limits.yml \
  -f docker-compose.load.yml up --build --wait
SCALE=1 load-tests/run.sh 700 140 10
SCALE=1 load-tests/run-scenario.sh load
```

No load run at scale has been made, so there is nothing to say about whether two instances are faster than one. Both
instances share the machine, the one Postgres and the one Redis, so a result on one host would not answer that alone.

## What to watch

From Gatling's report: p95 and p99 per request name (`place order`, `pay`, `read order`, `list events`,
`list categories`), requests per second, the error list, and for soak the "response time over time" chart: a line that
climbs while the rate is flat is drift.

From the host, while it runs: `docker stats` for CPU and memory per container, and for each container's memory limit
(a service at its limit slows down without erroring; `run.sh` counts these hits and swapped pages, and the same
checks apply here).

From Prometheus and Grafana, which need the observability profile (`docker compose --profile observability up -d
prometheus grafana`, Grafana on port 3000, Prometheus on 9090, dashboard "Rebut"). These metric names are the ones the
dashboard in `docker/grafana/dashboards/rebut.json` queries:

- Latency and errors per service: `http_server_requests_seconds_bucket` and `http_server_requests_seconds_count`
  (by `application`, `uri`, `status`).
- Database connection pool: `hikaricp_connections_active` and `hikaricp_connections_pending`. Pending above zero for a
  sustained time means requests wait for a connection. The pool's size is a setting in each service, not exported here.
- CPU and heap: `process_cpu_usage`, `jvm_memory_used_bytes`. For soak, heap that does not fall back after garbage
  collection is the sign to look for.
- Kafka: `kafka_consumer_fetch_manager_records_lag_max` per group, plus the outbox backlog `outbox_unpublished` and
  `outbox_oldest_unpublished_age_seconds`. A lag or backlog that grows and never drains is a finding.
- Gateway: `gateway_ratelimit_decisions_total`, `gateway_ratelimit_failopen_total`.
- Inventory: `inventory_holds_total` by outcome, `inventory_holds_expired_total`, `inventory_sweeper_run_seconds`.
- Payment: `payment_outcomes_total`, `payment_bank_call_seconds_bucket`, `resilience4j_circuitbreaker_state`.

RabbitMQ is used by the notification service and has no panel in the dashboard; its queue depth is in the broker's
management UI on port 15672.

## Not decided

- Real targets for p95, p99 and error rate. The defaults only catch a run that has gone badly wrong.
- The expected production rate, so `targetRate` and the stress levels are guesses at what a laptop survives.
- Whether soak should run longer than 30 minutes, and which drift counts as a failure (today it is read by eye).
