# Contact Manager Pro

![CI](https://github.com/KIRAZINA/contact-manager-pro/actions/workflows/ci.yml/badge.svg)

A multi-interface contact manager built on **Java 17**: one modular-monolith core exposed simultaneously as an interactive **console CLI**, a **Javalin 6 REST API**, and a **hybrid mode** running both at once — plus an embedded **web dashboard** and **Swagger UI**, all packaged into a single fat JAR with zero Node.js/npm build steps.

Every mutation — from any interface — flows through the same sealed Command pipeline: validated by the domain, executed as exactly one undoable/redoable step, persisted transactionally to embedded SQLite, journaled into a revision table for point-in-time time-travel, and recorded in a rotating JSON-Lines audit log that is also streamed live over Server-Sent Events.

## Architecture

```mermaid
flowchart TD
    subgraph Interfaces
        CLI["Console UI<br/>ConsoleView (keys 1-9, u, f, s, b, i, e)"]
        WEB["Web Dashboard<br/>/ (static, vanilla JS)"]
        SWG["Swagger UI<br/>/docs"]
        API["REST API<br/>ContactApiServer (Javalin 6)"]
    end
    WEB -->|"fetch / EventSource"| API
    SWG -->|"GET /api/v1/openapi.json"| API
    CLI --> CTRL["ContactController"]
    API --> CTRL
    CTRL --> SVC["ContactService"]
    SVC --> CM["CommandManager<br/>undo/redo stacks (max 1000)"]
    CM --> CMD["Sealed Command hierarchy<br/>Create · Update · Delete · Archive<br/>Restore · BulkImport · BulkDelete"]
    CMD --> DOM["Domain<br/>Contact entity + PhoneNumber / Email / Address<br/>value objects with invariants"]
    CMD --> REPO["SqliteContactRepository<br/>WAL mode · PRAGMA user_version = 3"]
    CM -->|"post-persistence"| AUD["AuditLogger<br/>JSON-Lines + rotation<br/>async AuditListener dispatch"]
    AUD -->|"audit events"| SSE["SSE stream<br/>GET /api/v1/audit/stream"]
    REPO --> DB[("SQLite<br/>contacts · contact_revisions<br/>idempotency_keys")]
    SSE --> WEB
```

**Layers**

| Layer | Responsibility |
|---|---|
| `app` | Bootstrap (`Application`): mode/port parsing, legacy CSV migration, shutdown hook + periodic 60 s flush, lifecycle wiring. |
| `view` | `ConsoleView` — menu loop, prompts, shared list rendering for list/search/filter/sort results. |
| `controller` | `ContactController` — thin translation layer from UI/HTTP to the service. |
| `service` | `ContactService` (orchestration, import pipeline) + `CommandManager` (bounded undo/redo history, audit notification). |
| `command` | Sealed `Command` interface with exactly 7 implementations — the only write path in the system. |
| `domain` | `Contact` entity (archived-mutation guard, last-contact-point invariant), value records `PhoneNumber` / `Email` / `Address` (normalize + validate at construction), `ContactStatus`, `ContactFactory`. |
| `repository` | `ContactRepository` interface; `SqliteContactRepository` (single shared JDBC connection, WAL, schema v3) and `IdempotencyRepository`. |
| `observer` | `AuditLogger` (JSON-Lines file with numbered rotation, console mirror, non-blocking async listener dispatch), `AuditEvent`, `AuditListener`. |
| `api` | `ContactApiServer` (Javalin routes, RFC 9457 mapping, SSE, static hosting), DTOs, `ContactEtag` (SHA-256 strong ETags), `OpenApiSpec`, `ProblemDetail`. |

**Storage (SQLite, `PRAGMA user_version = 3`)**

- `contacts` — current state.
- `contact_revisions` — append-only journal written inside every repository write path (`save`, `saveAll`, `deleteById`, `deleteAllById`); deletes insert `DELETE` tombstones. Powers `asOf` time-travel. Indexed on `(contact_id, recorded_at, revision_id)`.
- `idempotency_keys` — request hash + stored `201` response body per `Idempotency-Key`, making POST retries replay-safe.

Older databases (schema v0–v2) migrate in place on startup without data loss.

## Key Engineering & API Highlights

- **Conflict-safe concurrency** — every contact representation carries a strong SHA-256 `ETag`. `PUT` requires `If-Match`: missing → `428 Precondition Required`, stale → `412 Precondition Failed` (with the current ETag in the Problem Detail).
- **Transactional idempotency** — `POST /contacts` with `Idempotency-Key`: same key + same body replays the stored `201` response without creating a duplicate; same key + different body → `409 Conflict`. Keys persist in SQLite, so replay survives restarts.
- **Point-in-time time-travel** — `GET /api/v1/contacts/{id}?asOf=<ISO-8601 LocalDateTime>` returns the historical snapshot from `contact_revisions` (`404` if the contact did not exist yet or was deleted by then, `400` if malformed).
- **Session undo/redo everywhere** — CLI keys `7`/`8` and HTTP `POST /api/v1/commands/undo|redo` operate on the same bounded (1000-step) stacks; empty stacks over HTTP return `409` (“Nothing to undo/redo”). A bulk import or batch delete is exactly one undo step.
- **Dry-run CSV import sandbox** — `POST /api/v1/contacts/import?dryRun=true` runs the identical validation + two-pass deduplication pipeline (within-file duplicates, then against-existing duplicates) and returns structured counts/row reasons without persisting, pushing commands, or writing audit entries. `dryRun=false` commits as a single command (`201`).
- **Real-time audit stream** — `GET /api/v1/audit/stream` (SSE) pushes every EXECUTE/UNDO/REDO event as JSON to connected clients. Dispatch is asynchronous (single-thread daemon executor in `AuditLogger`), so slow listeners never block command execution or the audit file write — and the dashboard feed even captures mutations made from the CLI in `--hybrid` mode.
- **Standardized errors & docs** — all errors are RFC 9457 Problem Details (`application/problem+json`, with per-field `violations` on `422`), and the full API is described by an embedded OpenAPI 3.1 document at `/api/v1/openapi.json`.
- **Zero-build web UI** — the dashboard at `/` and Swagger UI at `/docs` are static files (`src/main/resources/public/`) served from the JAR classpath. No bundler, no framework, no extra runtime dependencies (Swagger UI assets load from CDN, with a raw-JSON fallback link).

**Stack:** Java 17 · Maven 3.9+ (shaded fat JAR) · Javalin 6.3 (embedded Jetty) · Jackson 2.18 · SQLite JDBC 3.47 (WAL) · JUnit 5 + jqwik property tests · Docker multi-stage build.

## Quick Start

### Prerequisites
- JDK 17+
- Maven 3.9+ (for building from source; the Docker image builds with Maven 3.9.11)

### Build & test
```bash
mvn clean test      # 172 tests: unit, property-based, repository, integration, HTTP API, console view
mvn clean package   # builds target/contact-manager-pro.jar (shaded fat JAR)
```

### Run modes
```bash
java -jar target/contact-manager-pro.jar                  # CLI (default)
java -jar target/contact-manager-pro.jar --server --port=8080   # HTTP API + dashboard only
java -jar target/contact-manager-pro.jar --hybrid --port=8080   # CLI foreground + HTTP background
```

Port resolution: `--port=N` or `--port N`, else `$PORT`, else `8080`.

Server-mode URLs:
- Web Dashboard: http://localhost:8080/
- Swagger UI: http://localhost:8080/docs (alias: `/swagger-ui`)
- OpenAPI document: http://localhost:8080/api/v1/openapi.json
- REST base: http://localhost:8080/api/v1

Runtime files (`contacts.db` + WAL/SHM, `audit.log` + rotations, exports/imports) are created in the working directory on first run.

## Console Commands Reference

| Key | Action |
|---|---|
| `1` | Add contact |
| `2` | List contacts |
| `3` | Search (substring over name, phones, and emails) |
| `4` | Delete contact by ID |
| `5` | Archive contact |
| `6` | Restore contact |
| `7` | Undo last action |
| `8` | Redo last undone action |
| `9` | Exit |
| `u` | Edit contact — blank input keeps the current value; for the address, `clear` or `-` removes it; archived contacts cannot be edited |
| `f` | Filter contacts — `1` by status (`ACTIVE`/`ARCHIVED`), `2` by created-date range (`YYYY-MM-DD`; blank bound = open-ended) |
| `s` | Sort contacts — by last name, first name, or created date |
| `b` | Batch delete — comma-separated contact IDs (blank cancels); the whole batch is one undoable, audited action |
| `i` | Import contacts from a CSV file (validated and deduplicated; rejected rows are reported) |
| `e` | Export all contacts to `contacts_export.csv` (refuses to overwrite an existing file) |

## REST API Reference

Base path: `/api/v1`. All errors are RFC 9457 Problem Details — `400` malformed input, `404` not found, `409` conflict (idempotency reuse / empty undo-redo stack), `412` stale `If-Match`, `422` validation (with `violations[]`), `428` missing `If-Match`.

Example error body:
```json
{
  "type": "about:blank",
  "title": "Precondition Failed",
  "status": 412,
  "detail": "If-Match precondition failed: resource was modified, current ETag is \"9f2c…\"",
  "instance": "/api/v1/contacts/3fa85f64-5717-4562-b3fc-2c963f66afa6"
}
```

### Endpoints

| Method & path | Description |
|---|---|
| `GET /` | Embedded web dashboard |
| `GET /docs` · `GET /swagger-ui` | Swagger UI page; `/swagger-ui` redirects to `/docs` |
| `GET /api/v1/health` | `{"status":"UP","version":"1.0-SNAPSHOT"}` |
| `GET /api/v1/openapi.json` | OpenAPI 3.1 document |
| `GET /api/v1/contacts` | List contacts. Query params: `q` (search), `status` (`ACTIVE`/`ARCHIVED`), `from`/`to` (created-date range, `YYYY-MM-DD`), `sortBy` (`firstName`/`lastName`/`createdAt`) |
| `POST /api/v1/contacts` | Create → `201` + `Location` + `ETag`. Optional `Idempotency-Key` header (replay-safe) |
| `GET /api/v1/contacts/{id}` | Current contact. Add `?asOf=<ISO-8601 LocalDateTime>` for a point-in-time snapshot |
| `PUT /api/v1/contacts/{id}` | Replace contact. Requires `If-Match` with the current `ETag` (`428` missing, `412` stale) |
| `DELETE /api/v1/contacts/{id}` | Delete → `204` |
| `POST /api/v1/contacts/{id}/archive` · `/restore` | Archive / restore → `200` + `ETag` |
| `POST /api/v1/contacts/batch-delete` | Body `{"ids":[...]}`; deletes as one undoable action; returns deleted IDs + count |
| `POST /api/v1/contacts/import?dryRun=true\|false` | Raw CSV body. `dryRun=true` → `200` preview (nothing persisted); `dryRun=false` → `201` committed result with accepted/skipped/duplicate breakdown |
| `GET /api/v1/commands/status` | `{canUndo, canRedo, undoStackSize, redoStackSize}` |
| `POST /api/v1/commands/undo` · `/redo` | Undo/redo → `200` + stack status; `409` when the stack is empty |
| `GET /api/v1/audit/stream` | SSE stream of `audit` events (send `Accept: text/event-stream`, as browser `EventSource` does) |

Contact JSON (`ContactRequest`/`ContactResponse`): `firstName`, `lastName`, `phones[]`, `emails[]`, `address` (`{street, city, region, postalCode, country}` or `null`), `status`, `createdAt`, `updatedAt`, `etag`, `id` (responses only).

**CSV import format** — header line `firstName,lastName,phones,emails,address`; multiple phones/emails are pipe-separated (`+380671234567|+380509876543`), and the address cell is five pipe-separated parts (`street|city|region|postalCode|country`). Rows that fail validation are skipped and reported; deduplication uses the contact key (primary email/phone) in two passes: within-file first, then against existing contacts.

### Example `curl` flows

Create with idempotency, then replay (same key + body → stored `201`, no duplicate; change the body → `409`):
```bash
curl -s -X POST localhost:8080/api/v1/contacts \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-1' \
  -d '{"firstName":"Ivan","lastName":"Petrenko","phones":["+380671234567"],"emails":["ivan@test.com"]}'
```

Optimistic locking — capture the ETag from the `ETag` response header, then update with `If-Match` (missing → `428`, stale → `412`):
```bash
ETAG=$(curl -sI localhost:8080/api/v1/contacts/$ID | grep -i '^ETag:' | tr -d '\r' | cut -d' ' -f2)
curl -s -X PUT localhost:8080/api/v1/contacts/$ID \
  -H 'Content-Type: application/json' -H "If-Match: $ETAG" \
  -d '{"firstName":"Ivan","lastName":"Kovalenko","phones":["+380671234567"],"emails":["ivan@test.com"]}'
```

Time-travel, dry-run import, undo/redo, live audit feed:
```bash
curl -s "localhost:8080/api/v1/contacts/$ID?asOf=2026-01-01T10:00:00"     # snapshot (404 if absent then)
curl -s -X POST "localhost:8080/api/v1/contacts/import?dryRun=true" \
  -H 'Content-Type: text/plain' --data-binary @contacts.csv        # preview only
curl -s -X POST localhost:8080/api/v1/commands/undo                  # undo over HTTP
curl -s -N -H 'Accept: text/event-stream' localhost:8080/api/v1/audit/stream
```

## Web Dashboard & Swagger UI

- **Dashboard (`/`)** — single-page vanilla-JS UI: health/SSE badges, Undo/Redo controls with stack sizes, ETag-visible contact cards (Edit with `If-Match`, archive/restore, delete, time-travel inspect), idempotency create/replay demo, stale-ETag `412` demo, `asOf` inspector, dry-run import sandbox, live SSE audit feed, and an RFC 9457 Problem Details viewer for every error.
- **Swagger UI (`/docs`)** — renders `/api/v1/openapi.json` via `swagger-ui-dist@5` (CDN) with deep-linking; works without a trusted TLS/CORS setup because everything is same-origin. If the CDN is unreachable, the page links straight to the raw OpenAPI JSON.

## Docker Deployment

Multi-stage build: `maven:3.9.11-eclipse-temurin-17` compiles the fat JAR; the runtime stage (`eclipse-temurin:17-jre`) copies only the JAR. All runtime-mutable files live under `/app/data` in the container (the image `WORKDIR`), so a single bind mount covers the database (+WAL/SHM), audit log rotations, and CSV files.

```bash
docker build -t contact-manager-pro:local .

# Interactive CLI (needs a TTY)
docker run -it --rm contact-manager-pro:local

# Background API server (dashboard + Swagger UI on :8080)
docker run -d --rm -p 8080:8080 --name cm contact-manager-pro:local --server --port=8080

# Persist data on the host (same command with a volume; PowerShell: -v ${PWD}/data:/app/data)
docker run -d --rm -p 8080:8080 -v $(pwd)/data:/app/data --name cm contact-manager-pro:local --server --port=8080
```

Notes:
- The legacy `contacts.csv` migration behaves identically in the container: a `contacts.csv` dropped into the mounted data dir on first run is imported once and renamed to `contacts.csv.bak`.
- Security stance: the container runs as root by default (no `USER` directive) — a deliberate choice for this local, single-user tool. The default CLI mode exposes no network listener; `--server`/`--hybrid` intentionally add one and should not be port-forwarded to untrusted networks as-is.

## CI/CD Pipeline

`.github/workflows/ci.yml` runs on pushes/PRs to `main` and on manual dispatch, with two jobs:

1. **`build-test-and-smoke`** — checkout → Temurin JDK 17 (Maven cache) → `mvn -B clean test` → upload Surefire reports (always) → package the shaded fat JAR → **end-to-end smoke test**: starts `java -jar … --server --port=18080` in `/tmp/smoke-jar`, polls `/api/v1/health`, asserts `"UP"` in health, `"openapi"` in the OpenAPI doc, `200` on `/` and `/docs`, and a `201` idempotent contact create — with the JVM always terminated via `trap` → uploads the fat JAR as a build artifact.
2. **`docker-build-and-smoke`** (needs job 1) — builds `contact-manager-pro:ci`, runs it detached on port 18081, polls health, verifies `/api/v1/health` and `/api/v1/openapi.json`, and always removes the container via `trap`.

## Project Layout

```
src/main/java/com/example/contacts/
  app/          Application bootstrap, AppConstants
  view/         ConsoleView (CLI)
  controller/   ContactController
  service/      ContactService, CommandManager
  command/      sealed Command + 7 implementations, ImportReport, DedupKeyExtractor
  domain/       entity/Contact, value/{PhoneNumber,Email,Address}, enum_/ContactStatus, factory/
  repository/   ContactRepository + SqliteContactRepository, IdempotencyRepository
  observer/     AuditLogger, AuditEvent, AuditListener
  api/          ContactApiServer, ProblemDetail, OpenApiSpec, dto/
  util/         ContactCsvCodec, CsvImporter (legacy), CsvUtil
  exception/    ValidationException, ImportException, ExportException
src/main/resources/public/   index.html (dashboard), swagger.html (Swagger UI)
src/test/java/com/example/contacts/   unit, jqwik property, repository, API integration, console tests
.github/workflows/ci.yml     extended verification pipeline
Dockerfile                   multi-stage build (Maven → JRE, /app/data workdir)
```

## Design Trade-offs (kept on purpose)

- **Single shared JDBC connection, no pool** — WAL mode gives durability without solving problems this single-user tool doesn't have.
- **No service-level transaction demarcation** beyond the batch paths (`saveAll` for import, `deleteAllById` for batch delete/import-undo); every other write is a single self-committing statement.
- **`ValidationException` is unchecked** and carries both parse and business-rule failures, avoiding `throws` clauses through five layers.
- **Commands hold a direct repository reference** rather than receiving it via DI — standard for the Command pattern at this scale.
- **Audit dispatch is asynchronous**: listeners (e.g. SSE clients) run on a daemon dispatcher thread; a broken subscriber can never break or slow a mutation.

## Notes

- Database (`contacts.db`), audit log (`audit.log`), and generated CSVs live in the current execution folder and are git-ignored (`target/`, `*.db*`, `*.log*`, `contacts_export.csv`, `.jqwik-database`, `.idea/`, `.vscode/`).
- Every contact must have at least one phone number or email address; archived contacts reject mutations until restored.
- Audit log rotates at 10 MB into `audit.log.1` … `audit.log.3` (oldest discarded).
