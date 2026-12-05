# Offer Management Platform

An end-to-end offer lifecycle for retail financial products: offers are authored against a multi-product catalog, approved by a second person, published to Salesforce Marketing Cloud, decided across millions of customers under eligibility rules and contact guardrails, delivered as reconciled audiences, and measured through the responses that come back.

It follows the shape of the offer lifecycle I owned at a large bank, where creation, management, validation, decisioning and delivery through Marketing Cloud covered many retail products and around six million customers. The code here is new and contains nothing proprietary. Products, segments and people are fictional, customer data is synthetic, and Marketing Cloud is replaced by a local mock; no real credentials are used anywhere.

| Part | Stack | Responsibility |
| --- | --- | --- |
| `services/offer-service` | Java 17, Spring Boot 3.5, Spring JDBC, PostgreSQL (H2 in PostgreSQL mode for tests) | Product catalog, offers and versions, maker-checker approvals, decision runs, pre-delivery guardrails, response ingestion, transactional outbox |
| `services/decision-engine` | Java 17 and the JDK only: no frameworks, no third-party libraries | Streams a customer snapshot and decides who receives which offer on which channel |
| `services/sync-worker` | Go 1.24, standard library only | Relays outbox events to Marketing Cloud: offer publication and audience delivery with reconciliation; includes `mock-mc` |
| `web` | Angular 22 (standalone components, signals, strict TypeScript, reactive forms) | Offer builder, approvals, decision runs, delivery status |

## Lifecycle

```mermaid
flowchart LR
    subgraph offer [Offer]
        A[Draft] -->|submit| B[Pending approval]
        B -->|approve, second person| C[Approved]
        C -->|publish, If-Match| D[Publishing]
        D -->|sync-worker upserts offer| E[Live]
        D -->|retries exhausted| F[Sync failed]
    end
    subgraph run [Decision run]
        E -->|request run for a send date| G[Requested]
        G -->|decision-engine claims| H[Running]
        H -->|summary and audiences| I{Guardrails}
        I -->|any check fails| J[Blocked]
        I -->|all pass or drift| K[Awaiting approval]
        K -->|approve delivery| L[Delivering]
        K -->|offer changed since decision| M[Rejected]
        L -->|every audience reconciled| N[Delivered]
        L -->|upload or reconciliation fails| O[Failed]
    end
    subgraph feedback [Feedback]
        N -->|journey sends| P[Marketing Cloud]
        P -->|sent, opened, clicked, applied, unsubscribed| Q[Contact history and consent]
        Q -->|read by the next run| G
    end
```

```mermaid
flowchart TB
    browser[Browser] --> web[web: Angular + nginx]
    web -->|/api| os[offer-service]
    os --> pg[(PostgreSQL)]
    engine[decision-engine] -->|claim, manifest, history, result| os
    engine -->|audience files| vol[(decision-data volume)]
    worker[sync-worker] -->|outbox poll, ack, fail| os
    vol -->|read-only| worker
    worker -->|OAuth2, data extension rows, row counts, journey events| mc[Marketing Cloud REST API or mock-mc]
    mc -.->|responses| os
```

## Offers and the product catalog

`GET /api/v1/products` returns 14 products across cards, lending, mortgages, deposits, chequing, registered investing and creditor insurance. Each product carries a terms schema (decimal, integer, choice and boolean fields with ranges, scale and units), cross-field constraints (for example the minimum credit limit must not exceed the maximum), a minimum age, whether provincial age of majority applies, products that exclude a customer, products a customer must already hold, and the phrases its disclaimer must contain (APR for borrowing products, CDIC for deposits).

The builder renders the terms form from that schema and validates every field as you type; offer-service applies the same rules on save and returns field-level problem details that the form maps back onto its controls. Messages are validated per channel: email subject at most 60 characters and an unsubscribe link, SMS at most 160 characters with the STOP keyword, push title at most 40 and body at most 120.

