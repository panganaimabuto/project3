# Demo recording script

A 5–10 minute walkthrough. The brief (§8) requires you to show **the main flow, one
failure path, the AI feature, and the tests running**. §9 lists what reviewers are
actually judging, and every one of those is answered somewhere below:

| What they're checking (§9) | Where it lands |
|---|---|
| Explain the architecture without hiding behind framework terminology | Segment 1 |
| Trace one request end to end | Segment 3 |
| Explain one trade-off and the alternative you rejected | Segment 2 |
| Show what happens when a dependency fails | Segments 4 and 5 |
| Explain how you'd scale it and what breaks first | Segment 7 |
| Identify security risks in your own solution | Segment 7 |
| Modify a small piece of behaviour live | Keep in reserve; see "If they ask you to change something" |

---

## Before you hit record

```bash
cd ~/Downloads/project4
docker compose down -v          # empty database, so seeding is visible
docker compose up -d
until curl -sf localhost:8080/actuator/health >/dev/null; do sleep 3; done
```

Have these open in tabs, in this order:

1. `http://localhost:3000/jobs` — the console
2. A terminal in the repo root
3. `docs/ARCHITECTURE.md` (for the diagram in §3.1)
4. `http://localhost:8080/swagger-ui/index.html`

Sign in as **admin / admin123** *before* recording, so you don't burn 20 seconds on it.

Two ground rules that matter more than the script:

- **Say the "why" before the "what".** Anyone can narrate a screen. The marks are for
  judgement.
- **Don't hide the rough edges.** Every known limitation in this project is deliberate
  and defensible. Volunteering one is worth more than being caught by it.

---

## Segment 1 — What this is, and the one hard problem (60s)

Show the console with the jobs list on screen.

> "This is a distributed job scheduler with an operations console. Operators define
> one-off and recurring jobs, run them on demand, cancel them, and inspect execution
> history without touching a server.
>
> The interesting problem isn't the CRUD. It's this: I'm running **two backend
> replicas**. When a cron fires, both of them believe it fired. Exactly one execution
> must happen, and either replica must be able to pick it up."

Point at the header: **Times in CAT · Africa/Harare**.

> "One thing to notice early — everything is stored as UTC instants, but cron fields are
> interpreted in each job's own timezone, and the console renders in CAT. Those are
> three different decisions and conflating them is the classic scheduler bug."

---

## Segment 2 — The design, and the trade-off (90s)

This is the highest-value 90 seconds in the recording. Say it slowly.

> "I solved it with two mechanisms, deliberately, because deciding and doing are
> different problems.
>
> **The materializer serialises the decision.** Every replica ticks every five seconds,
> but a ShedLock advisory lock means only one does the work. It finds due jobs and
> writes a `job_executions` row — the run exists as a durable row *before* any worker
> touches it.
>
> **The workers parallelise the execution.** Every replica polls the same queue with
> `SELECT … FOR UPDATE SKIP LOCKED`. Rows locked by another transaction get stepped
> over rather than waited on, so eight workers claim eight disjoint sets with no
> coordinator. Adding a replica adds capacity.
>
> **Serialise the decision, parallelise the work.**"

Then the line that matters most:

> "Underneath both there's a partial unique index on `(job_id, scheduled_for, attempt)`.
> If the lock were ever misconfigured, or a clock skewed, or a lease expired early, the
> second insert just fails. So the lock is an *optimisation*; the **index** is the
> guarantee. That's the difference between hoping you win a race and making the race
> unwinnable."

**The trade-off, and what you rejected:**

> "The obvious alternative is Quartz. It's twenty years mature and it solves this. I
> rejected it because its clustered mode is another schema and another misfire model I'd
> be explaining second-hand — and this assessment is grading whether I understand
> concurrency, which Quartz would hide. Two hundred lines I can defend line by line beat
> a framework I can only describe. For a real production system I'd say Quartz or
> Temporal, and that's written up in `docs/adr/0002`."

---

## Segment 3 — Main flow, traced end to end (90s)

