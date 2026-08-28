"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import clsx from "clsx";
import { api } from "@/lib/api/client";
import type { ExecutionResponse } from "@/lib/api/types";
import { JOB_TYPE_LABELS, TRIGGER_TYPE_LABELS, isExecutionActive } from "@/lib/api/types";
import { queryKeys, useCancelExecution } from "@/lib/api/queries";
import { useAdaptivePollInterval } from "@/lib/hooks/useAdaptivePolling";
import { formatAbsolute, formatDuration, formatRelative, toIsoAttribute } from "@/lib/time";
import CopyButton from "@/components/CopyButton";
import { StatusPill } from "@/components/StatusPill";
import {
  Badge,
  Button,
  Card,
  DetailRow,
  ErrorState,
  Mono,
  ProgressBar,
  SectionHeading,
  Skeleton,
} from "@/components/ui";

/**
 * The screen an operator opens when something went wrong.
 *
 * Everything here is chosen for that moment: the timeline says where it got to,
 * the correlation id is one click from the clipboard because the next step is
 * grepping the backend log with it, and a failure's type and reason are at the
 * top rather than buried under the successful-case chrome.
 */
export default function ExecutionDetail({ executionId }: { executionId: string }) {
  const [active, setActive] = useState(true);
  const refetchInterval = useAdaptivePollInterval(active);

  const execution = useQuery({
    queryKey: queryKeys.execution(executionId),
    queryFn: () => api.get<ExecutionResponse>(`/api/v1/executions/${executionId}`),
    refetchInterval,
  });

  const data = execution.data;

  useEffect(() => {
    // A terminal execution never changes again, so polling stops entirely --
    // the only reason to keep asking is a status that can still move.
    setActive(data ? isExecutionActive(data.status) : true);
  }, [data]);

  const cancel = useCancelExecution();

  if (execution.isPending) return <ExecutionDetailSkeleton />;

  if (execution.isError) {
    return (
      <Card>
        <ErrorState
          error={execution.error}
          title="Could not load this execution"
          onRetry={() => void execution.refetch()}
          retrying={execution.isFetching}
        />
      </Card>
    );
  }

  const running = data !== undefined && isExecutionActive(data.status);
  const row = execution.data;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <Link href="/executions" className="text-[12px] text-ink-muted hover:text-accent">
              Executions
            </Link>
            <span className="text-[12px] text-ink-subtle">/</span>
            <Link
              href={`/jobs/${row.jobId}`}
              className="truncate text-[17px] font-semibold tracking-tight hover:text-accent"
            >
              {row.jobName}
            </Link>
            <StatusPill status={row.status} />
          </div>
          <div className="mt-1 flex flex-wrap items-center gap-2 text-[12px] text-ink-muted">
            <Badge tone={row.jobType === "DATA_SUMMARY" ? "info" : "neutral"}>
              {JOB_TYPE_LABELS[row.jobType]}
            </Badge>
            <Badge tone={row.triggerType === "MANUAL" ? "accent" : "neutral"}>
              {TRIGGER_TYPE_LABELS[row.triggerType]}
            </Badge>
            <span>Attempt {row.attempt}</span>
            {row.triggeredBy && <span>· triggered by {row.triggeredBy}</span>}
          </div>
        </div>

        <div className="flex items-center gap-2">
          <span className="text-[11px] text-ink-subtle" aria-live="polite">
            {refetchInterval === false
              ? "Polling paused"
              : running
                ? `Live · every ${refetchInterval / 1000}s`
                : "Final"}
          </span>
          {running && (
            <Button
              size="sm"
              variant="danger"
              disabled={cancel.isPending}
              onClick={() => cancel.mutate(row)}
            >
              {cancel.isPending ? "Cancelling…" : "Cancel"}
            </Button>
          )}
        </div>
      </div>

      {/* Failure first. An operator on this page after an alert should not have
          to scroll past the happy path to find out what broke. */}
      {row.status === "FAILED" && (
        <Card className="border-danger/40 bg-danger-soft">
          <div role="alert" className="px-4 py-3">
            <p className="text-[13px] font-medium text-danger">
              {row.failureType ?? "Execution failed"}
            </p>
            <p className="mt-1 text-[12px] whitespace-pre-wrap text-ink">
              {row.failureReason ?? "No reason was recorded."}
            </p>
            {row.correlationId && (
              <div className="mt-2 flex items-center gap-1.5 text-[11px] text-ink-muted">
                <span>Correlation id:</span>
                <CopyButton value={row.correlationId} label="correlation id" />
              </div>
            )}
          </div>
        </Card>
      )}

      {row.status === "RUNNING" && (
        <Card>
          <div className="px-4 py-3">
            <div className="flex items-baseline justify-between">
              <p className="text-[12px] font-medium text-ink">In progress</p>
              <span className="text-[12px] text-ink-muted tabular">
                {Math.round(row.progressPct ?? 0)}%
              </span>
            </div>
            <ProgressBar
              className="mt-2"
              value={row.progressPct}
              label={`Progress of ${row.jobName}`}
            />
            <p className="mt-1.5 text-[11px] text-ink-subtle">
              Reported by {row.workerId ?? "the worker"} on its last heartbeat.
            </p>
          </div>
        </Card>
      )}

      <div className="grid gap-4 lg:grid-cols-[320px_minmax(0,1fr)]">
        <div className="space-y-4">
          <Card>
            <SectionHeading title="Timeline" />
            <div className="px-4 py-3">
              <Timeline execution={row} />
            </div>
          </Card>

          <Card>
            <SectionHeading title="Identifiers" />
            <dl className="px-4 py-3">
              <DetailRow label="Execution id">
                <CopyButton value={row.id} label="execution id" />
              </DetailRow>
              <DetailRow label="Correlation id">
                {row.correlationId ? (
                  <CopyButton value={row.correlationId} label="correlation id" />
                ) : (
                  <span className="text-ink-subtle">—</span>
                )}
              </DetailRow>
              <DetailRow label="Worker">
                {row.workerId ? <Mono>{row.workerId}</Mono> : <span className="text-ink-subtle">not yet claimed</span>}
              </DetailRow>
              <DetailRow label="Job">
                <Link href={`/jobs/${row.jobId}`} className="text-accent hover:underline">
                  {row.jobName}
                </Link>
              </DetailRow>
            </dl>
          </Card>
        </div>

        <div className="space-y-4">
          <Card>
            <SectionHeading title="Timings" description="All times in the console zone." />
            <dl className="grid gap-x-6 px-4 py-3 sm:grid-cols-2">
              <DetailRow label="Scheduled for">
                <time dateTime={toIsoAttribute(row.scheduledFor)}>
                  {formatAbsolute(row.scheduledFor)}
                </time>
                <div className="text-[11px] text-ink-subtle">
                  {formatRelative(row.scheduledFor)}
                </div>
              </DetailRow>
              <DetailRow label="Started">
                {row.startedAt ? formatAbsolute(row.startedAt) : <span className="text-ink-subtle">—</span>}
                {row.startedAt && (
                  <div className="text-[11px] text-ink-subtle">
                    {/* The gap between due and started is queue latency, which
                        is the number that explains a "late" job. */}
                    {formatDuration(
                      new Date(row.startedAt).getTime() - new Date(row.scheduledFor).getTime(),
                    )}{" "}
                    after it was due
                  </div>
                )}
              </DetailRow>
              <DetailRow label="Finished">
                {row.finishedAt ? formatAbsolute(row.finishedAt) : <span className="text-ink-subtle">—</span>}
              </DetailRow>
              <DetailRow label="Duration">
                <span className="tabular">
                  {row.durationMs === null && running ? "still running" : formatDuration(row.durationMs)}
                </span>
              </DetailRow>
            </dl>
          </Card>

          <Card className="overflow-hidden">
            <SectionHeading
              title="Result"
              description="Written by the handler to the execution row."
            />
            <div className="p-4">
              <ResultView execution={row} />
            </div>
          </Card>
        </div>
      </div>
    </div>
  );
}