Every edit creates an immutable version. An approval records the version and the SHA-256 of its canonical JSON, the approver must not be the person who made that version, and publishing requires `If-Match` and a matching hash. Publishing writes the status change and an outbox event in one transaction; sync-worker delivers it idempotently with retries and dead-lettering.

## Decisioning

A decision run is requested for a send date and a set of live offers. offer-service binds the run to each offer's approved version and content hash and writes a canonical manifest (offers, eligibility rules, channels, priorities, value scores, caps, control-group sizes, contact policy) whose SHA-256 is stored with the run. decision-engine claims the run under a lease, downloads the manifest and the contact history, decides, writes its files, and reports a summary that echoes the manifest hash; offer-service refuses a summary for any other manifest.

**Input.** A gzip CSV snapshot with 31 columns per customer (age, province, language, tenure, segment, products held, credit score band, income band, KYC status, delinquency, bankruptcy, deceased and do-not-contact flags, consent per channel, last contact date and 7-day and 30-day contact counts per channel, last offer date) and a control file with its as-of date and row count. The contact history from offer-service is overlaid on the snapshot: sends since the snapshot date update the frequency counters, applications add the product to the customer's holdings, and unsubscribes withdraw channel consent regardless of date.

**Stages.** Each customer is taken through every offer in a fixed order and the first failing check is recorded with a reason code. Channel-level checks remove one channel and drop the offer only when no channel is left.

| Stage | Rule | Reason codes |
| --- | --- | --- |
| Hard exclusions | Deceased, do-not-contact, bankruptcy, delinquency, KYC not complete; younger than the product's minimum age or the age of majority in the customer's province (19 in BC, NB, NL, NS, NT, NU and YT) | `DECEASED`, `DO_NOT_CONTACT`, `BANKRUPTCY`, `DELINQUENT`, `KYC_INCOMPLETE`, `UNDER_MINIMUM_AGE` |
| Consent | Express consent per channel, CASL style; unsubscribes from the history override the snapshot | `NO_CONSENT` (per channel, and for the offer when no channel is left) |
| Product holdings | Already holds the product; holds a conflicting product; lacks a required product (a renewal needs a mortgage) | `ALREADY_HOLDS`, `CONFLICTING_PRODUCT`, `MISSING_REQUIRED_PRODUCT` |
| Eligibility | The offer's rules, compiled from a small JSON rule language (`all`, `any`, `not`; comparisons, ranges, sets and product holdings). The summary counts failures per top-level clause | `INELIGIBLE` |
| Contact policy | Cool-off after the last offer; global cap on contacts in 30 days; per channel a minimum gap and 7-day and 30-day caps | `COOL_OFF`, `GLOBAL_CAP_30D`, `CHANNEL_MIN_GAP`, `CHANNEL_CAP_7D`, `CHANNEL_CAP_30D` |
| Control-group holdout | `unsigned(first 8 bytes of SHA-256(campaign salt : customer key)) mod 10000` below the offer's percentage in basis points | `CONTROL_GROUP` |
| Arbitration | Offers ranked by priority, then value score, then offer id; at most one offer per channel, at most `maxOffersPerCustomer` offers, and never past the global 30-day cap | `ARBITRATION_LOST` |
| Audience cap | Per offer, the winners with the lowest rank `mix64(customer hash XOR offer seed)` are kept, ties broken by key | `AUDIENCE_CAP` |

**Outputs.** One CSV per offer and channel holding only the customer key and the personalization fields the manifest asks for (language and province by default), a control-group file, and `summary.json` with the funnel per offer: evaluated, dropped and remaining per stage, counts per reason, failures per eligibility clause, drops per channel, control group and audience, plus file names, row counts and SHA-256s. The summary contains no timings, so the same input always produces the same bytes.

**Streaming and determinism.** A reader thread cuts the snapshot into fixed chunks of 10,000 rows, a pool of threads decides them, and the calling thread writes results strictly in chunk order. At most twice as many chunks as threads are in flight, so memory does not grow with the snapshot. The audience cap is applied without holding audiences in memory: winners are spilled to disk with their rank, a 65,536-bucket histogram of the rank finds the boundary bucket, and only that bucket is sorted. Chunk boundaries do not depend on the thread count and nothing is random, so output files are byte-identical for any number of threads; a test checks this and the benchmark compares hashes across runs.

