# kt-ledger

A double-entry accounting ledger service written in Kotlin on Spring Boot 3. It keeps a chart of
accounts, posts balanced journal entries in many currencies, reports balances and trial balances
as of any date, exports CSV, and closes monthly periods into retained earnings.

## Features

- **Chart of accounts**: asset, liability, equity, income and expense accounts, each in one ISO
  4217 currency, with parent/child hierarchies (same type, no cycles) and CSV import that is all
  or nothing.
- **Journal entries**: at least one debit and one credit line. Single-currency entries must balance
  exactly. Multi-currency entries must balance in the functional currency. A rounding residual of
  at most one minor unit per line goes to the largest line.
- **Money**: `BigDecimal` held at each currency's minor-unit scale (JPY 0, USD 2, BHD 3) with
  HALF_EVEN rounding. Allocation uses the largest remainder method, so no cents are lost.
- **FX**: historical rates. A lookup uses the latest rate on or before the posting date, then the
  inverse pair, then triangulates through the functional currency. An optional maximum rate age
  can be set.
- **Balances**: as of any date, both in the account's own currency and in the functional currency.
  Also trial balance, account statement with running balance, and CSV export (with protection
  against CSV formula injection).
- **Period close**: months close in order and only after they end. Closing posts an entry that
  zeroes income and expense into retained earnings at historic functional values. Only the latest
  closed month can be reopened, and reopening reverses its closing entry. Nothing can be posted
  into a closed month.
- **Safety**: optimistic locking (`version` column, exposed as `ETag`/`If-Match`) and
  `Idempotency-Key` replay for postings and reversals. Row locks stop postings from racing an
  account close or a period close. Each entry can be reversed only once.
- **API**: REST under `/api/v1`, errors as RFC 9457 `application/problem+json`, OpenAPI from
  springdoc, and Actuator health with liveness and readiness probes.

## Architecture

```
ledger-domain        Pure Kotlin, no Spring. Money, Account, FxRateBook, JournalEntryFactory,
                     balances / TrialBalance / AccountStatement, PeriodRules, ClosingEntryGenerator.
       ▲
ledger-persistence   Spring JDBC (JdbcClient) + Flyway on Postgres. Repositories plus transactional
                     services (AccountService, PostingService, BalanceService, FxRateService,
                     PeriodService) that load state, run the domain rules and persist results.
       ▲
ledger-api           Spring Web MVC controllers, DTOs, validation, problem+json advice, CSV
                     reader/writer, springdoc, Actuator. Builds the boot jar.
build-logic          Gradle convention plugins: Kotlin/JVM 21 toolchain, ktlint, detekt, JaCoCo,
                     JUnit 5, and the `integrationTest` JVM test suite.
```

Main design choices:

- The domain module depends on nothing from Spring. Every accounting rule lives there and is unit
  tested without a database.
- Postgres is the single source of truth. Balances are computed by SQL aggregation over
  `journal_lines`; no running totals are kept, so there is nothing that can drift. The schema is in
  `ledger-persistence/src/main/resources/db/migration`.
- Concurrency control:
  - Postings take `FOR SHARE` locks on the period row and on the account rows they touch.
  - Period close and account close take `FOR UPDATE` locks, so they wait for in-flight postings to
    finish.
  - Idempotency keys are serialised with a transaction-scoped advisory lock.

### Configuration

| property / env var | default | meaning |
|---|---|---|
| `LEDGER_DB_URL` | `jdbc:postgresql://localhost:5436/ledger` | JDBC URL |
| `LEDGER_DB_USER` / `LEDGER_DB_PASSWORD` | `ledger` / `ledger` | DB credentials |
| `LEDGER_FUNCTIONAL_CURRENCY` | `USD` | currency all entries must balance in |
| `LEDGER_RETAINED_EARNINGS_CODE` | `3900` | equity account that period close posts into |
| `LEDGER_FX_MAX_AGE_DAYS` | unset | reject FX rates older than this many days |
| `PORT` | `9100` | HTTP port |

### API overview

