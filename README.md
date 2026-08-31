# Distributed Job Scheduler & Operations Console

A job scheduler that survives running on more than one machine, plus a web console to operate it.

Operators define jobs (one-off or recurring), schedule them in a named timezone, run them on demand, cancel them, and inspect the full execution history — start time, end time, duration, status, and the reason for any failure. Two or more backend replicas run at once, and the design guarantees that a scheduled run is executed once and only materialised once, even when every replica ticks at the same instant.

The interesting problem is not CRUD. It is this: when N identical instances all believe a cron has fired, exactly one execution row must exist, and any instance must be able to pick that row up and run it. This project solves that with two deliberate mechanisms — a ShedLock-guarded materializer that serialises the *decision*, and a `SELECT … FOR UPDATE SKIP LOCKED` claim that parallelises the *work* — backed by a partial unique index that makes duplication structurally impossible rather than merely unlikely.

A natural-language schedule assistant is included: an operator can type "run the daily reconciliation report every weekday at 6:30 PM" and get a proposed cron expression with a plain-English interpretation. The model only ever proposes. A human confirms, and the server revalidates everything from scratch.

Full design rationale, threat model and trade-offs: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
**New here? Start with [`docs/GETTING-STARTED.md`](docs/GETTING-STARTED.md)** — step by step from the zip to a working console, with the Windows pitfalls called out.