## Pre-delivery guardrails

offer-service evaluates these when the engine reports, and again for the first four when someone approves delivery.

| Guardrail | Rule | Outcome when it does not hold |
| --- | --- | --- |
| `OFFER_UNCHANGED` | Each offer is still at the version the run was bound to, that version is live, its approval covers the bound hash, and the stored content still hashes to it | Blocked; at approval time the run is `REJECTED` |
| `ACTIVE_WINDOW` | The send date is within each offer's start and end dates | Blocked or rejected |
| `SEND_DATE` | The send date is not in the past | Blocked or rejected |
| `SEED_LIST` | Seed contacts are configured; every delivered audience includes them | Blocked or rejected |
| `MAX_AUDIENCE` | Each offer's audience is within its own cap and the platform ceiling (`MAX_AUDIENCE_PER_OFFER`) | Blocked |
| `AUDIENCE_DRIFT` | Each audience is within `DRIFT_THRESHOLD_PERCENT` of the last delivered audience for the same offer and channel | Needs a second approval: the person who requested the run cannot release it |

## Delivery and reconciliation

Approving delivery queues one outbox event per non-empty audience, with idempotency key `runId:offerId:channel`, the file's SHA-256, the decided row count, the seed keys and the expected total. For each event sync-worker:

1. checks the file's SHA-256 against the decision, so a changed or partial file is never sent;
2. upserts rows into the audience data extension in batches of `AUDIENCE_BATCH_SIZE`, keyed by run, offer, channel and customer, and remembers how far it got so a retry resumes instead of starting over;
3. upserts the seed contacts;
4. counts the rows Marketing Cloud holds for that run, offer and channel; if the count differs from decided plus seeds, the delivery fails permanently and the journey is not started;
5. fires the journey entry event and acknowledges with the accepted row count.

offer-service records accepted against expected rows. The run is `DELIVERED` when every audience is, and `FAILED` as soon as one fails, at which point the run's remaining audiences are cancelled and sync-worker skips any of their events it already fetched. mock-mc can fail any operation (`POST /admin/fail` with `operation` set to `rowset`, `count`, `journey` or `any`) or silently drop rows (`POST /admin/drop-rows`) to exercise these paths.

## Feedback loop

`POST /internal/responses` takes batches of up to 1,000 events (`SENT`, `OPENED`, `CLICKED`, `APPLIED`, `UNSUBSCRIBED`), idempotent by event id. Sends count toward the next run's frequency caps, an application adds the offer's product to the customer's holdings, and an unsubscribe withdraws consent for that channel in every later run. The next run downloads these events with its contact history and the engine overlays them on the snapshot. The delivery view shows response counts per offer and channel.

## Benchmark

`scripts/benchmark-decision-engine.sh 6000000` generates a seeded synthetic snapshot of 6,000,000 customers and decides the eight offers in `services/decision-engine/examples/manifest.json` with one thread and with one thread per CPU, then compares the output hashes. Measured on 2 vCPUs (Intel Xeon @ 2.10GHz), 7.8 GiB RAM, OpenJDK 21.0.13.1 running classes compiled for Java 17, with `-Xmx512m`:

| | 1 thread | 2 threads |
| --- | --- | --- |
| Wall time | 12.55 s | 11.51 s |
| Throughput | 478,002 customers/s | 521,456 customers/s |
| Peak heap (sum of heap pool peaks) | 118 MiB | 165 MiB |
| Peak RSS (`VmHWM`) | 190 MiB | 216 MiB |

