# Testing

What is tested in Rebut, with which tools, how to run each suite, and what is not covered yet. The README explains what each scenario proves; this file is the map.

## Test levels

| Level | Tool | Where | Needs |
| --- | --- | --- | --- |
| Unit | JUnit 5, AssertJ, Mockito | `*/src/test` of every service module (`*UnitTests`, `MaskTests`, `EmailComposerTests` and others) | Java 25 |
| Component | Spring Boot Test, MockMvc, hand-written HTTP stubs (`StubBank`, `StubUpstream`) | the same folders, `@SpringBootTest` and MockMvc classes | Java 25 |
| Integration | Testcontainers with real Postgres, Kafka, RabbitMQ and Redis | the same folders (`ContainersTestConfig`, `KafkaTestBase`, `TestInfrastructure`) | Docker |
| Smoke | REST Assured, JUnit 5 tag `smoke` | `e2e-tests`, package `e2e.api`: `SmokeHealthTest`, `SmokeCriticalFlowTest`, `SmokeIdentityFlowTest` | the compose stack running |
| API system | REST Assured, JUnit 5 tag `system` | `e2e-tests`, package `e2e.api` | the compose stack, with `--profile demo` for `DemoApiTest` |
| End-to-end scenarios | JUnit 5, `java.net.http`, Awaitility, direct database checks | `e2e-tests`, package `e2e` (untagged) | the compose stack (`docker-compose.e2e.yml`) |
| UI | Playwright (Chrome) | `ui-tests/` | Node; Docker only for stack mode |
| Performance | Gatling | `load-tests/` | the compose stack (`docker-compose.load.yml`) |

Third parties: the bank is `fake-bank`, our own sandbox that runs in the compose stack (cards `tok_ok`, `tok_decline`, `tok_slow`, `tok_no_reply`), and email goes to Mailpit in the same stack. No WireMock is used. Inside the service modules, the bank and upstreams are replaced by small hand-written HTTP stubs.

## How to run

Unit, component and integration (Docker must be running for Testcontainers):

```sh
./mvnw verify
```

Smoke, API system tests and end-to-end scenarios need the stack first:

```sh
docker compose -f docker-compose.yml -f docker-compose.e2e.yml --profile demo up --build --wait
./mvnw -B -Pe2e -pl e2e-tests -am verify -Dgroups=smoke
./mvnw -B -Pe2e -pl e2e-tests -am verify -Dgroups=system
./mvnw -B -Pe2e -pl e2e-tests -am verify -DexcludedGroups=smoke,system   # the end-to-end scenarios, about 12 minutes
docker compose --profile demo down -v
```

