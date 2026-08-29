# Deployment

Three supported paths, in increasing order of operational weight. All three run
the same two images; only the surrounding infrastructure changes.

---

## Running on Windows

Everything below works under Docker Desktop with the WSL2 backend. Two things
differ from macOS and Linux and both have bitten someone:

- **Open the console at `http://localhost:3000` exactly.** Not the machine name,
  not the LAN IP — see *TLS is not optional beyond localhost* below for why the
  login silently fails on those.
- **Keep `.env` as LF, not CRLF.** A trailing carriage return ends up inside the
  value, so the seeder hashes `admin123\r` while you type `admin123`. The
  repository ships a `.gitattributes` that forces LF on checkout, and the
  application now strips surrounding whitespace from these values, so this
  should not arise — but if it does, `scripts\doctor.ps1` detects it.

`powershell -ExecutionPolicy Bypass -File scripts\doctor.ps1` checks both, plus
container health and whether the API accepts the demo password directly.

## 1. Local / review (one command)

```bash
cp .env.example .env
openssl rand -base64 48        # paste into JWT_SECRET
# set POSTGRES_PASSWORD to anything
docker compose up --build
```

| Service | URL |
|---|---|
| Console | http://localhost:3000 |
| API | http://localhost:8080 |
| Swagger UI | http://localhost:8080/swagger-ui.html |
| Health | http://localhost:8080/actuator/health |
| Metrics (Prometheus) | http://localhost:8080/actuator/prometheus |

Sign in as `admin` / `admin123` (ADMIN) or `viewer` / `viewer123` (VIEWER).

This stack runs **two backend replicas behind an nginx gateway** deliberately.
`docker compose logs backend` shows one instance winning the materializer lock
each tick while both execute claimed work — the distributed behaviour is
observable rather than asserted.

---

## 2. Single VM (production overlay)

```bash
./scripts/deploy.sh build
./scripts/deploy.sh up
./scripts/deploy.sh status
```

The overlay in `docker-compose.prod.yml` changes five things that matter:

| Change | Why |
|---|---|
| Postgres port not published | Nothing outside the compose network should reach the database |
| `demo` profile dropped | No seeded accounts with known passwords |
| Images pinned and pulled, not built on the box | A deploy should not depend on a compiler being present |
| Memory limits per service | One runaway job cannot starve the host |
| Log rotation (`max-size`, `max-file`) | An unbounded json-file driver eventually fills the disk |

`scripts/deploy.sh` refuses to start if `JWT_SECRET` is missing, shorter than 32
bytes, or still one of the known placeholder strings. Failing to boot is the
correct behaviour: a scheduler that signs tokens with a secret from the
repository is worse than one that is down.

### TLS is not optional beyond localhost

The session cookie is marked `Secure` whenever the browser reached the console
over HTTPS, and browsers **silently discard a `Secure` cookie sent over plain
HTTP**. `localhost` is exempt — browsers treat it as a secure context — and
nothing else is.

The practical consequence, which is worth knowing before someone hits it: serving
the console on a LAN address or hostname over plain HTTP produces a login that
returns `200` and then bounces straight back to the sign-in page, because the
cookie was thrown away. It looks exactly like a rejected password and there is
nothing in the server logs to say otherwise.

So there are two supported ways to run this:

| Address | Scheme | Works |
|---|---|---|
| `http://localhost:3000` | HTTP | Yes — browsers treat localhost as secure |
| `https://scheduler.example.com` | HTTPS | Yes — the intended production shape |
| `http://192.168.1.50:3000` | HTTP | **No.** The cookie is discarded |

Behind a TLS-terminating proxy the hop to Next is plain HTTP, so forward the
original scheme or the cookie will be built for the wrong one:

```nginx
proxy_set_header X-Forwarded-Proto $scheme;
```

The cookie logic reads `X-Forwarded-Proto` first and falls back to the request
URL, so a correctly configured proxy needs nothing else.

### What to put in front of it