Generating the snapshot took 13.6 s and produced a 283 MB gzip file. Each run planned 2,652,417 contacts and held out 742,207 control-group rows, writing 14 audience files, the control file and the summary (155 MB in total). Both runs produced identical files: the SHA-256 over every file's SHA-256 was `3f4d85ae…` for each. The second thread added 9% on this machine. Decompression and splitting into chunks run on one reader thread and output on the calling thread, both sharing the two vCPUs with the deciding threads; I have not measured on a larger machine.

CI runs the same script on 50,000 customers with one and two threads as a smoke test.

## Design decisions and trade-offs

**No frameworks in the engine.** The engine is a batch job that reads one file and writes a few, so it uses only the JDK: its own JSON parser (with a nesting limit), CSV parsing on byte offsets, `java.net.http` to talk to offer-service and `com.sun.net.httpserver` for its health endpoint. The jar starts quickly and every line that touches customer data is in the repository. The cost is code that a library would otherwise provide, covered by its own tests.

**Determinism over raw speed.** Ordered output, hash-based holdout and ranking, and a summary without timings make every run reproducible from its manifest and snapshot. That is what allows a byte-for-byte golden test, an audit to recompute a past decision, and the thread-count check. Writing in input order means a slow chunk holds back the writer; with bounded chunks the stall is short.

**Holdout before arbitration.** Control assignment depends only on the customer key and the campaign salt, so it is stable across runs and independent of which other offers are in the run. The consequence is that the control group is drawn from everyone eligible, not from arbitration winners. Lift should therefore be measured intent-to-treat: control against all eligible non-control customers. In the benchmark the lowest-priority offer has 49,655 customers in its control group but 7,980 in its audience, because most of its eligible customers win a higher-priority offer.

**Capped customers do not fall back.** A customer removed by an offer's audience cap is not reconsidered for a lower-ranked offer; that would need a second arbitration pass over the spilled winners. The funnel reports them under `AUDIENCE_CAP`.

**Run bound to approved content.** The manifest is generated from the approved versions and hashed, the engine echoes the hash, and delivery re-checks that every offer is still the approved, live version. An edit after decisioning cannot reach customers through an old run.

**One outbox for both deliveries.** Audience deliveries reuse the outbox, relay, retry and dead-letter path built for offer publication; only the event type and payload differ. Files move through a shared volume because audiences are large; in production this would be object storage with the same hash check.

**Reconcile before the journey.** Counting rows after upload and before the journey entry event means a silent loss stops the campaign before any customer is contacted, at the price of one extra API call per audience.

**Framework-free cores elsewhere too.** offer-service keeps its state machines, validation, hashing, guardrails and use cases in packages without Spring imports, tested with in-memory repositories; Spring maps HTTP and SQL onto them.

Known limits, kept out of scope on purpose:

- One engine claims one run at a time. Several engines can poll safely, because a claim is a compare-and-set with a lease, but a single run is not split across machines.
- The contact-history overlay is held in memory, so it grows with the number of customers who had contact since the snapshot, not with the snapshot. Duplicate customer keys in a snapshot are not detected.
- The processed-key store of sync-worker is a local file, which suits a single worker.
- `X-User` stands in for authentication; `/internal/*` would need service-to-service authentication in production.
- Marketing Cloud is a mock that implements the endpoints used here: token, data extension rowset upsert, rowset count with a filter, and journey entry events.

## Run with Docker

Requirements: Docker with Compose v2, plus `curl` and `jq` for the demo scripts.

```bash
scripts/dev-up.sh                # builds and starts everything, waits until every container is healthy
scripts/demo-publish.sh          # one offer from draft to live, including the refused self-approval
scripts/demo-decision-run.sh     # two live offers through a decision run, delivery and responses
```

`demo-decision-run.sh` makes sure a travel card and a savings offer are live tomorrow, requests a run, prints each offer's funnel and any guardrail that did not pass, approves delivery as a second person, waits until every audience is reconciled, and reports responses for the email audience. Run it again to see the effect: the applicant is dropped at product holdings, the unsubscribers lose email consent, the other recipients are held back by the email minimum gap, and each audience is compared with its first delivery for drift. The engine generates a synthetic snapshot of `DEMO_CUSTOMERS` customers (default 200,000) on first start.