// --- Timeline --------------------------------------------------------------

/**
 * The state machine, rendered. Each step is either reached (with its instant)
 * or not, so a PENDING row visibly has two steps still ahead of it rather than
 * simply lacking timestamps.
 */
function Timeline({ execution }: { execution: ExecutionResponse }) {
  const terminalLabel =
    execution.status === "SUCCESS"
      ? "Succeeded"
      : execution.status === "FAILED"
        ? "Failed"
        : execution.status === "CANCELLED"
          ? "Cancelled"
          : "Finished";

  const steps: { label: string; at: string | null; reached: boolean; tone: string }[] = [
    {
      label: "Queued",
      at: execution.scheduledFor,
      reached: true,
      tone: "bg-idle",
    },
    {
      label: "Claimed by a worker",
      at: execution.startedAt,
      reached: execution.startedAt !== null,
      tone: "bg-info",
    },
    {
      label: terminalLabel,
      at: execution.finishedAt,
      reached: execution.finishedAt !== null,
      tone:
        execution.status === "SUCCESS"
          ? "bg-ok"
          : execution.status === "FAILED"
            ? "bg-danger"
            : execution.status === "CANCELLED"
              ? "bg-warn"
              : "bg-idle",
    },
  ];

  return (
    <ol className="space-y-3">
      {steps.map((step, index) => (
        <li key={step.label} className="flex gap-3">
          <div className="flex flex-col items-center">
            <span
              className={clsx(
                "mt-1 size-2 shrink-0 rounded-full",
                step.reached ? step.tone : "bg-edge-strong",
              )}
              aria-hidden
            />
            {index < steps.length - 1 && <span className="mt-1 w-px flex-1 bg-edge" aria-hidden />}
          </div>
          <div className="pb-1">
            <p
              className={clsx(
                "text-[12px] font-medium",
                step.reached ? "text-ink" : "text-ink-subtle",
              )}
            >
              {step.label}
            </p>
            <p className="text-[11px] text-ink-subtle tabular">
              {step.at ? formatAbsolute(step.at) : "not yet"}
            </p>
          </div>
        </li>
      ))}
    </ol>
  );
}

