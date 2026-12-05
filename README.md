# Offer Publishing Platform

A small, complete system for authoring marketing offers, getting them approved by a second person, and publishing them to Salesforce Marketing Cloud without losing or duplicating anything along the way.

I built it to show patterns I used on a bank's marketing and offer management platform: versioned content, approvals bound to exactly what was reviewed, maker-checker controls, a transactional outbox, and an idempotent relay with retries and dead-lettering. The code here is new and contains nothing proprietary. All brands, products, segments and people in the sample data are fictional, and Marketing Cloud is replaced by a local mock for development.

| Part | Stack |
| --- | --- |
| `services/offer-service` | Java 17, Spring Boot 3.5, Spring JDBC, PostgreSQL (H2 in PostgreSQL mode for tests) |
| `services/sync-worker` | Go, standard library only; includes `mock-mc`, a mock Marketing Cloud API |
| `web` | Angular 22 (standalone components, strict TypeScript, reactive forms, RxJS) |
| Root | Docker Compose, multi-stage Dockerfiles, Bash scripts, GitHub Actions |

## The problem

A marketing team creates an offer, for example "15% off the annual fee for customers in Ontario and Quebec over 18". Before it reaches customers:

- someone other than the author has to approve it,
- what goes out must be exactly what was approved, not a later edit,
- the offer has to land in the marketing platform even if that platform is slow or briefly down,
- a retry must never send the same campaign twice,
- and when delivery finally fails, people need to see it instead of assuming the offer is live.

Writing to the database and calling the marketing API in the same request does not meet these goals: one can succeed while the other fails, and blind retries create duplicates. The design below handles each of these cases explicitly.

## Architecture

```
  Browser
     |
     v
+-----------------+   /api/*    +----------------------------+        +--------------------------+
| web             |------------>| offer-service              |  JDBC  | PostgreSQL               |
| Angular + nginx |             | Spring Boot 3.5, Java 17   |------->| offers, offer_versions,  |
+-----------------+             |                            |        | approvals, outbox        |
                                | one transaction:           |        +--------------------------+
                                |   offer state + outbox row |
                                +----------------------------+
                                     ^   GET  /internal/outbox?limit=N
                                     |   POST /internal/outbox/{id}/ack
                                     |   POST /internal/outbox/{id}/fail
                                +----------------------------+
                                | sync-worker (Go)           |
                                | polls, retries, dedupes    |
                                +----------------------------+
                                     |  OAuth2 client credentials
                                     |  upsert data extension row
                                     |  fire journey entry event
                                     v
                                +----------------------------+
                                | Marketing Cloud REST API   |
                                | (mock-mc for local runs)   |
                                +----------------------------+
```

The relay uses HTTP polling of the outbox to keep the local setup light: no message broker is needed to run the whole flow on a laptop. The same outbox table can feed a Kafka producer instead, either through change data capture or a relay that publishes each row to a topic keyed by offer id, without changing how offer-service writes events.

## The publish sequence, step by step

1. **Create.** The maker (`X-User: alice.analyst`) posts an offer. offer-service validates it, stores version 1 as an immutable row, computes the SHA-256 of its canonical JSON and sets the status to `DRAFT`.
2. **Submit.** The maker submits it: `DRAFT -> PENDING_APPROVAL`.
3. **Approve.** A checker (`X-User: bob.approver`) approves. The service refuses with 403 if the checker made the current version. The approval row records the offer id, the version and the content hash: `PENDING_APPROVAL -> APPROVED`.
4. **Publish.** `POST /api/v1/offers/{id}/publish` with `If-Match: "1"`:
   - no or wrong `If-Match` returns 412, so a stale browser tab cannot publish a version nobody looked at;
   - an offer that is not `APPROVED`, or whose approval does not cover the current version, returns 409;
   - the hash of the stored content is recomputed and compared with the approved hash; a mismatch returns 409;
   - otherwise one database transaction moves the offer to `PUBLISHING` and inserts an outbox row (`offer.published`, payload JSON, idempotency key `offerId:version`). The response is 202 Accepted.
