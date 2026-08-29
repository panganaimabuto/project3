# Getting started

From the zip to a working console. About five minutes, most of it waiting for
the first image build.

Written for Windows because that is where the sharp edges are; macOS and Linux
notes are inline where they differ.

---

## Before you start

You need **Docker Desktop**, running. Nothing else — no Java, no Node, no
PostgreSQL. Everything builds and runs in containers.

- Windows: Docker Desktop with the **WSL2 backend** (the default).
- Check it is actually running: the whale icon in the tray should not say
  "starting". `docker version` should print both a Client and a Server section.

Give Docker at least **4 GB of memory** (Settings → Resources). The stack runs
PostgreSQL, two backend replicas, nginx and Next.js.

---

## Step 1 — Unzip

Extract the archive somewhere with a **short path and no spaces**:

```
C:\dev\scheduler
```

Deep paths under `C:\Users\<name>\Downloads\...` can exceed Windows' path limit
during the Node build and fail in ways that are hard to read.

Open **PowerShell** in that folder. Every command below is run from there — the
folder containing `docker-compose.yml`.

---

## Step 2 — Create your `.env`

```powershell
Copy-Item .env.example .env
```

macOS/Linux: `cp .env.example .env`

Now open `.env` and set two values. Everything else has a working default.

**`POSTGRES_PASSWORD`** — anything, this is a local database:

```
POSTGRES_PASSWORD=local-dev-password
```

**`JWT_SECRET`** — must be at least 32 characters. The application **refuses to
start** with the placeholder, deliberately: a scheduler that signs tokens with a
secret from a public repository is worse than one that is down. Generate one:

```powershell
# PowerShell
-join ((48..57) + (65..90) + (97..122) | Get-Random -Count 48 | % {[char]$_})
```

```bash
# macOS / Linux
openssl rand -base64 48
```

Paste the result:

```
JWT_SECRET=<the 48 characters you just generated>
```

> **Windows: save the file with LF line endings.** VS Code shows `CRLF`/`LF` in
> the bottom-right status bar — click it and choose `LF`. Notepad cannot do
> this; use VS Code or Notepad++. A stray carriage return ends up *inside* the
> password value, so the seeded account gets a password with an invisible
> character on the end and your login fails with what looks like the right
> password. The application strips whitespace defensively, but LF avoids the
> whole question.

Leave `SPRING_PROFILES_ACTIVE=demo`. Without it no demo accounts are created and
every login fails.

---

## Step 3 — Start it

```powershell
docker compose up --build
```

The first run downloads base images and compiles both applications. **Expect
5–15 minutes**, longer on a slow connection. Later runs take seconds.

Leave this window open — it streams the logs. To run it in the background
instead, add `-d`.

You are ready when the log settles and shows something like:

```
backend-1  | Started SchedulerApplication in 8.4 seconds
backend-2  | Started SchedulerApplication in 8.9 seconds
frontend-1 | ✓ Ready in 412ms
```

Two backend lines is correct. The stack runs **two replicas** on purpose — the
scheduler is designed to prevent duplicate execution across instances, and
running one would prove nothing.

Check health from a second PowerShell window:

```powershell
curl http://localhost:8080/actuator/health
```

Expect `{"status":"UP",...}`.

---

## Step 4 — Sign in

Open **`http://localhost:3000`** — type it exactly.

| | |
|---|---|
| Full access | `admin` / `admin123` |
| Read-only | `viewer` / `viewer123` |

> **Use `localhost`, not the machine name or IP address.** Over plain HTTP the
> browser will not keep the session cookie on any other address, and the login
> silently bounces you back to the sign-in page as though the password were
> wrong. If you need to reach the console from another machine, put HTTPS in
> front of it — see [`DEPLOYMENT.md`](DEPLOYMENT.md).

You should land on the jobs list with four seeded jobs. One of them,
**Heartbeat check**, runs every two minutes, so within a couple of minutes the
**Executions** tab fills on its own. That is the scheduler working unattended.