// --- Result ----------------------------------------------------------------

type Bucket = Record<string, unknown>;

/** Column labels for the DATA_SUMMARY aggregate, which arrives snake_cased. */
const BUCKET_LABELS: Record<string, string> = {
  bucket: "Bucket",
  order_count: "Orders",
  total_amount: "Total",
  average_amount: "Average",
};

function isBucketArray(value: unknown): value is Bucket[] {
  return (
    Array.isArray(value) &&
    value.length > 0 &&
    value.every((entry) => typeof entry === "object" && entry !== null && !Array.isArray(entry))
  );
}

function formatCell(value: unknown): string {
  if (value === null || value === undefined) return "—";
  if (typeof value === "number") {
    return Number.isInteger(value) ? String(value) : value.toFixed(2);
  }
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}

/**
 * A DATA_SUMMARY result is a table of numbers, so it is rendered as a table.
 * Pretty-printed JSON is still available underneath for everything else -- and
 * for the reviewer who wants to see the raw row.
 */
function ResultView({ execution }: { execution: ExecutionResponse }) {
  const result = execution.resultJson;

  if (!result) {
    return (
      <p className="text-[12px] text-ink-subtle">
        {isExecutionActive(execution.status)
          ? "No result yet — the handler writes it when the attempt completes."
          : execution.status === "SUCCESS"
            ? "This handler produced no result payload."
            : "No result was recorded for this attempt."}
      </p>
    );
  }

  const { buckets, ...summary } = result as { buckets?: unknown } & Record<string, unknown>;
  const columns = isBucketArray(buckets) ? Object.keys(buckets[0] as Bucket) : [];

  return (
    <div className="space-y-3">
      {Object.keys(summary).length > 0 && (
        <dl className="grid grid-cols-2 gap-x-6 sm:grid-cols-4">
          {Object.entries(summary).map(([key, value]) => (
            <DetailRow key={key} label={BUCKET_LABELS[key] ?? key}>
              <span className="tabular">{formatCell(value)}</span>
            </DetailRow>
          ))}
        </dl>
      )}

      {isBucketArray(buckets) && (
        <div className="overflow-x-auto rounded border border-edge">
          <table className="w-full border-collapse text-left">
            <thead>
              <tr className="border-b border-edge bg-surface-sunken">
                {columns.map((column) => (
                  <th
                    key={column}
                    scope="col"
                    className="px-3 py-1.5 text-[11px] font-medium tracking-wide text-ink-muted uppercase"
                  >
                    {BUCKET_LABELS[column] ?? column}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {buckets.map((bucket, index) => (
                <tr key={index} className="border-b border-edge last:border-0">
                  {columns.map((column) => (
                    <td key={column} className="px-3 py-1.5 text-[12px] text-ink tabular">
                      {formatCell(bucket[column])}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <details className="rounded border border-edge">
        <summary className="cursor-pointer px-3 py-1.5 text-[12px] text-ink-muted">
          Raw result JSON
        </summary>
        <pre className="overflow-x-auto border-t border-edge bg-surface-sunken p-3 font-mono text-[11px] text-ink">
          {JSON.stringify(result, null, 2)}
        </pre>
      </details>
    </div>
  );
}

function ExecutionDetailSkeleton() {
  return (
    <div className="space-y-4">
      <Skeleton className="h-6 w-72" />
      <div className="grid gap-4 lg:grid-cols-[320px_minmax(0,1fr)]">
        <Card className="space-y-3 p-4">
          {Array.from({ length: 6 }, (_, index) => (
            <Skeleton key={index} className="w-full" />
          ))}
        </Card>
        <Card className="space-y-3 p-4">
          {Array.from({ length: 8 }, (_, index) => (
            <Skeleton key={index} className="w-full" />
          ))}
        </Card>
      </div>
      <span className="sr-only" role="status">
        Loading the execution…
      </span>
    </div>
  );
}