5. **Relay.** sync-worker polls `GET /internal/outbox?limit=10` and handles events oldest first.
6. **Deduplicate.** If the event's idempotency key is already in the worker's processed-key store, the worker only acknowledges it again.
7. **Deliver.** The worker gets an access token (cached until shortly before expiry), upserts the offer row into a data extension keyed by offer id and version, and fires the journey entry event.
8. **Retry or fail.** Server errors, throttling, timeouts and network errors are retried with exponential backoff and full jitter, up to `MAX_ATTEMPTS`. A 401 refreshes the token once. A 4xx response or an unreadable payload is permanent. When the worker gives up it calls `/fail` with the running attempt count; at the limit (or for a permanent failure) offer-service dead-letters the event and marks the offer `SYNC_FAILED`.
9. **Confirm.** On success the worker writes the key to its store (temp file plus atomic rename) and calls `/ack`. offer-service marks the event `SENT` and the offer `LIVE`, recording which version is live.
10. **Show.** The offer page polls until the status leaves `PUBLISHING`, so people see `LIVE` or `SYNC_FAILED` rather than a silent gap.

## Design decisions

**Versioned offers.** Every edit inserts a new immutable version and moves the offer back to `DRAFT`. The offer row only points at the current version and remembers which version is live in Marketing Cloud, so a live offer can be revised and reviewed while the old version keeps running. Saving content identical to the current version is a no-op and keeps its approval.

**Approval bound to version and hash.** An approval names a version and the SHA-256 of that version's canonical JSON (content plus audience, keys sorted, no whitespace, decimals normalized so `10`, `10.0` and `10.00` hash the same, set-like lists sorted). An edit creates a new version, so the old approval no longer applies. The hash check at publish time also catches content that changed without going through the API.

**Maker-checker.** The approver must not be the person who made the version being approved. The web app greys out the button, but the rule is enforced by the service and returns 403.

**Optimistic concurrency.** Publishing requires `If-Match` with the version; edits accept it. Every state change is a compare-and-set update on version and status, so two people publishing at once produce one 202 and one 409.

**Transactional outbox.** The status change and the event row commit or roll back together. There is no window where the offer says `PUBLISHING` without an event, or an event exists for an offer that was never published. A Spring test forces the outbox insert to fail and checks that the status change rolls back with it.

**Idempotent relay.** The idempotency key is `offerId:version`. The database enforces one event per key, the worker never sends a key it has already delivered, the `/ack` and `/fail` endpoints can be repeated safely, and the data extension upsert is keyed so a repeat overwrites rather than duplicates. The worker records the key before acknowledging, so a lost ack leads to a second ack, not a second campaign.

**Backoff with full jitter.** Retry n waits a random time between zero and `min(BACKOFF_MAX, BACKOFF_BASE * 2^(n-1))`, which keeps many workers from retrying in lockstep against a recovering API.

**Dead-lettering.** Attempt counts are cumulative across polls and never decrease, so a restart does not reset the budget. Dead-lettered events leave the queue and the offer shows `SYNC_FAILED`.

**Eventual consistency with visible status.** Publishing returns 202 because delivery happens later. The UI follows the status until it settles.

**Framework-free core.** The state machine, canonical hashing, validation, overlap detection and all use cases live in `domain` and `application` packages with no Spring imports. Persistence and transactions are passed in as interfaces, so the core is tested with plain unit tests and in-memory repositories. The Spring layer maps HTTP to those use cases and SQL to those interfaces.

**Errors and tracing.** Errors are RFC 7807 problem details with a stable `code`, the request id and, for validation, a list of `{field, message}` that the web app maps onto form controls. The browser sends an `X-Request-Id` on every call; offer-service puts it in the logging context (JSON logs, Elastic Common Schema), echoes it in responses and stores it on outbox rows, and the worker logs it with each delivery.

## Failure modes handled

| Situation | What happens |
| --- | --- |
| Approver is the author of the version | 403, offer stays `PENDING_APPROVAL` |
| Offer edited after approval | New version in `DRAFT`; publishing the old version gives 412, the new one 409 until approved |
| Stored content changed without the API | Hash differs from the approved hash, publish returns 409 |
| Publish from a stale tab | `If-Match` mismatch, 412 |
| Two publishes at the same time | Compare-and-set lets one through, the other gets 409 |
| Edit attempted while publishing | 409, the in-flight event settles first |
| Outbox insert fails | Whole publish transaction rolls back, nothing is half-published |
| Marketing Cloud returns 5xx, 429 or times out | Retries with jittered backoff |
| Access token expires or is revoked | Renewed before expiry; a 401 triggers one refresh and retry |
| Marketing Cloud rejects the request (4xx) | Reported as permanent, dead-lettered without retries |
| Retries exhausted | Event dead-lettered, offer `SYNC_FAILED` and visible in the UI |
| Ack lost, or worker restarts after delivering | Key found in the processed-key store, event acknowledged without resending |
| Worker stopped during a retry wait | Event stays pending and is picked up after restart |
| Two offers for one product overlap in time | Flagged while typing (async validator) and rejected again on save |

Known limits, kept out of scope on purpose:

