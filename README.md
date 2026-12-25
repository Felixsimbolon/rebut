# Rebut

Rebut is a backend for selling concert tickets when thousands of buyers try to buy a limited number at the same moment. There is no frontend; everything is used through the API. Buyers sign in with an identity service, come in through a gateway that checks their signed token, hold tickets in Inventory, pay through a fake bank and are told the outcome; the Java services behind the gateway talk through Kafka and RabbitMQ and each keeps its own database.

## The promises

The system is meant to keep four promises, each checked by tests (what has run and what has not is listed next). The first three were there from the start; the fourth came with [resale](#tickets-transfer-and-resale):

1. It never sells more tickets than exist.
2. Tickets that were set aside but not paid for always go back on sale, even after a crash.
3. A buyer is never charged without ending up with either tickets or a refund.
4. A seller is paid exactly once for each ticket sold on, and only after the buyer owns it.

## What is proven and what is not yet

**Proven, by tests that have run** (the first two points on the system as it stood when the waiting room was finished, the rest on 2026-11-23; see [Tests](#tests) and [Measured results](#measured-results)):

- All three promises are implemented and tested end to end, including with Inventory, Order, Payment, Notification and Redis killed in the middle, and were checked again after ticket rushes of 700 and 1,000 buyers and with a service killed during a 700 buyer rush.
- The gateway limits a burst from one buyer and lets requests through when Redis is down. The waiting room admits buyers in join order at its rate and refuses them when Redis is down; three e2e scenarios cover it (a rush through it, Redis killed mid-queue, selling out).

- On 2026-11-23 the whole Docker build ran and the end-to-end suite passed: 21 tests, 0 failures, 2 skipped by design. The tracing end-to-end test passed too. That run found a bug no earlier test had: the Kafka listeners read the `traceparent` header as bytes instead of a String. It was fixed in commit 42129aa.
- The live demo ran against the real stack on 2026-11-23, with tickets held for 1 minute so promise 2 could settle. Rushes of 200 buyers and 60 tickets with the waiting room on and `order-service` killed and started in the middle ended with all three promises on PASS on the page, with the stand counts adding up to the total on every read and no errors in the browser console. A run with `inventory-service` killed in a small rush made the page say Inventory was not answering and keep the last counts, and the promises passed after it was started again. Each rush with a kill lasted between 126 and 448 seconds on this laptop, because the stack was slow to bring Order back while buyers kept retrying.
- The first demo run showed promise 3 as FAIL. The cause is in the page's own check, found by reading the code and the databases and not reproduced: an order that went from EXPIRED to REFUNDED between two looks was compared with a bank reading taken earlier, when the charge was still there. Read afterwards, the bank and the orders agreed. It was fixed in commit 3fc0899 with a unit test, and the runs after it passed.

**Used in load runs on 2026-11-23, with no clean result for the room:** Pattern B (a Redis counter in front of the order row: six A and B runs and two kill runs, one of the six clean), and the two waiting room fixes made after the first room runs (a buyer told sold out leaves the queue; the room has its own Redis timeout) together with the heap setting for Order and the gateway (two finished room-off runs and one finished room-on run, none clean; in the room run the gateway issued 260 admission tokens and buyers read 260, against 400, 385 and 414 issued in the first room runs; the next room run never got an answer from the gateway, cause not found). **Not used in a load run:** tracing. Details are in each section.

**The Buy it yourself panel and the confirmation email, run on 2026-11-28** (see [Live demo](#live-demo) and [Telling the buyer](#telling-the-buyer)):

- The whole Docker build, `./mvnw -B verify`, ended with 452 tests run, 0 failures, 0 skipped. Its first run found one failing test, Order's `NotificationJobTests.anOrderPlacedWithoutAnAddressQueuesAJobWithNone`. The test was wrong, not the code: `JdbcClient.single()` refuses a null value, and a job with no address has none. The helper was fixed (commit 6f8f239) and the run above is the one after it. Inventory's `AvailableTests`, written without being run, passed as written.
- The end-to-end suite against the stack with Mailpit: the first run, on a stack started a few minutes before, ran 21 tests with 3 failures (`CrashTest` twice, `NotificationTest` once) and 2 skipped. The cause was not found. The gateway log of that run shows Redis commands timing out after 500 milliseconds, and the Docker VM has about 5 GB, which is less than the sum of the services' memory limits, but neither was shown to be the cause. The three tests passed when run again on the same stack, and a full rerun gave 21 run, 0 failures, 2 skipped (`VerifyLoadRunTest`, and the tracing test, which needs the tracing override).
- On the demo profile with `HOLD_DURATION=1m`, a rush of 1 buyer, 40 tickets, 0 bots and no waiting room, a visitor bought through `/api/buy` with an email address, paid with the approved card and reached `CONFIRMED`. Mailpit then held exactly one mail for that order, naming the order id, the stand (`East stand`) and 2 tickets. A visitor paying with the declined card ended `PAYMENT_FAILED`, the 3 tickets were available again within seconds (the stand read 10 of 10 again) and one mail for that outcome arrived. The three promises read PASS on the page at the end. The panel was clicked through in headless Chromium (email typed, stand chosen, approved card, `CONFIRMED`) with no console errors, and `http://localhost:8025` opened.
- Mail failure, one run each. With Mailpit stopped, a confirmed order's send failed, the listener's retries ran out and the job went to the dead letter queue. After Mailpit was started again nothing arrived, which is the design above: no replay. The full address did not appear in any container's log of that run (counted over `docker compose logs`, 0 hits); the logs showed `l***@example.com`. With Mailpit paused instead, so that sends hung, and resumed right after the order was confirmed, one mail arrived and `notification.jobs` was empty again.
- `docker compose --profile demo up --build --wait` ended with exit 1 and "rebut-demo-1 is unhealthy" in that run, because the demo service took 65 seconds to start on a busy machine; it was healthy shortly after and `up` without `--wait` is not affected. On 2026-11-29 the demo started in 44 seconds on an idle stack (the JVM reported 18.6 seconds of it), so the 65 seconds was not reproduced and its cause was not found.

**Run in GitHub Actions on 2026-12-25** (run 51743249077 on `main`, commit a0ae721, all five jobs green; see [Tests](#tests)):

- "Unit, component and integration tests": `./mvnw -B verify` ran 945 tests, 0 failures, 0 errors, 0 skipped. They include the Testcontainers tests of the [identity service](#identity), the waiting room's lottery and adaptive rate, [numbered seats](#numbered-seats), [updates without polling](#updates-without-polling) and [tickets, transfer and resale](#tickets-transfer-and-resale).
- "Smoke and API system tests": against the compose stack with the demo profile, 10 smoke tests and then 168 API system tests (the smoke classes among them), 0 failures, 0 skipped. `IdentityApiTest` and `SmokeIdentityFlowTest` go through the gateway's token check to the identity service.
- "End-to-end scenarios (kills, rushes, outages)": 49 tests, 0 failures, 12 skipped (the 10 of `ScaleTest`, which has its own job, `VerifyLoadRunTest` and `TracingTest`). The scenarios of the lottery, the adaptive rate, numbered seats, the event streams and resale, with its check of the fourth promise, passed. The first attempt of this job ended when GitHub lost contact with the runner and left no log; this is the second attempt.
- "End-to-end scenarios at scale": `ScaleTest`, 10 tests, 0 failures, 0 skipped, against [two of every service](#two-of-every-service-behind-a-load-balancer) behind nginx. It also passed 10 of 10 in a manual run on the stage branch (run 51740900281, commit 680ab0e). The demo, Prometheus, Grafana and `docker-compose.scale.limits.yml` were not part of this job.
- "UI tests (Playwright, simulated pages)": 18 tests passed.

**Not run:** the panel through the waiting room, the slow and never-answers cards, a visitor order that expires and is refunded, the visitor's seats in the Stadium tab, bots, a second browser tab, a phone-sized screen, the email's text read in a mail client other than Mailpit, and any address that is not at `example.com`.

**Not measured:**

- Pattern A against Pattern B on a clean A run: all three A runs swapped, so how much of B's advantage is the gate and how much the gateway container is not known. See [Pattern B](#pattern-b-a-redis-counter-in-front).
- The rate limit under a full rush on a healthy gateway: the four load runs through the gateway all swapped and the gateway container hit its memory limit in three of them.
- Whether the waiting room makes the line fairer. With the room Order's connection pool never queued and no bot got an order, but only one of the six runs was clean and the data does not show a fairness difference.
- Why the gateway stopped answering for the whole of one room run on 2026-11-23 (its health check timed out and all 710 requests ended in 60 second timeouts), and why one run without the room collapsed (487 of 700 place order requests failed, no order confirmed, the promises held). Neither cause was found. The gateway's thread dump from the hang shows all four carrier threads of the virtual thread scheduler blocked on class loading locks and a jar lock of the fat jar, but 23 cold-start bursts against a single gateway did not reproduce it (see "Reading the on2 thread dump" in [`load-tests/RESULTS.md`](load-tests/RESULTS.md)); one Redis warning about a slow disk (AOF fsync) falls inside the second run's window and was not tested as the cause. On 2026-11-29 the question "do the compose memory limits add up to more than the Docker VM, so the VM swaps and stalls" was measured: the limits sum to 5,632 MiB for the load run's stack (6,656 MiB with the Gatling container) against the VM's 4,882 MiB, but in six replayed runs (off, on, off, on, off, on) the VM never had less than 1,108 MiB available and its stalls lined up with CPU saturation, not with memory; the gateway answered every health probe but one (answered at the next probe) and the hang did not recur, so its cause is still not found (see "Stalls under load" in [`load-tests/RESULTS.md`](load-tests/RESULTS.md)). Those six runs have no promise check, because of a bug in the driver script. The same six runs on a Google Cloud VM the same day (8 vCPUs, 32 GB, SSD, Docker Engine on Linux) had no failed buyer request, the three promises held in all six runs and in all six warm-ups, and the sampler saw no swap, no memory pressure and no gap over 5 seconds. That supports "the machine, not a code defect under this load", but it does not say which resource (a second series later that day on an 8 vCPU VM with about 7.9 GB, `n2-highcpu-8`, was also clean: no failed buyer request, six of six promise checks passed, no swap, at least 3,972 MiB of memory available. So 32 GB was not needed, but 7.9 GB is still above the laptop Docker VM's 4,882 MiB, so memory is not separated from CPU and disk), and the gateway hang, the 504s and the Redis 500 ms timeouts did not occur there, so their causes are still not found. Gatling reads about 98% of requests failed in the VM runs only because each run's bots sent about 100,000 requests and nearly all got 429 from the rate limit (see "The same series on a Google Cloud VM" and the `n2-highcpu-8` subsection after it in [`load-tests/RESULTS.md`](load-tests/RESULTS.md)).
- The waiting room on the current settings, against no room: two finished runs without it and one with it, none clean.
- Why Grafana does not become healthy in time with the observability profile: on 2026-11-29 `up --wait grafana` ended unhealthy in four tries, at 256 MiB and at 512 MiB, while its start took from about 2.7 minutes to more than 5; the cause was not found and no setting was changed.
- What tracing costs.
- The numbers on the live demo page are not measurements.

## Contents

- [What is proven and what is not yet](#what-is-proven-and-what-is-not-yet)
- [How the parts fit together](#how-the-parts-fit-together)
- [Run it](#run-it)
- [The purchase flow](#the-purchase-flow): [placing an order](#placing-an-order), [messages never lost](#how-messages-are-never-lost-and-never-applied-twice), [Inventory](#inventory), [numbered seats](#numbered-seats), [paying](#paying), [telling the buyer](#telling-the-buyer), [tickets and resale](#tickets-transfer-and-resale)
- [In front of the services](#in-front-of-the-services): [identity](#identity), [gateway and rate limit](#gateway-and-rate-limit), [waiting room](#waiting-room), [updates without polling](#updates-without-polling), [Pattern B](#pattern-b-a-redis-counter-in-front)
- [Observability](#observability): [metrics](#metrics-and-dashboards), [tracing](#tracing)
- [Tests](#tests)
- [Measured results](#measured-results)
- [Live demo](#live-demo): [accounts](#accounts)
- [Layout](#layout)
- [Design decisions and tradeoffs](#design-decisions-and-tradeoffs)
- [License](#license)

## How the parts fit together

```mermaid
flowchart LR
    buyer([Buyer])

    subgraph spring["Spring services"]
        gw["Gateway<br/>token check, routes,<br/>rate limit, waiting room"]
        identity["Identity<br/>accounts, tokens"]
        order["Order"]
        inv["Inventory"]
        pay["Payment"]
        notif["Notification"]
        bank["Fake bank"]
    end

    subgraph pg["Postgres: one database and user per service"]
        odb[("order_db")]
        idb[("inventory_db")]
        pdb[("payment_db")]
        ndb[("notification_db")]
        iddb[("identity_db")]
    end

    kafka{{"Kafka<br/>inventory.* and payment.* topics"}}
    rabbit{{"RabbitMQ<br/>notification jobs, payment retry jobs"}}
    redis[("Redis<br/>rate limit buckets, rooms, tokens,<br/>category cache, status channel")]

    prom["Prometheus"]:::optional
    graf["Grafana"]:::optional
    tempo["Tempo"]:::optional
    demo["Live demo page"]:::optional

    buyer -->|"POST /orders, pay,<br/>GET /orders, GET /events"| gw
    gw --> order
    gw --> inv
    gw --> redis
    gw -->|"/auth, public keys"| identity
    identity --> iddb
    inv --> redis
    pay -->|"charge, lookup, refund"| bank

    order --> odb
    inv --> idb
    pay --> pdb
    notif --> ndb

    order <==> kafka
    inv <==> kafka
    pay <==> kafka
    order ==> rabbit
    pay <==> rabbit
    rabbit ==> notif

    order -->|"publishes status changes"| redis
    order -.->|"stock counter, Pattern B"| redis
    order -.->|"available count, Pattern B"| inv
    demo -.->|"buyers and bots"| gw
    demo -.->|"accounts and tokens"| identity
    demo -.->|"kill and start<br/>through the Docker socket"| spring
    prom -.->|"scrapes metrics"| spring
    graf -.-> prom
    graf -.-> tempo
    spring -.->|"spans"| tempo

    classDef optional stroke-dasharray: 5 5
```

Solid arrows are HTTP calls and database access. Thick arrows are messages: Kafka carries the purchase flow between Order, Inventory and Payment, and RabbitMQ carries jobs (Payment's retries after a pause, Order's notification jobs for Notification). Dashed boxes and arrows are optional: the demo page, Prometheus and Grafana, Tempo, and the Redis counter of Pattern B each need a compose profile or override file (see [Run it](#run-it)). The services and Redis are described in the sections below.
## Run it

Requirements: Docker with Compose. Java is only needed to build or run outside Docker; the Maven Wrapper downloads Maven itself. All commands are run from the repository root.

### The base stack

```sh
docker compose up --build --wait
```

The first build downloads every Maven dependency and takes several minutes. Later builds reuse the cache.

| Service | Host port | Health |
| --- | --- | --- |
| gateway | 8080 | none on this port; health is on the management port 9081, inside the network |
| Postgres | 5432 | |
| Kafka | 9092 | |
| RabbitMQ | 5672, management UI on 15672 | |
| Mailpit | the inbox at http://localhost:8025, on this computer only | the container's own check |

Each service that uses Postgres has its own database and user. The `db-init` service creates the ones that are missing and exits, and those services wait for it, so a volume made before a database existed only needs the next `up`. It runs `docker/postgres/init/01-service-databases.sh`, the script Postgres itself runs on an empty volume; an existing user keeps its password.

Mailpit catches the confirmation emails that Notification sends and shows them in a web inbox at http://localhost:8025; its SMTP port stays inside the network and nothing is delivered outside it. The gateway is the only Spring service with a host port. Identity, Inventory, Order, Payment, Notification, the fake bank and Redis are reachable inside the compose network only; the infrastructure ports stay open so a service can be run from the IDE. `docker compose ps` shows each service's health. To call a service directly, for example Inventory's admin API, run `curl` inside its container as shown in [Inventory](#inventory); the e2e and load compose files open the service ports their tests need.

Once it is up, create an event and its categories as shown in [Inventory](#inventory), then sign up and place an order as shown in [Placing an order](#placing-an-order). A waiting room is opened as shown in [Waiting room](#waiting-room).

To work on one service from the IDE, start only the infrastructure and run that service's main class. Its defaults point at `localhost`. Redis has no host port, so Inventory run this way works without its category cache.

```sh
docker compose up -d postgres kafka rabbitmq
```

Stop everything and delete the database volume:

```sh
docker compose down -v
```

### Optional parts

Each one needs a compose profile or an override file; without it the base stack is unchanged. Stop any of them with `down -v` and the same profile or files.

#### Switch on Pattern B (the stock gate)

```sh
docker compose -f docker-compose.yml -f docker-compose.stock-gate.yml up --build --wait
```

Order then keeps a Redis counter in front of the order row; see [Pattern B](#pattern-b-a-redis-counter-in-front).

#### Start Prometheus and Grafana

```sh
docker compose --profile observability up --build --wait
```

| What | URL |
| --- | --- |
| Grafana, dashboard "Rebut" | http://localhost:3000 |
| Prometheus | http://localhost:9090 |

Grafana lets anyone in as admin, so use this profile on a local machine only. Stop it with `docker compose --profile observability down -v`. The dashboard and the metrics are described in [Metrics and dashboards](#metrics-and-dashboards).

#### Start tracing

```sh
docker compose -f docker-compose.yml -f docker-compose.tracing.yml --profile observability up --build --wait
```

Grafana at http://localhost:3000 gets Tempo as a second data source, and Tempo's own API is on http://localhost:3200. Do not use this file for a measured load run; see [Tracing](#tracing) for how to read a trace and what the file changes.

#### Start the live demo

> **Warning: the demo container mounts the Docker socket** (`/var/run/docker.sock`), so it can start and kill containers and, through that, control the Docker host. It runs as root in its container, because the socket is root-only there. That is why it is published only on `127.0.0.1:8085` and only under the `demo` profile. Never expose this port or run the profile on a shared machine. The page can kill and start only `order-service`, `inventory-service`, `payment-service`, `notification-service` and `redis`, found by their compose service label; any other name is refused.

```sh
docker compose --profile demo up --build
```

Then open http://localhost:8085 for the store; the page that runs a rush is http://localhost:8085/rush.html (see [Live demo](#live-demo)). The admin account for Manage events is `admin` with the password `admin-local-pw`, a public default for your own machine only: set `DEMO_ADMIN_USERNAME` and `DEMO_ADMIN_PASSWORD` before the first start to choose others (see [Accounts](#accounts)). Without `--profile demo` nothing changes: the demo service is not started. Stop it with `docker compose --profile demo down -v`. Tickets are held for 10 minutes unless `HOLD_DURATION` is set; for a quicker demo use `HOLD_DURATION=1m docker compose --profile demo up --build`. What the page shows is in [Live demo](#live-demo).

#### Two of every service behind a load balancer

```sh
docker compose -f docker-compose.yml -f docker-compose.scale.yml up --build --wait
```

This runs two of the gateway, Order, Inventory, Payment, Notification and Identity (`gateway-2`, `order-service-2` and so on) behind one nginx container, `lb`, which takes over port 8080. Postgres, Kafka, RabbitMQ, Redis, the fake bank, the demo and `lb` itself stay single, so this shows that the services can be doubled, not that the system survives losing a machine. Profiles work as before (`--profile demo`, `--profile observability`). Give the scale file right after `docker-compose.yml` and before any other override, and give the same files to `down -v`.

The second instances are written in `docker-compose.yml` under the profile `scale`, which the scale file takes off them. They are there and not in the scale file because a YAML anchor reaches only within one file, and `extends` would hand them the first instance's published ports. The scale file lowers the memory limits so that a functional run fits one machine; for a run that is measured, or a public demo, add `-f docker-compose.scale.limits.yml` after it, which gives the base limits back.

**What the load balancer retries.** nginx sends requests to the two instances of a service in turn. A connection that is refused or not made within 2 seconds goes to the other instance, and an instance that failed is left alone for 5 seconds. A request that reads (`GET`, `HEAD`), and also a `PUT` or `DELETE`, may be sent to the other instance when the first one broke off or did not answer. A `POST` or `PATCH` that may have reached an instance is **never** sent again: the caller gets the error and repeats it with the same `Idempotency-Key`, as with the gateway's own rule. The two event stream paths are not buffered and may stay quiet for 10 minutes. `lb` adds the caller's address to `X-Forwarded-For` and the gateway trusts it, so the limits per address still see the buyer. The settings are in `docker/nginx/nginx.conf`.

**How two instances share the work.**

| Work | What keeps it from being done twice |
| --- | --- |
| Kafka messages | Consumer groups split the 3 partitions of a topic; the inbox skips a message seen before. |
| Outbox relay, hold sweeper, resale sweeper, payment safety net | Each row is taken with `FOR UPDATE SKIP LOCKED`. |
| Ticket claim expiry | One conditional `UPDATE`. |
| RabbitMQ jobs | One queue, each job handed to one consumer. |
| Notifications | One row per order and kind. |
| Waiting room admission, rate adjustment, sold out check, stock gate reconciliation | One instance takes the interval in Redis. |
| Signing keys | A unique index allows one active key, and each instance reads it from the database. |
| Log in and sign up limits | Counted in `identity_db`. |

Two outbox relays can publish unrelated rows out of order. The consumers only need a cause to arrive before its effect, and that holds, because an effect is written by someone who has already read the cause.

**What stays per instance.**

- The gateway's cached signing keys. After [revoking a key](#identity), send `POST /actuator/issuerkeys` to `gateway` and to `gateway-2`; a gateway left out keeps the key for up to `gateway.auth.jwks-max-age`.
- The gateway's list of categories with a waiting room, read from Redis every tick: a room opened through one gateway is enforced by the other up to one tick later.
- The cap on open streams (`gateway.stream.max-open`) and the rate limiter's pause after Redis failures.
- Payment's circuit breaker for the bank: each instance finds out for itself that the bank is down.
- The demo page adds up the metrics of both instances, but its Kill and Start buttons act on the first instance only. So does the gateway watchdog of the load series.

### Tests and load tests

```sh
./mvnw verify
```

Docker has to be running: tests that need Postgres or Kafka start their own containers through Testcontainers. The end-to-end tests are skipped in this build.

End-to-end tests, against a running stack (described in [End-to-end tests](#end-to-end-tests)):

```sh
docker compose -f docker-compose.yml -f docker-compose.e2e.yml up --build --wait
./mvnw -B -Pe2e -pl e2e-tests -am verify
```

The scenarios for two of every service, against a stack started with the scale file (they are skipped without `-Drebut.scale=true`):

```sh
docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.e2e.yml up --build --wait
./mvnw -B -Pe2e -pl e2e-tests -am verify -Dgroups=scale -Drebut.scale=true
docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.e2e.yml down -v
```

The tracing e2e test, against a stack started with the e2e and tracing files:

```sh
docker compose -f docker-compose.yml -f docker-compose.e2e.yml -f docker-compose.tracing.yml up --build --wait
./mvnw -B -Pe2e -pl e2e-tests -am verify -Dtracing=true -Dtest=TracingTest -Dsurefire.failIfNoSpecifiedTests=false
```

Load tests, the runs of [Measured results](#measured-results):

```sh
docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait
load-tests/run.sh 700 140 10                    # buyers, tickets, ramp seconds
load-tests/run.sh 700 140 10 payment-service    # kill a service during the rush
PUSH=1 load-tests/run.sh 700 140 10             # buyers hold event streams instead of polling
```

With two of every service, start the stack with the scale files and set `SCALE=1`, which makes the script call `lb` (no such run has been made):

```sh
docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.scale.limits.yml -f docker-compose.load.yml up --build --wait
SCALE=1 load-tests/run.sh 700 140 10
SCALE=1 load-tests/run.sh 700 140 10 order-service-2    # kill one of the two
```

The rush above is the spike scenario. The load, stress and soak scenarios, which have no targets decided yet, are in `load-tests/SCENARIOS.md`:

```sh
load-tests/run-scenario.sh load
load-tests/run-scenario.sh stress
load-tests/run-scenario.sh soak
```

## The purchase flow

An order is placed and its tickets held, then paid for, then confirmed. The sections below follow that path and say, at each step, what keeps the three promises true.

### Placing an order

```sh
# Sign up once; later, POST /auth/login with the same username and password. Both answer with an access token.
TOKEN=$(curl -s -X POST localhost:8080/auth/signup -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"correct-horse-1"}' | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p')

curl -i -X POST localhost:8080/orders \
  -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: 7f1c...' -H 'Content-Type: application/json' \
  -d '{"categoryId":"<id>","quantity":2}'
# 202 Accepted, Location: /orders/<orderId>

curl localhost:8080/orders/<orderId> -H "Authorization: Bearer $TOKEN"
# {"orderId":"...","status":"HELD","holdExpiresAt":"...", ...}
```

The buyer of an order is the account the token was signed for (see [Identity](#identity)). The token lasts 15 minutes; after that, log in again or use the refresh token from the same answer.

The body may also carry an optional `"email"`: where the confirmation email goes (see [Telling the buyer](#telling-the-buyer)). The first answer comes at once and the buyer's app asks again until the order is settled. Order statuses so far: `PENDING`, `HELD`, `SOLD_OUT`, `FAILED` (unknown category, or [seats](#numbered-seats) that were refused), `EXPIRED`. Sending the same `Idempotency-Key` again with the same body returns the same order; with a different body it is refused with 422.

```
buyer ──POST /orders──▶ Order ──HoldTickets──▶ inventory.commands ──▶ Inventory
  ▲                       │                                             │
  └──GET /orders/{id}─────┘◀── TicketsHeld / HoldRejected / HoldExpired ─┘ inventory.events
```

### How messages are never lost and never applied twice

**Saved together, sent later.** When a service changes something and has to tell another service, it writes the message into an `outbox` table in the same transaction. A job in the same service sends what is on the outbox to Kafka and marks it sent only after Kafka acknowledges. A crash can leave a message unsent for a moment, never lost.

**Handled once.** A message can therefore arrive twice. Each service records the id of every message it handles in an `inbox` table, in the same transaction as the work, and skips ids it has seen. The most important rules are also in the database: one hold per order, one order per buyer and key.

**Out of order.** Every message for one order uses the order id as its Kafka key, so it stays in sequence. Order statuses only move forward from the status each message expects, and an expiry that somehow arrives before its "held" still ends the order as `EXPIRED`.

**Messages that keep failing** are retried with growing pauses and then moved to a `<topic>.dlt` topic, so one bad message cannot block the others.

### Inventory

Tickets are sold by category (for example CAT 1). A `GENERAL` category, the default, is a count: it has a total and a remaining number. A `RESERVED` category has [numbered seats](#numbered-seats), and a buyer gets particular ones.

| Operation | What it does |
| --- | --- |
| hold | Sets tickets aside for an order until a deadline, or records that not enough were left. |
| confirm | Turns held tickets into sold ones. |
| release | Gives held tickets back on request, for example after a declined payment. |
| sweeper | Runs every second by default and gives back held tickets whose deadline has passed. |

Order asks for holds, confirms and releases through Kafka. The admin API creates events and categories, each category with a price in whole rupiah. The gateway does not route `/admin`, and no host port reaches Inventory directly, so the admin calls run inside its container; buyers read the list through the gateway:

```sh
docker compose exec inventory-service curl -s -X POST localhost:8080/admin/events -H 'Content-Type: application/json' -d '{"name":"Concert"}'
docker compose exec inventory-service curl -s -X POST localhost:8080/admin/events/{eventId}/categories -H 'Content-Type: application/json' -d '{"name":"CAT 1","total":100,"price":150000}'
curl localhost:8080/events/{eventId}/categories
```

`GET /admin/events/{eventId}/summary` gives total, available, held and sold per category, summed from the hold table in one statement and never from the cache; the live demo reads it.

**Editing the catalog.** All under `/admin`, so only reachable inside the network. `PATCH /admin/events/{eventId}` changes any of `name`, `venue`, `city`, `startsAt` (an ISO 8601 instant) and `description`, and only the fields in the body; a detail sent as `null` is cleared, the name cannot be (venue and city at most 120 characters, description at most 2000, else 400). `POST /admin/events` takes the same optional fields. `PATCH /admin/categories/{categoryId}` changes any of `name`, `price` and `total` in one statement; a new total moves `available` by the same difference and is refused with 409 when `available` would go below 0, that is when it would cut into held or sold tickets. `DELETE /admin/categories/{categoryId}` and `DELETE /admin/events/{eventId}` answer 409 when any hold row of the category (or of any category of the event) exists, whatever its status; the foreign key from `hold` to `ticket_category` is the guard, so a hold inserted at the same moment is caught too. A price change reaches an order when Inventory takes the hold for it, because the amount is stored on the order then and the charge reads that stored amount; an order that is already HELD keeps its price. `GET /events` lists events, newest first, and `GET /events/{eventId}` returns one (404 when unknown), both through the gateway as `{id, name, createdAt, venue, city, startsAt, description}`; the details are null for an event that has none.

**Cancelling.** `POST /orders/{orderId}/cancel` moves a HELD order of the calling buyer to CANCELLED with one conditional UPDATE, the same kind of guard as pay, so a cancel and a pay racing for one order cannot both win. The release goes to Inventory through the outbox in the same transaction. Any other status is a 409, another buyer's order is a 404. CANCELLED is final and sends no email.

The category list is served from a short-lived Redis cache, so the remaining count shown to buyers may be a few seconds old; buying never reads it and always checks the database.

#### How Inventory keeps the promises

**Never more tickets than exist.** Taking tickets is one statement: `UPDATE ticket_category SET available = available - 2 WHERE id = ? AND available >= 2`. Postgres lets one buyer at a time change the row, and the second buyer's condition is checked against the first buyer's result. A database rule, `CHECK (available BETWEEN 0 AND total)`, refuses any change that would go below zero or above the total.

**Unpaid tickets always come back.** Every hold has a deadline. The sweeper looks for overdue holds in the table each run, so if the service was down, the first run after it starts finds everything that expired in the meantime. It picks rows with `FOR UPDATE SKIP LOCKED`, so several copies of the service can sweep at the same time without taking the same hold.

**Confirm and expire cannot both win.** Both only act on a hold whose status is still `HELD`. Whichever changes the status first wins, and the other sees the new status and backs off. The status decides, not the clock: a payment that started before the deadline can still confirm until the sweeper gets there.

**A repeated request gets the same answer.** There is one hold row per order, enforced by a unique constraint. Running out of tickets is stored too, as a `REJECTED` hold, so a duplicate request that arrives after tickets came back cannot change "sold out" into "held".

#### Numbered seats

The admin creates a reserved category with a layout, at most 100 rows of 100 seats and 2000 seats in all. Row A is nearest the stage. The number of seats is the total and cannot be changed afterwards. `total` may be left out; given, the last row may be short.

```sh
docker compose exec inventory-service curl -s -X POST localhost:8080/admin/events/{eventId}/categories -H 'Content-Type: application/json' \
  -d '{"name":"Stalls","price":350000,"layout":{"rows":10,"seatsPerRow":20,"section":"Floor"}}'
```

`GET /events/{eventId}/categories/{categoryId}/seats` lists every seat with its id, row, number, label and status. It is public and limited by client address like the other event reads, and served from a Redis cache for `inventory.seat-map-cache.ttl` (1 second), so it is for display only. An order then names seats, or asks for the best free ones:

```sh
{"categoryId":"<id>","seatIds":["<seat>","<seat>"]}
{"categoryId":"<id>","quantity":2,"bestAvailable":true}                    # side by side in one row
{"categoryId":"<id>","quantity":3,"bestAvailable":true,"together":false}   # the 3 best, wherever they are
```

The order lists its `seats` once they are held. A refused order ends as `FAILED` with a `failureReason` of `SEATS_TAKEN` (a named seat is not free), `NO_ADJACENT_SEATS` (enough seats are free, but not that many side by side) or `INVALID_SEATS` (not seats of this category). Too few free seats ends as `SOLD_OUT`.

**The contention moves from one row to many.** Every hold of a general category updates the same counter row, so all its buyers wait in one queue for that row. A hold of numbered seats does not touch `ticket_category` at all: it locks and updates only its own seat rows, and the remaining number shown is counted from the seats. Buyers of different seats do not wait for each other. Buyers of the same seats do, and all but one of them lose.

**Why picking seats cannot deadlock.** A deadlock needs two transactions that each hold a lock the other wants. A request that names seats locks them in one statement in id order (`SELECT ... ORDER BY id FOR UPDATE`), so two buyers who want seats 1 and 2 both ask for the lower id first, and the second waits for the first while holding nothing the first still needs. It then checks that all are free and takes them, or takes none. Confirm, release and the sweeper lock seats in id order too.

**Best available skips seats that others are taking.** It reads the free seats without locking them, chooses the best run of neighbours (front rows first, then the middle of a row) and locks only that run with `FOR UPDATE SKIP LOCKED`. When another buyer is just taking one of those seats, the lock comes back short, Inventory lets go of what it did get (a savepoint) and tries the next best run. Only when every run has a seat that someone else is locking does it wait for the best one and look again, holding no other seat lock while it waits. Locking every free seat while choosing would be simpler and wrong: the other buyers would not see those seats and could be told there are none while seats are free. "Sold out" and "no adjacent seats" are decided on seats other transactions have committed, so a hold that is about to roll back can never cause either.

**The invariant.** For a reserved category, AVAILABLE + HELD + SOLD seats equals the total, and every HELD or SOLD seat belongs to exactly one live or confirmed hold of its category, which has as many seats as its quantity. A seat row has one `hold_id`, so one seat cannot be sold twice, and the seats move with their hold in the same transaction: confirm sells them, release and expiry free them. The end-to-end consistency check tests this after every rush over numbered seats.

### Paying

```sh
curl -i -X POST localhost:8080/orders/<orderId>/pay -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"paymentMethod":"tok_ok"}'
# 202 Accepted; poll GET /orders/<orderId> until CONFIRMED
```

The fake bank decides the outcome from the payment method, like test cards at a real provider: `tok_ok` succeeds, `tok_decline` is declined, `tok_slow` succeeds after 5 seconds (longer than the 2 second timeout), and `tok_no_reply` takes the money and never answers. Paying again for the same order returns the same answer and never charges twice.

| Order status | Meaning |
| --- | --- |
| `PAYING` | Payment is calling the bank, or waiting to call it again because the circuit breaker refused the call. |
| `PAYMENT_CHECKING` | The bank did not answer and Payment keeps asking it what happened. |
| `CONFIRMING` | The bank took the money and Inventory is asked to confirm the tickets. |
| `CONFIRMED` | The tickets belong to the buyer. |
| `PAYMENT_FAILED` | Declined or bank unavailable. No money moved and the tickets were released. |
| `REFUND_PENDING`, `REFUNDED` | Money was taken but the tickets could not be given. |

When an order reaches `CONFIRMED`, `PAYMENT_FAILED`, `REFUNDED` or `EXPIRED`, Order adds a notification job to its outbox in the same transaction, and Notification logs one line per order and outcome even if the job arrives twice. If the order was placed with an email address, Notification also sends one email; see [Telling the buyer](#telling-the-buyer).

#### How a buyer is never charged without tickets or a refund

**One charge per order.** Payment has one row per order and sends the order id to the bank as the idempotency key, so a repeated message or a retry cannot charge twice.

**No charge starts after the deadline.** Payment refuses a charge whose hold has already run out, before calling the bank.

**No guessing when the bank is silent.** A charge that times out is marked unknown and a job asks the bank what happened: after 1 second, 5 seconds, then every 30 seconds. The delays are RabbitMQ queues with a time limit that hand the job back to the work queue. After an hour without an answer the job goes to a dead letter queue for a person to look at.

**Money that arrives late is refunded.** Every successful payment, however late, makes Order ask Inventory to confirm. Inventory is the referee: if the hold was already released or expired it answers "too late" and Order asks Payment for a refund. Refunds are retried the same way until the bank confirms them.

**A crash in the middle is found.** Payment records "charging" before calling the bank and the result after. A row left in "charging" by a crash is picked up by a periodic check and resolved by asking the bank.

**The bank call is protected.** 2 second timeout, two retries with the same key, and a circuit breaker. Only a call the breaker refused before anything was sent counts as "no money moved".

**A charge the breaker refused is tried again.** Nothing reached the bank, so Payment keeps the charge waiting (`CHARGE_DEFERRED`) and a job tries it again after 1 second, 5 seconds, then every 10 seconds, with the same key, so a retry cannot charge twice. The waits work like the re-check's, with wait queues of their own, and the three delays are settings (`payment.charge-retry`). No retry starts at or after the hold deadline: if the breaker still refuses the charge when the next retry would come too late, or a retry finds the deadline has passed, the payment fails as bank unavailable without calling the bank, and the order goes `PAYMENT_FAILED` (or stays `EXPIRED` if its hold already ran out). A retry that gets an answer is handled like a first try, and one that gets none goes to the re-check. The periodic check re-sends a retry job that went missing, and fails the payment instead when its deadline has already passed.

Known limit: a charge request delayed in the network could, in theory, reach a real bank after the bank answered "never received" to a lookup. Real providers handle this with a validity window on the idempotency key; the fake bank on the same host does not reproduce it.

### Telling the buyer

**What is sent.** One email for each of the four outcomes Notification already records (`CONFIRMED`, `PAYMENT_FAILED`, `REFUNDED`, `EXPIRED`), as plain text. It gives the order id, the category's name, the number of tickets, the final status and what that status means in words, and says that this is a demo with a fake bank and that the message went to a Mailpit inbox and nowhere else. An order that goes `EXPIRED` and is then refunded gets two emails, one for each outcome, as it gets two notification rows.

**Where it goes.** Notification speaks SMTP to Mailpit (`SPRING_MAIL_HOST=mailpit`, port 1025 inside the compose network). Mailpit keeps what it receives and shows it at http://localhost:8025, published on this computer only. Any address works, because Mailpit accepts all of them; nothing leaves the compose network, and sending to real addresses would need a real mail server and is not set up.

**How the address travels.** `POST /orders` takes an optional `email`. Order only checks its shape (something before and after an `@`, a dot in the domain, no spaces, at most 254 characters) and answers 400 otherwise, because only a mail server can say whether an address exists. It is stored on the order row (`email`, Order migration V6) and copied into the notification job together with the category id and the quantity, so Notification needs no access to Order's database. `GET /orders/{id}` never returns it. A retry with the same `Idempotency-Key` and another address keeps the first one. Simulated buyers and bots send none, and a job without an address only gets the log line, as before.

**Where the address stays.** In the order row, in the outbox row and in the job on the queue; a job that ends in the dead letter queue keeps it there. Nothing deletes it after the notification, which is acceptable for a demo with a local inbox and would not be for a real system. Logs never show it: the line that says a notification was sent shows the first letter and the domain (`v***@example.com`), and an error from the mail library is rewritten without the address and without its original exception, because that library quotes the address in its messages.

**The category's name.** The job carries only the category's id, so Notification asks Inventory for the name through the same internal path Order uses for stock (`GET /admin/categories/{id}/available`, which now also returns `name`). If that call fails the email shows the category id instead; a missing name never fails the job. `notification.inventory-url` and `notification.inventory-timeout` are settings.

**Once per outcome, even when RabbitMQ delivers twice.** The guard is the same as before: a row in `notifications` with the primary key (order, kind). The email is sent after that row is inserted and before the transaction commits, so the transaction decides whether the email happens:

- A second delivery of the same job, or a second job for the same order and kind, finds the row and sends nothing. Two deliveries at once cannot both send, because the second insert waits for the first one's commit.
- If the SMTP send fails, the insert rolls back, the job is retried by the listener's retry settings (`spring.rabbitmq.listener.simple.retry` in `notification-service/src/main/resources/application.yml`, placeholder values like the rest of that block) and, once they run out, goes to the dead letter queue. Nothing is recorded as sent, so no email is lost to a failure that was seen.
- If the email goes out and the process dies, or the commit fails, before the row is committed, the job is delivered again, finds no row and sends a second email. So the trade-off is stated plainly: **at most a duplicate email, never a missing one**, and only after a crash in that short window. Recording first and sending after would turn the same crash into a missing email, so it was not done that way.
- The SMTP connection and read timeouts are settings (`spring.mail.properties`), not measurements. Without them a mail server that never answers would hold the job and a database connection open for good.

**Mailpit down does not touch the three promises.** Notification is at the end of the line: Order puts the job on RabbitMQ whether or not Mailpit works, and no order, hold or payment waits for a notification. With Mailpit down, emails fail, retry and end in the dead letter queue (`notification_email_failed_total` counts the failed sends), and the log-only notifications of simulated buyers go on as before. Notification's own health does not include the mail server, so it stays UP, and its start does not wait for Mailpit to be healthy.

**What was run.** Unit tests without Docker: the text for each kind, the sender with a mocked mail sender, the address mask, the job's JSON (including a job from before the new fields), the once-per-outcome rules with a stand-in table and transaction (a failed send, a duplicate, and a send followed by a failed commit), the category lookup against a local test server, the mail settings of `application.yml` turning into a sender, and in Order the optional field and its checks. The tests that need Docker have run: Order's `NotificationJobTests` (the address in the outbox row, a replay with another address) passed after one test helper was fixed, and Inventory's `AvailableTests` (the name in the reply) passed. On 2026-11-28 the emails were also checked against a real Mailpit: one mail for a confirmed order and one for a declined one, the full address absent from the logs, and the Mailpit-down behaviour described above (see [What is proven](#what-is-proven-and-what-is-not-yet)).

### Tickets, transfer and resale

When an order becomes `CONFIRMED`, Order writes one `ticket` row per unit in the same transaction as the status change: the owner (the order's buyer), the face value (the order's amount divided by its quantity) and, for numbered seats, the seat label. A unique key on (order, unit) refuses a second issue. `ticket_transfer` keeps who has owned each ticket: issued, sent on or resold.

A ticket is `ACTIVE`, `TRANSFER_PENDING` (waiting to be claimed) or `LISTED` (for sale). That is one column with one value, so a ticket is never listed and on its way to someone else at once. Every change of a ticket is one `UPDATE` guarded by its owner and status: of two requests racing for one ticket, one changes the row and the other is refused.

The buyer routes need a token, like the order routes:

| Route | What it does |
| --- | --- |
| `GET /tickets` | your tickets, each with its transfer or listing |
| `POST /tickets/{id}/transfer` | starts a transfer and answers with the claim code |
| `POST /tickets/{id}/transfer/cancel` | takes the ticket back before it is claimed |
| `POST /tickets/claim` with `{"code": "...", "email": "..."}` | makes the ticket yours; the email is optional |
| `POST /tickets/{id}/listing` with `{"price": 150000, "email": "..."}` | puts it up for resale; the email is optional |
| `POST /tickets/{id}/listing/cancel` | takes it off sale |
| `GET /events/{id}/listings` | public: what is on sale for an event |
| `POST /listings/{id}/reserve` with `Idempotency-Key` | holds a listing while you pay; the body is optional, `{"email": "..."}` |
| `POST /resales/{id}/pay` with `{"paymentMethod": "tok_ok"}` | pays, with the same test cards as an order |
| `GET /resales`, `GET /resales/{id}` | your resale purchases |

**Sending a ticket.** The claim code is 16 random characters and is shown once; Order stores only its SHA-256. The owner changes in one `UPDATE` that also requires the same old owner, the same code and an unexpired claim, so two claimers, or a claim against a cancel, end with one winner. A code nobody claims within `order.tickets.claim-expiry` (24 h) puts the ticket back to `ACTIVE`. While a transfer waits, the ticket is still the sender's.

**The price cap.** A listing may ask at most the face value times `order.resale.price-cap-percent` divided by 100. It starts at 100, so nobody can ask more than the face value. The check is part of the statement that marks the ticket `LISTED`, so a price over the cap never gets a row (422). A seller cannot buy their own listing.

**Buying a listing** is a second saga, `ResaleFlow`, written like the one for orders:

```
buyer ──reserve, pay──▶ Order ──ChargePayment (RESALE)──▶ Payment ──▶ bank
                          ◀───────── PaymentSucceeded ────────┘
                        move the ticket to the buyer, and in the same transaction:
                        Order ──PayoutSeller──▶ Payment ──▶ bank (POST /payouts)
                          ◀───────── PayoutCompleted ─────────┘
```

| Purchase status | Meaning |
| --- | --- |
| `RESERVED` | The listing is held for this buyer until `reservedUntil`. |
| `PAYING`, `PAYMENT_CHECKING` | As for an order: calling the bank, or asking it what happened. |
| `TRANSFERRING` | The money is in and the ticket is moving. It is committed together with the next status, so nobody sees it. |
| `PAYOUT_PENDING` | The buyer has the ticket and the seller is owed the money. |
| `COMPLETED` | The seller has been paid. |
| `PAYMENT_FAILED` | Declined or bank unavailable. The listing is on sale again. |
| `EXPIRED` | The reservation ran out. The listing is on sale again. |
| `REFUND_PENDING`, `REFUNDED` | Money arrived for a ticket that could not be given. |

**Escrow.** The buyer's money stays with the platform until the ticket has moved. Moving the ticket and asking for the payout are one transaction in Order: the command goes into the outbox there, so it cannot exist without the move. Payment pays the seller with the resale purchase id as the key, so a repeated command or a retry pays once. A payout the bank did not answer is looked up first and then tried again through RabbitMQ like a refund, and after an hour it goes to a dead letter queue.

**Money that arrives late.** A reservation lasts `order.resale.reservation-duration` (10 min). When it runs out, also with a payment still unanswered, the purchase is `EXPIRED` and the listing goes back on sale. If the money arrives after that, the buyer gets the ticket when the same listing is still on sale, and is refunded otherwise.

**One payment path.** Payment's commands and events carry a `purpose`, `ORDER` or `RESALE`, so one payments table, one charge path and one refund path serve both. A message without it, written before this, means `ORDER`.

**The fourth promise: a seller is paid exactly once for each ticket sold, and only after the buyer owns it.** Unique indexes allow one live reservation and one winner per listing, the payout is asked for only in the transaction that moves the ticket, the history allows one move per purchase, and the bank keeps one payout per purchase id. Promise 3 covers a resale buyer as it covers an order: the money ends with a completed purchase or goes back.

**Telling people.** The new owner of a claimed ticket, a resale buyer once the ticket is theirs and a seller once paid get the same log line as an order outcome, and an email when the request carried an address. The store sends the account's address.

**What is left out.** Orders confirmed before this existed have no tickets, and a ticket of an order held before Order recorded its event cannot be listed. A reservation cannot be cancelled; it runs out. Buying a listing does not go through the waiting room. Ticket and resale changes are not sent over the [status streams](#updates-without-polling); the pages read them again.

## In front of the services

### Identity

`identity-service` owns the accounts and signs the tokens that say who a buyer is. Before it existed the gateway believed a plain `X-Buyer-Id` header from anyone, and the accounts lived inside the demo's backend, where they protected the demo's pages and nothing else. It is a separate service so that the gateway and every client trust one issuer, and so that password hashes and signing keys are in a database only it can open (`identity_db`, user `identity_user`).

| Call | Body | Answer |
| --- | --- | --- |
| `POST /auth/signup` | `username`, `password`, optional `email` | 201 with tokens; 400, 409 or 429 |
| `POST /auth/login` | `username`, `password` | 200 with tokens; 401 or 429 |
| `POST /auth/refresh` | `refreshToken` | 200 with tokens; 401 |
| `POST /auth/logout` | `refreshToken` | 204 |
| `GET /auth/me` | `Authorization: Bearer` | 200 with the account; 401 |

Buyers reach these through the gateway. The answer with tokens is `accessToken`, `tokenType`, `expiresAt`, `expiresIn`, `refreshToken` and `account` (`id`, `username`, `role`, `email`).

**Accounts.** A username is 3 to 32 characters of `a-z 0-9 . _ -`, kept in lowercase; a password is at least 8 characters and at most 72 bytes, because BCrypt reads no more; the email is optional. Passwords are stored as BCrypt hashes. A wrong password and an unknown name get the same message. After 5 wrong passwords for one username, or 20 from one address, within 10 minutes, logging in answers 429 with `Retry-After`. Sign up takes at most 20 accounts per address in 10 minutes (`identity.signup.max-per-address` and `identity.signup.window`). Both sets of numbers are starting values, not measured; the counts are in `identity_db`, so they survive a restart and two instances count together, and a per-username limit means someone else can keep a username locked for that window. One admin account is created at startup from `identity.admin.username` and `identity.admin.password` when no account has that name; an existing account is never changed.

**Access tokens** are JWTs signed with RS256, valid for 15 minutes. The header carries `kid`; the claims are `sub` (`user-<account id>`, which Order, Inventory and the waiting room see as the buyer id), `iss` (`rebut-identity`), `aud` (`rebut-gateway`), `exp`, `iat`, `jti` and `role` (`USER` or `ADMIN`). The public keys are at `GET /.well-known/jwks.json` on identity, which the gateway does not route.

**The gateway verifies them itself** and calls identity only to fetch keys: signature, `exp` with 5 seconds of clock skew, `iss` and `aud`. It removes any `X-Buyer-Id` the client sent, sets it from `sub` and does not forward the token. A missing, forged or expired token on a buyer route is 401 with `WWW-Authenticate: Bearer`. The keys are cached: an unknown `kid` makes the gateway fetch them again, at most once every 3 seconds, and it refreshes them after 5 minutes. When it meets a `kid` it does not know and cannot read the keys, it answers 503 with `Retry-After`; tokens signed with a key it already holds keep working while identity is down. These durations are under `gateway.auth` and are starting values, not measured.

The price of checking locally is that **an access token cannot be revoked**. Logging out, or the theft detection below, ends the refresh tokens, but an access token already handed out is accepted until it expires, up to 15 minutes later. A change of role also shows from the next token. Asking identity on every request would close that and would make identity a single point of failure for every order.

**Refresh tokens** are 32 random bytes, stored only as a SHA-256 hash, valid for 7 days and good for one use: each refresh answers with a new one. All tokens descended from one login form a family. A token presented a second time means somebody else has a copy, and there is no telling which holder is the thief, so the whole family is revoked and the answer is 401. Logging out revokes the family too. The cost is that a client which retries a refresh after losing the answer looks the same as a thief and has to log in again. The 7 days count from each new token, so a family that is used keeps living.

**Signing keys** are in the `signing_key` table. One is active; a partial unique index keeps two instances starting at once from both creating one. The first is generated on first start, and a new one every 30 days (`identity.keys.rotation-interval`) or on demand on the management port, which is not published:

```sh
docker compose exec identity-service curl -s -X POST localhost:9086/actuator/signingkeys   # rotate
docker compose exec identity-service curl -s localhost:9086/actuator/signingkeys           # active and published kids
```

A retired key stays published until the access token lifetime plus 5 minutes has passed, so tokens signed just before a rotation keep working. A gateway that fetched the keys within the last 3 seconds refuses the new `kid` until that interval is over. Rotation is not revocation: after it a leaked key stays trusted for those 20 minutes.

**Revoking a leaked key** deletes it and, when it was the signing one, makes a new one at once:

```sh
docker compose exec identity-service curl -s -X DELETE localhost:9086/actuator/signingkeys/<kid>
docker compose exec gateway curl -s -X POST localhost:9081/actuator/issuerkeys   # and gateway-2 when there are two
```

Identity stops publishing and accepting the key with the first command. The gateway still has it cached: the second command drops it immediately. Without it, the gateway drops it when it first meets a token signed with the new key, and in any case on the first request after its cached keys are 5 minutes old (`gateway.auth.jwks-max-age`). While identity cannot be reached the gateway keeps what it has, the revoked key included. Every access token signed with that key is refused, the honest ones too. Refresh tokens still work, so an API client refreshes and goes on; in the demo a logged-in visitor is logged out at the next page load and logs in again, and simulated buyers of a running rush are refused for up to 5 minutes, until the demo asks for new tokens.

**The private keys are encrypted in the database** (envelope encryption). In plain words: each private key is locked in its own box with a key made only for it (the data key, AES-GCM), and that small data key is then locked with one master key, `IDENTITY_KEY_ENCRYPTION_KEY`, which is not in the database. The table holds only the two locked things, so a stolen database or backup cannot sign tokens by itself. `docker-compose.yml` sets a public local default, `docker-compose.public.yml` refuses to start without your own value (`openssl rand -base64 32`), and `deploy/gcp` generates one on the VM. A service run from the IDE needs the variable set too. With another master key than the one the rows were written under, identity does not start and says so; restore the old value, or delete the rows of `signing_key` and restart, which makes a new key. Changing the master key on purpose is that same procedure: there is no re-wrapping step.

The tradeoff that remains: the master key sits in an environment variable, so whoever can read the container's settings (or `rebut.env` on the VM) and the database has everything, and identity itself holds the decrypted private key in memory. A real system would keep the master key in a KMS or an HSM, which unwraps data keys without ever handing the key out.

**The demo keeps the tokens on its side.** It stays the backend of its pages: the browser has the `REBUT_SESSION` cookie and the CSRF token, and the access and refresh tokens are only in the server session, never sent to the browser. The demo refreshes the access token shortly before it expires and revokes the family at log out. Refreshing is single-flight per session: a second request of the same browser that arrives during a refresh waits and takes its result, a failed one too, so two requests never send the same refresh token and get the login revoked as theft. A script injected into a page therefore finds no token to take away, although it could still act through the open session.

**Tokens for simulated buyers.** A rush has buyers that are not accounts. `POST /internal/tokens` on identity, with `{"subjects":["rush-...", "you-..."]}`, returns tokens with `role` `BUYER_SIM` that last 5 minutes, up to 1,000 per call. The gateway does not route it and it has no authentication: **anything inside the compose network can call it** and place orders as any simulated buyer, though not as an account, because `user-` subjects are refused. That is the same trust the Inventory admin API gets. A real system would make the demo authenticate to identity.

**The test issuer.** The e2e tests and the load runs need many buyers, and signing each one up would measure identity instead of the purchase flow, so they sign their own tokens with a key pair that exists only for tests (`test-only-jwt-private-key.txt` in the test resources of `e2e-tests`, `load-tests` and `gateway`). `docker-compose.e2e.yml` and `docker-compose.load.yml` mount the public half into the gateway and set `gateway.auth.extra-public-keys`; `docker-compose.yml` and `docker-compose.public.yml` do not. The private key is in this public repository, so **a gateway started with either test override accepts a token from anyone**: never use them on a server others can reach.

#### Accounts from before

Accounts made before the identity service existed are in `demo_db` and are **not migrated**: sign up again. The demo no longer reads or writes that database.

A Postgres volume from before needs nothing done by hand for the new database: the one-shot `db-init` service creates whatever database or user is missing at every start (see [The base stack](#the-base-stack)).

### Gateway and rate limit

Buyers reach the system only through the gateway on port 8080. It routes `POST /orders`, `POST /orders/{id}/pay`, `POST /orders/{id}/cancel`, `GET /orders` (the buyer's own orders, newest first, at most 50) and `GET /orders/{id}` to Order, `GET /payments/{code}` and `POST /payments/{code}/pay` to Order (a held order has a random 16-digit payment code, payable by anyone who holds it until the hold expires; after that, or once paid or cancelled, the code answers `410 Gone` with a plain message), and `GET /events` and `GET /events/**` to Inventory, and `POST /auth/signup`, `/auth/login`, `/auth/refresh`, `/auth/logout` and `GET /auth/me` to [Identity](#identity). The ticket, listing and resale routes of [Tickets, transfer and resale](#tickets-transfer-and-resale) go to Order; `GET /events/{id}/listings` is public, limited by client address, and matched ahead of the `/events/**` route to Inventory. The buyer routes, which need a token, are `/tickets/**`, `/listings/**`, `/resales/**`, `/orders/**` (which includes the [order stream](#updates-without-polling)), `POST /events/{id}/queue`, `GET /events/{id}/queue/me` and its [stream](#updates-without-polling); the rest are public, among them the waiting room's [draw record](#checking-the-draw) at `GET /events/{id}/queue/draw`, which takes a token if one is sent and never asks for one. Nothing else is routed: `/admin` is a 404 at the gateway, and the other services have no host port (see [Run it](#the-base-stack)). The gateway serves its own health and metrics on a separate management port, 9081, which the base compose file does not publish (Prometheus and the container health check reach it inside the network, and the e2e compose file publishes it for the tests). `/actuator/**` on port 8080 is a 404.

**What is limited.** Each buyer, taken from the access token, has two token buckets in Redis; on the public routes the buckets belong to the client's address instead. The public read of a [lottery draw](#checking-the-draw) counts against the buyer when the request carries a valid token, and against the address when not. The write bucket covers `POST /orders`, `POST /orders/{id}/pay`, `POST /orders/{id}/cancel`, `POST /payments/{code}/pay` and the `POST /auth/**` calls; the read bucket covers the GET routes, so polling for status cannot use up the allowance for placing orders. The address is the connection's own, or the one in `X-Forwarded-For` when the connection comes from a proxy named in `gateway.trusted-proxies` (compose names the demo), so a client cannot choose its own. Every request takes one token, and a bucket holds a fixed number and gets some back every refill period. The configured settings (in `gateway/src/main/resources/application.yml`, starting values that were not tuned from measurements) are 5 tokens and one back every 5 seconds for writes, and 20 tokens and 5 back every second for reads. A request that finds the bucket empty gets `429` with `Retry-After` in whole seconds, and never reaches Order. A new buyer id now costs a sign up, which is limited per address, so this limits a client with a few accounts; one with many addresses can still collect many.

**When Redis is down the gateway lets requests through.** If Redis does not answer within the command timeout (500 ms) or cannot be reached, that request goes through unlimited, a warning is logged and `gateway_ratelimit_failopen_total` counts it. One failed or slow call does not switch limiting off: after 3 failed calls in a row Redis is not tried for 2 seconds, and then the next request tries it again. Calls that were in flight together when the first one failed (a gateway pause times them all out at once) count as one failure, and one successful call resets the count. The timeout, the count and the interval are settings, not measurements; the first version switched limiting off for 5 seconds after a single 200 ms timeout, which on a busy laptop let most requests through (the gateway counted 13,975 requests let through over the e2e work, and 795 and 821 in the first two load runs of [Measured results](#measured-results)). The gateway also opens its Redis connection in the background at startup, so the first requests are limited too. This is safe for the three promises because none of them depends on the limit. Tickets are protected by the database statement in Inventory, held tickets by their deadline and the sweeper, and money by one charge per order and the refund path; all of those also hold when a buyer repeats a request, because of the idempotency key. The limit only protects capacity. Failing closed would turn a Redis outage into an outage of selling, which is the worse failure. The price is that during an outage a client can send as much as it likes; the e2e tests check both sides.

**Errors from a service.** A service that cannot be reached is a 503 and one that does not answer within 30 seconds is a 504 (connect and read timeouts are settings, and the read timeout covers the whole answer, headers and body: an answer cut off by it is also a 504, and one the service breaks off a 502, as long as nothing has been sent to the buyer yet). The gateway never retries, because a repeated `POST /orders` could place an order twice; the buyer's client repeats the request with the same `Idempotency-Key` and, after a 429, waits `Retry-After` first.

### Waiting room

The admin can open a waiting room for an event. While it is open, buyers for that event queue at the gateway and are let in at a set rate, and only a buyer who has been let in can place an order for it. The room exists to stop the flood reaching Order and to keep the order fair (earlier in line, earlier in). Two options change how: a [lottery](#the-lottery) for the buyers who arrive before the sale opens, and an [adaptive rate](#adaptive-rate) that follows how Order is coping. Events without a room work exactly as before.

```sh
# 1. Join. Joining again keeps the place.
curl -s -X POST localhost:8080/events/<eventId>/queue -H "Authorization: Bearer $TOKEN"
# {"status":"WAITING","position":<n>,"estimatedWaitSeconds":<n>,"pollAfterSeconds":<n>}

# 2. Poll every pollAfterSeconds (or hold the queue stream). Polling is what keeps the place.
curl -s localhost:8080/events/<eventId>/queue/me -H "Authorization: Bearer $TOKEN"
# {"status":"ADMITTED","admissionToken":"...","tokenExpiresAt":"..."}

# 3. Order with the token.
curl -i -X POST localhost:8080/orders \
  -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: 7f1c...' -H 'Content-Type: application/json' \
  -H 'X-Admission-Token: <admissionToken>' \
  -d '{"categoryId":"<id>","quantity":2}'
```

The status is one of `LOBBY` (the sale has not opened: there is no position yet, and the answer carries `opensAt` and `pollAfterSeconds`), `WAITING` (the position is exact; the wait is an estimate worked out from the position and the admission rate, not a promise), `ADMITTED` (the answer carries the token), `SOLD_OUT`, `NOT_IN_QUEUE` (never joined, dropped for not polling or holding a stream, or admitted but the token ran out unused: join again, at the back) and `CLOSED` (there is no room for this event, so orders need no token). Both queue calls use the read bucket of the rate limit, so polling never uses up the allowance for placing orders, and both need an access token. In a room with a lottery, `LOBBY` answers also carry `drawCommitment`, and `WAITING`, `ADMITTED` and `SOLD_OUT` answers after the draw carry `drawCommitment`, `drawSeed`, `lobbySize` and `drawnAt` (see [Checking the draw](#checking-the-draw)).

**The token.** A random string kept in Redis for one event and one buyer, made when the buyer is let in. It lives for the room's token window, which the admin sets per room and which defaults to `gateway.waiting-room.default-token-window`. It can be used for several orders and for retries of the same order inside the window, and `POST /orders` for a category of that event is refused with a 403 problem when the token is missing, belongs to another buyer or has expired; that request is not passed on to Order. Paying and reading an order need no token, and neither do orders for categories whose event has no open room. A token that runs out unused gives the place back: the buyer joins again at the back. The buyer id comes from the access token, so an admission token only works for the account that queued. It ties an order to an account, not to a person: one person with several accounts can queue several times.

**Who goes first.** Join order comes from a counter in Redis, not from any gateway's clock. Every gateway instance runs an admitter every tick; for each room and tick Redis lets exactly one of them in (`SET NX PX`), and that one lets in up to the room's rate, in join order. Adding instances does not raise the rate and losing one does not stop the room. A buyer who has neither polled nor held a [queue stream](#updates-without-polling) for the room's abandon timeout is removed from the queue when the admitter next runs, wherever they stand, and may join again at the back.

#### The lottery

A room can be opened with `opensAt`, the instant the sale starts. Without it places go by arrival, so a popular sale is won by whichever script fires first at the exact second. With it, everyone who joins before `opensAt` waits in a lobby. At the first admitter tick at or after `opensAt`, the instance that holds that tick's lock moves the whole lobby into the line in random order, in one Lua script, and only then admits. Being first in the lobby is then worth the same as joining a second before the sale opens. Buyers who join after `opensAt` stand behind the whole lobby in arrival order, including those who come in the moment before the draw has run.

A lottery takes away the reward for being fastest. It does not stop one person from entering with many accounts. Proof of work was considered for that and left out: it costs a real buyer on a slow phone more than it costs a script on a server.

**Keeping a lobby place.** Lobby buyers poll like everyone else, and joining again keeps the place. Nobody is removed from the lobby before the draw, and each lobby buyer's abandon timeout starts at the draw, so arriving early is never held against them. A buyer who left is therefore still drawn, and is removed one abandon timeout later unless admitted first. The draw is one script, so Redis runs nothing else while it shuffles; how long that takes for a large lobby was not measured.

Opening an open room again without `opensAt` keeps the time it has. A new time keeps the line as it is: buyers who join from then on wait in the lobby and are drawn behind it. Closing the room and opening it again is the way to remove a time, and it drops the lobby, the seed and the record of the draw.

##### Checking the draw

**Commit before, reveal after.** When a room gets an `opensAt`, the gateway takes a 128-bit seed from `SecureRandom`, stores it with the room and publishes its SHA-256 (of the seed's 32 hex characters), the `drawCommitment`. Buyers see it while they wait in the lobby. The seed is shown nowhere until the draw has run, and the draw uses that stored seed. So the operator cannot look at who is in the lobby and then choose a seed that favours someone: a different seed would not hash to the commitment already shown. For the same reason a new `opensAt` keeps the seed while anyone is waiting in the lobby, and only an empty lobby gets a new one.

**Redoing it.** `GET /events/{eventId}/queue/draw` is public and needs no buyer id. It returns `drawn`, `opensAt` and `drawCommitment`, and after the draw also `drawSeed`, `lobbySize`, `drawnAt` and `lobby`: the SHA-256 of each drawn buyer id, first place first, with `you` true on the caller's own entry when the request carries a valid access token. To check a draw:

1. Compare the SHA-256 of `drawSeed` with the commitment seen before the draw.
2. Sort the listed hashes.
3. Shuffle them with the seed: split it into four 32-bit words `x, y, z, w`, and for `i` from the lobby size down to 2 swap the items at `i - 1` and `next() % i`, where `next()` is one step of xorshift128.
4. The result is the listed order. `LotteryDraw.order(hashes, seed)` does steps 2 and 3.

The script shuffles with a small generator of its own because what Redis's `math.random` gives cannot be reproduced outside Redis. The record stays in `wr:drawn:<eventId>` until the room closes. It is read with the read bucket of the rate limit, counted against the buyer in the token when a valid one is sent and against the client's address when not; a missing or bad token is not refused, and a client's own `X-Buyer-Id` is ignored here as everywhere. How large a record stays comfortable to serve was not measured.

**What is left to trust.** The operator holds the seed from the start and runs the service, so they could still add buyers of their own to the lobby, or take some out, before the draw. A buyer can see that their own entry is in the list and how long the list is. Tying a place to an account and limiting sign ups per address makes filling the lobby costly for an outsider; it does not bind the operator. A hash also hides a buyer id from a casual reader only: ids that can be guessed, such as a numbered `user-<n>`, can be found by hashing them all.

#### Adaptive rate

A rate chosen in advance is a guess about what Order can take. With `mode` `ADAPTIVE` the room moves its own rate between `minRate` and `maxRate` the way TCP finds how fast it may send, additive increase and multiplicative decrease: while Order answers well, add `rate-step`; when it does not, halve. Answering well means that the 95th percentile of `POST /orders` is at most `targetP95` and the share of failed answers is at most `maxErrorShare`, where failed is a 5xx, including the 503 and 504 for an Order that cannot be reached or does not answer in time. The rate climbs only after a window with at least `min-samples` orders, because a quiet window says nothing about whether Order can take more. A bad window halves it however few orders it had.

**The signal is the gateway's own view.** Each instance times the calls it forwards, counts them in fixed buckets, and once per `health-window` adds its counts to a hash in Redis (`wr:health:<window start>`), so one window combines every gateway and every Order instance behind the address. Order's connection pool metrics were the other candidate; they would have to be read from each Order instance and turned into a rule for what counts as trouble, while latency and errors at the gateway are what buyers get. The counts cover all of `POST /orders`, events without a room included, because they all load the same Order. The time runs until Order's answer starts, the p95 reported is the upper edge of the bucket it falls in, and a change in the rate follows what happened up to two windows earlier. A window that Redis would not take is logged and dropped; no request waits for it or fails because of it.

**One step per interval.** Only the instance that admitted for a tick looks, and Redis hands the last complete window to one look per room and `adjust-interval` (`SET NX PX`), so two gateways do not halve twice. The new rate is stored with the room's settings, where every instance reads it, and only if the room was not changed in between: what the admin sets wins. Each change writes one log line, and the room status shows `mode`, the current `rate`, the limits, `lastP95Ms`, `lastErrorShare`, `lastAdjustedAt` and `lastDirection`.

**Sold out.** At most once per `sold-out-check-interval` per room (whichever instance gets there first), the gateway reads the event's category list from Inventory, which Inventory serves from its short-lived cache. When every category shows 0 available, waiting buyers are told `SOLD_OUT` and the admitter stops until the list shows tickets again. That list is display data, a few seconds old at times: it only saves buyers from waiting for nothing and never refuses an order. The database statement in Inventory still decides who gets a ticket. A buyer who is told `SOLD_OUT` is taken out of the queue by that same call, because they stop polling; if tickets come back (a declined payment, a hold that ran out) they get no token and must join again at the back, while buyers who were not told yet keep their place, their order and an exact position. Before this, such buyers stayed queued and were given tokens nobody read.

**When Redis is down the room fails closed.** The queue calls and `POST /orders` for a roomed category answer `503` with `Retry-After` (`retry-after`), and nothing is passed on to Order, even for a buyer who held a good token a moment ago. A slow answer is not an outage: the room's Redis commands have their own timeout, `redis-timeout`, longer than the rate limit's 500 ms, so a slow reply or a pause of the gateway's own JVM does not fail a buyer. An answer that comes later than that, or a Redis that stops answering, still gives the 503, and one that cannot be connected to is refused at once. Nothing is retried; the longer timeout is the only change, and the cost is that a buyer waits up to that long before the 503 when Redis hangs. The setting was not tuned from measurements, and `gateway_waitingroom_redis_timeouts_total` counts the failures that were timeouts. The rate limit does the opposite and lets requests through, and both are right for what they protect. The three promises (tickets, held tickets, money) never depend on the limit or the room, so either can fail either way without breaking them. The rate limit only protects capacity, and refusing everyone would stop sales. The room exists to stop the flood and keep the order fair; if it let everyone through while Redis was away, the flood would arrive at Order at the worst moment and the line would mean nothing. Orders for events without a room are not touched: the gateway keeps its own copy of the category-to-event map (refreshed from Redis every tick, and kept as it was when a refresh fails), so deciding whether a category has a room needs no Redis call. A category known to have a room gets the 503; one not known to have a room passes. The gaps are a gateway that starts while Redis is down (it knows no rooms yet) and a room opened on another instance, which this one learns about at its next tick.

**Opening a room.** The admin endpoint is on the management port, which is not published, so only someone inside the compose network can reach it; there is no login on it for that reason. Opening fetches the event's categories from Inventory and stores which categories belong to the event. Opening an open room again changes its settings and keeps the queue; closing it drops the queue and the tokens.

```sh
docker compose exec gateway curl -s -X POST localhost:9081/actuator/waitingroom/<eventId> \
  -H 'Content-Type: application/json' -d '{"rate":<buyers per second>,"tokenWindow":"60s","abandonAfter":"30s"}'
docker compose exec gateway curl -s localhost:9081/actuator/waitingroom/<eventId>
docker compose exec gateway curl -s -X DELETE localhost:9081/actuator/waitingroom/<eventId>
# A lottery when the sale opens, then a rate that follows Order:
docker compose exec gateway curl -s -X POST localhost:9081/actuator/waitingroom/<eventId> \
  -H 'Content-Type: application/json' \
  -d '{"opensAt":"<instant, such as 2027-01-31T12:00:00Z>","mode":"ADAPTIVE","rate":<start>,"minRate":<lowest>,"maxRate":<highest>,"targetP95":"<duration>","maxErrorShare":<0 to 1>}'
```

Leaving out `rate`, `tokenWindow` or `abandonAfter` takes the defaults below; an adaptive room without a `rate` starts at `minRate`, and limits left out take the `default-` settings. A `mode` left out means `FIXED`, so opening an adaptive room again without it fixes the rate. `400` answers limits that do not satisfy `1 <= minRate <= rate <= maxRate`, a target that is not positive, a share outside 0 to 1, a malformed `opensAt`, and adaptive limits sent without `mode` `ADAPTIVE`. The status shows the settings, `queued`, `admitted` (tokens that have not run out) and `soldOut`. `/actuator/waitingroom` is a 404 on port 8080.

Settings in `gateway/src/main/resources/application.yml` under `gateway.waiting-room`; they are starting values that were not tuned from measurements, and the admission rate is meant to be chosen per event from load test results:

| Setting | Default | Meaning |
| --- | --- | --- |
| `tick` | `1s` | How often the admitter runs; one instance admits per room per tick. |
| `default-rate` | `10` | Buyers let in per second when the admin gives no rate. |
| `default-token-window` | `60s` | How long a token works. |
| `default-abandon-after` | `30s` | How long a waiting buyer may go without polling or holding a queue stream. |
| `sold-out-check-interval` | `5s` | Longest a room goes without reading Inventory's list, across all instances. |
| `retry-after` | `5s` | `Retry-After` sent with a 503. |
| `redis-timeout` | `2s` | Longest one room command waits for Redis before the 503. The rate limit keeps its own `redis-timeout` under `gateway.rate-limit`. |
| `max-poll-seconds` | `5` | Longest `pollAfterSeconds`. |
| `max-order-body` | `16KB` | While a room is open the gateway reads each POST body to find the category; a larger body is refused with 413. |
| `health-window` | `5s` | How much of Order's answers one window holds, and how often an instance adds its counts to Redis. |
| `adjust-interval` | the health window | Least time between two adjustments of one adaptive room. |
| `rate-step` | `2` | Buyers per second added after a good window. |
| `min-samples` | `10` | Orders a window needs before it may raise the rate. |
| `default-min-rate`, `default-max-rate` | `1`, `100` | Limits of an adaptive room when the admin gives none. |
| `default-target-p95` | `1s` | Target of an adaptive room when the admin gives none. |
| `default-max-error-share` | `0.05` | Failed share an adaptive room accepts when the admin gives none. |

The room's keys in Redis all start with `wr:`, so they cannot meet the rate limit's buckets or Inventory's cache. **What Redis keeps.** Redis in `docker-compose.yml` writes an append-only file (AOF, `appendfsync everysec`, in the named volume `redis-data`), so a restart or a kill loses at most about a second of writes: rooms, queues, places and tokens come back, and the e2e test below checks it. Its memory policy is `volatile-lru` with a 64 MB cap, so only keys that carry a TTL can be evicted: rate limit buckets, Inventory's category cache, admission tokens, the tick locks and the sold-out flags (checked in a running Redis). Room settings, the category map, the join counter and the queues have no TTL and are never evicted. If memory fills with those, writes fail: the room answers 503 (it fails closed) and the rate limiter lets requests through (it fails open), which is the split described above. The cost of the policy is that under memory pressure a token can be evicted before its window ends, and that buyer then loses the place. `docker compose down -v` removes the volume, and with it every room.

### Updates without polling

A buyer waiting in a queue or for an order can hold one connection open and be told when something changes, instead of asking every second or so. The gateway serves both as [Server-Sent Events](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events): one long HTTP answer that the server writes lines into.

```sh
curl -N localhost:8080/orders/<orderId>/stream -H "Authorization: Bearer $TOKEN"
# id: 1
# event: status
# data: {"orderId":"...","status":"HELD"}

curl -N localhost:8080/events/<eventId>/queue/me/stream -H "Authorization: Bearer $TOKEN"
# id: 1
# event: queue
# data: {"status":"WAITING","position":<n>,"estimatedWaitSeconds":<n>,"pollAfterSeconds":<n>}
```

**The order stream.** The current status first, then every change. The stream ends after `CONFIRMED`, `SOLD_OUT`, `FAILED`, `PAYMENT_FAILED`, `CANCELLED`, `REFUNDED` or `EXPIRED`. A stranger's order answers `404`, as `GET /orders/{id}` does. Opening a stream takes one token of the buyer's read bucket, and the token is checked then, so a stream can outlive its access token by at most its lifetime.

**The queue stream** sends, as events named `queue`, what `GET /events/{id}/queue/me` answers: at once, then each time the answer changes. That is the place, `LOBBY` with the opening time and the draw commitment, the draw's seed once there is one, and `ADMITTED` with the token, `SOLD_OUT`, `NOT_IN_QUEUE` or `CLOSED`, after any of which the stream ends. Joining stays `POST /events/{id}/queue`. Once per admission tick each gateway instance reads the places of all the queue streams it holds in one Redis pipeline, with the same script as the poll, so holding a stream keeps the place as polling does, and a stream costs no rate limit token after the one that opened it. A buyer who closes the page is noticed only when a write to them fails, at the latest a heartbeat or two later, and counts as present until then, so they can be dropped that much later than a polling buyer; a token issued meanwhile runs out unused. If Redis stops answering, open queue streams stay open and say nothing until it answers again, and opening one gets the poll's `503`.

**The database stays the truth; a push is a hint.** After a transaction that changes an order commits (never one that rolls back), Order publishes `{orderId, status}` on the Redis channel `order:status`, and every gateway instance passes it to the streams it holds for that order. Redis pub/sub keeps nothing: a gateway that is restarting or reconnecting misses what was said meanwhile. So an order stream that has heard nothing for 30 seconds reads the order again, and a status it did not know is sent then. A published status is sent only when it is further along than the last one sent, so a late message cannot take an order backwards. Publishing runs on its own thread behind a bounded queue: with Redis down the order still commits, the failure is logged and counted (`order_status_push_total{outcome}`), and Order's health does not look at Redis. The price is that a lost message can delay a status by up to 30 seconds, and nothing else depends on it.

**Polling still works.** `GET /orders/{id}` and `GET /events/{id}/queue/me` are unchanged, and a client that gets no stream uses them. The store page takes each queue event as it would a poll's answer, and polls once every 30 seconds besides. For an order it opens a stream, reads the order when the stream reports a change (the answer has what the event does not, the payment code among it) and once every 30 seconds besides, and goes back to polling every one or two seconds when the stream is refused or cut. An `EXPIRED` order that was charged late still moves on to a refund after its stream has ended; the page reads it until then. A browser's `EventSource` cannot send a Bearer header, so the demo opens the gateway's stream with the token it holds for the session and passes the bytes to the page as they arrive. The public setup's Caddy flushes `text/event-stream` answers at once, so it needs no setting for this.

**Limits.** Settings under `gateway.stream` in `gateway/src/main/resources/application.yml`, chosen values and not measurements:

| Setting | Default | Meaning |
| --- | --- | --- |
| `max-open` | `2000` | Streams one instance holds at once; above it `503` with `Retry-After`. |
| `lifetime` | `5m` | The server ends a stream after this and the client connects again, which starts with the current state. |
| `heartbeat` | `15s` | A comment line goes out after this long with nothing to say, which also finds a client that left. |
| `quiet-reread` | `30s` | An order stream that heard nothing for this long reads the order again. |
| `retry-after` | `5s` | `Retry-After` sent with a 503. |
| `order-timeout` | `5s` | Longest one read of the order waits. |

Each open stream holds a connection and a virtual thread on the gateway and on the demo. Over plain HTTP/1.1 a browser opens only six connections to one site, so several tabs waiting at once on `localhost` can hold each other up; over HTTPS, Caddy serves HTTP/2, which does not have that limit. What streams save in requests and gateway CPU has not been measured; `PUSH=1 load-tests/run.sh` is there for that.

### Pattern B: a Redis counter in front

Off by default. When it is on, Order keeps a count of the tickets left in each category in Redis and checks it before it writes an order. A buyer whose tickets are surely gone is turned away right there with `409` and a problem body (`orderStatus` is `SOLD_OUT`; the problem's own `status` is the HTTP 409). No order row, no message to Kafka and no notification is made, and the request never reaches Inventory. A retry with the same `Idempotency-Key` after tickets came back may pass.

**Where it sits, and why there.** The load runs without the waiting room queued at Order's connection pool: 284, 364 and 291 requests were waiting for a connection at the highest sample ([Measured results](#measured-results), runs 1, 3 and 5), and at 5 buyers per ticket most buyers end up sold out. The gate refuses those buyers before they take a connection, write a row or send a message. The waiting room does a similar job one step earlier, at the gateway, and is a separate feature; this one also works without it.

**Numbered seats are not counted.** The gate passes every order for a `RESERVED` category: which seats are free is in the seat rows, and a count could not say whether a named seat, or two seats side by side, are still there.

**Inventory's database still decides.** The counter never says that tickets exist, only that they are gone. If it is too high, a buyer gets through and Inventory's conditional UPDATE refuses the hold as before, so the tickets cannot be oversold; the cost is one wasted order. If it is too low for long, tickets stay unsold, so that side is corrected actively.

**One script, atomically.** In one Lua script in Redis: if this buyer's `Idempotency-Key` is already recorded, nothing is taken and the normal path returns the existing order; if the category has no counter, the buyer passes; otherwise the quantity is subtracted, and if the counter would go below zero it is put back and the buyer is turned away. A passed key is recorded with a TTL (`idempotency-mark-ttl`, a setting), so a retry does not take twice. If the mark has expired and the order already exists, the extra take is given back at once.

**Giving back.** The order row records whether it took from the counter (`took_stock`). When such an order changes to `SOLD_OUT` or `FAILED` (Inventory's answer), `EXPIRED` or `PAYMENT_FAILED`, its quantity is added back to the counter, after the status change has committed and only if that change really happened (the rule the notification job uses), so a repeated event gives back nothing. An order that never took (gate off, or passed without a counter) gives back nothing. A `REFUNDED` order went through `EXPIRED`, so it gave back once, there. A crash between the commit and the give back leaves the counter low, which the reconciliation fixes.

**Reconciliation, in two directions.** A job in Order, every `reconcile-interval`, compares each counter with the truth: the target is what Inventory says is available, minus the quantity of Order's `PENDING` orders that took from the counter (Inventory has not counted those yet). A counter below the target is always raised, because that is unsold tickets. A counter above the target is lowered only when the category has no such `PENDING` order, because with some the gap may only be orders still on their way. A category that passed without a counter is filled at the next tick. Raising adds the difference in a script instead of writing a value, so a buyer who takes tickets while the job runs is not lost; lowering applies only if the counter is still what the job read. One Order instance acts per interval (`SET NX PX`, as the gateway's admitter does), and if Inventory does not answer the tick is skipped.

**Redis trouble lets buyers through (fail open).** A failed or slow call passes that buyer, as the rate limit does; after `consecutive-failures-to-skip` failures in a row Redis is left alone for `redis-retry-interval`. The command timeout is its own setting, `redis-timeout`, so one slow call does not count as an outage. The promises do not depend on the counter, so failing open costs only the saving. Keys all start with `stock:`, so they cannot meet the gateway's `wr:` keys or its buckets, and counters have no TTL, so `volatile-lru` never evicts them; only the idempotency marks and the lock expire.

**Switching it on.** `order.stock-gate.enabled` in `order-service/src/main/resources/application.yml`, default `false`; with it off the gate makes no Redis call and registers no metric of its own (Order still publishes [status changes](#updates-without-polling) to Redis). To run it in compose add the override file `docker-compose.stock-gate.yml` (command under [Run it](#switch-on-pattern-b-the-stock-gate)). All other settings in that block are starting values, not measurements.

| Setting (`order.stock-gate`) | Default | Meaning |
| --- | --- | --- |
| `enabled` | `false` | Pattern B on or off. |
| `idempotency-mark-ttl` | `10m` | How long a passed key is remembered. |
| `redis-timeout` | `500ms` | Longest one gate command waits for Redis. |
| `consecutive-failures-to-skip` | `3` | Failed calls in a row before Redis is left alone. |
| `redis-retry-interval` | `2s` | How long it is left alone. |
| `reconcile-interval` | `5s` | How often counters are reconciled. |
| `inventory-url`, `inventory-timeout` | `http://localhost:8081`, `2s` | Where and how long to read Inventory's `GET /admin/categories/{id}/available`, which the gateway does not route. |

Metrics on Order, present only when the gate is on: `order_stockgate_passed_total`, `order_stockgate_turned_away_total`, `order_stockgate_skipped_total{reason="redis_down"|"no_counter"}`, `order_stockgate_given_back_total`, `order_stockgate_give_back_failed_total`, `order_stockgate_reconciled_total{change="raised"|"lowered"|"filled"}` and `order_stockgate_reconcile_skipped_total{reason}`. The demo shows the turned-away count as "turned away at the door".

**What it adds.** Order now depends on Redis for one more thing (a client with timeouts, and `stock:` keys that AOF keeps), a table column and an index, a scheduled job that needs Inventory's new endpoint, a lock, three Lua scripts and a new answer for buyers (409) that clients must handle. The Gatling simulation counts a buyer's 409 with `orderStatus` SOLD_OUT as that buyer's final outcome (`SOLD_OUT_AT_THE_DOOR`) and not as a failure, but a bot refused with a 409 still counts as a failed request there; the demo buyers treat a 409 as sold out.

**Measured on 2026-11-23, weakly.** Six runs at 700 buyers for 140 tickets without the waiting room, with ten bots, alternating A and B three times each, plus one B run with Redis killed and one with Order killed in the middle of a rush. The method and every table are in [`load-tests/RESULTS.md`](load-tests/RESULTS.md). One run per cell, and only one of the six (a B run) is clean by the rule used there: the three A runs swapped, one B run swapped 14 pages over the limit and one B run failed 2.25% of the buyers' requests.

- What the runs show: with the gate Order's database held 168 to 262 orders against 735 to 765 without, because 452 to 539 of the 700 buyers were turned away at the door. Order's pool had fewer waiting connections at its peak in each of the three pairs (14 to 126 against 40 to 323), and the place order median was lower in each pair (4.8 to 8.3 s against 5.4 to 9.5 s). In all five B runs, kills included, the counter ended equal to Inventory's available number and the three promises held; the reconciliation job also corrected counters in those runs, so the runs do not show that giving back alone is enough.
- What they also show: the gate does nothing for the first seconds. In every B run 86 to 143 requests passed because the category had no counter yet (it is filled at the next reconciliation tick), and 0 to 47 more passed because a Redis call failed or timed out. Both kill runs failed more than 1% of the buyers' requests (3.30% with Redis killed, 7.22% with Order killed); whether the kill caused that was not separated.
- What they do not show: how much of the difference is the gate and how much is the gateway container, because every A run swapped and the gateway hit its memory limit in all three (199, 92 and 401 times) while no B run did; a fairness effect (the first quarter of the buyers won 94% to 100% of the tickets in both patterns); and the kill runs against an A run.

The tests that need Docker ran on 2026-11-23 with the rest of the build (the end-to-end suite: 21 run, 0 failures, 2 skipped by design); two of the gate's own tests needed fixing first (commits 7efa112 and 83d92bf).

## Observability

### Metrics and dashboards

Each service serves Prometheus metrics at `/actuator/prometheus`, tagged with `application`, and with two of every service also with `replica` (`1` or `2`). A separate compose profile adds Prometheus and Grafana; without the profile nothing changes. The command, the URLs and the note that Grafana lets anyone in as admin are under [Run it](#start-prometheus-and-grafana). Prometheus scrapes the seven Spring services every 5 seconds.

The dashboard has rows for HTTP, Messaging, Inventory, Payment, Runtime, and Gateway and notifications. HTTP, JVM, Hikari and Kafka client metrics come from Spring Boot. The metrics below are ours:

| Metric | Where | Meaning |
| --- | --- | --- |
| `outbox_unpublished` | every service | Outbox rows Kafka has not acknowledged yet. |
| `outbox_oldest_unpublished_age_seconds` | every service | Age of the oldest of those rows, 0 when there are none. |
| `outbox_published_total` | every service | Outbox messages acknowledged by Kafka. |
| `inbox_duplicates_total` | every service | Messages skipped because their id was already handled. |
| `inventory_holds_total{outcome}` | inventory | Hold requests: `held`, `rejected` (sold out) or `repeat`. |
| `inventory_holds_expired_total` | inventory | Holds the sweeper expired. |
| `inventory_sweeper_run_seconds` | inventory | Time of one sweeper run. |
| `payment_outcomes_total{outcome}` | payment | `succeeded`, `declined`, `bank_unavailable`, `too_late`, `unknown` or `refunded`, once per status change. |
| `payment_bank_call_seconds{operation,result}` | payment | Time of a bank `charge`, `lookup` or `refund`, retries included, and what it returned. |
| `resilience4j_circuitbreaker_state{name="bank"}` | payment | 1 for the state the bank circuit breaker is in. |
| `order_transitions_total{to}` | order | Orders that moved to a status, counted only when the guarded update changed a row. |
| `gateway_ratelimit_decisions_total{bucket,outcome}` | gateway | Rate limit decisions: bucket `write` or `read`, outcome `allowed` or `limited`. |
| `gateway_ratelimit_failopen_total` | gateway | Requests let through unlimited because Redis could not answer. |
| `gateway_stream_open{kind}` | gateway | Event streams this instance holds now. |
| `gateway_stream_events_total{kind}` | gateway | Events written to streams, heartbeats not counted. |
| `gateway_stream_refused_total{kind}` | gateway | Streams refused because the instance was at its cap or stopping. |
| `order_status_push_total{outcome}` | order | Status changes sent to Redis: `published`, `failed` or `dropped` (the queue in front of Redis was full). |
| `gateway_waitingroom_joined_total` | gateway | Buyers who entered a queue; joining again while queued is not counted. |
| `gateway_waitingroom_admitted_total` | gateway | Buyers given a token by this instance's admitter (the other instances count their own). |
| `gateway_waitingroom_admitted_seen_total` | gateway | Buyers who read their token for the first time; set against `admitted` to see tokens nobody picked up. |
| `gateway_waitingroom_sold_out_removed_total` | gateway | Queued buyers taken out of the queue when they were told `SOLD_OUT`. |
| `gateway_waitingroom_skipped_abandoned_total` | gateway | Queued buyers removed because they stopped polling and held no stream. |
| `gateway_waitingroom_tokens_rejected_total{reason}` | gateway | `POST /orders` for a roomed category refused with a 403: `missing`, or `invalid` (wrong buyer, unknown or expired token). |
| `gateway_waitingroom_redis_failures_total` | gateway | Waiting room calls that Redis did not answer; the room answers 503 for them. |
| `gateway_waitingroom_redis_timeouts_total` | gateway | The part of `redis_failures` that waited past the room's `redis-timeout`, as against a refused or lost connection. |
| `gateway_waitingroom_queue_length{event}` | gateway | Buyers waiting in an open room, as this instance's admitter last saw it. |
| `gateway_waitingroom_rate{event}` | gateway | Admission rate of an open room, per second, as this instance's admitter last saw or set it. |
| `gateway_waitingroom_rate_changes_total{event,direction}` | gateway | Changes this instance made to an adaptive room's rate, `up` or `down`. |
| `notification_sent_total{kind}` | notification | Notifications sent, once per order and kind. |
| `notification_duplicate_total{kind}` | notification | Jobs skipped because that order and kind was already notified. |
| `notification_email_sent_total{kind}` | notification | Emails the SMTP server took. Can exceed `notification_sent_total` after a crash between the send and the commit, see [Telling the buyer](#telling-the-buyer). |
| `notification_email_failed_total{kind}` | notification | Emails the SMTP server did not take; the job is retried. |

### Tracing

A trace is the list of timed steps (spans) that one request caused, all carrying one trace id. With tracing on, an order can be followed from the gateway through Order, Kafka, Inventory, Payment, the bank call, RabbitMQ and Notification in Grafana, instead of by matching log lines across six services.

The command is under [Run it](#start-tracing). The extra file adds Grafana Tempo (image `grafana/tempo:2.10.10`, local storage, traces are gone when its container is removed) and turns span export on in every service. Grafana at http://localhost:3000 gets Tempo as a second data source next to Prometheus: Explore, pick Tempo, paste a trace id. Tempo's own API is on http://localhost:3200, for example `curl localhost:3200/api/traces/<traceId>`. Tempo's memory limit (512 MB) and the one second batching of spans are settings, not measurements.

**Finding the trace of an order.** Every log line a service writes while it handles a request or a message has the trace id and span id, as `[<traceId>-<spanId>]` after the thread name, so a log line leads to its trace. A request that arrives without a `traceparent` header starts a new trace, so placing an order and paying for it are two traces. To get one trace for both, send the same W3C `traceparent` header (`00-<32 hex>-<16 hex>-01`) with `POST /orders` and with the pay call; everything that follows, including the notification, then sits under your trace id. The e2e `TracingTest` does that.

#### What you can follow

| Hop | How the trace crosses it |
| --- | --- |
| Buyer to gateway, gateway to Order and Inventory | The gateway's server span, then its HTTP client span with the W3C `traceparent` header (Spring Boot's own instrumentation). |
| Payment to the fake bank | Payment's bank client uses the JDK HTTP client, which Boot does not instrument, so it makes one client span per attempt itself and sends the `traceparent`. The fake bank serves its request under it. |
| Order, Inventory and Payment to the next service through Kafka, and Order to Notification through RabbitMQ | The outbox, below. |

**How the outbox carries the trace.** The relay that sends an outbox row runs on its own thread after the transaction, so the trace has to travel with the row. The outbox write stores the `traceparent` of the span it runs in, in a new nullable `traceparent` column (migrations Order V5, Inventory V4, Payment V2). The relay reads it from the row and sends it as the `traceparent` header of the Kafka record or the RabbitMQ message. A consumer (the Kafka listeners in Order, Inventory and Payment, the RabbitMQ listener in Notification) runs its work in a span named `<topic or queue> process` that is a child of that header. A row written before the column existed has no value: it is relayed without the header and consumed in a trace of its own. The code is `Traces` in the `messaging` module.

**Export is off by default.** Spans leave a service only when `management.tracing.export.otlp.enabled` is true, which the override sets, together with sampling probability 1.0 (a setting) and Tempo's OTLP address. Without the override every service still passes the trace id on and writes it in its log lines, but records no span (sampling 0), so the measured load runs, which do not use the override, export nothing. `management.tracing.export.enabled=false` is not used for this: in Spring Boot 4 it also switches off propagation and the ids in the log lines. What tracing costs in time and memory has not been measured, so the figures in [Measured results](#measured-results) do not include it and a measured run should not use the override.

**Not traced.** The outbox relay and other scheduled work start no trace of their own, Payment's own retry jobs on RabbitMQ are not linked to the charge that scheduled them, and two background HTTP calls (Order's stock reconciler reading Inventory, the gateway's sold-out check of a room) have no spans.

Without Docker, the tests that cover this are unit tests: `Traces` and the outbox write in `messaging`, each consumer in its service, the bank client in `payment-service`, and the gateway and fake bank joining an incoming trace. The ones that need Docker are `TraceAcrossRelayTests` in `messaging` (one trace id through a real Kafka and RabbitMQ) and the e2e `TracingTest`, which places and pays one order and asks Tempo for the trace. Run it against a stack started with the e2e and tracing files; the commands are under [Run it](#tests-and-load-tests).

## Tests

### Unit and module tests

`./mvnw verify` runs them (commands under [Run it](#tests-and-load-tests)). Tests that need Postgres or Kafka start their own containers through Testcontainers, so Docker has to be running. The end-to-end tests are skipped there; they are described [below](#end-to-end-tests).

The Inventory tests all run against a real Postgres through Testcontainers.

| Promise | Test |
| --- | --- |
| Never more tickets than exist | 1,000 buyers released at the same moment against 100 tickets. |
| Available + held + sold always equals the total | 2,000 holds, confirms, releases, sweeps and clock jumps run at once, while a checker keeps reading the three counts in one statement. |
| Confirm and expire at the same instant: exactly one wins | 500 confirms race four sweepers on overdue holds. Each order ends confirmed or expired, matching the answer its caller got. |
| Unpaid holds come back, including after a restart | The application is started, makes holds, and is stopped before sweeping. A second start against the same database gives every ticket back. |
| No seat is held twice | Many threads ask for overlapping seats of a reserved category at once: each seat has one winner and no request deadlocks. Parallel best-available requests get seats side by side while there are any. |
| Seats move with their hold | Confirm, release and expiry of holds over numbered seats, and a concurrent mix of them, after which AVAILABLE + HELD + SOLD equals the total and every taken seat has its hold. |

To check the tests can fail, each safeguard was removed once by hand: without `available >= quantity`, without `status = 'HELD'` on confirm, and without the sweeper's row lock. Each removal made a test fail.

### End-to-end tests

The `e2e-tests` module drives the running compose stack and checks both databases afterwards. After every scenario it waits until no order is `PENDING` (none stuck), checks `available + held + sold = total` on every poll, and once all holds have expired checks that every ticket is back and every order matches its hold.

| Scenario | What happens |
| --- | --- |
| Rush | 150 buyers released at once against 50 tickets. |
| Repeat | The same request sent twice gives one order and one hold. |
| Reserved rush | 60 buyers name overlapping seats of one front row while 30 ask for the best two side by side. No seat is sold twice, some lose with `SEATS_TAKEN`, and the best-available buyers who got seats got neighbours. |
| Best available | With a seat taken in the middle of a row of five, three side by side is refused as `NO_ADJACENT_SEATS`, two are given, and three more are `SOLD_OUT`. |
| Unknown category | The order ends `FAILED` with no hold. |
| Expiry | A held order becomes `EXPIRED` and its tickets come back. |
| Kill Inventory | 300 buyers; Inventory is killed with SIGKILL after one second and started again. |
| Kill Order | 300 buyers; Order is killed and started again while clients keep retrying with the same key. Every request ends up as exactly one order. |
| Burst | One buyer sends 40 `POST /orders` at once with different keys. Some get `429` with `Retry-After`, Order holds exactly as many orders for that buyer as got `202`, another buyer sending at the same time is not limited, and the limited buyer is let in again after waiting. |
| Redis stopped | Redis is killed. A buyer places ten orders in a row without a `429`, follows an order to `HELD`, and the category list still answers. After Redis starts again, a new buyer's burst gets `429`. |
| Room rush | Forty buyers join a room opened at 5 per second, poll as told, order with their token and pay. Admission follows join order and no tick admits more than 5 (read from the tick stored in each token, because a buyer's poll can lag the admission by seconds). A buyer who never joined, or who uses another buyer's token or none, gets `403`, the gateway counts those refusals, and the consistency and notification checks pass. |
| Room, Redis killed | Thirty buyers wait in a room at 2 per second. Redis is killed with SIGKILL: queue calls, joins and an order with a good token answer `503` with `Retry-After`. After the restart the room is still open with its rate, every buyer that was in line more than 2 seconds before the kill is still in line (admitted ones with the same token), waiting buyers keep their relative order behind the admitted ones, admission resumes and everyone orders and pays. Writes from the last 2 seconds before the kill may be missing, which the test allows and counts; anything older missing fails it. |
| Room sold out | Ten tickets, sixty buyers in a room at 2 per second. After the last ticket is held, every buyer still waiting is told `SOLD_OUT` within the sold-out check interval plus Inventory's cache lifetime plus the tick, the longest poll interval and 3 seconds (all but the 3 seconds are read from the services' `application.yml`); buyers told so never ordered, and the ten tickets end `CONFIRMED`. |
| Room lottery | Twenty buyers join before `opensAt` and wait in the lobby; five join after the draw. The line and the admitted buyers, read in one script, hold each early buyer exactly once, in an order that is not the order of arrival, with the five late ones behind in their own order. Admission follows the drawn places and no late buyer is let in before an early one. The commitment seen in the lobby is the SHA-256 of the revealed seed, and redoing the shuffle with `LotteryDraw` gives the listed and admitted order. |
| Room adaptive rate | Orders are placed steadily while an adaptive room has a 1 ms target: its rate halves down to `minRate`. With a 30 second target it climbs again. |
| Kill Notification | Five orders are settled and notified, then Notification is killed and ten more are confirmed or declined. Nothing is recorded while it is down; after it starts, every order has exactly its notification. |
| Transfer | A bought ticket is sent with a claim code. One person claims it, and the code is then spent. |
| Resale | A price above the face value is refused. Two buyers reserve one listing at once; one gets it, pays and owns the ticket, and the seller is paid once, after the move. |
| Resale, bank outage | The bank takes the money and is then down until the reservation runs out. With the ticket still on sale the purchase ends `COMPLETED`; with the seller having taken it back it ends `REFUNDED` and nobody is paid out. |

Buyer traffic in every scenario goes through the gateway; a client that gets `429` waits `Retry-After` and sends the same request with the same key. Admin calls, the fake bank's admin endpoints and the kill commands go to the services directly. The end of every scenario also checks Notification: an order that ended `CONFIRMED`, `PAYMENT_FAILED`, `REFUNDED` or `EXPIRED` has exactly one notification row of that kind in `notification_db`, and an order that ended `SOLD_OUT` or `FAILED` has none. A `REFUNDED` order may also have an `EXPIRED` row, because a payment that succeeded after the hold ran out goes `EXPIRED`, then `REFUND_PENDING`, then `REFUNDED`, while one that was being confirmed when the hold ran out skips `EXPIRED`.

Every scenario also checks the tickets: a confirmed order has one per unit and no other order has any, each ticket's owner is the one its history ends with, and it is on sale exactly when it says `LISTED`. A `COMPLETED` resale purchase has one charge and one payout made after the ticket moved; any other has no payout and no money kept.

The commands are under [Run it](#tests-and-load-tests). The e2e override shortens resale reservations to 30 seconds, holds to 30 seconds so expiry can be observed and opens the service ports the tests use for admin calls and kill commands. CI runs these scenarios on every push to main and the smoke and API tests on every pull request; [TESTING.md](TESTING.md) has the full map of test levels and CI jobs.

#### Payment scenarios

End-to-end scenarios against the compose stack. After each one, every order is compared with the bank's own records: a `CONFIRMED` order must be charged, a `REFUNDED` order must be refunded, and any other order must have no money held.

| Scenario | Result |
| --- | --- |
| Paid | `CONFIRMED`, tickets sold, one charge. |
| Declined | `PAYMENT_FAILED`, tickets back before the hold runs out. |
| Bank takes the money without answering | The retry with the same key finds the charge; `CONFIRMED`. |
| Bank down until the deadline | `EXPIRED`, no charge at the bank. |
| Payment succeeds after the hold expired | `REFUNDED`. |
| Eight pay requests at once | One charge. |
| Payment killed with SIGKILL during 40 payments | Half the charges take 5 seconds at the bank, and Payment is killed once the bank has recorded at least 10. Every order settles as `CONFIRMED`, `REFUNDED` or `EXPIRED`, and the bank holds money only for the confirmed ones. |

#### With two of every service

`ScaleTest` runs against the [scale stack](#two-of-every-service-behind-a-load-balancer). Buyers come in through `lb`; where a test has to know which instance did something it reads that instance's own metrics. Each scenario ends with the same consistency checks as above. **All of them passed in GitHub Actions on 2026-12-25** (job "End-to-end scenarios at scale", run 51743249077: 10 tests, 0 failures, 0 skipped).

| Scenario | What it shows |
| --- | --- |
| Two sweepers | Holds run out with two Inventory instances: every one is expired once, both sweepers expire some, and nothing is sold twice. |
| Order killed | One Order instance is killed during 300 orders. The other takes over all partitions, every buyer has exactly one order, and orders placed afterwards are paid. |
| Room, two gateways | No admission tick lets in more than the room's rate, and the two gateways together admit every buyer once. |
| Adaptive rate, two gateways | The rate changes at most once per interval. |
| Stream across instances | A stream held on gateway 1 is told `CONFIRMED` for an order whose events Order 2 processes, sooner than the gateway would have read the order again. |
| Two notification consumers | Both send some, and each outcome is sent once. |
| Gateway killed | With one gateway gone the other still answers, and no order is doubled. |
| Stock gate | With two Order instances the reconciliation runs once per interval. |
| Reserved seats | With two Inventory instances no seat is sold twice. |
| Resale through either instance | Reserved on one Order instance and paid on the other: the seller is paid once and the ticket has one owner. |

#### API tests

The `e2e-tests` module also holds API tests written with REST Assured and JUnit 5, in the package `io.github.felixsimbolon.rebut.e2e.api`. They call the gateway, Inventory's admin port and the demo service as a client would, one request at a time, and check the status code and body of each answer. Every class is tagged `system`, and the two that guard the purchase are also tagged `smoke`.

| Class | Covers |
| --- | --- |
| `SmokeHealthTest` (smoke) | Actuator health of the gateway and identity (management ports), Inventory, Order, Payment, Notification and the fake bank. |
| `SmokeIdentityFlowTest` (smoke) | Log in through the gateway and place an order with the token. |
| `IdentityApiTest` | Sign up, wrong password, refresh rotation and reuse, log out, expired and forged tokens, a client's `X-Buyer-Id` being ignored, internal paths being unrouted, key rotation and revocation. |
| `SmokeCriticalFlowTest` (smoke) | Create an event and a category, place an order through the gateway, wait for `HELD`, pay with `tok_ok`, wait for `CONFIRMED`. |
| `OrderFlowTest` | Place, read, list, pay, cancel, pay by payment code, event and category reads. |
| `OrderValidationTest` | Quantity 0, negative, the maximum (read from `order.max-tickets-per-order`) and one above it, missing or malformed fields, unknown category, missing key, wrong content type. |
| `OrderAccessTest` | No token (`401` at the gateway), another buyer's order (`404`, the same as an unknown one), unknown order, event and payment code. |
| `OrderStateTest` | Cancel a confirmed order, pay a cancelled or expired one, pay twice, cancel twice. |
| `InventoryAdminApiTest` | Event dates and size limits at the boundary, category totals and prices, conflicts and unknown ids. |
| `DemoApiTest` | Sign up and login rules, CSRF, admin routes without login and as a plain user, the store as two different accounts. Skipped with a message when the demo service is not running. |
| `TicketApiTest` | The ticket and resale routes need a token and listings do not; the price cap; a listed ticket cannot also be sent; the reserve key; other buyers' tickets and purchases are not there. |

```sh
# smoke only
./mvnw -B -Pe2e -pl e2e-tests -am verify -Dgroups=smoke
# every API test (the expiry case waits for a 30 second hold)
./mvnw -B -Pe2e -pl e2e-tests -am verify -Dgroups=system
```

Start the stack with `--profile demo` as well to run the demo cases: `docker compose -f docker-compose.yml -f docker-compose.e2e.yml --profile demo up --build --wait`. Without `-Dgroups` the whole e2e suite runs as before, API tests included.

The tests aim at the local compose ports by default. To aim the whole e2e module at another host, set a system property or an environment variable (the property wins): `rebut.gatewayUrl` or `REBUT_GATEWAY_URL` (default `http://localhost:8080`), `rebut.gatewayManagementUrl` or `REBUT_GATEWAY_MANAGEMENT_URL` (9081), `rebut.inventoryUrl` or `REBUT_INVENTORY_URL` (8081), `rebut.orderUrl`, `rebut.paymentUrl`, `rebut.notificationUrl`, `rebut.bankUrl` (8082, 8083, 8084, 8090) `rebut.identityManagementUrl` or `REBUT_IDENTITY_MANAGEMENT_URL` (9086), and `rebut.demoUrl` or `REBUT_DEMO_URL` (8085). The ticket limit can be set with `rebut.maxTicketsPerOrder`, and the demo admin login with `rebut.demoAdminUsername` and `rebut.demoAdminPassword` (default `admin` and `admin-local-pw`).

Nothing here needs WireMock. The only third parties are the bank and the mailbox, and both are sandboxes that run in the compose stack. The API tests pay through the fake bank; they do not read the mailbox: the fake bank (cards `tok_ok`, `tok_decline`, `tok_slow`, `tok_no_reply`) and Mailpit.

Each test uses a new buyer id, because the gateway's write limit is five requests per buyer and then one every five seconds; it signs a token for that id with the [test key](#identity). Identity counts failed logins per address, so the wrong password cases are few on purpose, and a lock-out test is left out because it would block the logins of every test after it.

## Measured results

A Gatling simulation runs a ticket rush against the compose stack: 5 buyers per ticket arrive over 10 seconds, each asks for 1 to 4 tickets, polls once a second, and pays at once if the tickets are held. Afterwards the three promises are checked against both databases and the bank's records. The runs below were made before the gateway checked tokens (see [Identity](#identity)), so none of the numbers includes that work; what it costs has not been measured.

| Buyers : tickets | Requests | Failed | Place order p50 / p95 | Buyer's wait for "held" or "sold out" p50 / p95 |
| --- | --- | --- | --- | --- |
| 700 : 140, run 1 | 10,797 | 0% | 5.2 s / 13.3 s | 24.4 s / 28.5 s |
| 700 : 140, run 2 | 4,689 | 0% | 0.91 s / 3.3 s | 2.6 s / 4.7 s |
| 700 : 140, run 3 | 5,970 | 0% | 0.40 s / 1.4 s | 2.1 s / 3.6 s |
| 1000 : 200, run 1 | 7,925 | 0% | 0.59 s / 2.4 s | 2.3 s / 3.7 s |
| 1000 : 200, run 2 | 15,019 | 0% | 1.0 s / 3.2 s | 6.1 s / 9.3 s |
| 700 : 140 through the gateway with 10 bots, run 1 (swapped, not a result) | 1,136 | 53% | 7.0 s / 12.9 s | 9.6 s / 16.1 s |
| 700 : 140 through the gateway with 10 bots, run 2 (swapped, not a result) | 1,336 | 31% | 10.0 s / 16.7 s | 14.0 s / 18.3 s |
| 700 : 140 through the gateway with 10 bots, after the fixes, run 3 (swapped, not a result) | 1,947 | 3.75% | 7.7 s / 15.6 s | 13.7 s / 18.8 s |
| 700 : 140 through the gateway with 10 bots, after the fixes, run 4 (swapped, not a result) | 2,375 | 0.59% | 3.9 s / 8.2 s | 13.1 s / 21.3 s |

How it was measured: all runs on 2026-11-16 on a Windows laptop (4 threads), with every service, the databases, Kafka and the load generator in one Docker VM of about 4.8 GB, in one sitting on the same containers, one run after the other. Settings: 512 MB per service except Order at 768 MB, connection pools of 10, tickets held for 2 minutes. The three runs at 700 : 140 are all listed and do not agree: run 1 was slower than runs 2 and 3 by a factor of 4 to 9.5 in place order p95 (13.3 s against 3.3 s and 1.4 s) with no swapping, and why was not found. A third run at 1000 : 200 swapped 24,867 pages after Order's heap had grown to nearly its maximum (551 of 557 MiB) and the container hit its 768 MB limit 677 times, so it is not a result (its order to "held" or "sold out" p50 was 20.7 s); the other runs are clean (under 1% failed, under 1,000 pages swapped, promise check passed). At Order's earlier 512 MB limit two of three repeats at 700 : 140 swapped. See `load-tests/RESULTS.md`; the numbers for the old 512 MB limit are kept there as history.

Through the gateway (2026-11-17, the stack with the gateway, Redis and Notification added, 10 bots sending `POST /orders` in a loop for 15 seconds from the start of the rush): both runs at 700 : 140 swapped (6,231 and 29,876 pages) and are not results. The gateway container hit its own 384 MB limit 245 and 1,018 times while no other container hit its limit, 53% and 31% of requests failed (mostly the gateway's 5 second read timeout, and in the second run Gatling failing to connect to the gateway), and the gateway let 795 and 821 requests through without a limit decision because Redis commands timed out. No normal buyer got a 429 and the bots got none and one, so the limit's effect on bots under load was not measured. The promise check and the notification check passed in both runs: 62 and 69 notifications sent, 62 and 69 expected. A third run was not made, because the second swapped as well.

Through the gateway, after the fixes (later on 2026-11-17: gateway container 512 MB, a Redis timeout of 500 ms and limiting skipped only after 3 failed calls in a row, a 30 second read timeout, bodies cut off by a timeout answered 504 instead of 500, actuator off the public port; same bots): two runs at 700 : 140, and neither is a result. The first swapped 1,333 pages and failed 3.75% of requests (73 gateway 503s whose cause was not found); the second swapped 20,318 pages, the gateway container hit its 512 MB limit 959 times (the other four containers 0), and 0.59% of requests failed. Two runs in a row swapped, so a third was not made. The gateway let 34 of 1,947 and 91 of 2,375 requests through without a limit decision (about 1.7% and 3.8%, against about 70% before), and its log never showed limiting being switched off. The bots sent only 59 and 69 requests because the gateway answered them slowly, so they got 0 and 4 429s; no normal buyer got a 429. A 200 : 40 warm-up with the same bots on the same stack, run just before them and not a result either, shows the limit working while the gateway was fast: the bots sent 282 requests and 212 got a 429. The gateway answered no request with a 500 in these runs (264 and 102 before). The promise check and the notification check passed: 74 and 71 notifications sent, 74 and 71 expected. Through the gateway the order to "held" or "sold out" p50 was 13.7 s and 13.1 s, and place order p50 was 7.7 s and 3.9 s, against 0.4 to 5.2 s place order p50 in the three direct runs at the same size; the runs are not like for like (three more containers, bots, swapping), and the direct runs differed from each other by a factor of 4 to 9.5 on their own.

With and without the waiting room (2026-11-17, six runs at 700 : 140 with 10 bots, alternating, order-service and gateway recreated and warmed up with a 200 : 40 run before each; the room admits 40 buyers per second, the highest arrival rate at which Order's pool stayed unqueued in the earlier runs without a room):

| Run | Room | Place order p50 / p95 | Arrival to final outcome p50 / p95 | Order pending connections (max) | Buyer requests failed | Swapped pages |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | no | 7.8 s / 15.3 s | 20.9 s / 31.0 s | 284 | 5.13% | 20,926 |
| 2 | yes | 4.5 s / 7.1 s | 6.4 s / 14.8 s | 0 | 4.23% | 347 |
| 3 | no | 7.5 s / 14.9 s | 25.7 s / 30.4 s | 364 | 1.16% | 28,151 |
| 4 | yes | 4.8 s / 8.9 s | 18.1 s / 25.2 s | 0 | 0.19% | 1 |
| 5 | no | 8.1 s / 13.3 s | 21.9 s / 33.9 s | 291 | 0.44% | 28,650 |
| 6 | yes | 4.6 s / 8.0 s | 9.0 s / 18.5 s | 7 | 1.31% | 0 |

Only run 4 is clean: the runs without the room swapped (the gateway container hit its 512 MB limit 567 to 939 times) and runs 2 and 6 failed more than 1% of the buyers' requests, mostly with 503s from the room failing closed when a Redis call took over 500 ms. With the room Order never queued, and no bot got an order in any run (0 of 85, 73 and 76 bot requests; without the room the bots got 33, 63 and 43 orders and held tickets nobody paid for). About 430 to 440 of the 700 buyers were told sold out in the queue instead of by Order, which is most of the shorter total time and also means the runs cannot separate the effect of the rate from the effect of the early sold-out answer. The tickets went to the first quarter of the buyers by arrival or join (94% to 100% of the tickets in all six runs, with or without the room), because they are gone within the first 2 seconds of the ramp, so these runs do not show a fairness difference; what the room guarantees (admission in join order, never above the rate) is shown by the e2e tests. The room's admitter also issued 124 to 203 more tokens than buyers who saw one (some of those went to buyers whose poll failed), probably mostly to buyers already told sold out; see `load-tests/RESULTS.md`, "Waiting room". After those runs the room was changed in three ways, none re-measured yet: a buyer told sold out leaves the queue (so no token is issued to them), the room has its own Redis timeout of 2 s instead of sharing 500 ms, and Order and the gateway now get 60% of their container for the heap instead of 75% (`MAX_RAM_PERCENTAGE` in `docker-compose.yml`, the other services keep 75%). A later round is to measure them.

Pattern A against Pattern B (2026-11-23, six runs at 700 : 140 with 10 bots and no waiting room, alternating, order-service and gateway recreated and warmed up before each; B is the Redis counter in front of Order, see [Pattern B](#pattern-b-a-redis-counter-in-front)):

| Run | Pattern | Place order p50 / p95 | Arrival to final outcome p50 / p95 | Orders in Order's database | Order pending connections (max) | Buyer requests failed | Swapped pages |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A1 | A | 9.5 s / 20.8 s | 25.5 s / 29.7 s | 735 | 99 | 0.46% | 4,360 |
| B1 | B | 8.3 s / 16.9 s | 12.3 s / 26.3 s | 262 | 59 | 0% | 1,014 |
| A2 | A | 7.3 s / 13.9 s | 21.0 s / 32.6 s | 747 | 323 | 0.11% | 3,719 |
| B2 | B | 5.2 s / 10.6 s | 6.9 s / 16.1 s | 220 | 126 | 0% | 828 |
| A3 | A | 5.4 s / 12.3 s | 19.1 s / 24.0 s | 765 | 40 | 0.14% | 5,075 |
| B3 | B | 4.8 s / 7.3 s | 5.6 s / 13.5 s | 168 | 14 | 2.25% | 0 |

Only B2 is clean. Every A run swapped and the gateway hit its memory limit in all three (199, 92 and 401 times), no B run hit it; the place order and arrival columns also fall over the sitting in both patterns, so a pair is not a controlled comparison. A kill of Redis and a kill of Order in B runs left all three promises intact and failed 3.30% and 7.22% of the buyers' requests; there is no A kill run to compare with.

The waiting room again on the current settings (2026-11-23, off and on alternating, stopped after four of six runs): without the room off1 had 5,369 swapped pages and 322 pending connections at Order, and off2 collapsed (26% of requests failed, no order confirmed, promises intact); the one finished run with the room (on1) had Order's pool at 0 pending, 251 orders in the database against 737, 18 swapped pages, 1.56% of the buyers' requests failed (all gateway 504s), 260 tokens issued and 260 read, and no bot order; the second room run never got an answer from the gateway. None of the four is clean, and the causes of the collapse and the hang were not found. Tables and what was and was not checked are in [`load-tests/RESULTS.md`](load-tests/RESULTS.md).

Killing Payment, Inventory and Order in turn during a 700 : 140 rush, with payments in flight at that moment, left all three promises intact each time: every order ended confirmed, payment failed or sold out (two orders ended expired in the Order run), and the bank held money only for the confirmed ones. All three of these runs swapped more than 1,000 pages, so they show the promises holding, not clean timings.

The full tables, the method, the four gateway runs and what changed between them, an experiment with G1 garbage collection, the earlier runs at Order's 512 MB limit, and what limited the run are in [`load-tests/RESULTS.md`](load-tests/RESULTS.md). The commands to repeat a run are under [Run it](#tests-and-load-tests).

## Live demo

The demo service serves the pages below with one top nav, and a page talks only to the demo service, never to the gateway or Inventory itself:

| Page | Path | What it is |
| --- | --- | --- |
| Buy tickets | `/` | The store. A list of events, an event's categories with name, price and available count, for a category of [numbered seats](#numbered-seats) a seat map to pick from (or "best available", side by side unless unticked), a quantity (up to `demo.max-tickets-per-order`) and an optional email (filled in from the account when it has one, still editable), then the waiting room when the event has one, the order, the hold countdown, the payment step and the follow to the final status, as in the Buy it yourself panel below. Browsing needs no account; buying and My orders need a login. The payment step shows the order's 16-digit payment code (grouped 4-4-4-4, with a copy button), the amount, the deadline and a link to Rebut Pay, and still offers paying right there with a test card. My orders lists the account's orders, from any device, with their status, the payment code and a Cancel button while an order is `HELD`. Rush events from the load test show up here too. |
| My tickets | `/#tickets` | One card per ticket of the account. Send one with a claim link (the page shows the code once), claim one with a link or a typed code, put one up for resale at no more than the cap shown, or cancel either. An event page lists what others are selling, and buying one reserves it and is paid with a test card like an order. Needs a login. |
| Manage events | `/admin.html` | Create, rename and delete events; for each event create, rename and delete categories, counted or with numbered seats (rows, seats per row, section) and change a category's price or total; turn the event's waiting room on or off with an admit rate, optionally with the time the sale opens (which starts the [lottery](#the-lottery)) and an adaptive rate; see available, held and sold per category from Inventory's summary. A refusal from Inventory (409) is shown in the words it sent. Only an admin account can use it: the page says so to anyone else, and the demo service answers 401 without a login and 403 for a normal account. |
| Rebut Pay | `/pay.html` | A simulated bank, labelled as one. Type or paste a payment code (or open `/pay.html?code=...`), see the event, category, quantity, amount and deadline, pick a test card and pay. It needs no login, like paying a bank virtual account: whoever holds the code can pay it. An expired, cancelled or already paid code is shown in plain words (the 410 messages from Order), an unknown one as "No payment with this code". |
| Log in, Sign up | `/login.html`, `/signup.html` | Username and password, see [Accounts](#accounts). The header shows the logged-in username with a Log out button, or Log in and Sign up links. |
| Load test | `/rush.html` | The rush page described in the rest of this section. It stays open to everyone, as before, and keeps its own per-tab buyer. |

The demo service reaches Inventory's admin endpoints and the gateway's management port on the compose network (`/api/admin/...`), and the gateway's public and buyer endpoints: `/api/store/...` for the store, as the logged-in account, `/api/buy/...` for the load test page's Buy it yourself panel, as the browser tab, and `/api/pay/{code}` for Rebut Pay, as nobody in particular. Opening any of the pages with `?fixture` runs it on a simulation in the browser, with no backend: `fixture-store.js` answers the store and the admin page (its state lives in the tab's `sessionStorage`, so an event made on the admin page shows in the store of the same tab) and `fixture.js` answers the load test page, Start rush and Stop rush included. The fixture also simulates tickets, transfer and resale, with one offer from a made-up seller on one event. Each page says on it that the data is simulated. In a simulated visit the accounts are the browser's own (kept in `localStorage`, passwords only as a SHA-256 digest, the login in the tab's `sessionStorage`), the fixture admin is `admin` with the password `admin-local-pw` (the login page says so), orders get payment codes, Rebut Pay pays them, and `?fixture&hold=8` shortens the hold to 8 seconds so an expired code can be seen without waiting two minutes. In a simulated visit Rebut Pay opens in the same tab, because the simulated orders live in that tab. The top nav keeps `?fixture` on its links. For static hosting such as Vercel, serve the folder `demo/src/main/resources/static` and open `/?fixture` for the store, `/admin.html?fixture` and `/rush.html?fixture`; the pages without `?fixture` need the demo service behind them.

**View with simulated data.** The three pages, `/`, `/admin.html` and `/rush.html`, are on Vercel at https://rebut-demo.vercel.app. It is simulated data made up by the browser, not a running system: no Rebut service, Docker container or database is behind it. A request without `?fixture` is redirected to the same page with it. Vercel serves a copy of `demo/src/main/resources/static` that was deployed separately, so a later change to the files here reaches it only when it is deployed again. To run the real stack on a public server instead, see [deploy/gcp/README.md](deploy/gcp/README.md).

### Accounts

The store has accounts so that an order belongs to a person and not to a browser tab. They are deliberately simple: a username and a password, no Google or other outside login. The accounts, the passwords and the limits on guessing are in [Identity](#identity); the demo is the backend of its own pages (a BFF) and a client of it.

- **Sign up and log in.** `POST /api/signup` and `POST /api/login` pass to identity, with the browser's address, and log the person in. `POST /api/logout` ends the session, `GET /api/me` says who is logged in (`{"authenticated": false}` when nobody is, with status 200, so a page that is not logged in gets no error in its console). When identity does not answer, signing up and logging in answer 502.
- **The session.** A session cookie, `REBUT_SESSION`, `HttpOnly` and `SameSite=Lax`, lasting 12 hours. Every request that changes something needs the CSRF token: the demo sends it as the cookie `XSRF-TOKEN`, which the page's script can read, and the page sends it back in the `X-XSRF-TOKEN` header, which a page on another site cannot do. This covers the load test page's own POSTs (start and stop a rush, kill and start a service) too, so those pages send the header as well. The cookies are not marked `Secure`, because the demo is served over plain HTTP on localhost.
- **Orders follow the account.** For a logged-in person the demo calls the gateway with that account's access token, so My orders shows the same orders on any device. A browser tab without an account can still look at events. The load test page's panel keeps its per-tab buyer, `you-<tab id>`, with a token for simulated buyers.
- **The admin.** Manage events needs the role `ADMIN`. `docker-compose.yml` sets `admin` / `admin-local-pw` on identity as a documented local default; set `DEMO_ADMIN_USERNAME` and `DEMO_ADMIN_PASSWORD` before the first start to choose others.
- **Tested how.** Unit and MockMvc tests in the demo module cover what is passed to and from identity, the tokens staying out of every response, refreshing, log out, the CSRF token, `/api/me` and the 401 and 403 rules; one Testcontainers test starts the whole demo context (it needs Docker, so it runs in CI and is skipped on a machine without it). The account rules are tested in the identity module. The pages did not change and were clicked through in `?fixture` mode earlier; `DemoApiTest` ran against the demo with identity on the compose stack in GitHub Actions on 2026-12-25 (job "Smoke and API system tests", run 51743249077): 47 tests, 0 failures, 0 skipped.

[A recording of one demo run](docs/demo.webm) (webm, 37 seconds: the Stadium tab filling, `order-service` killed and started, the three promises passing). It is a recording of a demo run, not a measurement, and the minutes spent waiting for Order to come back are cut to a few sampled frames.

A browser page that runs a ticket rush through the real gateway and shows it as it happens: tickets going from available to held to sold, buyers waiting in the room, bots being refused, and a service killed in the middle of the rush while the three promises are checked again and again.

Start it with the command under [Run it](#start-the-live-demo) and open http://localhost:8085/rush.html. Without `--profile demo` nothing changes: the demo service is not started.

> **Warning: the demo container mounts the Docker socket**, so it can start and kill containers and control the Docker host. Never expose its port or run the profile on a shared machine. The full warning is under [Run it](#start-the-live-demo).

**The numbers on the page are a demo, not measurements.** The sizes are small, the buyers run in one process on the same machine as the services, and every run differs. Measured results are in [Measured results](#measured-results) and `load-tests/RESULTS.md`; nothing on the page should be quoted as one.

What the page shows:

| Panel | What it shows |
| --- | --- |
| Rush | Buyers, tickets, bots, waiting room on or off and its admit rate, numbered seats on or off (each stand then has 20 seats to a row and its buyers ask for the best available), Start and Stop. One rush at a time. Each rush creates a new event with four stands and splits the tickets between them. The form refuses sizes over the limits in `demo/src/main/resources/application.yml` (`demo.limits`): 5000 buyers, 2000 tickets, 100 bots, an admit rate of 500 per second and a ramp of 120 seconds. They are settings that keep a click from swamping the machine, and sizes near them were not tried (only the defaults were, see below). |
| Buy it yourself | A visitor buys tickets like in a normal ticket app, next to the simulated buyers and bots: pick a stand and a quantity (up to `demo.max-tickets-per-order`, which must match `order.max-tickets-per-order`), join the waiting room if the event has one and watch the place and the estimated wait, order with the admission token and a fresh idempotency key, count down the hold, pay (always with `tok_ok`, the card the fake bank approves, because the panel is there to follow an order through the rush, not to try bank failures; the store and Rebut Pay still offer all four test cards; no real money moves) and follow the order to its final status with a plain explanation. An optional email field says the confirmation goes to the Mailpit inbox at http://localhost:8025 and nowhere else; the page checks its shape before the visitor joins the queue. A 429 is shown with its `Retry-After`. The page talks only to the demo service (`/api/buy/...`), which sends each browser tab's calls to the gateway under its own buyer id (`you-` plus an id kept in `sessionStorage`), with a token for that id. The pay button is disabled while a payment is being sent, and the demo refuses a second pay for the same order before it reaches the gateway (Order also never charges an order twice). It needs an event, so it says to start a rush first when there is none; a finished rush's event still sells what is left. |
| Tickets, Stands tab | One tile per ticket, per stand, read from Inventory's own database through `GET /admin/events/{eventId}/summary` (not the cache the gateway serves). Available is an outline, held is dashed with a fill, sold is solid, so colour is not the only cue. In a rush with numbered seats each tile is one seat in its own state, the front row first. The Stands tab stays as the view for browsers without WebGL. |
| Tickets, Stadium tab | The same counts drawn as a concert venue: a stage at one end and one curved stand per category, with one seat for each ticket. The first seats of a stand are the sold ones, then the held ones, then the available ones, so the seats show counts and not which buyer has which seat; with numbered seats each seat is drawn in its own state instead, in the order of the seat map. Held and sold differ in brightness as well as colour. Click a stand, or use the list under the view, to see the stage from that stand; Back to overview returns. Dragging turns the overview. Without WebGL it says so and points to the Stands tab, and it draws nothing while its tab is hidden. |
| Buyers and orders | Buyers by step, and the rush's orders by status as the buyers last saw them. |
| Waiting room | Rate, waiting, let in, sold out, from the gateway's management endpoint. |
| Gateway | The answers the page's buyers and bots got to `POST /orders`, bots apart, and the gateway's own counters for the rush. The same snapshot has `latency`: for each of the two groups, how many orders were timed and the median, 95th percentile and slowest answer time in milliseconds. A time runs from the demo sending `POST /orders` to the answer, or to the failure or timeout, so it is what the demo's own buyers saw through the gateway on this machine, not a benchmark. The 50th and 95th are rounded to within about 5% (the slowest is exact), the numbers start again with each rush, and the visitor's own orders are not counted. |
| Services | Docker's state of each service, whether it answers, a few of its own counters, and Kill (SIGKILL) and Start buttons. |
| Recent events | Rush started, room opened, service killed or started, sold out, promises that changed, errors. The page no longer has a panel for the three promises; the demo service still checks them, and a change shows up here. |

The Stadium tab uses Three.js 0.187.0, copied into `demo/src/main/resources/static/vendor/three/0.187.0/` with its licence and loaded through an import map, so the page needs no CDN and no build step. The page loads it only when the Stadium tab is first opened. Opening `rush.html` with `?fixture` runs a simulated rush in `fixture.js` from the form's values instead of the stream, to work on the page without the stack; the numbers in it are not real.

Every page uses Bricolage Grotesque for headings and Instrument Sans for text, copied as latin woff2 files with their OFL licences into `demo/src/main/resources/static/vendor/fonts/`, so the fonts need no CDN either. On a desktop window the load test page is one screen: the controls and five live numbers on top, then a timeline of sold and held tickets with accepted orders per second, the buyers by step and the orders by status, the gateway's answers per sender with the latency and the waiting room, the services, and the tickets per stand. A panel with more than fits scrolls inside itself. Buy it yourself and the recent events are under that screen, as two tabs of one panel. Red on the page marks failures only: a buyer who left because the tickets ran out and a bot turned away by the waiting room are grey. All of it is drawn in the browser from the snapshots the page received, so a page opened in the middle of a rush starts its timeline there.

**Buy it yourself: unit-tested, and run against the real stack on 2026-11-28 for a paid order, a declined one and the email (see [What is proven](#what-is-proven-and-what-is-not-yet)).** The visitor's orders are real orders in the rush's event, so the three promises check them like any other. They are counted apart from the simulated buyers and bots (orders by status, confirmed tickets, and a "You" row in the Gateway panel), so the buyers' numbers stay about the buyers. A visitor order placed after the rush has ended starts the hold clock of promise 2 from that order, because its tickets are held for a full hold time from then. The visitor's tickets are drawn in a teal, round tile in the Stands tab and in a teal seat in the Stadium tab, as the last of the sold or held ones of the stand, because Inventory only counts tickets there; with numbered seats they are drawn on the visitor's own seats. With `?fixture` the panel simulates the queue, the order and the payment in `fixture.js`; the page-level notice says the data is simulated and no backend is running, and the email field is disabled with a note that no email is sent there. The page follows an order until its final status; for a paid order that is `EXPIRED` it keeps checking for the refund up to the demo service's own limit (the hold time, the margin and two minutes, sent to the page as `followSeconds` in `/api/config`), then says plainly that it stopped following and what the order was at that point. The demo module has no browser tests: the proxy, the visitor order tracking and the promise interaction have unit tests, the page was clicked through in `?fixture` mode in headless Chrome, and on 2026-11-28 a script drove the real panel once in headless Chromium (email, stand, approved card, `CONFIRMED`) without console errors. The waiting room path of the panel and the slow card cases have not been run.

A source that does not answer, such as a service you just killed, shows as unavailable in its own panel; the rest of the page keeps going. The demo calls the gateway (port 8080, and the management port 9081 for the room and metrics), Inventory's admin API, the fake bank's `/admin/charges` and each service's `/actuator/prometheus`, all on the compose network, and never reads a database. Nothing needs the observability profile. The buyers follow the load test's simulation: join the queue if there is a room, order with the token, wait for held or sold out, pay with a mix of `tok_ok`, `tok_decline`, `tok_slow` and `tok_no_reply`, and bots post orders without a token for 20 seconds.

**Why the form starts at 200 buyers and 60 tickets, with the room on at 20 per second and 5 bots.** It was chosen by trying on 2026-11-18, on the Windows laptop of "Measured results" with the Docker VM at about 5 GB, and not by measuring. The check was the one `load-tests/run.sh` uses: pages the Docker VM swapped out during a rush (`pswpout` in `/proc/vmstat`). At this size a rush with nothing killed swapped none, and two rushes in a row with `order-service` killed after 8 seconds swapped 915 and 952 pages, under the 1,000 that "Measured results" calls clean. Larger sizes swapped more with a service killed, with `inventory-service` killed unless noted: 300 buyers and 100 tickets swapped 935 and 2,220 pages in two runs (and none in an earlier run with `order-service` killed), 200 and 100 swapped 8,081 in the first run after Docker was restarted, 400 and 250 swapped 4,028, and 300 and 150 swapped 11,751, so those are not offered as defaults. The numbers moved from run to run and with what had run before, so treat the size as a starting point; on another machine it may swap. The form accepts up to the limits in `demo.limits`, which are well above anything tried here.

Tickets are held for 10 minutes unless `HOLD_DURATION` is set, so with bots and no room the second promise can stay PENDING that long. Inventory and the demo both read `HOLD_DURATION`; the command for a quicker demo is under [Run it](#start-the-live-demo).

Kill and Start on Redis work: the waiting room answers again after Redis starts. A compose command that recreates Redis while the gateway is running is different, because the gateway keeps the old address and the room answers 503 until `docker compose restart gateway`; this showed up twice while preparing the demo.

## Layout

| Module | Purpose |
| --- | --- |
| `contracts` | Records for the messages services send each other. No logic. |
| `messaging` | Outbox, inbox, dead letter handling and the carrying of a trace across a message, shared by the services. Mechanism only, no business rules. |
| `inventory-service` | Ticket counts and numbered seats per category, holds, and the sweeper. |
| `identity-service` | Accounts, signed access tokens and their keys, refresh tokens. |
| `order-service` | Accepts purchase requests and coordinates each purchase; holds the tickets, their transfers, listings and resale purchases. |
| `payment-service` | Charges, refunds and pays sellers through the fake bank. |
| `notification-service` | Takes notification jobs from RabbitMQ, records each order outcome once, logs it and, when the order has an address, sends the confirmation email to Mailpit. |
| `e2e-tests` | Tests against the running compose stack through the gateway, including killing services and Redis. Run with `-Pe2e`. |
| `load-tests` | Gatling ticket rush through the gateway, with an optional group of bots and an optional waiting room, and `run.sh`, which runs it, checks the three promises and the notifications and writes a per-buyer CSV, and `report.sh`, which prints a run's numbers. Never runs in a normal build. |
| `fake-bank` | Stands in for the payment provider. Runs as its own process so the connection to it can fail. It keeps its records in memory and is treated as never crashing. |
| `demo` | A browser page that runs a ticket rush through the gateway, shows it live, can kill and start services through the Docker socket, and re-checks the three promises. Only under the `demo` compose profile. See "Live demo". |
| `gateway` | The public entry point. Takes the buyer from a verified token, routes buyer requests to Order, Inventory and Identity, limits each buyer's request rate with buckets in Redis, runs the waiting room for events that have one, and streams queue places and order status changes. |

## Design decisions and tradeoffs

- **One Postgres container, one database and one user per service.** Each service user can connect only to its own database; Postgres refuses the rest. CI checks this.
- **Plain SQL through `JdbcClient`, schema changes through Flyway.** The ticket logic depends on specific SQL statements, and an ORM would hide them.
- **Spring MVC with virtual threads.** Code reads top to bottom, and a request waiting on the database does not hold an OS thread.
- **Messages between services are JSON.** A schema registry with Avro is the option at larger scale; it is not used here to keep the setup small.
- **The category row stores only the remaining count.** Held and sold are summed from the hold table, so confirming a purchase does not touch the row every buyer is competing for.
- **Numbered seats are one row each, and their holds skip the category row.** Buyers then compete per seat and not for one counter; the price is a larger table, a count over seat rows wherever "left" is shown, and the lock ordering and `SKIP LOCKED` described under [Numbered seats](#numbered-seats).
- **The Order service coordinates each purchase** (orchestration). After a crash, one table shows which step every order is on.
- **Outbox with a polling job, not change data capture.** Debezium reading the Postgres log is the option at larger scale; polling is enough here and has no extra moving parts.
- **Kafka for what happened, RabbitMQ for jobs to do.** Kafka carries the purchase flow between services. RabbitMQ holds jobs: Payment's "try again after a pause" and Notification's "tell the buyer".
- **Tickets and resale live in Order.** Moving a ticket and asking for the seller's payout are then one local transaction. A service of its own for tickets would need another saga step between the two.
- **One payment attempt per order.** A declined order is finished and the buyer places a new one. Several attempts per order would need a key per attempt and make every timeout case track several charges.
- **One public port, the gateway.** Buyers get a limit per buyer and the services have no host port; the admin API is not routed. With two of every service nginx holds the port and passes everything to the two gateways.
- **nginx between the instances, not client-side load balancing.** One configuration file covers every internal call and needs no discovery service. It is a single point of failure that a real deployment would double.
- **The gateway verifies tokens itself.** Identity is not called per request, so an order does not depend on it being up; the price is that an access token works until it expires, even after a log out. See [Identity](#identity).
- **The rate limit fails open.** When Redis cannot answer, requests go through unlimited. Nothing that keeps the three promises depends on the limit, and refusing everyone would stop sales. The cost, and the counts from the first version, are in [Gateway and rate limit](#gateway-and-rate-limit).
- **The waiting room fails closed, unlike the rate limit.** When Redis cannot answer, the queue calls and orders for a category with a room get a 503 with `Retry-After`. The room exists to stop the flood and keep the order fair, and neither works if everyone is let through during an outage; the three promises hold either way. Events without a room are not affected. The cost is that selling for a roomed event pauses while Redis is away. See [Waiting room](#waiting-room).
- **Redis keeps what the room needs and may drop the rest.** AOF with `appendfsync everysec` and `volatile-lru` under a 64 MB cap: keys with a TTL can be evicted, room settings, the category map and queues cannot, and a restart loses at most about a second. What happens when memory fills is in [Waiting room](#waiting-room).
- **A Redis counter in front of the order row is optional, and the database still decides.** With `order.stock-gate.enabled` (off by default) Order turns away buyers whose tickets are surely gone before it writes anything, to spare its connection pool. It adds Redis calls, a column, a job and a new 409 answer; in three load runs it kept 452 to 539 of 700 buyers out of Order's tables, but the three runs without it all swapped, so how much of the difference is the gate is not settled. See [Pattern B](#pattern-b-a-redis-counter-in-front).
- **Tracing with Spring Boot's own OpenTelemetry support, and the trace id stored in the outbox row.** No Java agent. The relay sends rows later and on another thread, so without the stored `traceparent` every outbox would end a trace. Export to Tempo is off unless `docker-compose.tracing.yml` is used, and what it costs has not been measured; see "Tracing".
- **Deadlines use the application's clock, not the database's.** Tests can move time forward instead of waiting. This assumes every copy of the service has its clock synchronized (NTP).

## License

MIT