Click **Run now** on *Heartbeat check*. While it runs:

> "That POST went from the browser to a Next.js route handler — the JWT lives in an
> httpOnly cookie, so JavaScript can't read it and an XSS bug can't steal it. The
> handler attaches a bearer token and a correlation ID and proxies to Spring.
>
> Spring checked the role at the filter, inserted a PENDING row, and returned `201`
> immediately. **Nothing ran on the request thread.**
>
> Within a second a worker on one of the two replicas claimed it with `SKIP LOCKED`,
> flipped it to RUNNING, and started executing on a virtual thread."

Point at the progress bar moving.

> "The console polls every two seconds while anything is running, ten when nothing is,
> and stops entirely when the tab is hidden."

Open the execution detail when it finishes.

> "Start, end, duration, status, the worker that ran it, and the correlation ID — which
> is the same ID in the backend logs, so a failure in the UI is one grep from the cause."

Then open *Daily reconciliation report* → an execution → the result panel.

> "This one does real work — it aggregates orders by region and stores the result. It's a
> pure read plus a write to its own row, so it's idempotent, which matters in a second."

---

## Segment 4 — The failure path (60s)

Run **Nightly export (known failure)**.

> "This one fails on purpose, at step 3 of 5."

When it goes red, open it.

> "Failure type, the reason, how far it got, and the correlation ID. No stack trace ever
> reaches the client — that goes to the log, correlated by that ID."

Then the point worth making:

> "The failure I'd actually highlight is a different one. Earlier I killed a replica
> mid-execution. Its rows sat RUNNING with nobody running them — that's the case most
> schedulers get wrong, because a dead worker's rows are invisible to the claim query
> and the job just silently stops happening.
>
> Every claim carries a **lease** the worker has to keep extending. A reaper finds
> expired leases and reclaims them. So the guarantee is honestly **at-least-once**, not
> exactly-once — a handler that crashed halfway may run again, which is exactly why both
> handlers are idempotent. Claiming exactly-once here would be false."

---

## Segment 5 — The AI feature (75s)

Click the **Schedule assistant** button, bottom-right of any screen. Type:

> `run the daily reconciliation report every weekday at 6:30 PM`

> "That's the brief's own example sentence."

When the proposal appears:

> "It proposed `0 30 18 * * MON-FRI` in Africa/Harare, with a plain-English reading and
> a confidence score. The badge says AI-generated and nothing is saved yet.
>
> The important part is what the server did with it. **The model never writes.** It
> returns a proposal, and I re-run every validator a hand-typed cron faces — same parser,
> same dialect, no weaker path for machine-authored schedules. I reject unsupported cron
> syntax, invalid timezones, and anything firing more than once a minute, which is the
> AI-specific abuse path.
>
> And these next-run times aren't the model's. **I compute them myself and throw away
> whatever it claimed**, so when the operator confirms, they're confirming against the
> engine's arithmetic."

Then the honesty beat:

> "It runs on Anthropic here, but `AI_PROVIDER=mock` is the default — an offline parser,
> so you can run this whole project with no API key and no cost. There are adapters for
> OpenAI and Groq behind the same port.
>
> Wiring the live provider actually caught a bug the mock never could: the adapter set
> `temperature`, and current Anthropic models reject sampling parameters with a 400. Every
> proposal failed — but it failed *gracefully*: a clean 503, a correlation ID, and the
> manual cron field still right there. The AI is never on the critical path."

---

## Segment 6 — Two replicas, and the tests (75s)

```bash
docker compose logs backend | grep -i "materializ\|claimed" | tail -20
```

> "Two replicas. One wins the materializer lock each tick; both claim and execute work."

Then:

```bash
./scripts/test.sh unit          # fast, no Docker
# or the full suite:
# cd backend && mvn test
```

> "199 backend tests and 39 frontend. The ones that matter run against real PostgreSQL in
> Testcontainers, because every interesting bug here is a concurrency bug and none of them
> reproduce on H2."

Call out one by name:

