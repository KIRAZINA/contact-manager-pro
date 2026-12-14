# Contact Manager Pro

A fast, lightweight console-based contact manager built with Java 17. It uses an MVC-style architecture, the Command pattern for undo/redo support, an embedded SQLite database for secure transactional storage, and JSON Lines for structured logging. An optional REST HTTP API (Javalin) exposes the same operations, including point-in-time snapshots, dry-run import, HTTP undo/redo, a real-time audit stream, and an OpenAPI document. The same server also embeds a zero-build web dashboard (vanilla HTML/CSS/JS, no Node.js) and a Swagger UI page.

## Features
- **Full CRUD operations**: Create, edit, view, search, delete, archive, and restore contacts, plus filtering (by status or created-date range), sorting (last name / first name / created date), and batch deletion of multiple contacts by ID.
- **Session-Scoped Undo/Redo for every mutation**: Create, update, delete, archive, restore, bulk CSV import, and batch delete all execute as commands — each user action is exactly one undo/redo step (capped at 1000 items to keep memory clean) and produces exactly one JSON-Lines audit entry. There are no unaudited write paths.
- **SQLite Persistence**: Replaces simple files with fully ACID-compliant embedded relational storage (`contacts.db`) in WAL mode.
- **JSON Lines Logging**: Generates structured audit trails (`audit.log`) with automatic numbered rotation — when the log exceeds 10 MB, generations are shifted (`audit.log.1` → `audit.log.2` → `audit.log.3`) and the oldest is dropped.
- **CSV Import**: Automatically detects existing legacy `contacts.csv` files on first boot, migrates data to SQLite, and moves the old CSV to `contacts.csv.bak`.
- **Time-Travel Snapshots**: SQLite schema v3 keeps a `contact_revisions` journal — every save/delete records a revision (deletions as tombstones) — so any contact can be read as it existed at a given moment via `GET /api/v1/contacts/{id}?asOf=<ISO-8601 LocalDateTime>`. Databases at schema v0–v2 migrate in place without data loss.
- **Dry-Run Import**: `POST /api/v1/contacts/import?dryRun=true` runs the full validation/deduplication pipeline and returns a structured preview (accepted/skipped/within-file and against-existing duplicates) without persisting, pushing commands, or writing audit entries; `dryRun=false` commits the same pipeline as one undoable action.
- **Real-Time Audit Stream**: `GET /api/v1/audit/stream` (Server-Sent Events) pushes every EXECUTE/UNDO/REDO audit event to connected clients as `audit` events carrying JSON.
- **OpenAPI**: `GET /api/v1/openapi.json` serves an OpenAPI 3.1 document covering all routes, headers, and error shapes.

## Console Commands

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

## HTTP API

Start the API with `--server` (HTTP only) or `--hybrid` (HTTP in the background plus the console UI in the foreground). The port comes from `--port=N`, else `$PORT`, else `8080`:

```bash
java -jar target/contact-manager-pro.jar --server --port=8080
java -jar target/contact-manager-pro.jar --hybrid   # console + API together
```

All routes share the console's domain rules, command execution, undo/redo, and auditing — there are no unaudited write paths. Errors are RFC 9457 Problem Details (`application/problem+json`); validation failures (422) carry per-field `violations`.