- The processed-key store is a local JSON file, which suits a single worker. Several replicas would need a shared store and a lease on outbox rows (for example `SELECT ... FOR UPDATE SKIP LOCKED`).
- Delivery is at least once at the journey call: if Marketing Cloud accepts the entry event but the response is lost, a retry repeats it. A production setup would use the platform's own deduplication where available.
- After `SYNC_FAILED` the way forward is a new version and a new approval; there is no endpoint to re-queue a dead-lettered event.
- `X-User` stands in for authentication. In production the user would come from the identity provider's token, and `/internal/*` would require service-to-service authentication.

## Run with Docker

Requirements: Docker with Compose v2, plus `curl` and `jq` for the demo script.

```bash
docker compose up --build        # or: scripts/dev-up.sh  (detached, waits until every container is healthy)
scripts/demo-publish.sh          # in another terminal
```

The demo creates an offer as the maker, shows the self-approval being refused, approves it as the checker, shows publishing without `If-Match` being refused, publishes with it and waits until the offer is `LIVE`.

| URL | What |
| --- | --- |
| http://localhost:8080 | Web app (nginx, proxies `/api` to offer-service) |
| http://localhost:8081/api/v1/offers | Offer API, direct |
| http://localhost:8081/actuator/health | offer-service health |
| http://localhost:8082/metrics | Worker metrics (Prometheus text format) |
| http://localhost:9090/admin/state | What the mock Marketing Cloud received |

To see retries and dead-lettering, make the mock fail before running the demo:

```bash
curl -X POST localhost:9090/admin/fail -d '{"count": 3, "status": 503}'   # retried, then LIVE
curl -X POST localhost:9090/admin/fail -d '{"count": 5, "status": 503}'   # attempts exhausted, SYNC_FAILED
```

Stop with `scripts/dev-down.sh` (add `--volumes` to delete the database and worker state).

Images and containers:

| Service | Image | User | Health check |
| --- | --- | --- | --- |
| offer-service | Maven build stage, `eclipse-temurin:17-jre` runtime | uid 10001 | `GET /actuator/health` |
| sync-worker | Go build stage, `distroless/static` runtime | uid 65532 | `sync-worker healthcheck` (probes `/healthz`) |
| mock-mc | Go build stage, `distroless/static` runtime | uid 65532 | `mock-mc healthcheck` |
| web | Node build stage, `nginx-unprivileged` runtime | uid 101 | `GET /healthz` |
| postgres | `postgres:16-alpine`, named volume `pgdata` | image default | `pg_isready` |

Compose starts services in dependency order using `depends_on` with `condition: service_healthy`. The distroless images have no shell or curl, so the Go binaries probe themselves when run with the `healthcheck` argument.

## Run without Docker

For working on one part at a time:

```bash
docker compose up -d postgres                                   # or any PostgreSQL 16 on port 5433

cd services/offer-service
DB_URL=jdbc:postgresql://localhost:5433/offers PORT=8081 mvn spring-boot:run

cd services/sync-worker
MOCK_MC_CLIENT_ID=local-client MOCK_MC_CLIENT_SECRET=local-secret go run ./cmd/mock-mc
OFFER_SERVICE_URL=http://localhost:8081 MC_CLIENT_ID=local-client MC_CLIENT_SECRET=local-secret \
  LISTEN_ADDR=:8082 go run ./cmd/sync-worker

cd web
npm ci && npm start                                             # http://localhost:4200, proxies /api to :8081
```

## Tests

```bash
scripts/check.sh    # runs every check below for the toolchains installed locally
```

| Component | Command | What is covered |
| --- | --- | --- |
| offer-service | `mvn -B verify` | 73 unit tests for the framework-free code (state machine, canonical JSON and hashing, validation, overlap rules, every use case against in-memory repositories, ETag parsing, request id handling) and 27 Spring Boot tests with MockMvc and H2: publish happy path through ack, 412 without or with a stale `If-Match`, 409 for drafts, edits after approval and tampered content, 403 maker-checker, outbox insert failure rolling back the status change, idempotent ack and fail, dead-lettering, validation problem details, overlap endpoint, request ids, health |
| sync-worker | `go vet ./...`, `gofmt -l .`, `go test -race ./...` | 40 tests using `httptest`: delivery and ack, retry then success, dead-letter after max attempts with cumulative counts, duplicate events not resent (also across a restart), permanent errors not retried, shutdown during backoff, token caching, refresh before expiry and after a 401, backoff bounds, atomic key store, metrics output, configuration, the mock server, health probe |
| web | `npm test -- --watch=false`, `npm run build` | 44 Vitest tests in jsdom (no browser needed): cross-field and async validators including debounce and dropping stale responses, the draft store, the request context interceptor, problem detail mapping, form mapping, polling, and component tests for the builder and detail pages |
| scripts | `shellcheck scripts/*.sh` | All scripts |

