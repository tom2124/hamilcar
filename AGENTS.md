# Hamilcar — project overview, diagnostic notes and implementation plan

> Pivot: implementation language is **Kotlin** (JVM) with a **React (TypeScript)** web UI.
> Everything below reflects that. Nothing is code yet except the Phase-0 skeleton (see §9).

---

## 1. Project overview

- **Name:** hamilcar
- **Purpose:** A testing utility for OPC-UA clients and servers. It embeds a highly
  configurable OPC-UA **server** and **client** (both built on Eclipse Milo) that people
  can drive to test *other* servers/clients, exposed through a lightweight web interface.
- **Tech stack decisions:**
  - Language: **Kotlin** (server-side, JVM 21) + **TypeScript/React** (web UI).
  - Build: **Gradle** (Kotlin DSL, 9.x), plugins:
    - `org.jetbrains.kotlin.jvm` (Kotlin 2.0.x)
    - `application`
    - `com.gradleup.shadow` v9.6.1 (uberjar)
    - committed `gradlew` + `gradle/wrapper/gradle-wrapper.properties`
  - Web framework: **Ktor** (ktor-server-core, ktor-server-netty, ktor-server-content-negotiation,
    ktor-serialization-kotlinx-json, ktor-server-cors, ktor-server-status-pages). Lightweight, fits the container.
  - Server libs:
    - `org.eclipse.milo:milo-sdk-server:1.2.0-RC3` (embedded OPC-UA server)
    - `org.eclipse.milo:milo-sdk-client:1.2.0-RC3` (embedded OPC-UA client)
  - State: SQLite (`org.xerial:sqlite-jdbc` v3.54.1.0). Access via raw JDBC in Phase 0;
    optional upgrade to Exposed later.
  - Config/API language: **JSON** everywhere (server config, client config, dynamic node
    model, UI <-> backend protocol). kotlinx.serialization. (EDN dropped with the Clojure pivot.)
  - Validation: kotlinx.serialization + manual checks (or `kotlinx.serialization` schemas).
  - Web UI: **React 18 + TypeScript**, built with **Vite**, served as static assets by Ktor.
  - Frontend location: `frontend/` (Vite project); build output copied into `src/main/resources/static`.
- **Delivery:** Docker — single all-in-one container (`eclipse-temurin:21-jre-alpine`,
  user `hamilcar` non-root), web on **:8080**, OPC-UA on **:4840**, data volume `/opt/hamilcar/data`.

---

## 2. This file (AGENTS.md)
This file should be updated with information about any significant changes or architecture decisions after making them.

## 3. Scope

### 3.1 Embedded OPC-UA **server** (core) — `org.eclipse.milo:milo-sdk-server:1.2.0-RC3`
- Variable nodes: scalar types (double, float, long, int, uint, byte, sbyte, bool, string, byte[],
  etc.), string arrays; folders/groups.
- Security config (§5.1): security policies, self-signed cert generation, optional provided certs
  dir, user accounts with roles.
- Events & alarms: periodic sampling of watched nodes; alarm states (ack/confirm, severity),
  multiple event types.
- Dynamic nodes: runtime add/remove/update via API (and later UI).
- Server-side subscriptions: data changes propagated.
- Methods: callable server methods (Kotlin code).
- History: node values written to SQLite on change.

### 3.2 Embedded OPC-UA **client** (core) — `org.eclipse.milo:milo-sdk-client:1.2.0-RC3`
- Connect/disconnect to a given endpoint.
- Read, Write.
- Browse (tree of a node).
- Subscribe: data changes (monitored items) and events/alarms.
- Call methods.
- Diagnostics: session diagnostics + log capture.
- Timeouts/retries: configurable.

### 3.3 Web app (core, React)
- Server panel: configure/start/stop the single server; status, endpoints, errors, diagnostics;
  JSON editor for the namespace model.
- Clients panel: create/edit/start clients; connect; basic ops views (read results, browse tree,
  subscriptions).
- Live client view: tiles with latest values/alarms.
- Logs & diagnostics: per-server and per-client logs, tailable.

### 3.4 Stretches (later phases)
- Scenarios (multi-step, assertions, chains), runs + history browsing, reports (HTML, JUnit XML,
  CSV, artifact downloads), extra ops per scenario step.

---

## 4. Architecture decisions

### 4.0 Core principle — Diagnostics first
This tool exists to help engineers diagnose issues in their OPC-UA servers/clients.
Therefore **good diagnostic information and feedback for any error is essential** and
must be built into every layer:
- Every operation (connect, read, write, browse, subscribe, call, start/stop) must
  surface a meaningful error message to the UI and the logs, never fail silently.
- All exceptions are logged with full stack traces (server-side) and their message
  is returned in the API response (`{"error": "..."}`) so the UI can display it.
- The DB `logs` table is the single source of truth for per-target diagnostics;
  the UI tails it. stdout (run.log) is a secondary mirror.
- When in doubt, prefer more diagnostic output over less.

1. **Milo is the UA stack of record.** Both server and client wrap Eclipse Milo.
2. **JSON is the config/API language.** Native to Kotlin (kotlinx.serialization) and React.
3. **SQLite for persistence.** One file in the data dir; schema small (§6).
4. **Polling first, websockets as upgrade.** Phase-1 UI uses polling `/api/*` endpoints.
5. **No UI auth (core).** Localhost-style tool.
6. **One app process**: JVM serves Ktor HTTP (UI + `/api/*`) and manages embedded UA
   servers/clients. No sidecars.
7. **Logs go to SQLite.** App-level logs and per-server/client diagnostics in `logs` table.
8. **Milo/Netty debug logging suppressed** via `src/main/resources/logback.xml` (root INFO, milo/netty WARN).
9. **All operation failures are logged** (SLF4J + DB logs table) with full stack traces.
10. **State reset on startup**: Server status → "stopped", all client statuses → "stopped" with "disconnected on startup" error.
8. **Security defaults:** server trusts any client cert by default; security policies configurable;
   endpoint certificates self-signed by default or user-provided.
9. **Single server instance** (see §10).
10. **Container runs as non-root `hamilcar`**, data at `/opt/hamilcar/data`.

---

## 5. Security model (core)

### 5.1 Server endpoint security
- Security policies: `None`, `Basic256`, `Basic256Sha256`, `Aes128Sha256`, `Aes256Sha256`,
  `ECDSA-P256Sha256`, `ECDSA-P521Sha256`, `X25519Sha256` (subset as available by Milo).
- Certificates: self-signed generated by server (default) or user-provided certs dir.
- Users: accounts `{"name", "password", "roles"}`; UA auth over secured endpoints.
- Trust lists: not in core (future).

### 5.2 Web auth — none (core).

### 5.3 Client connect config
- endpoint URL, policy, user/password, timeouts, retries.

---

## 6. DB schema (core)