> "`DuplicatePreventionIntegrationTest` races two materializers on the same window and
> asserts exactly one row — then does it again *with the application lock removed*, to
> prove the guarantee is the index rather than the lock. And it asserts what the index
> deliberately does **not** block: a manual run-now, and a retry attempt."

---

## Segment 7 — Scaling, and what I'd criticise (60s)

> "**What breaks first**: the claim query. Every worker polls the same hot index. That
> binds around a few hundred executions a second. In-place fixes are jittered polling, a
> bigger batch, then sharding the claim by job-ID hash. Past that Postgres stops being the
> queue and a broker takes over, with Postgres kept as the ledger.
>
> **The metric I'd page on** is scheduler lag — how long the oldest unclaimed run has been
> waiting. Counts tell you what already happened; lag tells you you're falling behind while
> it's still happening.
>
> **Security risks in my own solution**: the JWT has no refresh or revocation, so logout is
> client-side only. `RUNNING` executions cancel cooperatively — I can't safely kill a
> thread. And there's a window where a replica dying between recording a failure and
> queueing its retry loses that retry; closing it properly needs an outbox, which I judged
> too much machinery for four days.
>
> The thing I'd defend hardest is that **there is no code path in this repo that executes a
> shell command or resolves a class from user input**. Job types are a sealed enum with
> typed payloads. For a scheduler, that's the whole ball game."

---

## If they ask you to change something live

§9 says they may. Rehearse **one** of these — each is a single file and under two minutes:

| Ask | Change |
|---|---|
| "Make it poll faster" | `SCHEDULER_WORKER_POLL_INTERVAL_MS` in `.env`, restart backend |
| "Add a field to the API response" | Add to `ExecutionDtos.ExecutionResponse` + its `from(...)` mapper |
| "Change the minimum interval" | `MIN_INTERVAL` in `CronScheduleCalculator` — then show its test fail |
| "Make a job retry more" | `maxAttempts` on the job in the edit form; show the retry row appear |

The third is the best one to volunteer: changing a rule and watching the test catch it
proves the tests are load-bearing.

---

## Questions to have an answer ready for

**"Why not exactly-once?"**
> Because it's not achievable here without distributed transactions across the job's side
> effects. At-least-once plus idempotent handlers is the honest, standard answer.

**"What if two people edit the same job?"**
> Optimistic locking. Second writer gets a 409 naming the field, and the UI offers to
> reload or knowingly overwrite. Never a silent last-write-wins.

**"Why is the frontend proxying instead of calling the API directly?"**
> So the JWT can live in an httpOnly cookie. Costs one hop; removes token theft via XSS.

**"What happens if Postgres goes down?"**
> Everything stops, deliberately. It's the single source of truth for schedules, history
> and locks. Runs resume from stored `next_run_at`, and each job's misfire policy decides
> whether missed windows fire once or are skipped — neither replays the backlog, because
> catch-up storms after an outage are a classic incident.

**"Did you use AI to write this?"**
> Yes, and it's disclosed in the README as the brief requires. Then move straight to
> something specific you can explain — the DST fall-back bug is the best one, because it's
> a real defect a test caught and the fix is three lines you can point at.

---

## Timing

| Segment | Target | Cumulative |
|---|---|---|
| 1 What it is | 1:00 | 1:00 |
| 2 Design + trade-off | 1:30 | 2:30 |
| 3 Main flow | 1:30 | 4:00 |
| 4 Failure path | 1:00 | 5:00 |
| 5 AI feature | 1:15 | 6:15 |
| 6 Replicas + tests | 1:15 | 7:30 |
| 7 Scaling + risks | 1:00 | 8:30 |

Leaves ~90 seconds of slack inside the 10-minute cap. If you're running long, **cut
Segment 6's log tailing, not Segment 2** — the design argument is what's being graded.

## If something breaks on camera

Don't restart and re-record. Say what you think happened, check the correlation ID in the
logs, and narrate the diagnosis. Debugging your own system calmly reads better than a
clean take, and it's precisely what §9 is trying to observe.