Terminate TLS at a reverse proxy (Caddy or nginx) in front of `frontend:3000`.
The API does not need to be publicly reachable at all — the Next.js BFF is the
only client, and it talks to `gateway:8080` over the internal network. Exposing
only the console reduces the attack surface to one port.

---

## 3. Managed containers (Fly.io, Render, ECS, Cloud Run)

The images are ordinary stateless containers, so any of these work. Two things
need care.

**Postgres must be managed, not a container.** Use RDS, Cloud SQL, Fly Postgres,
Neon or Supabase, and point `SPRING_DATASOURCE_URL` at it. The scheduler's entire
correctness argument — the partial unique index, `SKIP LOCKED`, advisory
locking — depends on a single durable Postgres. A container with an ephemeral
volume silently discards it.

**Split the tiers once traffic justifies it.** Run the same image twice:

| Deployment | `SCHEDULER_ENABLED` | Role |
|---|---|---|
| `scheduler-api` | `false` | Serves HTTP only. Scale on request latency. |
| `scheduler-worker` | `true` | Runs materializer, workers and reaper. Scale on `scheduler_lag_seconds`. |

This matters because the two tiers fail differently: a slow job should never
degrade API latency, and a traffic spike should never delay a cron. Until then,
leaving both on in one deployment is simpler and correct.

### Environment variables that must be set

| Variable | Notes |
|---|---|
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | Managed Postgres |
| `JWT_SECRET` | ≥32 bytes. Rotate by restarting; existing tokens are invalidated |
| `APP_DEFAULT_TIMEZONE` | `Africa/Harare` (CAT) by default |
| `SCHEDULER_ENABLED` | `true` on workers, `false` on API-only nodes |
| `AI_PROVIDER` | `mock` needs no key. `anthropic` / `openai` / `groq` need theirs |
| `SPRING_PROFILES_ACTIVE` | Never `demo` in production |

---

## Migrations

Flyway runs automatically on boot and takes a lock, so starting several replicas
at once is safe — one migrates, the rest wait. Migrations are forward-only; there
are no `down` scripts, because an automated rollback that drops a column is a
data-loss incident waiting for a bad night. To roll back, deploy the previous
image and write a new forward migration.

For a zero-downtime deploy, keep each migration backward-compatible with the
running version (add columns nullable, backfill, then tighten in a later
release), since both versions are briefly live at once.

## Rollout and rollback

Rolling deploys are safe by construction. A replica taken down mid-execution
leaves its rows `RUNNING` with a lease; the reaper on a surviving replica
reclaims them within one lease period (60s by default). That is the same
`kill -9` recovery path the tests exercise, so every deploy exercises it too.

Handlers must therefore be idempotent — both shipped handlers are.

## Backup and recovery

Postgres holds everything: job definitions, execution history, scheduler locks.
Use the provider's point-in-time recovery, and verify it by restoring into a
scratch database — an untested backup is a guess.

After a restore, jobs resume from their stored `next_run_at`. Runs missed during
the outage are governed by each job's `misfire_policy`: `RUN_ONCE` fires once and
realigns, `SKIP` realigns silently. Neither replays the whole backlog, which is
what prevents a catch-up storm on recovery.

## What to monitor

| Signal | Source | Why |
|---|---|---|
| `scheduler_lag_seconds` | `/actuator/prometheus` | **The one to alert on.** Seconds the oldest unclaimed run has waited. Sustained growth means workers cannot keep up |
| `scheduler_executions_total{status}` | same | Failure rate by job type |
| `scheduler_leases_expired` | same | Non-zero means replicas are dying mid-run |
| `scheduler_execution_duration` | same | p95/p99 per job type |
| `/actuator/health` | HTTP | Liveness and readiness probes (the only unauthenticated actuator route) |

`/actuator/prometheus` requires authentication, which is the right default for a
publicly-routed port but means a scraper needs a credential. In production, bind
the management endpoints to a separate port on the internal network
(`management.server.port`) and scrape that, rather than opening the route on the
public one.

Logs are ECS-format JSON on stdout with a `correlationId` on every line, so a
failure seen in the console can be traced end to end by that id.