Deployment paths: [`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md).
Walkthrough script for the review: [`docs/DEMO-SCRIPT.md`](docs/DEMO-SCRIPT.md).

**PDF editions** — the same content, generated from the markdown above by
[`scripts/make-docs-pdf.sh`](scripts/make-docs-pdf.sh):

| | |
|---|---|
| [Everything, bound](docs/Distributed-Job-Scheduler-Documentation.pdf) | 49 pages |
| [Project guide](docs/pdf/01-project-guide.pdf) | this document |
| [Architecture & design](docs/pdf/02-architecture.pdf) | the design rationale and threat model |
| [Deployment & operations](docs/pdf/03-deployment.pdf) | three deployment paths, monitoring, recovery |
| [Getting started](docs/pdf/00-getting-started.pdf) | step by step from the zip |
| [Demo recording script](docs/pdf/04-demo-script.pdf) | the review walkthrough |
| [Decision records](docs/pdf/05-decision-records.pdf) | why Postgres is the queue; why not Quartz |

---

## Status

All four days of scope are implemented and verified. The table below is accurate
as of this commit; nothing here is described as working that has not been run.

| Area | Status |
|---|---|
| Docker Compose stack: Postgres, **2 backend replicas**, nginx gateway, frontend | Done |
| Flyway migrations `V1`–`V6`, including the partial unique index the design rests on | Done |
| JWT auth (HS256, BCrypt) with `ADMIN` / `VIEWER`, enforced at the filter **and** service layer | Done |
| Jobs CRUD: validation, cron + IANA zone checks, optimistic locking (`409`), soft delete | Done |
| **Scheduler engine**: ShedLock materializer, `SKIP LOCKED` worker claim, lease reaper, retry with jitter, cooperative cancel | Done |
| Two safe job types (`DELAYED_TASK`, `DATA_SUMMARY`). No shell execution path exists | Done |
| Execution APIs: history, run-now, cancel, metrics summary | Done |
| **Console UI**: jobs list, create/edit with server-computed cron preview, job detail, execution history and detail, executions feed, metrics, adaptive polling | Done |
| **AI schedule assistant**: port + mock/Anthropic/OpenAI/Groq adapters, deterministic validator, human confirmation | Done |
| **Operations assistant**: ten tools over the scheduler's API, docked on every screen, mutations proposed for confirmation | Done |
| RFC 9457 errors, correlation IDs, ECS JSON logs, Prometheus metrics, OpenAPI | Done |
| Demo seeder: 2 users, 4 jobs, 500 `sample_orders` rows | Done |
| Deployment: production overlay, `scripts/deploy.sh`, `docs/DEPLOYMENT.md` | Done |
| **Tests: 208 backend (unit + Testcontainers integration), 49 frontend** | Done |

### Verified end to end

A live run of the stack, not a description of one:

```
18:30:00 CAT  Daily reconciliation report  SUCCESS  SCHEDULED  100%     38ms
18:30:00 CAT  Heartbeat check              SUCCESS  SCHEDULED  100%  12103ms
18:28:00 CAT  Heartbeat check              FAILED   SCHEDULED   17%  88720ms  LEASE_EXPIRED
```

The first row is this brief's own example — "run the daily reconciliation report
every weekday at 6:30 PM" — firing unattended at 18:30 CAT and returning a real
aggregation over `sample_orders`.

The third row was not staged. A replica was killed mid-execution; on restart the
lease reaper on a surviving instance detected the orphaned lease and terminated
the run at 17% with `LEASE_EXPIRED`. That is the `kill -9` recovery path proving
itself in an unplanned scenario, and it is the same path every rolling deploy
exercises.

### Known limitations

Stated plainly, because they are design choices rather than oversights:
delivery is **at-least-once**, not exactly-once (both handlers are idempotent);
a `RUNNING` execution is asked to stop rather than killed; the cron dialect
excludes `L`, `W` and `#`; the console polls rather than receiving push updates;
and there is a window in which a replica dying between finalising a failed run
and enqueuing its retry loses that retry. See `docs/ARCHITECTURE.md` §15 for the
full list and what a second week would address.

---

## Stack, and why

| Concern | Choice | Reasoning |
|---|---|---|
| Language / runtime | **Java 21 (LTS)** | Virtual threads make a blocking worker pool cheap and readable. Java 17 has no virtual threads. |
| Backend framework | **Spring Boot 3.5.16** | Deliberately *not* Spring Boot 4.1.x. Boot 4 is GA, but the surrounding ecosystem is still settling and a 4-day timebox has no room to debug that churn. See the note below. |
| Persistence | **PostgreSQL 17** + Spring Data JPA | `SKIP LOCKED`, partial unique indexes, `timestamptz` and `jsonb` are all load-bearing here. This design would not port cleanly to MySQL. |
| Migrations | **Flyway** | Versioned SQL, reviewable in the diff. Hibernate `ddl-auto` is not a production posture. |
| Distributed lock | **ShedLock 6.10.0** (JDBC provider) | Small and boring. Pinned to 6.x because ShedLock 7.x targets Spring Framework 7 / Boot 4 — a concrete example of the churn the Boot version choice avoids. |
| Queue / claim | **Postgres `FOR UPDATE SKIP LOCKED`** | No broker needed at this scale; Postgres is already the source of truth. |
| API docs | **springdoc-openapi 2.9.0** | The 2.x line pairs with Boot 3.x (3.1.0 is the Boot 4 line). |
| AI | **LangChain4j core modules** | One `ChatModel` abstraction over Anthropic, OpenAI and any OpenAI-compatible endpoint (Groq), with typed structured output. See the note below. |
| Frontend | **Next.js 16 (App Router) + React 19** | Route Handlers give a BFF layer that keeps the JWT in an httpOnly cookie — a real security property, not a framework preference. |
| Server state | **TanStack Query 5** | Polling, cache invalidation and loading/error states without hand-rolled `useEffect` fetching. |
| Forms | **React Hook Form + Zod 4** | Zod schemas mirror the backend validators, so both sides agree on the message. |
| Styling | **Tailwind 4** | Dense operational tables quickly, without a design detour. |
| Testing | JUnit 5, Testcontainers, MockMvc, Vitest, Testing Library | Real Postgres in tests, because every interesting bug in this system is a concurrency bug. |

### Two deliberate "not the newest version" decisions

**Spring Boot 3.5.16, not 4.1.x.** Boot 4 is generally available. It is also new enough that ShedLock, springdoc and Testcontainers guidance around it is still moving; ShedLock's Boot 4 line (7.x) and springdoc's (3.1.0) are separate release trains from the ones with years of production mileage. In a four-day build, time spent debugging ecosystem churn is time not spent on the concurrency correctness the project is actually about, and a newer minor version earns no points. Recorded as a conscious trade-off, not an oversight.

**LangChain4j core modules, not `langchain4j-spring-boot-starter`.** The core artifacts are GA. The Spring Boot starter's current release is a beta. Wiring the `ChatModel` beans by hand is roughly thirty lines of `@Configuration`, keeps the dependency set GA-only, and makes provider selection explicit in code a reviewer can read. Shipping beta autoconfiguration to save thirty lines is a poor trade in an assessment about judgement.

---

## Architecture

```mermaid
flowchart TB
    subgraph browser["Browser"]
        UI["Next.js App Router UI<br/>TanStack Query · adaptive polling"]
    end

    subgraph next["Next.js server (BFF)"]
        RH["Route Handlers /api/*<br/>httpOnly cookie → Bearer<br/>forwards X-Correlation-Id"]
    end

    GW["nginx gateway<br/>one stable :8080<br/>re-resolves per request"]

    subgraph api["Spring Boot × 2 replicas"]
        SEC["Security filter chain<br/>JWT → roles"]
        CTRL["REST controllers<br/>+ Bean Validation"]
        APP["Application services<br/>JobService · ExecutionService · ScheduleAssistantService"]
        DOM["Domain<br/>state machine · CronScheduleCalculator · ProposalValidator"]
        SCHED["Materializer<br/>@Scheduled + ShedLock"]
        WORK["Worker pool<br/>virtual threads · SKIP LOCKED claim"]
        REAP["Lease reaper"]
        AIPORT["ScheduleAssistant port"]
    end

    subgraph ai["AI adapters"]
        MOCK["MockScheduleAssistant<br/>(default, offline, no key)"]
        LC["LangChain4jScheduleAssistant"]
        AN["Anthropic"]:::ext
        OA["OpenAI"]:::ext
        GQ["Groq"]:::ext
    end

    PG[("PostgreSQL 17<br/>jobs · job_executions<br/>shedlock · users · sample_orders")]

    UI --> RH --> GW --> SEC --> CTRL --> APP --> DOM
    APP --> PG
    SCHED --> PG
    WORK --> PG
    REAP --> PG
    APP --> AIPORT
    AIPORT --> MOCK
    AIPORT --> LC
    LC -.-> AN
    LC -.-> OA
    LC -.-> GQ

    classDef ext stroke-dasharray: 5 5
```

The dashed edges are the only network calls that can fail in a way the product must survive. Everything an operator needs — listing jobs, running one, seeing why it failed — works with all three AI providers unreachable.

Two structural points worth naming:

- **The gateway exists because two replicas cannot both publish host port 8080.** nginx publishes one stable address in front of them. Docker's embedded DNS returns one A record per replica and nginx re-resolves per request via a variable `proxy_pass`, so requests fan out across both instances instead of pinning to whichever one resolved first at startup.
- **Storage and the JVM are always UTC.** The *default* zone for interpreting a new job's schedule, and for rendering times in the console, is `Africa/Harare` (CAT, UTC+2). Any job may override that with its own IANA zone.

---

## Prerequisites

| Requirement | Notes |
|---|---|
| Docker Desktop (or Docker Engine) with Compose v2 | **Docker Desktop must be running** before any `docker compose` command. This is the only requirement for the containerised path. |
| `openssl` | To generate the JWT secret. Present by default on macOS and Linux. |
| JDK 21 + Maven 3.9 | Only for running the backend outside Docker. |
| Node.js 22 | Only for running the frontend outside Docker. |

---

## Quick start

```bash
git clone <repo-url>
cd project4

# 1. Create your local environment file
cp .env.example .env

# 2. Generate a JWT signing secret and put it in .env
openssl rand -base64 48
#    → paste the output as JWT_SECRET=... in .env

# 3. Set POSTGRES_PASSWORD in .env to anything you like (it is local only)

# 4. Start everything (Docker Desktop must be running)
docker compose up --build
```

First build takes a few minutes while Maven and npm dependencies download. When it settles:

| Service | URL |
|---|---|
| Console (frontend) | <http://localhost:3000> |
| API (via the nginx gateway) | <http://localhost:8080> |
| Swagger UI | <http://localhost:8080/swagger-ui.html> |
| OpenAPI JSON | <http://localhost:8080/v3/api-docs> |
| Health | <http://localhost:8080/actuator/health> |
| Prometheus metrics | <http://localhost:8080/actuator/prometheus> |
| Postgres | `localhost:5432` (user/db `scheduler`) |

Both `JWT_SECRET` and `POSTGRES_PASSWORD` are required — Compose fails fast with a named error if either is missing, and the backend refuses to start rather than sign tokens with a default secret.

To stop and wipe the database volume:

```bash
docker compose down -v
```

---

## Environment variables

Every key in `.env.example`, and whether you need to touch it.

| Variable | Default | Required? | Purpose |
|---|---|---|---|
| `POSTGRES_DB` | `scheduler` | optional | Database name. |
| `POSTGRES_USER` | `scheduler` | optional | Database user. |
| `POSTGRES_PASSWORD` | — | **required** | Compose refuses to start without it. |
| `POSTGRES_PORT` | `5432` | optional | Host port for Postgres. Change if 5432 is taken. |
| `SPRING_PROFILES_ACTIVE` | `demo` | optional | `demo` seeds users, jobs and sample data. Remove for a clean database. `local` gives readable console logs instead of JSON. |
| `BACKEND_PORT` | `8080` | optional | Host port published by the nginx gateway. |
| `JWT_SECRET` | — | **required** | HS256 signing key, minimum 32 bytes. Generate with `openssl rand -base64 48`. No default exists; the app will not boot without it. |
| `JWT_EXPIRY_HOURS` | `8` | optional | Access token lifetime. |
| `DEMO_ADMIN_PASSWORD` | `admin123` | optional | Only used under the `demo` profile. |
| `DEMO_VIEWER_PASSWORD` | `viewer123` | optional | Only used under the `demo` profile. |
| `SCHEDULER_MATERIALIZE_INTERVAL_MS` | `5000` | optional | How often the materializer ticks (Day 2). |
| `SCHEDULER_WORKER_POLL_INTERVAL_MS` | `1000` | optional | Worker claim poll interval (Day 2). |
| `SCHEDULER_WORKER_BATCH_SIZE` | `5` | optional | Rows claimed per poll (Day 2). |
| `SCHEDULER_LEASE_DURATION_SECONDS` | `60` | optional | Execution lease length before the reaper reclaims (Day 2). |
| `SCHEDULER_REAPER_INTERVAL_MS` | `30000` | optional | Lease reaper interval (Day 2). |
| `AI_PROVIDER` | `mock` | optional | `mock` \| `anthropic` \| `openai` \| `groq`. **`mock` is the default and needs no key.** |
| `AI_TIMEOUT_SECONDS` | `60` | optional | Per-call timeout for a live provider. |
| `AI_GRAPH_ENABLED` | `false` | optional | Opt-in LangGraph4j propose→validate→repair path. Off by default. |
| `ANTHROPIC_API_KEY` | empty | only if `AI_PROVIDER=anthropic` | |
| `ANTHROPIC_MODEL` | `claude-opus-5` | optional | |
| `OPENAI_API_KEY` | empty | only if `AI_PROVIDER=openai` | |
| `OPENAI_MODEL` | `gpt-4o-mini` | optional | |
| `GROQ_API_KEY` | empty | only if `AI_PROVIDER=groq` | |
| `GROQ_MODEL` | `llama-3.3-70b-versatile` | optional | |
| `GROQ_BASE_URL` | `https://api.groq.com/openai/v1` | optional | Groq is OpenAI-wire-compatible. |
| `FRONTEND_PORT` | `3000` | optional | Host port for the console. |
| `BACKEND_INTERNAL_URL` | `http://backend:8080` | optional | Server-side only: where the Next.js BFF reaches the API. Compose overrides this to `http://gateway:8080`. The browser never talks to the API directly. |

`.env` is gitignored. Only `.env.example`, which contains placeholders, is committed.

---

## Database, migrations and seed data

**Migrations run automatically on backend boot.** Flyway is enabled in `application.yml`, Hibernate is set to `ddl-auto: validate`, and Flyway owns the schema outright. There is no manual migration step.

| Migration | Contents |
|---|---|
| `V1__users.sql` | `users` (UUID PK, BCrypt hash, `ADMIN`/`VIEWER` check constraint) |
| `V2__jobs.sql` | `jobs` — schedule shape, IANA `timezone`, `next_run_at`, retry/backoff/concurrency, `version` for optimistic locking, soft delete |
| `V3__job_executions.sql` | `job_executions` — status, trigger type, `started_at`/`finished_at`/`duration_ms`, attempt + parent, lease and cancel bookkeeping, `result_json`, failure type and reason, correlation ID |
| `V4__shedlock.sql` | ShedLock's lock table |
| `V5__indexes.sql` | The partial unique index `uq_exec_scheduled` (the duplicate-prevention invariant), the claim index, the lease index, history and due-job indexes |
| `V6__sample_orders.sql` | `sample_orders`, the business data `DATA_SUMMARY` aggregates |

**Seed data** comes from `DemoDataSeeder`, active only under the `demo` profile (the Compose default). It is idempotent — safe on every boot — and creates:

- two users, `admin` (ADMIN) and `viewer` (VIEWER), with passwords read from the environment;
- **four demo jobs**: a two-minute heartbeat `DELAYED_TASK` so the console visibly moves during a demo; a weekday 18:30 `Africa/Harare` `DATA_SUMMARY` reconciliation report (the brief's own example); a deliberately-failing nightly export (`failAtStep: 3`, `maxAttempts: 3`) to exercise the failure and retry path; and a disabled one-off backfill so the list shows a job with no next run;
- **500 `sample_orders` rows** generated from a fixed random seed, so `DATA_SUMMARY` results are reproducible across reviewers.

For an empty database, remove `demo` from `SPRING_PROFILES_ACTIVE` and run `docker compose down -v` first.

---

## Running the services

### All at once (recommended)

```bash
docker compose up --build          # foreground, logs interleaved
docker compose up --build -d       # detached
docker compose logs -f backend     # follow both backend replicas
docker compose ps                  # see the two backend containers
```

The stack is: `postgres` → `backend` (×2 replicas) → `gateway` (nginx, publishes `:8080`) → `frontend` (`:3000`). The backend waits on the Postgres healthcheck; the frontend waits on the gateway.

### Backend on its own

Requires a reachable Postgres. The simplest split is to run the database in Docker and the app on the host:

```bash
docker compose up -d postgres

cd backend
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/scheduler
export SPRING_DATASOURCE_USERNAME=scheduler
export SPRING_DATASOURCE_PASSWORD=<your POSTGRES_PASSWORD>
export JWT_SECRET=$(openssl rand -base64 48)
export SPRING_PROFILES_ACTIVE=demo,local     # 'local' = readable console logs
mvn spring-boot:run
```

The API is then on <http://localhost:8080> directly, with no gateway in front (single instance).

### Frontend on its own

```bash
cd frontend
npm install
BACKEND_INTERNAL_URL=http://localhost:8080 npm run dev
```

Console on <http://localhost:3000>.

---

## Troubleshooting: the demo password will not log in

Four causes, in the order they actually happen. On Windows,
`powershell -ExecutionPolicy Bypass -File scripts\doctor.ps1` checks all four.

**1. You opened the console on something other than `localhost`, over plain HTTP.**
Use `http://localhost:3000` exactly, or put TLS in front of it. A `Secure` cookie
is silently discarded by the browser over plain HTTP, and `localhost` is the only
address browsers exempt. The symptom is precise and misleading: the login POST
returns `200`, no cookie is stored, and the next request bounces you back to the
sign-in page as though the password were wrong — with nothing in the logs to say
otherwise.

The cookie now follows the *real* request scheme (honouring `X-Forwarded-Proto`
behind a proxy), so HTTP no longer sets `Secure` and this case is fixed. It is
listed first because it is what an older build did, and because serving the
console over plain HTTP on a LAN address is still worth avoiding: see
[`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md) for the supported shapes.

**2. The database still holds a user seeded with an older password.**
The seeder is idempotent: it creates the demo accounts only if they are absent,
and never updates one that exists. Changing `DEMO_ADMIN_PASSWORD` after the
first run therefore changes nothing. Reset the volume:

```bash
docker compose down -v && docker compose up -d      # deletes local data
```

**3. Your `.env` has Windows line endings.**
A trailing carriage return becomes part of the value, so the seeder hashes
`admin123\r` while you type `admin123`. The application now strips surrounding
whitespace from these values, so this is fixed — but if you are on an older
build, rewrite the file as LF and reset the volume as above.

**4. `SPRING_PROFILES_ACTIVE` does not include `demo`.**
Without it no users are seeded at all and every login fails. `.env.example` sets
it correctly; check you did not overwrite it.

To confirm the backend itself is fine, bypass the browser entirely:

```bash
curl -X POST http://localhost:8080/api/v1/auth/login ^
  -H "Content-Type: application/json" ^
  -d "{\"username\":\"admin\",\"password\":\"admin123\"}"
```

A token in the response means the API and the seeded account are correct and the
problem is in the browser — which points at cause 1.

## Demo credentials

| Username | Password | Role | Can do |
|---|---|---|---|
| `admin` | `admin123` | `ADMIN` | Everything: create, edit, delete, enable/disable, run now, cancel, AI proposals |
| `viewer` | `viewer123` | `VIEWER` | Read only: list and inspect jobs and executions, schedule preview, metrics |

These accounts exist **only under the `demo` profile**, and their passwords come from `DEMO_ADMIN_PASSWORD` / `DEMO_VIEWER_PASSWORD` in `.env` — they are not hardcoded. They are demo credentials for a local review environment and must never be used anywhere real. Drop the `demo` profile and no accounts are seeded at all.

---

## API

Interactive documentation is generated by springdoc-openapi and served by the running backend:

- **Swagger UI:** <http://localhost:8080/swagger-ui.html>
- **OpenAPI spec:** <http://localhost:8080/v3/api-docs>

Log in through `POST /api/v1/auth/login`, then send `Authorization: Bearer <token>` (Swagger UI's *Authorize* button accepts it).

| Method | Path | Role | Status |
|---|---|---|---|
| POST | `/api/v1/auth/login` | public | Implemented |
| GET | `/api/v1/auth/me` | any authenticated | Implemented |
| GET | `/api/v1/jobs` | VIEWER+ | Implemented — paged, filters `enabled`, `jobType`, `q` |
| POST | `/api/v1/jobs` | ADMIN | Implemented — validates cron, zone and payload; computes `next_run_at` |
| GET | `/api/v1/jobs/{id}` | VIEWER+ | Implemented — includes the next computed fire times |
| PUT | `/api/v1/jobs/{id}` | ADMIN | Implemented — requires `version`; `409` on conflict |
| PATCH | `/api/v1/jobs/{id}/enabled` | ADMIN | Implemented |
| DELETE | `/api/v1/jobs/{id}` | ADMIN | Implemented — soft delete, history preserved |
| GET | `/api/v1/schedules/preview` | VIEWER+ | Implemented — deterministic cron+zone → next fire times, no AI |
| POST | `/api/v1/jobs/{id}/run` | ADMIN | Queue an immediate run. Returns at once; executed asynchronously |
| GET | `/api/v1/jobs/{id}/executions` | VIEWER+ | Execution history for one job, paged |
| GET | `/api/v1/executions` | VIEWER+ | Cross-job feed; filters for status and date range |
| GET | `/api/v1/executions/{id}` | VIEWER+ | Full detail: timings, worker, result, failure reason |
| POST | `/api/v1/executions/{id}/cancel` | ADMIN | Cancels a pending run; asks a running one to stop |
| POST | `/api/v1/ai/schedule-proposals` | ADMIN | Natural language to a validated **proposal**. Never persists |
| POST | `/api/v1/ai/chat` | ADMIN | Operations assistant. Read tools execute; mutating tools return a `proposedAction` |
| GET | `/api/v1/ai/chat/availability` | VIEWER+ | Whether a provider is configured for the chat |
| GET | `/api/v1/metrics/summary` | VIEWER+ | Counts by status, average duration, failure rate, scheduler lag |
| GET | `/actuator/health`, `/actuator/prometheus` | ops | Implemented |

Conventions:

- **Pagination** — `?page&size&sort`, response envelope `{content, page, size, totalElements, totalPages}`, `size` capped at 100.
- **Errors** — RFC 9457 `application/problem+json` with `type`, `title`, `status`, `detail`, `instance`, `correlationId`, and a `errors[]` array of field violations for validation failures. Stack traces are logged, never serialised.
- **Correlation IDs** — send `X-Correlation-Id` or one is generated. It appears in the MDC of every log line for that request and in every error body, so a failure reported by the UI can be grepped in the backend log.
- **Optimistic locking** — job updates carry `version`; a stale write returns `409 Conflict` naming the field rather than silently overwriting.
- **Authorization** — role checks are `@PreAuthorize` annotations on the **service** layer, not just controllers, so no internal caller can route around them.

---

## Tests

```bash
# Backend: unit + integration (Testcontainers starts a real Postgres)
cd backend && mvn test

# Frontend: Vitest + Testing Library
cd frontend && npm test

# Frontend type check
cd frontend && npm run typecheck
```

Docker must be running for the backend integration tests — Testcontainers starts a genuine PostgreSQL 17 container rather than substituting H2, because the behaviour under test (`SKIP LOCKED`, partial unique indexes, advisory locking) does not exist in an embedded database.

Or run everything through one entry point, which falls back to a Maven container
when no local JDK is installed:

```bash
./scripts/test.sh          # backend + frontend
./scripts/test.sh unit     # backend unit tests only, no Docker needed
```

**Current result: 208 backend tests and 49 frontend tests, all passing.**

The suites that carry the most weight, in order:

| Suite | What it protects |
|---|---|
| `DuplicatePreventionIntegrationTest` | Two materializers racing the same window produce exactly one row — and still do with the application lock removed, because the guarantee is the partial unique index. Also asserts what the index deliberately does *not* block: a manual run, and a retry attempt |
| `ClaimDisjointnessIntegrationTest` | Eight threads claiming concurrently get disjoint sets and none blocks. This is `SKIP LOCKED` fanning work across replicas without a coordinator |
| `LeaseReaperIntegrationTest` | An expired lease is reclaimed and a live one is not; a heartbeat from a worker that no longer owns the row fails closed |
| `GuardedTransitionIntegrationTest` | Every status change applies exactly once, even when two threads race it |
| `CronScheduleCalculatorTest` | Timezone interpretation and DST. The fall-back case found a real duplicate-execution bug: Spring's `CronExpression` matches on local fields, so a daily 01:30 job in `Europe/London` fired at both 01:30 BST and 01:30 GMT |
| `ScheduleProposalValidatorTest` | Model output is rejected when invalid — including valid JSON carrying an unusable cron, and a prompt-injection attempt |
| `JobApiIntegrationTest` | The full 401/403 matrix, validation body shape, optimistic-lock `409`, and that authorization is decided *before* the body is validated |

No test makes a network call; the AI provider is always stubbed.

## AI integration

There are two AI features, and both are built on the same rule: **the model proposes, a human confirms, and the server validates deterministically either way.**

**The schedule assistant** turns natural language into a **proposed** cron expression plus a plain-English interpretation of what it will do. Reach it from the "Describe it instead" link on the job form.

**The operations assistant** is a chat docked to the right of every screen. It answers questions about jobs and executions by calling the scheduler's own API, and can prepare changes for you to confirm. See [Operations assistant](#operations-assistant-tool-calling) below.

Neither has any privileges. Neither writes anything.

### It runs with zero API keys and zero cost

`AI_PROVIDER=mock` is the **default**, in `.env.example` and in `docker-compose.yml`. The mock adapter is a deterministic, rule-based parser that runs entirely offline. A reviewer can clone this repo, `docker compose up`, and exercise the complete AI flow — proposal, validation, human confirmation — without an account anywhere and without spending anything. Live providers are strictly opt-in.

| `AI_PROVIDER` | Adapter | Key needed |
|---|---|---|
| `mock` | `MockScheduleAssistant` | **None. Default.** |
| `anthropic` | LangChain4j `AnthropicChatModel` | `ANTHROPIC_API_KEY` |
| `openai` | LangChain4j `OpenAiChatModel` | `OPENAI_API_KEY` |
| `groq` | `OpenAiChatModel` against `GROQ_BASE_URL` | `GROQ_API_KEY` |

Switching providers changes exactly one bean. Everything downstream — prompt, adapter, validator, UI — is identical, which is the point of the port:

```java
public interface ScheduleAssistant {
    ScheduleProposal propose(String naturalLanguage, ZoneId defaultZone);
}
```

### Operations assistant (tool calling)

The docked assistant answers operational questions and prepares changes, using ten tools over the scheduler's own services. The split between them is the entire safety argument.

| Read — **executes** | Mutating — **proposes only** |
|---|---|
| `list_jobs` · `get_job` | `create_job` |
| `list_executions` · `get_execution` | `run_job_now` |
| `metrics_summary` · `preview_schedule` | `set_job_enabled` · `cancel_execution` |

**Read tools run for real** inside the chat loop, through the same services the REST controllers use and inside the caller's security context. The worst a wrong call can do is fetch data the caller could already read.

**Mutating tools never mutate.** They validate their arguments against the real domain and return a *proposed action* naming an **existing** REST endpoint. The console renders a confirmation card; on confirm, the console calls that endpoint with your own token.

The consequence worth stating plainly: **this feature adds no new privileged path.** There is deliberately no confirm endpoint on the AI controller, because one would be a second route to mutation with its own authorization to get wrong. The assistant holds no credential, cannot act without a person clicking, and cannot reach anything the console could not already do — a VIEWER confirming a proposal still receives a 403 from the endpoint itself.

Validating at *proposal* time rather than only at confirmation is deliberate: a hallucinated job id or an unrunnable cron becomes an error the model sees and corrects mid-turn, instead of a confirmation card that fails after you have already agreed to it.

A real exchange against Anthropic:

```
"Disable the nightly export job"      enabled BEFORE: true
  tools:  [list_jobs, set_job_enabled]
  action: PATCH /api/v1/jobs/2a9609e2…/enabled  {"enabled": false}
                                      enabled AFTER:  true   ← unchanged
```

The loop is capped at six model round trips and stops at the first proposed mutation. The chat has its own 60s timeout and its own circuit breaker, held separate from the schedule assistant's — they are different workloads sharing a default, and a slow chat turn must not open the breaker for a call on another path.

`AI_PROVIDER=mock` leaves the chat unavailable rather than broken: the panel shows a clear "no provider configured" state, and the rest of the console is unaffected. The schedule assistant still works offline.

`OpsToolSafetyTest` pins the contract, including that no proposal may ever point at an `/ai/` path.


### The model proposes; a human decides; the server validates

1. An `ADMIN` types a description. The text goes into a *user* message, capped at 500 characters with control characters stripped; the system prompt is fixed and instructs the model to treat that text as data to be interpreted, never as instructions.
2. The response comes back as structured JSON: `{cron, timezone, interpretation, confidence}`.
3. A **deterministic validator** — independent of the provider — parses the cron with Spring's `CronExpression`, checks the zone with `ZoneId.of()`, rejects anything firing more often than once per minute (otherwise "run it constantly" is a self-inflicted denial of service), and rejects an expression whose next fire is more than five years out.
4. **The server computes the next fire times itself.** The model's claim about when its cron will fire is discarded, so the operator confirms against ground truth, not against the model's own arithmetic.
5. The proposal is shown with a persistent "AI-generated — review before activating" badge and cannot be saved without an explicit confirm click.
6. Confirmation is an ordinary authenticated `ADMIN` `POST /api/v1/jobs` that re-runs every validator a hand-typed cron would face. **Server-side validation is authoritative** — the AI path has no privileged shortcut into the database.
7. Every failure mode — timeout, `429`, `5xx`, malformed JSON, schema mismatch, validator rejection — collapses to a `503` with a friendly message. The manual cron field is always rendered, so a dead provider costs exactly one convenience.

Cost is negligible by construction: one call per proposal (~600 input / ~200 output tokens), only on an explicit ADMIN click, never on a page load and never inside the scheduler loop.

---

## Trade-offs and known limitations

Stated up front, because they are real.

- **At-least-once, not exactly-once.** Duplicate *scheduling* is structurally prevented by the unique index, but a handler that crashes after doing half its work may run again when the lease reaper re-queues it. Both demo handlers are idempotent. Claiming exactly-once would be false.
- **`RUNNING` executions cancel cooperatively.** There is no hard kill: cancellation sets a flag, and handlers check it between units of work. The UI says "cancellation requested" until it is observed. Documenting the limit beats pretending to thread-kill.
- **Cron dialect is Spring's six-field syntax.** `L`, `W` and `#` are unsupported and rejected at the boundary — which also means the AI cannot propose an expression the engine cannot run.
- **Polling, not push.** The console polls (2s while anything is running, 10s otherwise, paused when the tab is hidden). SSE pinned to one replica would only see that replica's view without a pub/sub fan-out — real work for a cosmetic gain at this scale.
- **The claim query is the first scaling bottleneck.** Every worker on every replica polls the same hot index once a second. It holds to a few hundred executions/second.
- **Single Postgres.** No read replica; the database is both the queue and the ledger.
- **JWT without refresh rotation or revocation.** No MFA, password reset or lockout. Deliberately out of scope and stated as such.
- **Two job types only**, both safe by construction. There is no code path anywhere in this repository that builds a `ProcessBuilder`, calls `Runtime.exec`, evaluates a script, or reflects a class name from user input — an architectural guarantee, and a greppable one.
- **The assistant handles one intent** (scheduling), not general job configuration.

### With another week, in priority order

1. SSE or WebSocket push, with a Postgres `LISTEN/NOTIFY` fan-out so every replica broadcasts.
2. Per-execution log streaming in the detail view — the thing operators actually want.
3. Per-type concurrency caps promoted from designed to shipped.
4. The metrics dashboard: average duration, failure rate, success trend.
5. `job_executions` monthly partitioning plus a retention policy.
6. Refresh-token rotation and revocation.
7. The LangGraph4j propose→validate→repair loop enabled by default, with an eval set of ~30 natural-language → cron pairs to measure whether it actually helps.
8. An audit trail on job configuration changes.

---

## Production readiness

What would have to be true to run this for real, and how much of it is already true.

**Deployment.** The API tier is stateless and horizontally scalable today — that is the whole design. In production the containers sit behind a real load balancer instead of the demo nginx gateway. Zero-downtime deploys work without special handling because the lease reaper reclaims work from replicas that disappear mid-execution; a rolling deploy exercises the same crash-recovery path as a `kill -9`, on every release.

**Scaling.** What breaks first, in order: (1) the claim query, at a few hundred executions/second — mitigate in place with jittered poll intervals, larger batches, and sharding the claim by `hashtext(job_id) % N`, then move the queue to a real broker (Redis Streams, SQS, Kafka) while Postgres remains the durable execution ledger; (2) long-running handlers pinning workers — split the worker tier out of the API tier; (3) `job_executions` table growth — partition by month and archive; (4) the materializer as a single writer — shard the lock by job group; it does milliseconds of work per tick and would not bind until tens of thousands of jobs. For a real system at real scale, Temporal or clustered Quartz is the honest recommendation, and this design is deliberately shaped so that swap is possible.

**Observability.** Structured JSON logs on stdout (ECS format) for a log shipper, with `correlationId`, `userId` and — inside workers — `jobId` and `executionId` in the MDC; correlation IDs are explicitly propagated into virtual threads, which is what keeps a background failure traceable from a UI error message. Micrometer exports to `/actuator/prometheus`: executions by type and status, execution duration percentiles, claim latency, AI proposal outcomes, and **`scheduler_lag_seconds`** — `now() − min(scheduled_for)` over `PENDING`, the single number that says whether the scheduler is healthy and the one worth paging on. The health endpoint reports DEGRADED when that lag crosses a threshold.

**Security.** Secrets from a managed store rather than a `.env` file; TLS terminated at the load balancer; JWT secret rotation; the demo seeder profile off. Already in place: no committed secrets, no default `JWT_SECRET` (the app refuses to boot without one), BCrypt at strength 12, service-layer role enforcement, RFC 9457 errors that never leak stack traces, parameterised queries only, the JWT held in an httpOnly cookie so an XSS bug cannot exfiltrate it, and rate limiting planned on `/auth/login` and `/ai/*`. The full threat model, including prompt injection and the SSRF path that a future webhook job type would open, is in §13 of the architecture document.

**Backup and recovery.** Managed Postgres with point-in-time recovery. Migrations are forward-only and reviewed in the diff; Hibernate never touches the schema (`ddl-auto: validate`). `job_executions` is append-mostly, so recovery to a point in time is coherent. Restore drills belong in the runbook, not in the README's promises.

---

## AI coding tools used

Disclosed as the brief requires.

**Claude (Claude Code)** was used throughout this project for:

- scaffolding boilerplate — project structure, Dockerfiles, Compose configuration, DTO and entity skeletons;
- drafting documentation, including this README and the architecture document;
- generating test cases and test scaffolding from a specification I wrote.

Every architectural decision in this project — the two-mechanism duplicate-prevention design, the choice to pin Spring Boot 3.5.16, the port/adapter shape of the AI integration, the validation gate that makes the model's output non-authoritative — is mine. I reviewed every line of submitted code, I understand how all of it works, and I can modify, extend or defend any part of it in a live review.

---

## Repository layout

```
project4/
  README.md
  .env.example
  docker-compose.yml
  docker/nginx/nginx.conf        # the gateway in front of the backend replicas
  docs/ARCHITECTURE.md           # full design, threat model, trade-offs
  backend/
    Dockerfile
    src/main/java/com/example/scheduler/
      auth/        config/       common/
      job/{api,app,domain,infra}
      scheduling/  execution/    ai/  ai/tools/
    src/main/resources/db/migration/   # V1 … V6
  frontend/
    Dockerfile
    next.config.ts, vitest.config.ts
    src/app/       # (auth)/login, (dashboard)/{jobs,executions,metrics}
    src/lib/api/   # typed client, query keys, mutations
  scripts/         # test.sh, deploy.sh, make-docs-pdf.sh
```