The event stream tests (see [Updates without polling](README.md#updates-without-polling)):

| Where | What |
| --- | --- |
| `order-service` | `StatusPublisherUnitTests` (no Docker). `OrderWiringTests` (no Docker): the whole application context starts with nothing to connect to, so a settings type that is not registered fails here. `StatusPushTests` (Docker): a committed change is published once, a rolled back one is not, and with Redis paused the change still commits and health stays up. |
| `gateway` | `OrderStreamTests` and `OrderStreamLimitTests` with a stubbed Order and no Redis: first event, another buyer's order, a change found by reading again, the end of the stream, heartbeats, the cap, the lifetime, and a queue stream refused while Redis is away. `OrderStreamPushTests` (Docker): a published message reaches the stream. `QueueStreamTests` (Docker): places, lobby and draw, `ADMITTED`, `SOLD_OUT`, `CLOSED`, and that a held stream keeps the place. The classes in `stream` cover the rules on their own. |
| `demo` | `StreamRelayTests`: bytes pass through as they arrive, and so does a 503 with `Retry-After`. |
| `e2e-tests` | `PushTest`: a queue stream reaches `ADMITTED`, and an order stream reaches `CONFIRMED` sooner than the gateway would have read the order again. |

The fixture mode the Playwright tests run in has no streams, so most specs cover the page's polling. `streams.spec.js` gives the fixture store fake ones and checks that the page follows them without polling the queue, and polls when they are refused. Real streams are only in the Java tests above.

The identity tests:

| Where | What |
| --- | --- |
| `identity-service` | Account rules, the sign up and login limits, access token claims, key encryption, rotation, revocation and publication, refresh rotation and reuse, the HTTP answers. The classes that run the SQL on a real Postgres need Docker. |
| `gateway` | `AuthRoutingTests` and the classes in `auth`: tokens accepted and refused, `X-Buyer-Id` replaced, key fetching and caching, client addresses. They need no Docker. |
| `demo` | Tokens staying in the session and out of every response, refreshing before expiry, the mint batches. `DemoContextTests` needs Docker. |
| `e2e-tests` | `IdentityApiTest` and `SmokeIdentityFlowTest` through the gateway of the running stack. |

These passed in GitHub Actions on 2026-12-25 (run 51743249077): the `identity-service`, `gateway` and `demo` tests, those on Testcontainers included, in the job "Unit, component and integration tests", and the two `e2e-tests` classes in the job "Smoke and API system tests".

The other e2e tests and the load simulations sign their own tokens with a test-only key that only `docker-compose.e2e.yml` and `docker-compose.load.yml` make the gateway trust; see [Identity](README.md#identity).

Base URLs default to the local compose ports. Point them elsewhere with a system property or an environment variable, for example `-Drebut.gatewayUrl=...` or `REBUT_GATEWAY_URL=...`; the full list is in the README under "API tests".

UI tests. The default mode serves the static pages itself and runs them with `?fixture`, so no backend is needed:

```sh
cd ui-tests && npm ci && npx playwright test
```

Stack mode runs the same flows against the real demo service on port 8085 (compose profile `demo`): `UI_MODE=stack npx playwright test`. `BASE_URL`, `ADMIN_USER`, `ADMIN_PASSWORD` and `EVENT_NAME` override the defaults. The seat, stream and ticket tests (10 of the 18) need the simulated data and skip themselves in this mode. CI runs stack mode in its own job, "UI tests (Playwright, real stack)".

Performance. Start `docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait`, then:

| Scenario | Command |
| --- | --- |
| Spike (the ticket rush) | `load-tests/run.sh 700 140 10` |
| Load | `load-tests/run-scenario.sh load` |
| Stress | `load-tests/run-scenario.sh stress` |
| Soak | `load-tests/run-scenario.sh soak` |

Each simulation seeds its own event and categories through Inventory's admin API before it starts, so it never runs against an empty database. Knobs, short modes and what to watch (p95 and p99, throughput, error rate, CPU and memory, the Hikari pool) are in `load-tests/SCENARIOS.md`. The p95, p99 and error-rate thresholds are loose placeholders marked TODO: no targets are decided.

## Two of every service

| Test | Level | What it checks |
| --- | --- | --- |
| `ScaleComposeTests` (gateway) | Unit, no Docker | Reads the compose files and `nginx.conf`: each second instance is the first apart from its names, under every override; no host port twice; `lb` listens where it is called and names real services; `non_idempotent` is absent; the limits file gives back the base limits. It merges the files by its own rules and does not run compose. |
| `LoginLimiterTests`, `SignUpLimiterTests` (identity) | Unit | Two limiters over one log count as one. |
| `JdbcAttemptLogTests` (identity) | Integration | The attempt table on a real Postgres, and parallel sign ups not passing the limit. |
| `BackendMetricsTests` (demo) | Unit | The metrics of two instances are added up, and one that does not answer is left out. |
| `StockReconcilerUnitTests` (order) | Unit | An instance counts only the intervals it reconciled. |
| `ScaleTest` (`e2e-tests`, tag `scale`) | End-to-end | The scenarios in the README's table "With two of every service". |

Run the last one against the scale stack:

```sh
docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.e2e.yml up --build --wait
./mvnw -B -Pe2e -pl e2e-tests -am verify -Dgroups=scale -Drebut.scale=true
docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.e2e.yml down -v
```

Without `-Drebut.scale=true` `ScaleTest` is skipped, so the other e2e commands are unaffected. In GitHub Actions on 2026-12-25 (run 51743249077) `JdbcAttemptLogTests` passed (2 tests, job "Unit, component and integration tests") and `ScaleTest` passed against the scale stack (10 tests, 0 skipped, job "End-to-end scenarios at scale"). `ScaleTest` also passed 10 of 10 in run 51740900281.

What `ScaleTest` does not cover: the expiry of a ticket claim code (it lasts too long for a test), a lost `lb`, Payment with one instance killed, and behaviour under load.

## Waiting room: lottery and adaptive rate

| Test | Level | What it checks |
| --- | --- | --- |
| `LotteryDrawTest` | Unit | The same seed gives the same order, the result is a permutation, a fixed seed and lobby give a pinned order, and the commitment is the SHA-256 of the seed. |
| `AimdTest` | Unit | Up by the step, halve on a slow or failing window, stay within the limits, keep on too few samples. |
| `OrderWindowTest` | Unit | Bucketing, p95, and counts from two instances adding up. |
| `OrderHealthTest` | Unit (store mocked) | Which answers count as failures, nothing written for an empty window, a failed flush dropped. |
| `RoomSettingsTest` | Unit | Defaults and refusals of the management port's settings. |
| `WaitingRoomLotteryTests` (gateway) | Integration | Lobby join, the seed unchanged from opening to draw and hidden before it, the draw giving the order `LotteryDraw` computes, the public record with an entry marked only for a token, the abandon timeout counted from the draw, a bad `opensAt` refused. |
| `WaitingRoomAdaptiveTests` (gateway) | Integration | One step per interval with two gateway instances, and halving down to the minimum when orders fail. |
| `WaitingRoomLotteryTest`, `WaitingRoomAdaptiveTest` (`e2e-tests`) | End-to-end | The two scenarios in the README's end-to-end table. |

The integration and end-to-end rows of this table need Docker. They passed in GitHub Actions on 2026-12-25 (run 51743249077): `WaitingRoomLotteryTests` (3 tests) and `WaitingRoomAdaptiveTests` (2) in the job "Unit, component and integration tests", `WaitingRoomLotteryTest` (1) and `WaitingRoomAdaptiveTest` (1) in the job "End-to-end scenarios (kills, rushes, outages)".

## Reserved seating

| Test | Level | What it checks |
| --- | --- | --- |
| `SeatFieldCompatibilityTests` (contracts) | Unit | Messages without the new seat fields still parse, and a message without seats is written as before. |
| `AdjacentRunsTests` (inventory) | Unit | Runs of neighbouring seats stay within a row, have no gap, and come best first. |
| `SeatRequestTests` (order) | Unit | The seat part of an order request and the form it is stored in for the idempotency check. |
| `SeatHoldTests`, `SeatCatalogApiTests`, `CommandListenerTests` (inventory) | Integration | Overlapping exact picks never deadlock and have one winner per seat, parallel best-available buyers get neighbours, `NO_ADJACENT_SEATS` against `SOLD_OUT`, seats follow confirm, release and expiry, the invariant after a concurrent mix, the layout and seat map API, and the replies to the commands. |
| `SeatOrderTests`, `StockGateOrderTests`, `HttpInventoryStockTests` (order) | Integration and component | Seat labels stored and returned, refusals shown, the stock gate passing numbered seats. |
| `AuthRoutingTests`, `RateLimitTests` (gateway) | Component and integration | The seat map is public and limited by client address. |
| `ReservedSeatingApiTest` (`e2e-tests`) | API system | The seat map, orders naming seats, and requests that contradict themselves. |
| `ReservedSeatingTest` (`e2e-tests`) | End-to-end | The two scenarios in the README's table, with the seat invariant checked on every poll. |
| `ui-tests/tests/seats.spec.js` | UI | Picking seats and buying them, the keyboard, best available, and a 375 px screen, in fixture mode. |

`load-tests/run.sh <buyers> <tickets>` with `RESERVED=1` rushes numbered seats: part of the buyers name seats among the front rows and the rest ask for the best available, and the same promise check runs after it, which for a reserved category includes AVAILABLE + HELD + SOLD = total and one owner per taken seat. The default rush is unchanged.

## Tickets, transfer and resale

| Test | Level | What it checks |
| --- | --- | --- |
| `PurposeCompatibilityTests` (contracts) | Unit | Payment messages without a purpose mean an order, and a resale purpose survives the round trip. |
| `OrderWiringTests`, `PaymentWiringTests`, `NotificationWiringTests`, `InventoryWiringTests` | Component, no Docker | Each application context starts with nothing to connect to. |
| `EventListenerTraceTests` (order) | Component | A payment event of a resale goes to `ResaleFlow`. |
| `ReserveRequestTests` (order) | Component, no Docker | A reserve with no body is accepted whatever content type it names; a body that is not valid is refused. |
| `TransferTests` (order) | Integration | One ticket per unit, none added by a repeated confirmation, only the code's hash stored, two claimers and claim against cancel with one winner, cancel and expiry. |
| `ListingTests` (order) | Integration | The price cap, the public list, cancel, listing against a transfer and against a claim. |
| `ResaleFlowTests` (order) | Integration | The payout only after the ticket moved, repeated events moving and paying once, decline, expiry, late money completing or refunded, two buyers for one listing, the seller not buying. |
| `PayoutTests` (payment) | Integration | One payout however often the command arrives, retries, a lost answer not paid again, the safety net. |
| `PayoutTests` (fake-bank) | Component | One payout per key, also under concurrent requests. |
| `TicketProxyTests`, `AuthSecurityTests`, `StaticPagesTests` (demo), `AuthRoutingTests` (gateway) | Component | What the demo forwards, which calls need a login, the listings being public. |
| `TicketApiTest` (`e2e-tests`) | API system | The routes through the gateway. |
| `ResaleTest` (`e2e-tests`) | End-to-end | The transfer and resale scenarios in the README's table; every scenario's shared check now counts tickets and payouts. |
| `ui-tests/tests/tickets.spec.js` | UI | Sending with a claim link, listing under the cap and buying with another account, a declined card, and a 375 px screen, in fixture mode. |

The integration, API and end-to-end rows of this table need Docker. They passed in GitHub Actions on 2026-12-25 (run 51743249077): `TransferTests` (7 tests), `ListingTests` (4), `ResaleFlowTests` (9) and `PayoutTests` in payment (5) in the job "Unit, component and integration tests", `TicketApiTest` (5) in the job "Smoke and API system tests", and `ResaleTest` (4) in the job "End-to-end scenarios (kills, rushes, outages)".

## CI

`.github/workflows/ci.yml`:

| Job | When | What |
| --- | --- | --- |
| Unit, component and integration tests | every pull request and push to main | `./mvnw -B verify` |
| Smoke and API system tests | every pull request and push to main | starts the stack with the demo profile, checks the database users, runs smoke, then the API system tests only if smoke passed. Any failure fails the pipeline. |
| End-to-end scenarios | push to main and manual runs, not pull requests | the untagged kill, rush and outage scenarios |
| End-to-end scenarios at scale | push to main and manual runs, not pull requests | `ScaleTest` against two of every service |
| UI tests | every pull request and push to main | Playwright in fixture mode |
| UI tests, real stack | push to main and manual runs, not pull requests | starts the stack with the demo profile, then Playwright in stack mode |

`.github/workflows/perf.yml` runs one Gatling scenario on a manual trigger only (`workflow_dispatch`, with the scenario and extra `-D` properties as inputs) and uploads the report. A shared runner's numbers are not measurements to compare.

## Results of the run that added the smoke, API, UI and performance suites (2026-12-02)

This run is older than the identity service: its `OrderAccessTest` and `DemoApiTest` were the versions of that time.

These are the surefire reports of the last full `-Pe2e` run on a laptop, which ran the tagged classes too.

| Suite | Result |
| --- | --- |
| Smoke classes | 8 of 8 passed, against the local compose stack |
| API system classes (tag `system`, smoke included) | 148 of 148 passed: `SmokeHealthTest` 7, `SmokeCriticalFlowTest` 1, `OrderValidationTest` 31, `OrderStateTest` 10, `OrderFlowTest` 13, `OrderAccessTest` 12, `InventoryAdminApiTest` 27, `DemoApiTest` 47 |
| End-to-end scenarios, run once to check nothing broke | all passed except `CrashTest.orderKilledMidRushLosesAndDuplicatesNothing`: a buyer kept getting `503` for 2 minutes after Order was killed (see "Perlu dicek") |
| UI, fixture mode | 8 tests, 24 of 24 passed when repeated 3 times; one earlier failure was fixed in the test helpers (they now wait for the login redirect) |
| UI, stack mode | not run |
| Load, stress, soak | compiled, not run yet. No numbers come from this work. |

## Not covered yet

- Load, stress and soak have never run; the first short run may show problems in the simulations themselves.
- UI stack mode has not passed on a laptop. Four runs on 2026-12-25, on a 4-CPU laptop whose CPU was at 100% with other programs, ended with 1, 4, 1 and 5 tests passed of the 8 that run in this mode. Each failure was an answer that came too late, not a wrong one: a sign up answered 502 after 29.8 seconds because it was the identity service's first request, the rush start was not answered within the test's 10 seconds, and an order was still `PLACING` after 10 seconds while the store's category calls took 8.5 to 8.9 seconds.
- UI stack mode passed in CI on 2026-12-26 (manual run 51946151105, job "UI tests (Playwright, real stack)"): 8 passed, 10 skipped, in 21.2 seconds. Its first two CI runs found three faults that the laptop runs had hidden behind slow answers: the rush page enabled Stop rush before its first snapshot, so the test's click waited for a button the snapshot had just disabled; the admin test waited for an event row that a fresh stack never has; and the test's rush of 20 buyers against 40 tickets left the store tests after it with `SOLD_OUT`.
- No `data-testid` attributes in the pages. The UI tests use roles and labels where they can, and ids or text elsewhere. Where a `data-testid` should go: the My orders card and its status chip (`store.js`, `buildTicket()`), `#o-status`, `#code-value` and `#choose-gate` in `index.html`, `#pay-chip` and `#pay-note` in `pay.html`, `#auth-message` in `login.html` and `signup.html`, `#new-event` and `#event-list` in `admin.html`, and in `rush.html` the inputs `#f-buyers`, `#f-tickets`, `#f-bots`, `#f-room`, the live values `#run-line` and `#h-sold`, and the Buy it yourself `#o-status`, `#pay-go` and `#buy-choose`.
- The login lock-out is not tested through the API, because it would block the logins of every test after it; `identity-service` tests it.
- Mailpit is not read by the API tests; the end-to-end scenarios check notifications in Notification's database instead.

## Perlu dicek

- **Another buyer's order answers `404`**, the same as an unknown id. The tests assert it as intended (it hides whether the order exists), but this is not written down as a rule anywhere.
- **`CrashTest` on a busy machine.** After Order was killed mid-rush, one buyer saw `503` for longer than the test's 2 minutes. The README already notes Order is slow to come back on a laptop. Whether that is the machine or a gap in the retry path was not looked into.
- **`rush.html?fixture` starts a rush by itself** on load, and Start rush stays disabled until it ends. The UI test uses `?fixture&idle` to start one through the form. Whether the auto-start is wanted for the public demo.
- **UI stack mode assumptions:** it picks the first event that has a price, which may have a waiting room, and its 10 second wait for `HELD` may then be too short.
- **Performance targets:** p95, p99 and error-rate thresholds, the expected production rate (so the load and stress levels are guesses), and a pass or fail rule for soak drift are all undecided.
- **Gateway read limit under load:** each simulated user is a new buyer with its own client address, so neither the per-buyer nor the per-address limit should cap the arrival rate; not confirmed by a run.

## Bugs found

- **Manage events: a Create event submit right after the page opens is lost.** `admin.html` shows the create form at once, but `admin.js` sets its `api` only after `await apis()` in `start()`. A submit before that throws on `api.createEvent` and nothing is created, with no message. Found by the UI test on the CI runner, which clicks faster than a laptop. Not fixed here; the UI test waits for the event list, which fills only after the API is loaded. No API test was disabled for a bug.
