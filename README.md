# Rebut

A backend for selling concert tickets when thousands of buyers try to buy a limited number at the same moment. There is no frontend; everything is used through the API.

The system is meant to keep three promises, each proven by a test:

1. It never sells more tickets than exist.
2. Tickets that were set aside but not paid for always go back on sale, even after a crash.
3. A buyer is never charged without ending up with either tickets or a refund.

## Status

Stage 5: a buyer can place an order, pay for it through a fake bank, and ends up with confirmed tickets, a failed payment with the tickets released, or a refund. All three promises are implemented and tested end to end, including with services killed in the middle, and checked again after ticket rushes of 700 and 1,000 buyers and with a service killed during a 700 buyer rush. Metrics, a dashboard and a load test are in place; see "Measured results". There is no gateway or rate limiting yet.

## Placing an order

```sh
curl -i -X POST localhost:8082/orders \
  -H 'X-Buyer-Id: alice' -H 'Idempotency-Key: 7f1c...' -H 'Content-Type: application/json' \
  -d '{"categoryId":"<id>","quantity":2}'
# 202 Accepted, Location: /orders/<orderId>

curl localhost:8082/orders/<orderId> -H 'X-Buyer-Id: alice'
# {"orderId":"...","status":"HELD","holdExpiresAt":"...", ...}
```

The first answer comes at once and the buyer's app asks again until the order is settled. Order statuses so far: `PENDING`, `HELD`, `SOLD_OUT`, `FAILED` (unknown category), `EXPIRED`. Sending the same `Idempotency-Key` again with the same body returns the same order; with a different body it is refused with 422.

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

### Tests that prove it

The `e2e-tests` module drives the running compose stack and checks both databases afterwards. After every scenario it waits until no order is `PENDING` (none stuck), checks `available + held + sold = total` on every poll, and once all holds have expired checks that every ticket is back and every order matches its hold.

| Scenario | What happens |
| --- | --- |
| Rush | 150 buyers released at once against 50 tickets. |
| Repeat | The same request sent twice gives one order and one hold. |
| Unknown category | The order ends `FAILED` with no hold. |
| Expiry | A held order becomes `EXPIRED` and its tickets come back. |
| Kill Inventory | 300 buyers; Inventory is killed with SIGKILL after one second and started again. |
| Kill Order | 300 buyers; Order is killed and started again while clients keep retrying with the same key. Every request ends up as exactly one order. |

```sh
docker compose -f docker-compose.yml -f docker-compose.e2e.yml up --build --wait
./mvnw -B -Pe2e -pl e2e-tests -am verify
```

The e2e override shortens holds to 30 seconds so expiry can be observed. CI runs the suite on every push.

## Paying

```sh
curl -i -X POST localhost:8082/orders/<orderId>/pay   -H 'X-Buyer-Id: alice' -H 'Content-Type: application/json'   -d '{"paymentMethod":"tok_ok"}'
# 202 Accepted; poll GET /orders/<orderId> until CONFIRMED
```

The fake bank decides the outcome from the payment method, like test cards at a real provider: `tok_ok` succeeds, `tok_decline` is declined, `tok_slow` succeeds after 5 seconds (longer than the 2 second timeout), and `tok_no_reply` takes the money and never answers. Paying again for the same order returns the same answer and never charges twice.

| Order status | Meaning |
| --- | --- |
| `PAYING` | Payment is calling the bank. |
| `PAYMENT_CHECKING` | The bank did not answer and Payment keeps asking it what happened. |
| `CONFIRMING` | The bank took the money and Inventory is asked to confirm the tickets. |
| `CONFIRMED` | The tickets belong to the buyer. |
| `PAYMENT_FAILED` | Declined or bank unavailable. No money moved and the tickets were released. |
| `REFUND_PENDING`, `REFUNDED` | Money was taken but the tickets could not be given. |