```sql
-- ---------------------------------------------------------------- server (singleton)
CREATE TABLE IF NOT EXISTS server (
  id           INTEGER PRIMARY KEY CHECK (id = 1),
  name         TEXT NOT NULL,
  port         INTEGER NOT NULL,
  security     TEXT NOT NULL,     -- JSON
  namespaces   TEXT NOT NULL,     -- JSON: node model (§9.1)
  status       TEXT NOT NULL,     -- created|starting|running|stopped|error
  error_text   TEXT,
  alarms       TEXT NOT NULL DEFAULT '{}',
  created_at   TEXT NOT NULL,
  updated_at   TEXT NOT NULL
);

-- ---------------------------------------------------------------- clients
CREATE TABLE IF NOT EXISTS clients (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  name         TEXT NOT NULL UNIQUE,
  endpoint     TEXT NOT NULL,
  config       TEXT NOT NULL,     -- JSON
  status       TEXT NOT NULL,
  last_error   TEXT,
  created_at   TEXT NOT NULL,
  updated_at   TEXT NOT NULL
);

-- ---------------------------------------------------------------- logs
CREATE TABLE IF NOT EXISTS logs (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  target       TEXT NOT NULL,     -- "server" or "client/<id>"
  level        TEXT NOT NULL,
  message      TEXT NOT NULL,
  created_at   TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS logs_target_idx ON logs(target, id);

-- ---------------------------------------------------------------- history (node values)
CREATE TABLE IF NOT EXISTS node_history (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  server_id    INTEGER NOT NULL,
  node_id      TEXT NOT NULL,
  value        TEXT NOT NULL,     -- JSON
  created_at   TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS node_history_server_idx ON node_history(server_id, node_id, id);
```

---

## 7. Project structure (sketch)

```
hamilcar/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradlew, gradle/wrapper/gradle-wrapper.properties
├── src/main/kotlin/hamilcar/
│   ├── Main.kt
│   ├── Config.kt
│   ├── state/
│   │   ├── Db.kt
│   │   ├── ServerRepository.kt
│   │   ├── ClientRepository.kt
│   │   └── LogRepository.kt
│   ├── server/ServerManager.kt
│   ├── client/ClientManager.kt
│   └── api/
│       ├── Routes.kt
│       └── Dtos.kt
├── src/main/resources/
│   ├── schemas.sql
│   └── static/                  # Vite build output (gitignored build artifact)
├── frontend/                     # React + Vite project
│   ├── package.json
│   ├── vite.config.ts
│   ├── index.html
│   └── src/
├── Dockerfile
├── .gitignore
└── docs/
```

---

## 8. Build file sketches

### 8.1 `build.gradle.kts`

```kotlin
plugins {
    kotlin("jvm") version "2.0.21"
    application
    id("com.gradleup.shadow") version "9.6.1"
}

group = "hamilcar"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://repo.clojars.org/")
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib")
    implementation("io.ktor:ktor-server-core:3.0.0")
    implementation("io.ktor:ktor-server-netty:3.0.0")
    implementation("io.ktor:ktor-server-content-negotiation:3.0.0")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.0.0")
    implementation("io.ktor:ktor-server-cors:3.0.0")
    implementation("io.ktor:ktor-server-status-pages:3.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("org.eclipse.milo:milo-sdk-server:1.2.0-RC3")
    implementation("org.eclipse.milo:milo-sdk-client:1.2.0-RC3")
    implementation("ch.qos.logback:logback-classic:1.5.6")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application { mainClass.set("hamilcar.MainKt") }

tasks.test { useJUnitPlatform() }

// Copy Vite build output into resources before processing
tasks.processResources {
    dependsOn("frontendBuild")
}
tasks.register<Exec>("frontendBuild") {
    workingDir = file("frontend")
    commandLine("npm", "run", "build")
}
tasks.register<Exec>("frontendInstall") {
    workingDir = file("frontend")
    commandLine("npm", "install")
}

shadowJar {
    archiveFileName.set("hamilcar.jar")
    manifest { attributes["Main-Class"] = "hamilcar.MainKt" }
    mergeServiceFiles()
}
```

### 8.2 `frontend/vite.config.ts`

```ts
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  plugins: [react()],
  build: { outDir: '../src/main/resources/static', emptyOutDir: true }
})
```

### 8.3 `Dockerfile` (multi-stage) + `docker-compose.yml`

`docker-compose.yml` provided for easy testing (named volume `hamilcar-data` so the
non-root `hamilcar` user keeps write access). For bind mounts, ensure the host directory
is owned by the container's `hamilcar` uid/gid (or chown it) — otherwise SQLite cannot
open the DB file.

`Dockerfile` is multi-stage: it builds both the frontend (Node + Vite) and backend
(Gradle + shadowJar) from source, then copies the single `hamilcar.jar` into the
`eclipse-temurin:21-jre-alpine` runtime image.

```dockerfile
FROM eclipse-temurin:21-jre-alpine

ENV HAMILCAR_DATA_DIR=/opt/hamilcar/data \
    HAMILCAR_WEB_PORT=8080 \
    HAMILCAR_SERVER_PORT=4840

RUN adduser -S hamilcar && mkdir -p /opt/hamilcar && chown -R hamilcar:hamilcar /opt/hamilcar
USER hamilcar

COPY build/libs/hamilcar.jar /opt/hamilcar/hamilcar.jar

EXPOSE 8080 4840
VOLUME ["/opt/hamilcar/data"]

ENTRYPOINT ["java", "-jar", "/opt/hamilcar/hamilcar.jar"]
```

---

## 9. Implementation plan (phases)

**Phase 0 — skeleton (✅ done):** Gradle + Kotlin project, Ktor server on :8080,
SQLite init + schema, singleton server row, client CRUD, logs, static UI shell, Dockerfile,
Vite frontend build wired into Gradle. Smoke test: `docker run` → `GET /` 200, `GET /api/server`
returns config.

**Phase 1 — Core UA server (M1, ✅ core done):** Milo OpcUaServer wrapper, certs, security endpoints,
namespace model (JSON) → DynamicService tree (folders, scalars, arrays, methods), dynamic
node ops, history writes.

**Phase 2 — Server alarms/events (M2, ✅ done):** sampling engine, ExclusiveLevelAlarm (high/high-high/low/low-low), event notifier wired, condition manager registration, scheduled evaluation every 1s. Alarm config via `alarms` JSON column.

**Phase 3 — Core UA client (M3, ✅ core done):** MiloClient wrapper with connect/disconnect,
read/write/browse, data-change subscriptions (monitored items + cached latest value),
call method, diagnostics. Client registry in ClientManager; config in DB `clients` table.

**Phase 4 — Web app basics (M4, ✅ done):** React UI: server panel (structured editors for
security/namespaces/alarms, start/stop/save, status, diagnostics), clients panel (structured
create form, connect/read/write/browse/subscribe/live value tiles/diagnostics), logs panel
(tailable, target selector). Polling-based.

**Known UI limitations:** none currently tracked. Method invocation landed — see §20.

**Phase 5 — Polish (M5) REMOVED** — see new task below.

**Phase 6+ — Stretches:** scenarios, reports, extra features (see §10).

---

## 9.1 JSON node model (core)

```json
{
  "folders": { "app": "Application folder" },
  "vars": {
    "app/temp": { "type": "double", "initial": 21.5, "description": "ambient temp" },
    "app/mode": { "type": "string", "initial": "idle" },
    "app/pressure": { "type": "double[]", "initial": [1.01, 0.99, 0.5] },
    "app/valid": { "type": "bool", "initial": false }
  },
  "methods": {
    "app/echo": { "params": [{ "name": "msg", "type": "string" }] }
  }
}
```

- `type` is a scalar keyword string (`"double"`, `"int"`, `"uint"`, `"byte"`, `"sbyte"`,
  `"bool"`, `"string"`, `"float"`, `"long"`) or an array `"double[]"`.
- Nodes get NodeIds of standard form (`i=42`, `ns=1;s=...`).

---

## 10. Assumptions

1. **Single server instance:** only one OPC-UA server instantiated at a time (config + runtime).
   Port from `HAMILCAR_SERVER_PORT` (default 4840) or UI field; error if busy.
