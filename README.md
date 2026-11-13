# Rebut

A backend for selling concert tickets when thousands of buyers try to buy a limited number at the same moment. There is no frontend; everything is used through the API.

The system is meant to keep three promises, each proven by a test:

1. It never sells more tickets than exist.
2. Tickets that were set aside but not paid for always go back on sale, even after a crash.
3. A buyer is never charged without ending up with either tickets or a refund.

## Status

Stage 0: the skeleton. The services start, connect to their own database, and report their health. No ticket logic exists yet, so none of the promises above is implemented or tested.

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
| `inventory-service` | Ticket counts per category and the tickets set aside for buyers. |
| `order-service` | Accepts purchase requests and coordinates each purchase. |
| `payment-service` | Charges and refunds through the fake bank. |
| `fake-bank` | Stands in for the payment provider. Runs as its own process so the connection to it can fail. It keeps its records in memory and is treated as never crashing. |

## Decisions so far

- **One Postgres container, one database and one user per service.** Each service user can connect only to its own database; Postgres refuses the rest. CI checks this.
- **Plain SQL through `JdbcClient`, schema changes through Flyway.** The ticket logic depends on specific SQL statements, and an ORM would hide them.
- **Spring MVC with virtual threads.** Code reads top to bottom, and a request waiting on the database does not hold an OS thread.
- **Messages between services are JSON.** A schema registry with Avro is the option at larger scale; it is not used here to keep the setup small.

## License

MIT