| URL | What |
| --- | --- |
| http://localhost:8080 | Web app; decision runs at `/runs` |
| http://localhost:8081/api/v1/offers | Offer API, direct |
| http://localhost:8081/actuator/health | offer-service health |
| http://localhost:8083/healthz | decision-engine health |
| http://localhost:8082/metrics | sync-worker metrics (Prometheus text format) |
| http://localhost:9090/admin/state?rows=none | What the mock Marketing Cloud received |

Failure injection applies to the next Marketing Cloud calls of that kind, so run the decision demo once first to have its offers live, then:

```bash
curl -X POST localhost:9090/admin/fail -d '{"count": 3, "status": 503}'                        # retried, then delivered
curl -X POST localhost:9090/admin/fail -d '{"count": 5, "status": 503, "operation": "rowset"}' # attempts exhausted, run FAILED
curl -X POST localhost:9090/admin/drop-rows -d '{"count": 1}'                                  # reconciliation mismatch, journey not started
```

Stop with `scripts/dev-down.sh`; add `--volumes` to delete the database, worker state, snapshot and run outputs.

| Service | Image | User | Health check |
| --- | --- | --- | --- |
| offer-service | Maven build stage, `eclipse-temurin:17-jre` runtime | uid 10001 | `GET /actuator/health` |
| decision-engine | Maven build stage, `eclipse-temurin:17-jre` runtime, volume `decision-data` | uid 10001 | `GET /healthz` |
| sync-worker | Go build stage, `distroless/static` runtime, `decision-data` mounted read-only | uid 65532 | `sync-worker healthcheck` |
| mock-mc | Go build stage, `distroless/static` runtime | uid 65532 | `mock-mc healthcheck` |
| web | Node build stage, `nginx-unprivileged` runtime | uid 101 | `GET /healthz` |
| postgres | `postgres:16-alpine`, volume `pgdata` | image default | `pg_isready` |

## Run without Docker

```bash
docker compose up -d postgres                                   # or any PostgreSQL 16 on port 5433

cd services/offer-service
DB_URL=jdbc:postgresql://localhost:5433/offers PORT=8081 mvn spring-boot:run

cd services/decision-engine
mvn -B package
java -jar target/decision-engine.jar worker --offer-service http://localhost:8081 \
  --snapshot /tmp/offers/snapshot/customers.csv.gz --runs-dir /tmp/offers/runs --generate-customers 200000

cd services/sync-worker
MOCK_MC_CLIENT_ID=local-client MOCK_MC_CLIENT_SECRET=local-secret go run ./cmd/mock-mc
OFFER_SERVICE_URL=http://localhost:8081 MC_CLIENT_ID=local-client MC_CLIENT_SECRET=local-secret \
  RUNS_DIR=/tmp/offers/runs LISTEN_ADDR=:8082 go run ./cmd/sync-worker

cd web
npm ci && npm start                                             # http://localhost:4200, proxies /api to :8081
```

The engine also runs on its own, with or without Maven, since it has no dependencies:

```bash
cd services/decision-engine
javac --release 17 -d build $(find src/main/java -name '*.java')
java -cp build dev.vineel.decisioning.cli.Main generate --customers 100000 --out /tmp/customers.csv.gz --as-of 2026-03-30
java -cp build dev.vineel.decisioning.cli.Main run --manifest examples/manifest.json \
  --snapshot /tmp/customers.csv.gz --out /tmp/run-1 --threads 2
```

## Tests

```bash
scripts/check.sh    # every check below for the toolchains installed locally
```

