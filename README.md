# Rebut

A backend for selling concert tickets when thousands of buyers try to buy a limited number at the same moment. There is no frontend; everything is used through the API.

The system is meant to keep three promises, each proven by a test:

1. It never sells more tickets than exist.
2. Tickets that were set aside but not paid for always go back on sale, even after a crash.
3. A buyer is never charged without ending up with either tickets or a refund.

## Status

Stage 1: the Inventory service works on its own and keeps promises 1 and 2. Nothing calls it yet except the admin API and the tests; orders and payments come in later stages, so promise 3 is not implemented.

## Inventory

Tickets are sold by category (for example CAT 1), not by seat. Each category has a total and a remaining count.

| Operation | What it does |
| --- | --- |
| hold | Sets tickets aside for an order until a deadline, or records that not enough were left. |
| confirm | Turns held tickets into sold ones. |
| release | Gives held tickets back on request, for example after a declined payment. |
| sweeper | Runs every second by default and gives back held tickets whose deadline has passed. |

Hold, confirm and release are Java methods for now; the Order service will call them through Kafka in stage 2. The admin API creates events and categories:

```sh
curl -X POST localhost:8081/admin/events -H 'Content-Type: application/json' -d '{"name":"Concert"}'
curl -X POST localhost:8081/admin/events/{eventId}/categories -H 'Content-Type: application/json' -d '{"name":"CAT 1","total":100}'
curl localhost:8081/events/{eventId}/categories
```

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

To work on one service from the IDE, start only the infrastructure and run that service's main class. Its defaults point at `localhost`.

```sh
docker compose up -d postgres kafka
```

Stop everything and delete the database volume:

```sh
docker compose down -v
```

## Tests

```sh
./mvnw verify
```

Tests that need Postgres start their own container through Testcontainers, so Docker has to be running.

## Layout

| Module | Purpose |
| --- | --- |
| `contracts` | Records for the messages services send each other. No logic. |
| `inventory-service` | Ticket counts per category, holds, and the sweeper. |
| `order-service` | Accepts purchase requests and coordinates each purchase. |
| `payment-service` | Charges and refunds through the fake bank. |
| `fake-bank` | Stands in for the payment provider. Runs as its own process so the connection to it can fail. It keeps its records in memory and is treated as never crashing. |

## Decisions so far

- **One Postgres container, one database and one user per service.** Each service user can connect only to its own database; Postgres refuses the rest. CI checks this.
- **Plain SQL through `JdbcClient`, schema changes through Flyway.** The ticket logic depends on specific SQL statements, and an ORM would hide them.
- **Spring MVC with virtual threads.** Code reads top to bottom, and a request waiting on the database does not hold an OS thread.
- **Messages between services are JSON.** A schema registry with Avro is the option at larger scale; it is not used here to keep the setup small.
- **The category row stores only the remaining count.** Held and sold are summed from the hold table, so confirming a purchase does not touch the row every buyer is competing for.
- **Deadlines use the application's clock, not the database's.** Tests can move time forward instead of waiting. This assumes every copy of the service has its clock synchronized (NTP).

## License

MIT
