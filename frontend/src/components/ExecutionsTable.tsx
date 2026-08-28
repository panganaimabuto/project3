"use client";

import type { ReactNode } from "react";
import Link from "next/link";
import clsx from "clsx";
import type { ExecutionResponse } from "@/lib/api/types";
import { JOB_TYPE_LABELS, TRIGGER_TYPE_LABELS, isExecutionActive } from "@/lib/api/types";
import { formatAbsolute, formatDuration, formatRelative, toIsoAttribute } from "@/lib/time";
import { StatusPill } from "@/components/StatusPill";
import {
  Badge,
  Button,
  EmptyState,
  ErrorState,
  Mono,
  ProgressBar,
  Skeleton,
} from "@/components/ui";

/**
 * The execution history table, shared by the job detail page and the cross-job
 * feed. One component so a row means the same thing in both places -- the same
 * columns, the same colours, the same cancel affordance.
 *
 * It is presentational on purpose: fetching, filtering, paging and polling all
 * belong to the screen around it, which is what lets the four states be tested
 * here directly without a query client or a network.
 */

export interface ExecutionsTableProps {
  executions: ExecutionResponse[] | undefined;
  isPending: boolean;
  isError: boolean;
  error?: unknown;
  onRetry?: () => void;
  retrying?: boolean;
  /** The feed shows which job a row belongs to; a job's own history does not. */
  showJobColumn?: boolean;
  /** Distinguishes "nothing matches these filters" from "nothing has run". */
  filtered?: boolean;
  emptyTitle?: string;
  emptyHint?: ReactNode;
  emptyAction?: ReactNode;
  onCancel?: (execution: ExecutionResponse) => void;
  /** The row whose cancel is in flight, so only that button shows a pending state. */
  cancellingId?: string | null;
  /** Pagination, rendered under the table by the screen that owns the page. */
  footer?: ReactNode;
}

export default function ExecutionsTable({
  executions,
  isPending,
  isError,
  error,
  onRetry,
  retrying,
  showJobColumn = false,
  filtered = false,
  emptyTitle,
  emptyHint,
  emptyAction,
  onCancel,
  cancellingId,
  footer,
}: ExecutionsTableProps) {
  const columnCount = showJobColumn ? 8 : 7;
  const rows = executions ?? [];
  const showEmpty = !isPending && !isError && rows.length === 0;

  return (
    <div>
      <div className="overflow-x-auto">
        <table className="w-full min-w-[880px] border-collapse text-left">
          <thead>
            <tr className="border-b border-edge bg-surface-sunken">
              {showJobColumn && <Th className="w-[20%]">Job</Th>}
              <Th className={showJobColumn ? "w-[14%]" : "w-[16%]"}>Status</Th>
              <Th className="w-[10%]">Trigger</Th>
              <Th className="w-[16%]">Scheduled for</Th>
              <Th className="w-[16%]">Started</Th>
              <Th className="w-[16%]">Finished</Th>
              <Th className="w-[10%]">Duration</Th>
              <Th className="w-[10%] text-right">Actions</Th>
            </tr>
          </thead>
          <tbody>
            {isPending && <LoadingRows columnCount={columnCount} />}

            {!isPending && isError && (
              <tr>
                <td colSpan={columnCount} className="px-3">
                  <ErrorState
                    error={error}
                    title="Could not load executions"
                    onRetry={onRetry}
                    retrying={retrying}
                  />
                </td>
              </tr>
            )}

            {showEmpty && (
              <tr>
                <td colSpan={columnCount} className="px-3">
                  <EmptyState
                    title={
                      emptyTitle ??
                      (filtered
                        ? "No executions match these filters"
                        : "No executions yet — this job has not run")
                    }
                    hint={
                      emptyHint ??
                      (filtered
                        ? "Try a wider date range, or clear the status and type filters."
                        : "Runs appear here the moment the scheduler materialises one, or as soon as you trigger one manually.")
                    }
                    action={emptyAction}
                  />
                </td>
              </tr>
            )}

            {!isPending &&
              !isError &&
              rows.map((execution) => (
                <ExecutionRow
                  key={execution.id}
                  execution={execution}
                  showJobColumn={showJobColumn}
                  onCancel={onCancel}
                  cancelling={cancellingId === execution.id}
                />
              ))}
          </tbody>
        </table>
      </div>
      {footer}
    </div>
  );
}

function Th({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <th
      scope="col"
      className={clsx(
        "px-3 py-2 text-[11px] font-medium tracking-wide text-ink-muted uppercase",
        className,
      )}
    >
      {children}
    </th>
  );
}