| Component | Command | Tests | What is covered |
| --- | --- | --- | --- |
| offer-service | `mvn -B verify` | 111 unit, 34 Spring Boot | Unit: state machines, canonical hashing, catalog and term validation, channel rules, every use case against in-memory repositories, decision run lifecycle, each guardrail, maker-checker on drift, response ingestion and consent, manifest and summary contracts shared with the engine. Spring with MockMvc and H2: publish flow through ack, `If-Match`, outbox rollback, validation problem details, decision run API |
| decision-engine | `mvn -B verify` | 63 | JSON parser, rule compiler, snapshot parsing and generation, manifest validation, contact history overlay, every stage and reason code, arbitration, holdout determinism, audience cap, identical output across thread counts (1 to 4) and chunk sizes (7 to 10,000 rows), a 27-customer golden dataset with expected files worked out independently, the worker against a fake offer-service |
| sync-worker | `go vet`, `gofmt -l`, `go test -race ./...` | 52 | Offer relay (retries, dead-lettering, duplicates, restarts, token refresh), audience delivery (hash check, batching, resume, seeds, reconciliation mismatch, skipping the rest of a failed run), the engine's golden audience file, mock-mc, configuration, metrics |
| web | `npm test -- --watch=false`, `npm run format:check`, `npm run build` | 60 | Validators, schema-driven terms forms, builder and detail pages, decision run list, detail (funnel, drift, approval, polling) and delivery status |
| scripts | `shellcheck scripts/*.sh` | | All scripts |

The manifest and summary formats are pinned by contract tests on both sides: offer-service checks the manifest it writes against a file the engine's tests parse, and parses the engine's golden summary; sync-worker uploads the engine's golden audience file.

GitHub Actions runs six jobs on every push and pull request: `java`, `decision-engine` (build, tests, benchmark smoke run), `go`, `web`, `shellcheck`, and `docker`, which validates the compose file, lints every Dockerfile with hadolint and builds every image.

## API

| Method and path | Purpose |
| --- | --- |
| `GET /api/v1/products` | Product catalog with terms schemas |
| `GET /api/v1/channels` | Channel message limits |
| `GET /api/v1/offers` | Current version of every offer |
| `POST /api/v1/offers` | Create (201, `ETag`) |
| `GET /api/v1/offers/{id}` | Offer with its current version, approval and allowed actions |
| `PUT /api/v1/offers/{id}` | Save a new version (optional `If-Match`) |
| `POST /api/v1/offers/{id}/submit` | Submit for approval |
| `POST /api/v1/offers/{id}/approve` | Approve the current version (maker-checker) |
| `POST /api/v1/offers/{id}/publish` | Publish; requires `If-Match`, returns 202 |
| `GET /api/v1/offers/overlaps` | Offers for the same product with overlapping dates |
| `POST /api/v1/decision-runs` | Request a run: `{offerIds, sendDate, campaignSalt?}` (201) |
| `GET /api/v1/decision-runs` | Recent runs |
| `GET /api/v1/decision-runs/{id}` | Run with offers, guardrails, audiences, responses and the engine summary |
| `POST /api/v1/decision-runs/{id}/approve-delivery` | Release delivery (second person when drift is breached) |
| `POST /api/v1/decision-runs/{id}/cancel` | Cancel a run that has not been delivered |
| `POST /internal/decision-runs/claim` | Engine claims the oldest requested run (204 when none) |
| `GET /internal/decision-runs/{id}/manifest`, `/history` | Manifest and contact history CSV |
| `POST /internal/decision-runs/{id}/result`, `/fail` | Engine reports its summary or a failure |
| `GET /internal/outbox?limit=N` | Pending events, oldest first |
| `POST /internal/outbox/{eventId}/ack`, `/fail` | Relay reports delivery (with accepted rows for audiences) or failure |
| `POST /internal/responses` | Response events from the delivery platform |

Mutating `/api` calls require the `X-User` header. nginx proxies only `/api`; `/internal` is not reachable through the web entry point.

## Configuration