GitHub Actions (`.github/workflows/ci.yml`) runs five jobs on every push and pull request: `java`, `go`, `web`, `shellcheck`, and `docker`, which validates the compose file, lints the Dockerfiles with hadolint and builds every image.

## API

| Method and path | Purpose |
| --- | --- |
| `GET /api/v1/products` | Products and their maximum discount |
| `GET /api/v1/offers` | Current version of every offer |
| `POST /api/v1/offers` | Create (201, `ETag`) |
| `GET /api/v1/offers/{id}` | Offer with its current version, approval and allowed actions |
| `PUT /api/v1/offers/{id}` | Save a new version (optional `If-Match`) |
| `POST /api/v1/offers/{id}/submit` | Submit for approval |
| `POST /api/v1/offers/{id}/approve` | Approve the current version (maker-checker) |
| `POST /api/v1/offers/{id}/publish` | Publish; requires `If-Match`, returns 202 |
| `GET /api/v1/offers/overlaps?productCode&startDate&endDate[&excludeOfferId]` | Offers for the same product with overlapping dates |
| `GET /internal/outbox?limit=N` | Pending events, oldest first (relay only) |
| `POST /internal/outbox/{eventId}/ack` | Mark delivered, offer becomes `LIVE` (idempotent) |
| `POST /internal/outbox/{eventId}/fail` | Report a failed delivery: `{reason, attempts, permanent}` (idempotent) |

Mutating `/api` calls require the `X-User` header.

## Worker configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `OFFER_SERVICE_URL` | `http://localhost:8080` | offer-service base URL |
| `MC_AUTH_URL`, `MC_REST_URL` | `http://localhost:9090` | Marketing Cloud auth and REST base URLs |
| `MC_CLIENT_ID`, `MC_CLIENT_SECRET` | required | OAuth2 client credentials |
| `MC_ACCOUNT_ID` | empty | Business unit, sent with the token request when set |
| `MC_DATA_EXTENSION_KEY` | `OFFERS` | External key of the data extension |
| `MC_EVENT_DEFINITION_KEY` | `APIEvent-offer-published` | Journey entry event definition |
| `POLL_INTERVAL` | `2s` | Wait between polls when the outbox is drained |
| `BATCH_SIZE` | `10` | Events per poll |
| `MAX_ATTEMPTS` | `5` | Delivery attempts per poll before reporting failure |
| `BACKOFF_BASE`, `BACKOFF_MAX` | `200ms`, `10s` | Backoff range |
| `HTTP_TIMEOUT` | `10s` | Timeout for each outbound call |
| `STATE_FILE` | `data/processed-keys.json` | Processed idempotency keys |
| `LISTEN_ADDR` | `:8081` | Address for `/healthz` and `/metrics` |
| `LOG_LEVEL` | `info` | `debug`, `info`, `warn` or `error` |

offer-service reads `DB_URL`, `DB_USER`, `DB_PASSWORD`, `PORT` and `OUTBOX_MAX_ATTEMPTS` (default 5).

## Project layout

```
.
├── docker-compose.yml
├── scripts/                     dev-up.sh, dev-down.sh, demo-publish.sh, check.sh
├── services/
│   ├── offer-service/           Spring Boot service
│   │   ├── Dockerfile
│   │   └── src/main/java/dev/vineel/offers/
│   │       ├── domain/          state machine, canonical JSON, hashing, validation, overlap (no Spring)
│   │       ├── application/     use cases and repository interfaces (no Spring)
│   │       ├── persistence/     JdbcClient repositories
│   │       ├── web/             controllers, DTOs, problem details, request id filter
│   │       └── config/          wiring
│   └── sync-worker/             Go module
│       ├── Dockerfile, Dockerfile.mock-mc
│       ├── cmd/sync-worker/     relay entry point
│       ├── cmd/mock-mc/         mock Marketing Cloud entry point
│       └── internal/            worker, outbox client, marketingcloud client, mockmc, retry,
│                                idempotency, metrics, config, healthcheck
├── web/                         Angular app, Dockerfile, nginx.conf
│   └── src/app/
│       ├── core/                API client, models, interceptor, problem details, user switcher
│       └── offers/              builder, detail, list, validators, draft store, polling
└── .github/workflows/ci.yml
```

## License

MIT. See [LICENSE](LICENSE).