When an order reaches `CONFIRMED`, `PAYMENT_FAILED`, `REFUNDED` or `EXPIRED`, Order adds a notification job to its outbox in the same transaction, and Notification logs one line per order and outcome even if the job arrives twice.

### How a buyer is never charged without tickets or a refund

**One charge per order.** Payment has one row per order and sends the order id to the bank as the idempotency key, so a repeated message or a retry cannot charge twice.

**No charge starts after the deadline.** Payment refuses a charge whose hold has already run out, before calling the bank.

**No guessing when the bank is silent.** A charge that times out is marked unknown and a job asks the bank what happened: after 1 second, 5 seconds, then every 30 seconds. The delays are RabbitMQ queues with a time limit that hand the job back to the work queue. After an hour without an answer the job goes to a dead letter queue for a person to look at.

**Money that arrives late is refunded.** Every successful payment, however late, makes Order ask Inventory to confirm. Inventory is the referee: if the hold was already released or expired it answers "too late" and Order asks Payment for a refund. Refunds are retried the same way until the bank confirms them.

**A crash in the middle is found.** Payment records "charging" before calling the bank and the result after. A row left in "charging" by a crash is picked up by a periodic check and resolved by asking the bank.

**The bank call is protected.** 2 second timeout, two retries with the same key, and a circuit breaker. Only a call the breaker refused before anything was sent counts as "no money moved".

Known limit: a charge request delayed in the network could, in theory, reach a real bank after the bank answered "never received" to a lookup. Real providers handle this with a validity window on the idempotency key; the fake bank on the same host does not reproduce it.

### Tests that prove it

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

## Inventory

Tickets are sold by category (for example CAT 1), not by seat. Each category has a total and a remaining count.

| Operation | What it does |
| --- | --- |
| hold | Sets tickets aside for an order until a deadline, or records that not enough were left. |
| confirm | Turns held tickets into sold ones. |
| release | Gives held tickets back on request, for example after a declined payment. |
| sweeper | Runs every second by default and gives back held tickets whose deadline has passed. |

Order asks for holds, confirms and releases through Kafka. The admin API creates events and categories, each category with a price in whole rupiah:

```sh
curl -X POST localhost:8081/admin/events -H 'Content-Type: application/json' -d '{"name":"Concert"}'
curl -X POST localhost:8081/admin/events/{eventId}/categories -H 'Content-Type: application/json' -d '{"name":"CAT 1","total":100,"price":150000}'
curl localhost:8081/events/{eventId}/categories
```

The category list is served from a short-lived Redis cache, so the remaining count shown to buyers may be a few seconds old; buying never reads it and always checks the database.

### How it keeps the promises

**Never more tickets than exist.** Taking tickets is one statement: `UPDATE ticket_category SET available = available - 2 WHERE id = ? AND available >= 2`. Postgres lets one buyer at a time change the row, and the second buyer's condition is checked against the first buyer's result. A database rule, `CHECK (available BETWEEN 0 AND total)`, refuses any change that would go below zero or above the total.

**Unpaid tickets always come back.** Every hold has a deadline. The sweeper looks for overdue holds in the table each run, so if the service was down, the first run after it starts finds everything that expired in the meantime. It picks rows with `FOR UPDATE SKIP LOCKED`, so several copies of the service can sweep at the same time without taking the same hold.

**Confirm and expire cannot both win.** Both only act on a hold whose status is still `HELD`. Whichever changes the status first wins, and the other sees the new status and backs off. The status decides, not the clock: a payment that started before the deadline can still confirm until the sweeper gets there.

**A repeated request gets the same answer.** There is one hold row per order, enforced by a unique constraint. Running out of tickets is stored too, as a `REJECTED` hold, so a duplicate request that arrives after tickets came back cannot change "sold out" into "held".

### Tests that prove it

All run against a real Postgres through Testcontainers.