| offer-service variable | Default | Meaning |
| --- | --- | --- |
| `DB_URL`, `DB_USER`, `DB_PASSWORD`, `PORT` | local PostgreSQL, 8080 | Database and port |
| `OUTBOX_MAX_ATTEMPTS` | `5` | Attempts before an event is dead-lettered |
| `DRIFT_THRESHOLD_PERCENT` | `20` | Audience change that needs a second approver |
| `MAX_AUDIENCE_PER_OFFER` | `2000000` | Platform ceiling per offer and run |
| `RUN_CLAIM_LEASE` | `PT30M` | After this a silent engine's run can be claimed again |
| `SEED_KEYS` | `seed-marketing-qa,seed-compliance-review` | Seed contacts added to every audience |

| sync-worker variable | Default | Meaning |
| --- | --- | --- |
| `OFFER_SERVICE_URL` | `http://localhost:8080` | offer-service base URL |
| `MC_AUTH_URL`, `MC_REST_URL` | `http://localhost:9090` | Marketing Cloud auth and REST base URLs |
| `MC_CLIENT_ID`, `MC_CLIENT_SECRET` | required | OAuth2 client credentials |
| `MC_ACCOUNT_ID` | empty | Business unit, sent with the token request when set |
| `MC_DATA_EXTENSION_KEY`, `MC_EVENT_DEFINITION_KEY` | `OFFERS`, `APIEvent-offer-published` | Offer publication targets |
| `MC_AUDIENCE_DATA_EXTENSION_KEY`, `MC_AUDIENCE_EVENT_DEFINITION_KEY` | `OFFER_AUDIENCES`, `APIEvent-audience-ready` | Audience delivery targets |
| `RUNS_DIR` | `data/runs` | Where the engine's run outputs are mounted |
| `AUDIENCE_BATCH_SIZE` | `500` | Rows per upsert (1 to 5000) |
| `POLL_INTERVAL`, `BATCH_SIZE` | `2s`, `10` | Outbox polling |
| `MAX_ATTEMPTS`, `BACKOFF_BASE`, `BACKOFF_MAX` | `5`, `200ms`, `10s` | Retries with full-jitter backoff |
| `HTTP_TIMEOUT` | `10s` | Timeout for each outbound call |
| `STATE_FILE` | `data/processed-keys.json` | Processed idempotency keys |
| `LISTEN_ADDR`, `LOG_LEVEL` | `:8081`, `info` | `/healthz` and `/metrics`; log level |

decision-engine takes command-line options: `run --manifest --snapshot --out [--history --threads --chunk-size --max-invalid-rows]`, `generate --customers --out [--seed --as-of]`, and `worker --offer-service --snapshot --runs-dir [--threads --poll-seconds --port --generate-customers --seed]`.

## Project layout

```
.
├── docker-compose.yml
├── scripts/                     dev-up, dev-down, demo-publish, demo-decision-run, benchmark-decision-engine, check
├── services/
│   ├── offer-service/           Spring Boot service
│   │   └── src/main/java/dev/vineel/offers/
│   │       ├── domain/          catalog, offers, validation, hashing; decisioning: runs, guardrails, manifest (no Spring)
│   │       ├── application/     use cases and repository interfaces (no Spring)
│   │       ├── persistence/     JdbcClient repositories
│   │       ├── web/             controllers, DTOs, problem details, request id filter
│   │       └── config/          wiring
│   ├── decision-engine/         plain Java 17
│   │   ├── examples/            sample manifest with eight offers
│   │   └── src/main/java/dev/vineel/decisioning/
│   │       ├── engine/          pipeline, stages, arbitration, cap, summary
│   │       ├── rules/           rule language and compiler
│   │       ├── snapshot/        format, parser, synthetic generator
│   │       ├── manifest/, history/, model/, json/
│   │       ├── worker/          offer-service client, run worker
│   │       └── cli/             run, generate, worker
│   └── sync-worker/             Go module: relay, offer and audience publishers, Marketing Cloud client, mock-mc
├── web/                         Angular app
│   └── src/app/
│       ├── core/                API clients, models, interceptor, problem details, user switcher
│       ├── offers/              builder, detail, list, validators, draft store, polling
│       └── runs/                decision run list, detail and delivery status
└── .github/workflows/ci.yml
```

## License

MIT. See [LICENSE](LICENSE).