/** An absolute time in CAT with its relative form underneath. */
function TimeCell({ value, relative }: { value: string | null; relative?: boolean }) {
  if (!value) return <span className="text-[12px] text-ink-subtle">—</span>;
  return (
    <>
      <time dateTime={toIsoAttribute(value)} className="text-[12px] text-ink">
        {formatAbsolute(value)}
      </time>
      {relative && (
        <div className="mt-0.5 text-[11px] text-ink-subtle">{formatRelative(value)}</div>
      )}
    </>
  );
}

function ExecutionRow({
  execution,
  showJobColumn,
  onCancel,
  cancelling,
}: {
  execution: ExecutionResponse;
  showJobColumn: boolean;
  onCancel?: (execution: ExecutionResponse) => void;
  cancelling: boolean;
}) {
  const active = isExecutionActive(execution.status);

  return (
    <tr className="border-b border-edge last:border-0 hover:bg-surface-hover">
      {showJobColumn && (
        <td className="px-3 py-2.5 align-top">
          <Link
            href={`/jobs/${execution.jobId}`}
            className="text-[13px] font-medium text-ink hover:text-accent hover:underline"
          >
            {execution.jobName}
          </Link>
          <div className="mt-0.5 text-[11px] text-ink-subtle">
            {JOB_TYPE_LABELS[execution.jobType]}
          </div>
        </td>
      )}

      <td className="px-3 py-2.5 align-top">
        <StatusPill status={execution.status} />
        {/* The progress bar is the thing that makes a running job visibly
            progress between polls (§10.3), so it only exists while RUNNING. */}
        {execution.status === "RUNNING" && (
          <div className="mt-1.5 w-24">
            <ProgressBar
              value={execution.progressPct}
              label={`Progress of ${execution.jobName}`}
            />
            <div className="mt-0.5 text-[11px] text-ink-subtle tabular">
              {Math.round(execution.progressPct ?? 0)}%
            </div>
          </div>
        )}
        {execution.attempt > 1 && (
          <div className="mt-1 text-[11px] text-warn">Attempt {execution.attempt}</div>
        )}
      </td>

      <td className="px-3 py-2.5 align-top">
        <Badge tone={execution.triggerType === "MANUAL" ? "accent" : "neutral"}>
          {TRIGGER_TYPE_LABELS[execution.triggerType]}
        </Badge>
        {execution.triggeredBy && (
          <div className="mt-0.5 truncate text-[11px] text-ink-subtle">
            {execution.triggeredBy}
          </div>
        )}
      </td>

      <td className="px-3 py-2.5 align-top">
        <TimeCell value={execution.scheduledFor} relative />
      </td>
      <td className="px-3 py-2.5 align-top">
        <TimeCell value={execution.startedAt} />
      </td>
      <td className="px-3 py-2.5 align-top">
        <TimeCell value={execution.finishedAt} />
      </td>

      <td className="px-3 py-2.5 align-top">
        <span className="text-[12px] text-ink tabular">
          {execution.durationMs === null && active ? "running…" : formatDuration(execution.durationMs)}
        </span>
        {execution.failureType && (
          <div className="mt-0.5 truncate text-[11px] text-danger" title={execution.failureType}>
            {execution.failureType}
          </div>
        )}
      </td>

      <td className="px-3 py-2.5 text-right align-top">
        <div className="flex items-center justify-end gap-2">
          {active && onCancel && (
            <Button
              size="sm"
              variant="ghost"
              disabled={cancelling}
              onClick={() => onCancel(execution)}
              aria-label={`Cancel execution of ${execution.jobName}`}
            >
              {cancelling ? "Cancelling…" : "Cancel"}
            </Button>
          )}
          <Link
            href={`/executions/${execution.id}`}
            className="text-[12px] font-medium text-accent hover:underline"
          >
            View
          </Link>
        </div>
        {execution.correlationId && (
          <Mono className="mt-1 block truncate text-[10px] text-ink-subtle">
            {execution.correlationId.slice(0, 8)}
          </Mono>
        )}
      </td>
    </tr>
  );
}

/** Skeletons that keep the real row height, so nothing shifts on load (§10.4). */
function LoadingRows({ columnCount }: { columnCount: number }) {
  return (
    <>
      {Array.from({ length: 5 }, (_, rowIndex) => (
        <tr key={rowIndex} className="border-b border-edge last:border-0">
          {Array.from({ length: columnCount }, (_, cellIndex) => (
            <td key={cellIndex} className="px-3 py-2.5">
              <Skeleton className={cellIndex === columnCount - 1 ? "ml-auto w-12" : "w-24"} />
            </td>
          ))}
        </tr>
      ))}
      <tr>
        <td colSpan={columnCount} className="sr-only" role="status" aria-live="polite">
          Loading executions…
        </td>
      </tr>
    </>
  );
}