---

## Step 5 — Look around

| Page | What it shows |
|---|---|
| **Jobs** | Schedules, next run in CAT, enable/disable, run now |
| **Executions** | Every run, live-refreshing while anything is in progress |
| **Metrics** | Counts by status, average duration, failure rate |
| Swagger | http://localhost:8080/swagger-ui.html |

Three things worth doing, in order:

1. **Press "Run now"** on *Heartbeat check* and watch the row move through
   `RUNNING` with a progress bar to `SUCCESS`. Nothing is polled by hand.
2. **Run "Nightly export (known failure)"**. It fails on purpose at step 3 of 5,
   and the execution detail shows the reason and a correlation ID that appears
   verbatim in the backend logs.
3. **Open a job and press "Describe it instead"**, then type
   *"every weekday at 6:30 PM"*. The assistant proposes a cron expression; the
   next-run times shown are computed by the server, not the model.

### The assistant panel

The chat docked on the right needs a real AI provider. With the default
`AI_PROVIDER=mock` it shows "no provider configured" and everything else works
normally. To enable it, set in `.env`:

```
AI_PROVIDER=anthropic
ANTHROPIC_API_KEY=sk-ant-...
```

then `docker compose up -d --force-recreate backend`.

The schedule assistant in step 3 above works offline on `mock`, without a key.

---

## Stopping and starting

```powershell
docker compose stop     # stop, keep the database
docker compose start    # start again
docker compose down     # remove containers, keep the database
docker compose down -v  # remove containers AND the database
```

`down -v` deletes your data and re-seeds the demo accounts on the next start.
That is the fix for most "it worked yesterday" problems.

---

## If something is wrong

Run the diagnostic first — it checks the four things that actually cause this,
in the order they happen:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\doctor.ps1
```

| Symptom | Cause | Fix |
|---|---|---|
| Login rejects a correct password | Not on `localhost`, over plain HTTP | Use `http://localhost:3000` |
| Login rejects a correct password | Database seeded with an older password | `docker compose down -v` then `up -d` |
| Login rejects a correct password | `.env` saved as CRLF | Re-save as LF, then `down -v` |
| Every login fails, no accounts exist | `SPRING_PROFILES_ACTIVE` is not `demo` | Set it, then `down -v` |
| Backend exits immediately | `JWT_SECRET` missing or under 32 chars | Set a real one |
| `port is already allocated` | Something else on 3000, 8080 or 5432 | Change `FRONTEND_PORT` / `BACKEND_PORT` / `POSTGRES_PORT` in `.env` |
| Build fails, `no space left on device` | Docker disk full | `docker system prune -af` |

To prove the backend and the account are fine, bypassing the browser entirely:

```powershell
curl.exe -X POST http://localhost:8080/api/v1/auth/login `
  -H "Content-Type: application/json" `
  -d '{\"username\":\"admin\",\"password\":\"admin123\"}'
```

A token in the response means the API and the seeded account are correct, and
the problem is in the browser — which almost always means the address is not
`localhost`.

---

## Running the tests

```powershell
docker run --rm -v ${PWD}/backend:/app -v maven-repo:/root/.m2 `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -w /app maven:3.9-eclipse-temurin-21 mvn -B test
```

The integration tests start a real PostgreSQL through Testcontainers, so Docker
must be running. Frontend tests need Node: `cd frontend; npm ci; npm test`.

---

## Where to read next

| | |
|---|---|
| What it is and why it is built this way | [`../README.md`](../README.md) |
| The design, the concurrency argument, the threat model | [`ARCHITECTURE.md`](ARCHITECTURE.md) |
| Production deployment, monitoring, recovery | [`DEPLOYMENT.md`](DEPLOYMENT.md) |
| Walkthrough script for the review | [`DEMO-SCRIPT.md`](DEMO-SCRIPT.md) |

PDF editions of all of these are in [`pdf/`](pdf/).
