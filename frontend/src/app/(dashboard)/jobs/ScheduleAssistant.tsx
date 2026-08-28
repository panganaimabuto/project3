"use client";

import { useState } from "react";
import { apiFetch, ApiError } from "@/lib/api/client";
import {
  MIN_CONFIRMABLE_CONFIDENCE,
  type ScheduleProposal,
} from "@/lib/api/types";
import { formatAbsolute } from "@/lib/time";
import { controlClassName } from "@/components/ui";

/**
 * Natural language to a proposed cron.
 *
 * Three properties this component exists to preserve, in order of importance:
 *
 * 1. **It cannot activate anything.** Confirming only writes the cron and
 *    timezone into the form fields. The job is still created by the normal
 *    submit, which re-validates server-side. The model is a typing accelerator
 *    with no privileges.
 * 2. **The fire times shown are the server's.** They are rendered from the
 *    proposal's `nextRuns`, which the backend computed itself after discarding
 *    whatever the model claimed. An operator confirming is agreeing to the
 *    engine's arithmetic.
 * 3. **It is never the only way in.** The manual cron field is always present,
 *    so a provider outage costs one convenience rather than the feature.
 */
export default function ScheduleAssistant({
  timezone,
  onAccept,
  /** Skip the collapsed link when the caller already provides the affordance. */
  startOpen = false,
  /** The confirm label; differs when accepting navigates rather than fills a field. */
  acceptLabel = "Use this schedule",
}: {
  timezone: string;
  onAccept: (cronExpression: string, timezone: string) => void;
  startOpen?: boolean;
  acceptLabel?: string;
}) {
  const [open, setOpen] = useState(startOpen);
  const [request, setRequest] = useState("");
  const [proposal, setProposal] = useState<ScheduleProposal | null>(null);
  const [error, setError] = useState<{ message: string; correlationId?: string } | null>(null);
  const [pending, setPending] = useState(false);

  const MAX_LENGTH = 500;

  async function propose() {
    const text = request.trim();
    if (!text) return;

    setPending(true);
    setError(null);
    setProposal(null);
    try {
      const result = await apiFetch<ScheduleProposal>("/api/v1/ai/schedule-proposals", {
        method: "POST",
        // apiFetch serialises this itself; passing a string here would
        // double-encode it and the server would reject the body.
        body: { request: text, timezone },
      });
      setProposal(result);
    } catch (err) {
      // Every provider failure mode arrives as one 503. The remedy is always the
      // same and is stated rather than implied: type the cron yourself.
      const apiError = err instanceof ApiError ? err : null;
      setError({
        message:
          apiError?.detail ??
          "The assistant could not be reached. Enter the cron expression manually to continue.",
        correlationId: apiError?.correlationId ?? undefined,
      });
    } finally {
      setPending(false);
    }
  }

  function accept() {
    if (!proposal) return;
    onAccept(proposal.cronExpression, proposal.timezone);
    if (!startOpen) setOpen(false);
    setProposal(null);
    setRequest("");
  }

  if (!open && !startOpen) {
    return (
      <button
        type="button"
        onClick={() => setOpen(true)}
        className="text-[13px] text-accent hover:underline"
      >
        Describe it instead
      </button>
    );
  }

  const lowConfidence = proposal ? proposal.confidence < MIN_CONFIRMABLE_CONFIDENCE : false;
  const needsClarification = proposal ? proposal.ambiguous || lowConfidence : false;

  return (
    <div className="rounded-md border border-line bg-raised p-3" data-testid="schedule-assistant">
      <div className="mb-2 flex items-baseline justify-between gap-3">
        <label htmlFor="assistant-request" className="text-[13px] font-medium">
          Describe the schedule
        </label>
        {startOpen ? null : (
          <button
            type="button"
            onClick={() => {
              setOpen(false);
              setProposal(null);
              setError(null);
            }}
            className="text-[12px] text-muted hover:underline"
          >
            Close
          </button>
        )}
      </div>

      <textarea
        id="assistant-request"
        value={request}
        maxLength={MAX_LENGTH}
        onChange={(e) => setRequest(e.target.value)}
        rows={2}
        placeholder="run the daily reconciliation report every weekday at 6:30 PM"
        className={`${controlClassName} h-auto py-1.5`}
        spellCheck={false}
      />

      <div className="mt-2 flex items-center gap-3">
        <button
          type="button"
          onClick={propose}
          disabled={pending || request.trim().length === 0}
          className="rounded-md bg-accent px-3 py-1.5 text-[13px] font-medium text-white disabled:opacity-50"
        >
          {pending ? "Asking…" : "Suggest schedule"}
        </button>
        <span className="text-[12px] text-muted">
          {request.length}/{MAX_LENGTH}
        </span>
      </div>

      {error ? (
        <div
          role="alert"
          className="mt-3 rounded-md border border-line bg-sunken p-2.5 text-[13px]"
        >
          <p>{error.message}</p>
          {error.correlationId ? (
            <p className="mt-1 font-mono text-[11px] text-muted">
              Correlation ID: {error.correlationId}
            </p>
          ) : null}
        </div>
      ) : null}

      {proposal ? (
        <div className="mt-3 rounded-md border border-line bg-sunken p-3" data-testid="proposal">
          <div className="mb-2 flex flex-wrap items-center gap-2">
            <span className="rounded bg-accent/15 px-1.5 py-0.5 text-[11px] font-medium text-accent">
              AI-generated — review before activating
            </span>
            <span className="text-[11px] text-muted">
              {proposal.providerUsed} · confidence {(proposal.confidence * 100).toFixed(0)}%
            </span>
          </div>

          <p className="text-[13px]">{proposal.interpretation}</p>

          <dl className="mt-2 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-[13px]">
            <dt className="text-muted">Cron</dt>
            <dd className="font-mono">{proposal.cronExpression}</dd>
            <dt className="text-muted">Timezone</dt>
            <dd>{proposal.timezone}</dd>
          </dl>

          <div className="mt-3">
            <p className="text-[12px] text-muted">
              Next runs, computed by the scheduler — not by the model
            </p>
            <ul className="mt-1 space-y-0.5 text-[13px]">
              {proposal.nextRuns.map((run) => (
                <li key={run} className="font-mono text-[12px]">
                  {formatAbsolute(run, proposal.timezone)}
                </li>
              ))}
            </ul>
          </div>

          {needsClarification ? (
            <p
              className="mt-3 rounded-md border border-line bg-raised p-2 text-[13px]"
              data-testid="clarification"
            >
              {proposal.clarification ??
                "This request was ambiguous. Check the cron and timezone before using it."}
            </p>
          ) : null}

          <div className="mt-3 flex items-center gap-2">
            <button
              type="button"
              onClick={accept}
              className="rounded-md border border-accent px-3 py-1.5 text-[13px] font-medium text-accent"
            >
              {needsClarification ? "Use anyway" : acceptLabel}
            </button>
            <button
              type="button"
              onClick={() => setProposal(null)}
              className="rounded-md border border-line px-3 py-1.5 text-[13px]"
            >
              Discard
            </button>
          </div>

          <p className="mt-2 text-[12px] text-muted">
            This only fills in the fields below. The job is created when you submit the
            form, and the server validates the schedule again.
          </p>
        </div>
      ) : null}
    </div>
  );
}