2. **JSON shape of node model:** §9.1.
3. **Live-view transport:** polling first; websockets upgrade later.
4. **Env vars:** `HAMILCAR_WEB_PORT` (8080), `HAMILCAR_SERVER_PORT` (4840),
   `HAMILCAR_DATA_DIR` (/opt/hamilcar/data).
5. **Server UA auth:** default trust-any (dev), credentials via `users` JSON.
6. **First milestone tag:** `v0.1.0` when Phase 1 (M1) lands.
7. **History retention:** unbounded by default.
8. **Kotlin/JS for UI?** No — React via Vite (TypeScript). Simpler and standard.

---

## 11. Testing & quality plan (core)

Implemented (JUnit 5, `./gradlew test`):
1. `hamilcar.state.DbTest` — schema creation (server/clients/logs/node_history tables).
2. `hamilcar.integration.ServerSmokeTest` — in-process server start, client connect, read
   (21.5), write (99.5), read-back (99.5).

Planned:
1. **Unit tests:** JSON node model → tree validation; DB CRUD round trips; JSON round-trip.
2. **Integration tests:** browse/subscribe/call; history writes; alarms fire events.
3. **UI smoke (docker):** `docker run` → `GET /` 200, `GET /api/server` returns config;
   update via `PUT /api/server` → start → `GET /api/server/state` shows running.
4. **CI (phase 5):** GitHub Actions with `./gradlew test`.

`tasks.test` uses up to two forks (measured fastest; six made the 10 s alarm wait flaky).
Each test class owns a distinct OPC-UA port in 4841-4860, its own `@TempDir` and its own
JVM-wide `Db`, so forks share nothing; new integration classes must pick ports outside
that range. `org.gradle.parallel` is set but has no effect on this single-module build.
`org.gradle.caching` and `org.gradle.configuration-cache` are enabled too: a clean
`test` restores compile/test outputs from the local build cache, and the Dockerfile runs
`frontendInstall` (not plain `npm ci`) so the task history survives into `shadowJar`.
Configuration-cache-incompatible closures (e.g. `file(...)` inside `onlyIf`) must be
replaced by declared task inputs/outputs.

---

## 12. Release & versioning

- SemVer tags: `v0.1.0` baseline at M1, then `v0.2.0`, etc.
- `scripts/release.sh <tag>` runs `./gradlew test` (backend tests plus the Vite
  typecheck/bundle via `processResources`), tags/pushes `<tag>`, then builds and pushes
  the multi-arch image to `ghcr.io/tom2124/hamilcar:<tag>` and `:latest`. The tag is
  passed as `APP_VERSION` and recorded in the image's OCI labels. Requires at least one
  commit and a buildx builder (`hamilcar-builder`, created/reused automatically).
- The Docker build stage is pinned with `--platform=$BUILDPLATFORM`: the jar is
  architecture-independent (SQLite and Jansi bundle natives for every platform), so the
  multi-arch release compiles once on the host and only builds the tiny Alpine JRE runtime
  stage per architecture. Do not remove it without checking for native build outputs.

---

## 14. Replace all JSON configuration with user-friendly UI — ✅ done (2026-11-22)

**Priority: High**

The entire UI currently uses raw JSON textareas for all configuration:
- Server security (policies, users, certs)
- Namespaces / node model (folders, variables with types/descriptions/initial values, methods)
- Alarms (limits, severities, deadbands)
- Client connection config (security policy, auth, timeouts)

**Goal:** Replace all raw JSON textareas with structured, validated, user-friendly forms.

**Requirements:**
- Type-aware editors for variables (dropdown for type, appropriate input for initial value)
- Array editors for string[]/double[] etc. (add/remove/reorder items)
- Form validation with inline errors (required fields, type mismatches, duplicate names)
- Schema-aware: generate JSON from form, validate against schema before submit
- Method parameter editor (name, type, description) with add/remove
- Alarm config: limit fields only shown for applicable alarm types, severity dropdowns

**Implementation approach:**
- Create reusable form components in React (TypeScript) with Zod/yup validation
- JSON still stored in DB, but generated from form state on submit
- On load, parse JSON to form state (with error handling for malformed JSON)
- "View JSON" toggle for power users

**Affected UI areas:**
- Server panel: Security tab, Namespaces tab, Alarms tab
- Client create/edit modal: Config tab

### Implementation (2026-11-22)
- `frontend/src/forms/model.ts` — plain-TypeScript parse/serialize/validation for namespaces,
  alarms, security and client config (no form-library dependency). Emits the same JSON shapes
  the server consumes.
- `NamespaceEditor` — folder/variable/method rows; type dropdown; scalar initial editors
  (bool select, numeric/string input); array editors with add/remove/reorder; method parameter
  rows (name/type/description).
- `AlarmsEditor` — source datalist from configured variables, per-limit fields, severities,
  shared/high/low deadbands; validates at least one limit and unknown sources.
- `SecurityEditor` — policy checkboxes sourced from the new `GET /api/server/policies`,
  username accounts with roles, optional certificate directory.
- `ClientConfigEditor` — policy, username/password, request timeout; replaces the raw config
  input on client creation (clients stay immutable after creation by decision).
- Validation: inline field errors plus a summary; Save blocks and reports the first issues.
  Malformed JSON falls back to a raw textarea with the parse error; a "Raw JSON" toggle is
  available per server tab for power users.
- Server support added alongside the UI: method model `params` are published as OPC-UA
  `InputArguments`; client `requestTimeoutMs` is honoured; `SecurityPolicies.supported` is the
  single source for policy names.
- Verified in a live browser: add/save folder+variable+method, InputArguments visible via
  browse, security policies/users persisted, alarm persisted, validation blocks an empty path,
  malformed JSON fallback recovers, client created with structured config and connected.

---

## 15. Show variable types in browse tree — ✅ done (2026-11-22)

**Resolution: Option C — browse + one batched Read.**

**Investigation findings (Milo 1.2.0-RC3):**
1. The OPC-UA Browse service never returns attributes; `ReferenceDescription` carries only
   browseName/displayName/nodeClass/referenceType/typeDefinition. → Option A is out.
2. Milo's `AddressSpace.browseNodes()` returns full `UaNode`s (with DataType), but internally
   issues one Read per referenced node (N+1) and silently **drops** nodes whose attribute read
   fails — unacceptable for a diagnostics tool.
3. `OpcUaClient.read()` accepts arbitrary `ReadValueId`s, so DataType + ValueRank for **all**
   Variable children can be fetched in a single batched Read.

**Implementation (`MiloClient.browse()`):**
- Browse as before, then one batched Read of `AttributeId.DataType` + `AttributeId.ValueRank`
  for all Variable-class children → 2 round-trips per tree expansion total, no N+1.
- DataType NodeId → display name: static map of the ns=0 built-ins (`"i=11"` → `Double`);
  custom types (enums/structs) resolved via the address space (Milo's NodeCache makes repeats
  free); final fallback = parseable NodeId string.
- ValueRank >= 0 → display name gets `[]` appended (e.g. `Double[]`); rows also carry the raw
  `valueRank` for diagnostics.
- Enrichment is best-effort: on failure it logs a warning and returns un-enriched rows —
  browse never fails because of it.
- API change: browse rows now include `dataType` (display string) and `valueRank` (raw, string)
  for Variable nodes only; other node classes unchanged.
- UI: `BrowseTree` (ClientsPanel.tsx) renders `dataType` in accent color next to Variable names.
- Tests: `ClientIntegrationTest.clientBrowses` asserts `Double`/`String`/`Double[]`
  (valueRank -1/1) and that non-Variable rows carry no `dataType`.