On top of the JSON API, the server embeds two static web UIs (served from the JAR's classpath `public/` folder — no Node.js build step, no extra dependencies):

- **Web Dashboard — `http://localhost:8080/`**: a single-page UI (vanilla HTML/CSS/JS with `fetch` + `EventSource`) showcasing every capability live: server health and SSE connection badges, HTTP Undo/Redo with stack sizes, contact search/filter/sort with ETag-aware Edit (plus a stale-ETag demo button that triggers the RFC 9457 412 banner), create flow with optional `Idempotency-Key` (generate/replay buttons demonstrate idempotent `201` replay vs `409` mismatch), the `asOf` time-travel inspector, the dry-run CSV import sandbox, and the real-time SSE audit feed (it also streams CLI mutations while running in `--hybrid` mode). All API errors render in a structured Problem Details viewer.
- **Swagger UI — `http://localhost:8080/docs`** (alias: `GET /swagger-ui` → redirect): loads `swagger-ui-dist@5` from CDN and renders the API from `/api/v1/openapi.json` with deep-linking. If the CDN is unreachable, the page links directly to the raw OpenAPI JSON.

| Method & path | Description |
|---|---|
| `GET /` | Embedded web dashboard (`public/index.html`, static hosting from classpath) |
| `GET /docs` · `GET /swagger-ui` | Swagger UI page (`public/swagger.html`); `/swagger-ui` redirects to `/docs` |
| `GET /api/v1/health` | `{"status":"UP","version":"1.0-SNAPSHOT"}` |
| `GET /api/v1/contacts` | List contacts; filters `q`, `status`, `from`/`to` (created-date range), `sortBy` (`firstName`/`lastName`/`createdAt`) |
| `POST /api/v1/contacts` | Create (201 + `Location` + `ETag`); optional `Idempotency-Key` header makes retries replay-safe |
| `GET /api/v1/contacts/{id}` | Get current contact; add `?asOf=<ISO-8601 LocalDateTime>` for the point-in-time snapshot (404 if absent/deleted then, 400 if malformed) |
| `PUT /api/v1/contacts/{id}` | Replace contact; requires `If-Match` with the current `ETag` (428 if missing, 412 if stale) |
| `DELETE /api/v1/contacts/{id}` | Delete (204) |
| `POST /api/v1/contacts/{id}/archive` · `/restore` | Archive / restore (200 + `ETag`) |
| `POST /api/v1/contacts/batch-delete` | Delete `{"ids":[...]}` as one undoable action; returns deleted IDs and count |
| `POST /api/v1/contacts/import?dryRun=true\|false` | Import a raw CSV body (header `firstName,lastName,phones,emails,address`). `dryRun=true` → 200 preview, nothing persisted; `dryRun=false` → 201 committed result |
| `GET /api/v1/commands/status` | `{canUndo, canRedo, undoStackSize, redoStackSize}` |
| `POST /api/v1/commands/undo` · `/redo` | Undo/redo over HTTP (200 + stack status; 409 Problem Detail when the stack is empty) |
| `GET /api/v1/audit/stream` | SSE stream of `audit` events (send `Accept: text/event-stream`, as browser `EventSource` does) |
| `GET /api/v1/openapi.json` | OpenAPI 3.1 document for the whole API |

Every contact representation carries a strong `ETag` (header and `etag` field): `POST`/`PUT` responses rotate it, and `PUT` demands the current value via `If-Match`, giving optimistic locking over HTTP just like the console's session undo.

```bash
ID=$(curl -s -X POST localhost:8080/api/v1/contacts -H 'Content-Type: application/json' \
  -d '{"firstName":"Ivan","lastName":"Petrenko","phones":["+380671234567"],"emails":["ivan@test.com"]}' | jq -r .id)
curl -s localhost:8080/api/v1/contacts/$ID?asOf=2026-01-01T00:00:00   # snapshot at a point in time
curl -s -X POST localhost:8080/api/v1/commands/undo                    # undo over HTTP
curl -s -N -H 'Accept: text/event-stream' localhost:8080/api/v1/audit/stream
```

## Architecture
The project follows a standard MVC structure combined with the Command pattern for mutations:

- **View (`ConsoleView`)**: Handles user interactions on the command line.
- **Controller (`ContactController`)**: Dispatches commands and returns friendly responses or validation errors.
- **Service (`ContactService`, `CommandManager`)**: Orchestrates operations and manages the undo/redo stack.
- **Domain (`Contact`, value records)**: Enforces business logic and validates inputs.
- **Repository (`SqliteContactRepository`)**: Handles all SQL database operations and safely maps records to domain entities.

## Requirements
- Java 17+
- Maven
- Docker (optional, for running in containers)

## Getting Started

### Build the Project
Use Maven to clean and package the application:
```bash
mvn clean package
```

### Run the Application
Run the packaged JAR:
```bash
java -jar target/contact-manager-pro.jar
```

### Run Tests
To run all 172 tests (unit, repository, integration, HTTP API, and console-view tests):
```bash
mvn test
```

## Running with Docker

### 1. Build the image
```bash
docker build -t contact-manager-pro:local .
```

### 2. Run the container interactively
The app is a console tool — it reads from `System.in` in a loop, so the run command needs `-it` (interactive + TTY) for the menu to work. Without `-it`, the container will start and immediately exit because there's no TTY for the menu to read from.
```bash
docker run -it --rm contact-manager-pro:local
```

### 3. Run with host persistence
Every runtime-mutable file the app produces or consumes (the SQLite database and its WAL/SHM files, the audit log and its rotated `.1`/`.2`/`.3` generations, the export CSV, the legacy import CSV and its `.bak` rename) lives under `/app/data` in the container, because the image's `WORKDIR` is set there. Mount a host directory to that path so all of those files survive container restarts:
```bash
docker run -it --rm -v $(pwd)/data:/app/data contact-manager-pro:local
```
A named volume works the same way (`-v cm-data:/app/data`); both are valid runtime choices and the image supports either.

Note on the legacy `contacts.csv` migration: if a `contacts.csv` is present in the bind-mounted directory on first run, the one-shot importer will read it and rename it to `contacts.csv.bak`. The rename only happens once per file, so dropping a fresh `contacts.csv` into the host directory and re-running will not re-trigger the migration unless the renamed `.bak` is removed. This matches the local behavior.

### Docker — security stance
The container runs as root by default (no `USER` directive in the Dockerfile). This is a deliberate choice for a local single-user console tool, not an unstated default:
- A compromised process inside the container would have access to the bind-mounted host directory, but the threat surface is the same as running the JAR directly on the host — in the default console mode there is no network listener, no untrusted input pipeline, and no service exposed to other users. (The optional `--server`/`--hybrid` HTTP modes intentionally add a listener; they are never enabled implicitly.)
- Adding a non-root user would require a `USER` directive plus ownership handling for the bind mount, which is a real new permission boundary the user has to debug. The cost is concrete (UID mismatches, `chown` directives, sticky-bit edge cases on WAL files) and the benefit is abstract (defense in depth for a tool with no remote attack surface).
- If the threat model changes — e.g., the tool ever imports untrusted CSVs from third parties, runs on a multi-tenant host, or is exposed via a network listener — the right answer is to add a non-root `USER` directive at that point, not preemptively.

### Why the Dockerfile is multi-stage
The build stage uses `maven:3.9-eclipse-temurin-17` (~600 MB) to compile and package the fat JAR. The runtime stage uses `eclipse-temurin:17-jre` (~250 MB), copying only the built JAR. The size difference is real, not cargo-culted: shipping the JDK and the full Maven cache in the runtime image would add ~400 MB of unused binaries to every `docker pull`. The `target/contact-manager-pro.jar` is the only artifact that crosses the stage boundary.

The build context is scoped with `COPY pom.xml ./` and `COPY src ./src` rather than `COPY . .`, so runtime artifacts from the working directory never enter the image; a `.dockerignore` additionally excludes `target/`, `.git/`, IDE directories, and `audit.log` from the context.

## Notes
- Database and audit log files are generated automatically in the current execution folder.
- Validation checks require every contact to have at least one phone number or email address.
- Archived contacts are protected from accidental modifications unless they are explicitly restored first.

## Trade-offs Kept on Purpose

This is a single-user embedded-SQLite console tool. The following choices are deliberate and not planned to change:

- **Single shared JDBC connection** (`SqliteContactRepository`): connection pooling and statement caching solve problems this tool doesn't have. WAL mode gives durability without them.
- **No service-level transaction demarcation** beyond the transactional batch paths (bulk import via `saveAll`, batch delete/import-undo via `deleteAllById`): every other write is a single statement that commits atomically on its own.
- **`ValidationException` is unchecked** and carries both parse and business-rule errors: checked exceptions would force ceremonial `throws` clauses through five layers for no functional gain at this scale.
- **`Command` holds a direct repository reference** rather than receiving it via DI: standard for the Command pattern at this scale; the dependency graph is small and explicit.
- **CSV import is one-shot and read-only**: the legacy `FileContactRepository` was removed; a small one-shot `CsvImporter` reads the legacy 9-field schema at first boot, the file is renamed to `.bak`, and SQLite is the only supported storage from then on.

## Mutation Testing — Status

A PIT one-shot mutation run was attempted against the domain layer in this session. The tooling did not run successfully on the development environment: PIT versions 1.15.8, 1.16.1, and 1.17.0 all failed with `Created 0 mutation test units in pre scan` followed by `No mutations found`, including with a single explicit class FQN as the target class filter. The plugin and its JUnit 5 support dependency were added to `pom.xml` and removed again after the failure was confirmed across versions. The PIT configuration is not part of the build.

What was produced instead is a **manual mutation analysis** of the domain layer: the most likely PIT-style mutations of `PhoneNumber`, `Email`, and `Contact` were enumerated and each checked against the assertions in the property tests and the existing unit tests. This is materially weaker than an actual mutation-testing tool running bytecode mutants against the suite — it is a human reasoning about what *should* survive, performed by someone who already knows the code. The two should not be conflated. If a future session wants tool-verified mutation coverage, PIT will need a working classpath setup on the build environment first.

Findings from the manual analysis (see commit history for full table):
- All conditional-boundary, null-check, normalization, dedup, and invariant mutations on the domain classes are killed by either the property tests or the existing `ContactTest` unit tests.
- The `Contact.removeEmail` invariant check had no direct test analogue to `removingLastPhoneShouldThrowException`; the missing test was added as `removingLastEmailShouldThrowException`, closing the gap.
- The three `Comparator` factories on `Contact` (`comparingByName`, `comparingByCreatedAtAsc`, `comparingByUpdatedAtDesc`) were unused in production and survived mutation testing only because nothing called them. They were removed as dead code, not as a test gap. They predated this session (shipped in the initial commit); the manual mutation analysis surfaced them, but they are not work introduced by this round.