| method & path | purpose |
|---|---|
| `POST /api/v1/accounts`, `GET /api/v1/accounts[?type&status&parentId]` | create / list accounts |
| `POST /api/v1/accounts/import` (`text/csv`) | import `code,name,type,currency,parent_code` |
| `GET/PATCH /api/v1/accounts/{id}`, `POST …/{id}/close`, `POST …/{id}/reopen` | read, rename, close, reopen (`If-Match`) |
| `GET /api/v1/accounts/{id}/balance?asOf=` / `…/statement?from&to` | balance / statement |
| `POST /api/v1/journal-entries` (`Idempotency-Key`) | post an entry |
| `GET /api/v1/journal-entries[?from&to&accountId&limit&offset]`, `GET …/{id}` | query entries |
| `POST /api/v1/journal-entries/{id}/reverse` | post a reversal |
| `PUT /api/v1/fx-rates`, `GET /api/v1/fx-rates`, `GET /api/v1/fx-rates/quote?from&to&on` | FX rates |
| `GET /api/v1/periods`, `POST /api/v1/periods/{yyyy-MM}/close`, `…/reopen` | period close |
| `GET /api/v1/reports/trial-balance[.csv]`, `GET /api/v1/reports/journal.csv`, `GET /api/v1/reports/accounts/{id}/statement.csv` | reports |
| `GET /actuator/health`, `/v3/api-docs`, `/swagger-ui.html` | operations and docs |

Example:

```bash
curl -s -XPOST localhost:9100/api/v1/accounts -H 'content-type: application/json' \
  -d '{"code":"1000","name":"Cash","type":"ASSET","currency":"USD"}'
curl -s -XPOST localhost:9100/api/v1/journal-entries -H 'content-type: application/json' \
  -H 'Idempotency-Key: order-42' \
  -d '{"entryDate":"2026-03-01","description":"Sale","lines":[
        {"accountId":"<cash-id>","side":"DEBIT","amount":"25.00"},
        {"accountId":"<sales-id>","side":"CREDIT","amount":"25.00"}]}'
```

## Development

Prerequisites:

- JDK 21. Gradle runs on it, and the toolchain is pinned to 21; if it is missing, the foojay
  resolver downloads it.
- Docker, for Postgres and for the Testcontainers-based integration tests.

Always use the Gradle wrapper (`./gradlew`, Gradle 9.9.3); never use a system Gradle.

| step | command | external services |
|---|---|---|
| setup (download Gradle, the JDK toolchain if needed, and build plugins) | `./gradlew help` | none |
| lint (detekt) | `./gradlew detekt` | none |
| format check (ktlint) | `./gradlew ktlintCheck` (fix with `./gradlew ktlintFormat`) | none |
| typecheck (compile main and all test sources) | `./gradlew classes testClasses integrationTestClasses` | none |
| unit tests | `./gradlew test` | none |
| integration tests (Testcontainers Postgres 17) | `./gradlew integrationTest` | Docker |
| e2e API tests (HTTP against the full app plus Testcontainers Postgres) | `./gradlew :ledger-api:integrationTest` (a subset of the integration tests) | Docker |
| coverage report (JaCoCo, in `*/build/reports/jacoco`) | `./gradlew jacocoTestReport` | Docker (it includes the integration tests) |
| everything above | `./gradlew check` | Docker |
| build the boot jar (`ledger-api/build/libs/kt-ledger.jar`), runs `check` | `./gradlew build` | Docker |
| container image | `./gradlew :ledger-api:bootJar && docker build -t kt-ledger:local .` | Docker |

Notes:

- Dependency versions come from `gradle/libs.versions.toml` and the Spring Boot BOM, and are pinned
  by Gradle lockfiles (`*/gradle.lockfile`). After changing a dependency, run
  `./gradlew resolveAndLockAll --write-locks` (and `cd build-logic && ../gradlew dependencies --write-locks`
  when you change a build plugin).
- `ledger-domain` fails `check` if its line coverage drops below 90 %.
- Integration tests live in each module's `src/integrationTest` (a Gradle JVM test suite). They
  start `postgres:17-alpine` through Testcontainers. Testcontainers finds Docker through the
  standard mechanisms: `DOCKER_HOST`, `~/.testcontainers.properties`, or `/var/run/docker.sock`.
  With OrbStack or Colima, when `/var/run/docker.sock` does not exist, export
  `DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock` (or the Colima socket) and
  `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`. The build itself contains no
  Docker configuration.
- If your network intercepts TLS, give Gradle a truststore with that CA, for example
  `JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=… -Djavax.net.ssl.trustStorePassword=…"`.

### Running locally

```bash
docker compose up -d postgres          # Postgres 17 on localhost:5436 (db/user/password: ledger)
./gradlew :ledger-api:bootRun          # API on http://localhost:9100, Flyway migrates on start
# or run the container image against the compose database:
./gradlew :ledger-api:bootJar && docker compose --profile app up -d --build app
docker compose down -v                 # stop and remove data
```

## License

MIT, see [LICENSE](LICENSE).