- Gotcha found while testing: the test fixture passes the namespace model in two places
  (`ServerRepository.updateConfig` AND the `HamilcarServer` constructor) — both must be edited.

### 15.1 Expand/collapse arrows based on ground truth, not node class — ✅ done (2026-11-22)

**Problem:** the tree showed expand arrows based solely on node class
(Object/Folder/ObjectType/Method). Wrong in both directions: Variables like `ServerStatus`
have children but got no arrow, and childless Objects got a useless arrow.

**Solution — batched per-child Browse probe (ground truth):**
- After the normal browse of a parent, one extra Browse *service call* carries a
  `BrowseDescription` per child (Forward, `HierarchicalReferences`, include subtypes — the
  exact reference set tree expansion requests). Each result's reference count says whether
  that child really has children. No heuristics, no N+1.
- `resultMask=BrowseName` keeps the payload minimal; `maxReferences=0` (Milo client
  convenience default) means full reference lists and **no server-side continuation points**.
- Chunked at 250 per call (Milo's default `MaxNodesPerBrowse`); a probe failure degrades
  gracefully — no `hasChildren` key in the rows.
- API: browse rows now include `hasChildren` (`"true"`/`"false"` string, like the rest of the
  row map). Total cost per expansion: browse + probe + (optional) DataType/ValueRank read.
- UI (`BrowseTree`): arrow visibility = `hasChildren` flag when present; the old node-class
  check remains only as fallback for when the probe failed.
- Tests: `clientBrowses` asserts Hamilcar folder → `"true"`, leaf variable `temp` →
  `"false"`, and `ServerStatus` (i=2253 children) → `"true"` with `dataType`
  `"ServerStatusDataType"` (also covers custom DataType resolution).

---

## 16. Server name reverting to "default" on Start — ✅ fixed (2026-11-22)

**Symptom:** editing the server name, then pressing Start, sometimes reverted the name
to `default`.

**Root causes (two, both fixed):**
1. **UI clobber:** `start()` posted `/server/start` and then called `refresh()`, which
   replaced the whole form state with the DB row — discarding unsaved name/port edits.
   The server then started with the *old* name (it is the endpoint path: `/lab-a`).
   `stop()` had the same clobber.
2. **Backend foot-gun:** `PUT /api/server` defaulted every missing field
   (`body["name"] ?: "default"`), so any partial body silently reset fields.

**Fixes:**
- `hamilcar.api.ServerUpdate.merge(current, body)`: missing fields keep current DB values;
  validates name (non-blank, no `/` since it is the endpoint path), port (1..65535),
  and JSON-object fields (accepts string-encoded JSON or embedded objects, rejects
  malformed/non-object). Route returns **400** with the reason on invalid input.
- `ServerPanel`: tracks `dirty` (incl. `dirtyRef`), `refresh()` skips while dirty,
  **Start saves pending edits first** (aborts if the save fails), status/error render
  from the polled `/server/state` DB row, and a yellow "Unsaved changes" banner appears.
- Tests: `hamilcar.api.ServerUpdateTest` (10 cases). Live smoke via curl confirmed:
  partial PUT preserves name; rename → `POST /start` → endpoints use `/lab-a`;
  invalid name → 400 and config unchanged.
- Note: there is **no auto-save on start** beyond the above — edits are persisted only by
  Save or by Start; the banner makes that explicit.

---

## 17. Rapid development workflow

### Recommended (host, no Docker for dev): Option B
- Terminal 1: `JAVA_HOME=/lib/jvm/java-21-openjdk HAMILCAR_DATA_DIR=/tmp/opencode/hamilcar-data HAMILCAR_WEB_PORT=8080 java -jar build/libs/hamilcar.jar` — starts the backend (fat jar built with `./gradlew shadowJar`)
- Terminal 2: `cd frontend && npm install && npm run dev` — Vite on `:5173`, proxy `/api` → `localhost:8080`
- Open `http://localhost:5173` — Vite proxies `/api` → `localhost:8080`.
- Connect clients to `opc.tcp://localhost:4840/milo`.

### Option A: Full docker compose (hot-reload frontend, **only when explicitly requested**)
`docker compose up` starts two containers:
- `hamilcar` — backend on `:8080` + `:4840` (rebuild image after Kotlin changes).
- `hamilcar-frontend` — Vite on `:5173`, proxy `/api` → `hamilcar:8080`.
Open `http://localhost:5173`, connect clients to `opc.tcp://hamilcar:4840/milo`.

### Option C: Backend in Docker + frontend on host
- `docker compose up hamilcar` — backend on `:8080`/`:4840`.
- Host: `cd frontend && npm install && npm run dev` — Vite on `:5173`, proxy `/api` → `localhost:8080`. Connect to `opc.tcp://localhost:4840/milo`.

### Notes
- The Vite proxy target in `frontend/vite.config.ts` defaults to `localhost:8080` (Option B/C). For Option A (container), override with `VITE_API_TARGET=http://hamilcar:8080` or edit the config.
- For Option A, `node_modules` is a named volume (`frontend_node_modules`); no root-owned files on host.
- **We do NOT use `./gradlew run` for testing**. Backend is tested by building a fat jar (`./gradlew shadowJar`) and running it manually with `java -jar build/libs/hamilcar.jar`.

### Rebuilding the production image
`docker build -t hamilcar:latest .` — multi-stage build compiles both frontend (Vite) and backend (Gradle shadowJar). No hot-reload.

### Logs
- Logs are cleared on application restart (`Db.clearLogs()` called in `Main.kt` after schema init).
- The Logs tab target dropdown lists `server` and `client: <name>` for each existing client (no manual client ID entry).

---

## 18. How to use this file

- Update `._agent_notes.md` as the project evolves. Phase completion = each milestone (M1..M5)
  with a summary section in §9. New questions/decisions → append to §10.

---

## 19. Cleanup pass (2026-11-22)

Scope: remove dead weight and fix defects that needed no product decisions.

### Removed
- `README.md` (deleted on request).
- `resources/public/index.html` — pre-Kotlin (Pedestal/Clojure) shell referencing `/js/app/main.js`.
- Duplicate `.shadow-cljs` entries in `.dockerignore`; unused `CreateClientRequest` DTO;
  unused `MiloClient.address()`, `HamilcarNamespace.getFolderNodes()`, unused imports.
- Deprecated `org.eclipse.milo...Identifiers` replaced with `NodeIds` everywhere.

### Build / deploy
- One frontend build path: Gradle `processResources -> frontendBuild`; `frontendInstall` uses `npm ci`.
- Dockerfile drops the duplicate manual Vite build, copies `package-lock.json`, keeps dependency caching.
- CI: `setup-node` (npm cache) plus `./gradlew test shadowJar` only; no duplicate frontend build.
- `.dockerignore` excludes nested `node_modules` and host-built `src/main/resources/static`.
- Vite proxy now honours `VITE_API_TARGET`; compose frontend container sets it to `http://hamilcar:8080`
  (previously the documented override did not exist).

### Fixed
- Startup: `Db.seedServer()` runs before the status reset, so a fresh DB ends `stopped`, not `created`;
  the unreachable `while (true)` loop after Ktor `start(wait = true)` is gone.
- `ServerManager.start()` validates `security`/`namespaces`/`alarms` JSON, rejects unknown security
  policies (never silently falls back to `None`), shuts down a half-started server, returns the
  reason in the API response and sets DB status `error`.
- `addNode` / `removeNode` return failure reasons (`server is not running`, `node not found`, exception text).
- Client connect verification failure disconnects the just-created session/poller (no leak);
  duplicate connect is rejected.
- `write` and `call` check OPC-UA status codes and surface `Bad_*` failures instead of reporting success.
- Client configs with an unknown `securityPolicy` now fail connect with the supported list
  instead of silently falling back to `None` (shared `hamilcar.security.SecurityPolicies`).
- All client operations (read/write/browse/subscribe/call) log failures to the DB `logs` table.
- Re-subscribing to a node replaces and deletes the previous subscription.
- `DELETE /api/clients/{id}/subscribe?nodeId=...` exposes the existing unsubscribe capability.
- History filter deduplicated. Alarm config honours `lowDeadband` (and explicit `highDeadband` /
  `lowDeadband`; both default to `deadband`). Alarms referencing unknown variables log a warning.
- Logs panel polls with a ref-held offset instead of an offset state dependency (no timer churn).

### Tests
- `DbTest` now exercises `Db.connect/initSchema/seedServer` via the `HAMILCAR_DATA_DIR` system property.
- New `SecurityPoliciesTest`: supported names resolve; unknown names are rejected.
- Verified: full `./gradlew test`, `shadowJar`, and live API smoke (server/client read, write, browse,
  subscribe, unsubscribe, call, invalid-policy start, dead-endpoint connect, write to missing node).

### Open questions (need product input)
1. **ECC security policies**: Milo 1.2.0-RC3 supports ECC/RSA-DH policies, but `CertLoader`
   generates only an RSA keypair/cert. Exposing them needs per-key-type certificate generation
   and endpoint setup (deferred by decision).
2. **Versioning baseline**: the repo still has no commits or `v0.1.0` tag (deferred until the
   app is "good").


---

## 20. Method invocation UI (2026-11-23)

- Backend: `MiloClient.methodArguments()` browses the method's `InputArguments` property and
  decodes `ExtensionObject` values into `Argument`; `GET /api/clients/{id}/method?methodNodeId=...`
  returns name/dataType/valueRank/description.
- Typed calls: `POST /api/clients/{id}/call` accepts JSON values (numbers, booleans, strings,
  arrays), converts each per the method signature (Int32/Int64/UInt*/Float/Double/Boolean/
  String and one-dimensional arrays) and rejects argument-count mismatches.
- Array outputs render as `[a, b]` instead of Java array identity strings.
- Embedded server methods now echo their input arguments as outputs (testing semantics).
- UI: clicking a Method node in the browse tree opens "Invoke method" with one typed editor
  per argument (bool select, numeric input, string, JSON-array input). Indexed outputs are
  shown; failures show the server error.
- Browse clicks now carry the parent node id, required as `objectNodeId` for Call.
- Tests: `ClientIntegrationTest.clientCallsMethodWithTypedArguments` asserts signature names
  and types plus typed echo outputs. Browser-verified end to end.

---

## 21. Modal system and client tabs (2026-11-23)

- Added `frontend/src/Modal.tsx`: portal-based dialog with backdrop, click-outside/Escape close,
  body scroll lock, and title/footer slots.
- `ClientsPanel` restructured: horizontal row of client tabs (name + status) with a
  "+ New client" button. Active tab is highlighted.
- Client creation moved into a modal (name, endpoint, structured connection config); a
  successful create closes the modal, selects the new client, and clears the form.
- The main pane renders only the selected client; otherwise it shows a prompt (or an
  empty-state hint when no clients exist).
- Verified in the browser: modal opens/closes via Escape/Cancel, create selects and displays
  the new tab, switching tabs updates the detail pane.

---

## 22. Inline node read/write and client log dock (2026-11-23)

- Removed the standalone Read/Write panels from the client view.
- Added a fixed-height (220 px) client log dock pinned to the bottom of the client screen.
  It tails `client/<id>` logs for the selected client and follows tab changes. Newest entries
  render at the top; older entries stay toward the bottom.
- Browse-tree Variable rows now expose `[R]` and `[W]` actions:
  - `[R]` reads the node; the value appears in the client log.
  - `[W]` opens a small modal for the value, then writes; success/failure is logged.
- Backend now logs successful reads (`Read <node> = <value>`) and writes
  (`Write <node> = <value>`); failures were already logged with the reason.
- Client health polling previously logged `Status: running` every second; status entries are
  now written only on transitions, so the dock stays readable.
- Verified in the browser: tree expansion shows `[R]/[W]`, read logs the value, write updates
  the node and logs it, read-back reflects the new value, and status entries no longer spam.

---

## 23. Clients keyed by name (2026-11-23)

- `clients` table uses `name` as its primary key; the `id` column is gone.
- API routes use the name: `/api/clients/{name}/connect`, `/read`, `/write`, `/browse`,
  `/subscribe`, `/method`, `/call`, `/diagnostics`, and `DELETE /api/clients/{name}`.
  Creation rejects names containing `/`.
- Logs targets are `client/<name>`; runtime and status-dedupe maps are keyed by name.
- UI tabs, selection, actions, method invocation and the log dock all use client names;
  no numeric client ids remain.
- Tests: full suite passing.

---

## 24. Viewport layout fix (2026-11-23)

- App shell is pinned to `100vh` with `overflow: hidden`; the sidebar owns full height and the
  main pane scrolls independently (`overflow-y: auto`).
- Fixes the sidebar version label being pushed below the viewport on long pages, notably the
  Clients page with the fixed log dock.

---

## 25. Subscription table and modal method invocation (2026-11-23)

- Browse-tree Variable rows expose `[R]`, `[W]`, and `[S]`.
- `[S]` opens a modal for the publishing interval (default 1000 ms; validated >= 100 ms).
  Backend keeps one subscription per node with its interval; `GET /api/clients/{name}/subscriptions`
  returns node/interval/latest value, and `DELETE .../subscribe?nodeId=` removes one.
- The single Subscribe panel was replaced by a table under the browse tree (polled every 1 s)
  listing node, interval, latest value, and a Delete button. Implemented as a CSS grid with
  `minmax(0, 2fr)` text columns and a fixed 90 px action column, so long node ids/values wrap
  and the Delete button can never be pushed out.
- Method invocation now opens in a modal when a Method node is clicked; the inline panel is gone.
- Tests: `ClientIntegrationTest.clientSupportsMultipleSubscriptions` asserts two nodes with
  distinct intervals and removal of one.

---

## 26. Structured value formatting (2026-11-23)

- Reads and subscription latest values now decode `ExtensionObject` contents instead of
  dumping raw bytes. `Argument[]` renders as `[name: Type, ...]` (with `[]` for arrays).
- Arrays format recursively; unknown structures fall back to their decoded `toString`.

---

## 27. Server autostart and plain client-connect errors (2026-11-23)

- On startup the web engine starts first, then `ServerManager.start()` brings the UA server up
  with the persisted configuration (seeded defaults on a fresh data dir). Autostart failure is
  printed as one line and leaves the web UI running.
- Client connection failures now print a single stdout line
  `Client '<name>' failed to connect: <reason>` instead of a Milo/Netty stack trace. The DB
  log entry is unchanged.

---

## 28. No stack traces on stdout (2026-11-23)

- Logback pattern ends with `%nopex`, so no logger (ours, Ktor, Netty, Milo) can emit stack
  frames to the console.
- `hamilcar.Logging.reason()` renders an exception chain as one line
  (`message (cause: root message)`), with newlines collapsed.
- Client/server manager failures, Ktor `StatusPages`, and the JVM default uncaught-exception
  handler now print plain one-line diagnostics.

---

## 29. Type-aware writes (2026-11-24)

- `MiloClient.write` reads the target node's `DataType` and `ValueRank` before writing and
  converts the input string to the matching Variant: Boolean, SByte/UByte, Int16/UInt16,
  Int32/UInt32, Int64/UInt64, Float, Double, String, including typed arrays. Unknown types
  fall back to the previous inference.
- Server node model accepts `int16`, `uint16`, `int64`, `uint64` (plus existing aliases) with
  correct unsigned backing types; the UI type dropdown lists them.
- Tests: `ClientIntegrationTest.clientWritesUnsignedTypes` covers max UInt64 and UInt32 writes
  and read-back.

---

## 30. Namespace folders/variables table (2026-11-24)

- Folders and variables now share one editable table: Path, Type, Description,
  Initial value, Remove. Folder rows show a `folder` badge and no initial editor.
- Variable rows keep the type dropdown and type-aware initial editors (scalars, bool select,
  array item add/remove/reorder). Add buttons sit below the table; methods stay card-based.
- Verified: editing `app/temp` initial to 25.5 and saving persisted the new JSON.

---

## 31. JSON array initial values (2026-11-24)

- Array-typed variables now use one JSON array input instead of per-item editors.
- Values are validated and coerced element-wise to the declared base type; invalid JSON or
  element types block Save. Invalid text is preserved in the draft so validation can see it.
- Verified: `["3","4"]` coerced and saved as `[3,4]`; `[1,"x"]` for `double[]` blocked Save
  and left the persisted value unchanged.

---

## 32. Server configuration presets (2026-11-24)

- New fourth configuration tab, **Presets**. It saves the current server configuration
  (port, security, namespaces, alarms) under a name, lists saved presets, loads one into the
  saved server config, and deletes user presets. Loading takes effect on the next server start.
- Storage: `server_presets` table with a `built_in` flag. Built-in presets cannot be
  overwritten or deleted (repository-enforced and covered by tests); the UI disables their
  Delete button and shows a badge.
- API: `GET /api/server/presets`, `GET /api/server/presets/{name}`,
  `POST /api/server/presets` (upsert), `POST /api/server/presets/{name}/apply`,
  `DELETE /api/server/presets/{name}`.
- Verified in the browser: save `prod-like`, change the port, load the preset (port restored
  and form refreshed), delete the preset (confirm + empty state).
- Tests: `PresetRepositoryTest` (CRUD, overwrite, built-in protection).

---

## 33. Preset auto-restart and clean shutdown (2026-11-24)

- Loading a preset while the UA server is running now restarts it automatically through
  `ServerManager.restart()` (stop + start against the updated saved config). The apply response
  reports `restarted` and any restart failure; the UI shows "server restarted" or the failure.
- Verified live: saved port 14864 as a preset, changed the saved port to 14865 while running,
  loaded the preset -> `{ok:true,restarted:true}`, config back to 14864, server running again
  and serving endpoints.
- SIGTERM now shuts down cleanly: an explicit `hamilcar-shutdown` hook stops the UA server, and
  the uncaught-exception handler ignores shutdown-hook threads and never throws while logging.
  Verified with `kill -TERM`: process exits, log contains no exception or `NoClassDefFoundError`.

---

## 34. Variable simulation functions (2026-11-24)

- Variables can carry `"function": "<expression>"` in the namespace model:
  `sin|cosine|square|triangle|random|ramp(min, max, periodSeconds)` and
  `randOf([values], periodSeconds)`. Periods are seconds; waves update at 100 ms,
  `random`/`randOf` resample once per period.
- UI: the variable table has a **Simulation** column. Selecting a function expands a
  parameter row (min/max/period, or JSON value list + period). The initial value is
  replaced by a "simulated" badge. Function choices are filtered by type: numeric
  types get all waveforms, string/bool get `randOf`, arrays get none.
- Types: waveform/random/ramp require a scalar numeric type; `randOf` requires list
  values compatible with the declared scalar type (strings, booleans or numbers).
- Validation runs in the UI and in `ServerUpdate` (PUT /api/server), rejecting unknown
  functions, bad periods, min > max, wrong list shapes/types, and arrays.
- Simulated writes suppress `node_history` recording, so 10 Hz waveforms do not flood
  history. Subscription monitoring still receives updated values. Alarm evaluation stays
  on its original 1 s cadence; only waveform updates run at 10 Hz.
- A stale static initial on a simulated variable is ignored (server-side and when the UI
  serializes the model), so invalid leftover text cannot break server startup.
- Verified live through an OPC UA client: sine/cosine/square/triangle/random/ramp all
  changed correctly over time; string/bool `randOf` switched values; subscriptions
  received updates; node_history stayed empty for simulated nodes.
- Tests: `SimulationTest` (waveforms, random bounds, randOf, argument splitting,
  invalid expressions) and new `ServerUpdateTest` cases for server-side validation.

---

## 35. Built-in water treatment profile (2026-11-24)

- Shipped `src/main/resources/profiles/water-treatment.json` as a built-in preset named
  **Water treatment plant**. It is installed at startup via `PresetRepository.ensureBuiltIns()`
  (idempotent, `INSERT OR IGNORE`, `built_in=1`) after `Db.seedServer()`.
- Contents: 12 folders under `plant` (intake/pumps, filtration/filter1/filter2, chemical/tanks,
  distribution, quality, energy, controls), **52 variables**, **23 exclusive-level alarms**, and
  **10 methods** (pump start/stop, valve, backwash x2, dose, calibrate, setpoint, mode,
  acknowledge alarms). 46 variables use the simulation functions (waves/ramp/random/randOf);
  the rest are static fallback values.
- Alarm thresholds cover flow, pressure, turbidity, pump current/vibration, filter differential
  pressure, pH, chlorine residual, tank levels, distribution pressure/level, quality, conductivity,
  power and voltage, with severities and deadbands. Fixed alarm builder usage so a one-sided
  alarm only sets the deadband for the side that has a limit (previously high-only alarms failed
  with "SeverityLow/LowDeadband configured without LowLimit").
- Verified live: applying the preset restarts the server on port 4840; browse shows 12 Objects,
  52 Variables, 10 Methods; 23/23 alarms created with zero failures; values are being simulated.
  The UI lists it with a built-in badge and disables Delete.
- Test: `PresetRepositoryTest` verifies one-time seeding, protection, structure/counts, alarm-source
  existence, and that every built-in simulation expression parses for its declared type.

---

## 36. Client event/alarm monitoring (2026-11-24)

- Client browse enrichment now reads `EventNotifier` for Object/View children and returns raw bits.
  The UI shows `[E]` only when `SubscribeToEvents` (0x01) is set.
- `MiloClient` has independent event subscriptions keyed by notifier NodeId. Each uses a standard
  BaseEventType `EventFilter` selecting EventId/EventType/SourceNode/SourceName/Time/Message/
  Severity plus condition fields (ConditionName, ActiveState(+Id), AckedState(+Id), Retain).
  The where-clause is empty; no Hamilcar-specific filtering.
- Events are normalized into `ClientEvent` records with a per-client sequence and a 500-event
  in-memory ring buffer. Overflow increments `dropped`; `GET /events?since=` is lossless until
  eviction. Events are intentionally not persisted to SQLite.
- API: `POST/DELETE /api/clients/{name}/event-subscribe`,
  `GET /event-subscriptions`, `GET /events?since=&limit=`, `DELETE /events`,
  `GET /event-types?nodeId=` (optional GeneratesEvent metadata only; never required).
- Declared event types are discovered from the notifier's HasTypeDefinition and its HasSubtype
  chain using GeneratesEvent/AlwaysGeneratesEvent. If absent, the UI falls back to All events and
  learns observed EventType NodeIds at runtime. Works with standard servers that publish no
  metadata, and with Views.
- UI: Event subscriptions table (notifier, interval, received, declared types) and a live event
  console with event-type/severity filters, alarms-only, search, pause, clear, and dropped warning.
  Severity/condition presentation is derived from standard fields; generic events still render.
- Verified in the browser against the built-in water plant: Server and Hamilcar notifiers exposed
  `[E]`; subscribing showed active/inactive condition events and server events; filters populate
  from observed event types; Clear and Delete work.
- Tests: `ClientIntegrationTest` covers browse EventNotifier capability, rejecting a Variable as
  notifier, rejecting intervals <100 ms, subscribing to the Server root notifier, receiving a
  condition event with severity/source/time, and unsubscribing. Full suite: 40 tests, 0 failures.

### Event scope clarification (2026-11-24)

- OPC UA refresh markers RefreshStart/RefreshEnd/RefreshRequired (i=2787/2788/2789) are
  subscription mechanics and were showing up from the Server source in every subscription.
  They stay in the client event feed but the UI hides them by default via a **Hide refresh
  events** checkbox. The checkbox state is persisted as `hideRefreshEvents` in the client's
  config JSON (`PUT /api/clients/{name}/event-preferences`); missing/false-compatible default is
  hidden=true.
- Verified with only the `Hamilcar` notifier subscribed: after clearing the feed, all events were
  sourced from `ns=2;s=Hamilcar`; no Server-sourced refresh markers appeared.
- The event console now labels each event with `via <notifier>` and has an **All notifiers**
  filter. Subscribing through the UI selects that notifier in the filter, so multiple notifier
  subscriptions do not visually mix. The Server Object still receives all server events by spec.

---

## 37. Light/dark theme (2026-11-29)

- Added a complete dark token set on `[data-theme="dark"]`; semantic surfaces, badges, code blocks,
  error/warning/success boxes and primary/danger button contrast are tokenized.
- `frontend/index.html` runs a pre-paint script: stored `hamilcar-theme` wins, otherwise the
  browser `prefers-color-scheme` decides. React starts from the already-applied theme.
- Live system changes are followed while no explicit preference is stored. The sidebar footer has
  a Dark/Light button next to `v0.1.0`; using it stores the chosen theme in localStorage.
- Verified light and dark in the browser, explicit toggle + reload persistence, and clean
  autodetection under an emulated dark system preference.

---

## 38. Explicit method invoke action (2026-11-29)

- Method nodes now show an `[I]` action alongside the existing `[R]/[W]/[S]/[E]` browser actions.
  Clicking the method row no longer opens the invoke modal; only `[I]` does.
- `[I]` opens the existing invocation modal with the method signature and parent object, so
  argument editing and invocation are unchanged.
- Verified with the built-in profile: `plant/intake/pumps/start` shows `[I]`, opens the modal with
  pump/duty/rampSeconds fields, and the helper text lists `[I]` as invoke.

## 39. Correctness and cleanup pass (2026-11-29)

- `Db` now serializes every statement on its single shared JDBC connection (Ktor request
  threads, the simulation thread and client status pollers all use it) and sets
  `PRAGMA busy_timeout=5000`; the connection was previously used concurrently without a lock.
- Client status persistence is transition-only: the 1 s health poll no longer rewrites
  `clients.status`/`updated_at` (or logs) when nothing changed.
- API robustness: missing `path` on `POST /api/server/nodes` returns 400 (was a 500 via
  `error()`); malformed request bodies and non-array JSON arguments are mapped to 400 by
  StatusPages instead of 500; `POST /api/clients/{name}/write` accepts array/object values as
  JSON text instead of failing on `jsonPrimitive`.
- Frontend: `ServerPanel` now prefers the polled DB `errorText` over the possibly stale form
  copy (the `??` operands were reversed); `api.ts` surfaces the backend's `error` field instead
  of raw JSON text and the four fetch wrappers share one implementation; the Logs "Clear" and
  client "Clear view" buttons no longer reset the tail offset (which immediately re-fetched the
  whole history); both log views cap their in-memory buffers at 1000 entries; the client event
  preference effect now re-reads the config when the client list refreshes.
- Dead weight removed: unused `CertBundle` fields (`keyPair`, `certificateChain`,
  `trustListManager`), unused imports, a duplicate `subscription.create()`/debug `println` in
  `AlarmEventTest`, and the nonstandard `allowScripts` key in `frontend/package.json`.
- `ClientRepository.delete()` replaces the direct `Db.exec` in `ClientManager.delete`.
- Tests: `DbTest` also asserts the `server_presets` table exists. `./gradlew test` and
  `frontend` `tsc`/`vite build` pass.

## 40. Editable client config and UA client identity (2026-12-01)

- Client endpoint + connection config are editable after creation: `PUT /api/clients/{name}`
  (`endpoint`, `config`) with a disabled-while-connected guard (400 "disconnect before
  editing") so a live session never silently diverges from the stored row. Name remains the
  immutable key. Config saves validate the JSON object and any `securityPolicy` against
  `SecurityPolicies`; unknown keys such as `hideRefreshEvents` survive an edit.
- UI: an `✎ Edit` button in the client header opens a modal (name read-only, endpoint,
  structured config editor). The editor model keeps unknown config keys in an `extra` map so
  round-tripping never drops preferences.
- Embedded Milo clients now identify as `hamilcar`: `ApplicationName`, `ApplicationUri` and
  `ProductUri` are set in the `OpcUaClientConfigBuilder`, so target servers list Hamilcar
  sessions by name instead of a generic Milo client.
- Tests: `clientIdentifiesAsHamilcar` asserts the server-side session description;
  `clientConnectionConfigUpdates` covers persistence, extra-key preservation, invalid policy
  and unknown client; `clientConfigLockedWhileConnected` asserts the connected guard.

## 41. Endpoint summary and server-wide discovery (2026-12-01)

- The discovery endpoint now lives at the conventional server-wide path `/discovery`; the
  main endpoint stays at `/<server name>`. It was previously `<name>/discovery` only because
  the path was built by appending to the server path — Milo has no such requirement (it
  advertises endpoints whose path ends with `/discovery`). Single-instance-per-port means
  there is no collision to avoid.
- `GET /api/server/endpoints/summary` returns each endpoint's full URI path
  (`/default`, `/discovery`) plus the live bound `port`, instead of only the last path
  segment (`substringAfterLast('/')` produced `default` / `discovery`). Hosts stay
  deduplicated in `addresses`.
- Server page: address chips became a host picker (defaults to `127.0.0.1` when present,
  else the first host). Each row renders the complete URL for that host — e.g.
  `opc.tcp://127.0.0.1:14847/discovery` — with a copy button, so only one URL per security
  config is shown instead of every host × endpoint combination.
- Verified live: `127.0.0.1:<port>/default` and `/discovery` are bound; the summary reports
  them; host switching rewrites the URLs; copy puts the URL on the clipboard. `ServerSmokeTest`
  now connects a client through `/discovery` (GetEndpoints + read of ServerStatus).

## 42. Managed client mirroring the embedded server (2026-12-02)

- Hamilcar now keeps one **managed** client named after the embedded server and pointed at
  `opc.tcp://127.0.0.1:<port>/<server name>`. It is created automatically (on the first server
  start, or on the first start after upgrading) and follows the saved server configuration:
  - `clients.managed INTEGER NOT NULL DEFAULT 0` (migration in `Db.initSchema` adds the column
    to existing DBs). `ClientConfig.managed` exposes it over the API.
  - `SelfClient` (`client/SelfClient.kt`) owns the sync: `ServerManager.start()` syncs the row
    before starting and connects it after success; `stop()` disconnects it. `PUT /api/server`
    and preset apply sync the row immediately while the server is stopped (runtime changes
    wait for the next start/restart, which is when they take effect).
  - Policy: `None` when the server offers it, otherwise the strongest offered policy
    (`Basic128Rsa15` < `Basic256` < `Basic256Sha256` < `Aes128Sha256` < `Aes256Sha256`).
    `hideRefreshEvents` preferences survive renames/restarts.
- **Client certificate**: `security/ClientCertificates.kt` generates a self-signed RSA
  identity once at `<data>/certs/client/client.pfx` (ApplicationUri `urn:hamilcar:client`).
  `MiloClient` uses it for any non-`None` policy, so user clients can connect to secured
  endpoints too. `ServerManager` passes it to `HamilcarServer`, which adds it to the file-based
  trust list, so the managed client connects to secured endpoints without user setup.
- **Fixed secured endpoints (pre-existing bug)**: `CertLoader` stored the server key under the
  legacy alias `server-ai`; Milo 1.2's `KeyStoreCertificateStore` derives the alias from the
  certificate type (`server-rsa-sha256`), so the certificate manager could not find its own
  certificate and every `Basic*`/`Aes*` endpoint failed with `Bad_CertificateInvalid`
  ("no certificate for provided thumbprint"). The alias is now `server-rsa-sha256`, and an
  existing `server-ai` entry is re-keyed in place (same key/certificate) on load.
- Guards: `PUT /api/clients/{name}` and `DELETE /api/clients/{name}` on the managed client
  return 400; `POST /api/clients` rejects the server name (current or managed) with
  "reserved for the embedded server connection"; `PUT /api/server` rejects renaming the server
  onto an existing user client's name.
- UI: the managed client shows a `managed` badge and no Connect/Disconnect/Edit/Delete
  controls ("Connects and disconnects with the server").
- Tests: `SelfClientTest` covers auto-creation, name/port/security change through
  `ServerManager.restart()` (including a secured `Basic256Sha256` session), stopped-server
  row sync and the edit/delete/create guards. Full suite: 46 tests, 0 failures. Verified live:
  API guards, rename+port+security on a running instance, and the Clients page rendering.

## 43. Reliable endpoint URL copy (2026-12-02)

- The endpoint copy button used `navigator.clipboard.writeText`, which only exists in secure
  contexts. Opening Hamilcar over plain HTTP on a LAN address made every copy fail.
- `frontend/src/clipboard.ts`: `copyText()` uses the async Clipboard API when the page is a
  secure context, otherwise (and on any async failure) falls back to a hidden textarea +
  `document.execCommand('copy')` inside the click handler. If both fail, the URL text is
  selected and the toast says to press Ctrl+C.
- Verified against the real system clipboard: `http://192.168.1.160:18080` (`isSecureContext`
  false, `navigator.clipboard` undefined) copies `/default`; `http://localhost:18080` copies
  `/discovery` through the async API.

## 44. Event subscription diagnostics vs. Microsoft OPC PLC (2026-12-02)

Investigated with `mcr.microsoft.com/iotedge/opc-plc:2.12.48` (`--alm`, `--ses`, `--dalm`).
Findings and fixes:

- **`[E]` is the EventNotifier attribute, not "this node emits events".** opcplc's
  deterministic-alarm sources (`VendingMachine1`) and alarm conditions
  (`VendingMachine1_DoorOpen`) report `EventNotifier=None`; the server raises the events on
  the condition node and propagates them to the notifier ancestors (the `VendingMachines`
  folder and the Server object, both `EventNotifier=SubscribeToEvents`). Subscribing to the
  source/condition directly is rejected by the server with `Bad_NotSupported` — UaExpert
  cannot do it either; it subscribes to a notifier and refreshes.
- **No client-side EventNotifier gate any more.** `MiloClient.subscribeEvents` used to
  require bit 1 and refused other nodes, hiding the server's answer. It now always creates
  the event monitored item and surfaces the per-item status:
  `Server rejected the event subscription for '<id>': StatusCode[name=Bad_NotSupported…]`.
  The UI offers a dimmed `[E]` on every Object/View (bright = EventNotifier advertises
  events) so any node can be attempted; failures appear in a toast and the client log.
- **ConditionRefresh after subscribe.** Like other clients, `subscribeEvents` now invokes
  `ConditionType.ConditionRefresh` (ObjectId `i=2782`, MethodId `i=3875`, SubscriptionId)
  so existing/retained conditions are replayed; RefreshStart/RefreshEnd (i=2787/i=2788) are
  delivered and remain hidden by default. Unsupported servers are logged at INFO, never
  fatal. `ClientIntegrationTest` asserts the markers arrive from the embedded server.
- **Event queue size.** Milo's default monitored-item queue is 1, so bursts and refresh
  replays overflowed and dropped events (EventQueueOverflow i=3035). Event items now request
  a queue of 1000.
- **Browse dedupe.** Servers return one reference per reference type; opcplc lists each
  alarm source twice (Organizes + HasEventSource). `browse()` now returns each `nodeId`
  once, so the tree no longer shows duplicates (React key collisions).
- Verified live against opcplc: source/alarm subscriptions show `Bad_NotSupported`; the
  folder and Server subscriptions deliver `Door Open`/`Door Closed` (TripAlarmType i=10751)
  plus refresh markers; the [E] buttons and toast behave as described in the browser.

## 45. Client screen redesign: pinned browser + detail pane (2026-12-02)

- The Clients page is now a fixed-height workspace instead of one long scrolling card
  (`.clients-page`, height `calc(100vh - 3rem)`): header, client tabs, a compact client bar,
  then a two-column split.
  - Left: `.browser-pane` (380 px, `flex: 0 0 380px`) with the node browser; it fills the
    available height and scrolls internally.
  - Right: `.details-pane` (`overflow-y: auto`) with Subscriptions, Event subscriptions and
    Live events as separate cards.
  - The client log dock stays fixed at the bottom; `.with-log` reserves 232 px so the split
    never hides behind it. The page itself never scrolls on this tab.
- Node browser improvements:
  - Rows are single-line: name with ellipsis + tooltip (name, node class, full NodeId),
    data type, then a fixed action cluster `[R] [W] [S]` / `[E]` / `[I]`; long names no
    longer wrap or push the actions away.
  - Clicking a row selects it (highlight) and the footer shows its NodeId with **Copy id**.
  - A filter box narrows the *loaded* tree by name or NodeId while keeping matching
    ancestors visible and expanded (lazy-loaded children are not fetched by the filter).
  - Row actions use compact `.tree-action` buttons; dimmed `[E]` still means
    `EventNotifier=0`.
  - Short viewports (`max-height: 840px`) hide the legend and tighten padding.
- Verified in the browser at 1400x900 and 1100x760: fixed split, tree scrolls inside its
  pane (30 rows, scrollHeight 713 vs clientHeight 182 at the narrow size), page `main`
  does not scroll, log dock visible, selection/copy/filter work.