| Promise | Test |
| --- | --- |
| Never more tickets than exist | 1,000 buyers released at the same moment against 100 tickets. |
| Available + held + sold always equals the total | 2,000 holds, confirms, releases, sweeps and clock jumps run at once, while a checker keeps reading the three counts in one statement. |
| Confirm and expire at the same instant: exactly one wins | 500 confirms race four sweepers on overdue holds. Each order ends confirmed or expired, matching the answer its caller got. |
| Unpaid holds come back, including after a restart | The application is started, makes holds, and is stopped before sweeping. A second start against the same database gives every ticket back. |

To check the tests can fail, each safeguard was removed once by hand: without `available >= quantity`, without `status = 'HELD'` on confirm, and without the sweeper's row lock. Each removal made a test fail.

## Run it

Requirements: Docker with Compose. Java is only needed to build or run outside Docker; the Maven Wrapper downloads Maven itself.

```sh
docker compose up --build --wait
```

The first build downloads every Maven dependency and takes several minutes. Later builds reuse the cache.

| Service | Host port | Health |
| --- | --- | --- |
| inventory-service | 8081 | http://localhost:8081/actuator/health |
| order-service | 8082 | http://localhost:8082/actuator/health |
| payment-service | 8083 | http://localhost:8083/actuator/health |
| fake-bank | 8090 | http://localhost:8090/actuator/health |
| Postgres | 5432 | |
| Kafka | 9092 | |
| RabbitMQ | 5672, management UI on 15672 | |

To work on one service from the IDE, start only the infrastructure and run that service's main class. Its defaults point at `localhost`.

```sh
docker compose up -d postgres kafka
```

Stop everything and delete the database volume:

```sh
docker compose down -v
```

## Metrics and dashboards

Each service serves Prometheus metrics at `/actuator/prometheus`, tagged with `application`. A separate compose profile adds Prometheus and Grafana; without the profile nothing changes.

```sh
docker compose --profile observability up --build --wait
```

| What | URL |
| --- | --- |
| Grafana, dashboard "Rebut" | http://localhost:3000 |
| Prometheus | http://localhost:9090 |

Grafana lets anyone in as admin, so use this profile on a local machine only. Prometheus scrapes the four services every 5 seconds. Stop it all with `docker compose --profile observability down -v`.

The dashboard has rows for HTTP, Messaging, Inventory, Payment and Runtime. HTTP, JVM, Hikari and Kafka client metrics come from Spring Boot. The metrics below are ours:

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

## Measured results

A Gatling simulation runs a ticket rush against the compose stack: 5 buyers per ticket arrive over 10 seconds, each asks for 1 to 4 tickets, polls once a second, and pays at once if the tickets are held. Afterwards the three promises are checked against both databases and the bank's records.

| Buyers : tickets | Requests | Failed | Place order p50 / p95 | Buyer's wait for "held" or "sold out" p50 / p95 |
| --- | --- | --- | --- | --- |
| 700 : 140, run 1 | 10,797 | 0% | 5.2 s / 13.3 s | 24.4 s / 28.5 s |
| 700 : 140, run 2 | 4,689 | 0% | 0.91 s / 3.3 s | 2.6 s / 4.7 s |
| 700 : 140, run 3 | 5,970 | 0% | 0.40 s / 1.4 s | 2.1 s / 3.6 s |
| 1000 : 200, run 1 | 7,925 | 0% | 0.59 s / 2.4 s | 2.3 s / 3.7 s |
| 1000 : 200, run 2 | 15,019 | 0% | 1.0 s / 3.2 s | 6.1 s / 9.3 s |

How it was measured: all runs on 2026-11-16 on a Windows laptop (4 threads), with every service, the databases, Kafka and the load generator in one Docker VM of about 4.8 GB, in one sitting on the same containers, one run after the other. Settings: 512 MB per service except Order at 768 MB, connection pools of 10, tickets held for 2 minutes. The three runs at 700 : 140 are all listed and do not agree: run 1 was slower than runs 2 and 3 by a factor of 4 to 9.5 in place order p95 (13.3 s against 3.3 s and 1.4 s) with no swapping, and why was not found. A third run at 1000 : 200 swapped 24,867 pages after Order's heap had grown to nearly its maximum (551 of 557 MiB) and the container hit its 768 MB limit 677 times, so it is not a result (its order to "held" or "sold out" p50 was 20.7 s); the other runs are clean (under 1% failed, under 1,000 pages swapped, promise check passed). At Order's earlier 512 MB limit two of three repeats at 700 : 140 swapped. See `load-tests/RESULTS.md`; the numbers for the old 512 MB limit are kept there as history.

Killing Payment, Inventory and Order in turn during a 700 : 140 rush, with payments in flight at that moment, left all three promises intact each time: every order ended confirmed, payment failed or sold out (two orders ended expired in the Order run), and the bank held money only for the confirmed ones. All three of these runs swapped more than 1,000 pages, so they show the promises holding, not clean timings.

The full tables, the method, an experiment with G1 garbage collection, the earlier runs at Order's 512 MB limit, and what limited the run are in [`load-tests/RESULTS.md`](load-tests/RESULTS.md). To repeat a run:

```sh
docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait
load-tests/run.sh 700 140 10                    # buyers, tickets, ramp seconds
load-tests/run.sh 700 140 10 payment-service    # kill a service during the rush
```

## Tests

```sh
./mvnw verify
```

Tests that need Postgres or Kafka start their own containers through Testcontainers, so Docker has to be running. The end-to-end tests are skipped here; see "Tests that prove it" above.

## Layout

| Module | Purpose |
| --- | --- |
| `contracts` | Records for the messages services send each other. No logic. |
| `messaging` | Outbox, inbox and dead letter handling shared by the services. Mechanism only, no business rules. |
| `inventory-service` | Ticket counts per category, holds, and the sweeper. |
| `order-service` | Accepts purchase requests and coordinates each purchase. |
| `payment-service` | Charges and refunds through the fake bank. |
| `notification-service` | Takes notification jobs from RabbitMQ and records and logs each order outcome once. |
| `e2e-tests` | Tests against the running compose stack, including killing services. Run with `-Pe2e`. |
| `load-tests` | Gatling ticket rush and `run.sh`, which runs it and then checks the three promises. Never runs in a normal build. |
| `fake-bank` | Stands in for the payment provider. Runs as its own process so the connection to it can fail. It keeps its records in memory and is treated as never crashing. |
| `gateway` | The public entry point. Routes buyer requests to Order and Inventory and limits each buyer's request rate. |

## Decisions so far

- **One Postgres container, one database and one user per service.** Each service user can connect only to its own database; Postgres refuses the rest. CI checks this.
- **Plain SQL through `JdbcClient`, schema changes through Flyway.** The ticket logic depends on specific SQL statements, and an ORM would hide them.
- **Spring MVC with virtual threads.** Code reads top to bottom, and a request waiting on the database does not hold an OS thread.
- **Messages between services are JSON.** A schema registry with Avro is the option at larger scale; it is not used here to keep the setup small.
- **The category row stores only the remaining count.** Held and sold are summed from the hold table, so confirming a purchase does not touch the row every buyer is competing for.
- **The Order service coordinates each purchase** (orchestration). After a crash, one table shows which step every order is on.
- **Outbox with a polling job, not change data capture.** Debezium reading the Postgres log is the option at larger scale; polling is enough here and has no extra moving parts.
- **Kafka for what happened, RabbitMQ for jobs to do.** Kafka carries the purchase flow between services. RabbitMQ holds jobs: Payment's "try again after a pause" and Notification's "tell the buyer".
- **One payment attempt per order.** A declined order is finished and the buyer places a new one. Several attempts per order would need a key per attempt and make every timeout case track several charges.
- **Deadlines use the application's clock, not the database's.** Tests can move time forward instead of waiting. This assumes every copy of the service has its clock synchronized (NTP).

## License

MIT
