"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { api } from "@/lib/api/client";
import type {
  ExecutionResponse,
  ExecutionStatus,
  JobResponse,
  PageResponse,
} from "@/lib/api/types";
import { EXECUTION_STATUSES, EXECUTION_STATUS_LABELS, JOB_TYPE_LABELS } from "@/lib/api/types";
import {
  queryKeys,
  useCancelExecution,
  useDeleteJob,
  useRunJobNow,
  useSetJobEnabled,
} from "@/lib/api/queries";
import { hasActiveExecution, useAdaptivePollInterval } from "@/lib/hooks/useAdaptivePolling";
import { describeSchedule } from "@/lib/schedule";
import {
  DEFAULT_TIMEZONE,
  formatAbsolute,
  formatRelative,
  toIsoAttribute,
} from "@/lib/time";
import ExecutionsTable from "@/components/ExecutionsTable";
import Pagination from "@/components/Pagination";
import {
  Badge,
  Button,
  Card,
  DetailRow,
  ErrorState,
  Mono,
  SectionHeading,
  Skeleton,
  StatusDot,
  controlClassName,
} from "@/components/ui";

const HISTORY_PAGE_SIZE = 10;

/**
 * The job detail screen.
 *
 * Two queries, deliberately separate: the configuration changes only when
 * somebody edits it, while the history changes on its own every few seconds.
 * Polling the whole page at 2s to keep one table fresh would refetch a static
 * config forty times a minute for nothing.
 */
export default function JobDetail({ jobId }: { jobId: string }) {
  const router = useRouter();
  const [statusFilter, setStatusFilter] = useState<"" | ExecutionStatus>("");
  const [page, setPage] = useState(0);
  const [confirmingDelete, setConfirmingDelete] = useState(false);

  const job = useQuery({
    queryKey: queryKeys.job(jobId),
    queryFn: () => api.get<JobResponse>(`/api/v1/jobs/${jobId}`),
  });

  /**
   * The polling decision has to be made before the rows exist, so it lives in
   * state and is updated by the effect below once they do (§10.3).
   */
  const [historyActive, setHistoryActive] = useState(false);
  const pollInterval = useAdaptivePollInterval(historyActive);

  const historyFilters = { status: statusFilter, page };
  const history = useQuery({
    queryKey: queryKeys.jobExecutions(jobId, historyFilters),
    queryFn: () =>
      api.get<PageResponse<ExecutionResponse>>(`/api/v1/jobs/${jobId}/executions`, {
        query: {
          status: statusFilter || undefined,
          page,
          size: HISTORY_PAGE_SIZE,
        },
      }),
    placeholderData: keepPreviousData,
    // 2s while anything here is still moving, 10s otherwise, nothing at all
    // while the tab is hidden.
    refetchInterval: pollInterval,
  });

  const executions = history.data?.content;

  useEffect(() => {
    setHistoryActive(hasActiveExecution(executions));
  }, [executions]);

  const setEnabled = useSetJobEnabled();
  const runNow = useRunJobNow();
  const cancel = useCancelExecution();
  const deleteJob = useDeleteJob();

  if (job.isPending) return <JobDetailSkeleton />;

  if (job.isError) {
    return (
      <Card>
        <ErrorState
          error={job.error}
          title="Could not load this job"
          onRetry={() => void job.refetch()}
          retrying={job.isFetching}
        />
      </Card>
    );
  }

  const data = job.data;

  return (
    <div className="space-y-4">
      {/* --- Header and actions ------------------------------------------ */}
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2">
            <Link href="/jobs" className="text-[12px] text-ink-muted hover:text-accent">
              Jobs
            </Link>
            <span className="text-[12px] text-ink-subtle">/</span>
            <h1 className="truncate text-[17px] font-semibold tracking-tight">{data.name}</h1>
          </div>
          <div className="mt-1 flex flex-wrap items-center gap-2">
            <Badge tone={data.jobType === "DATA_SUMMARY" ? "info" : "neutral"}>
              {JOB_TYPE_LABELS[data.jobType]}
            </Badge>
            <span className="inline-flex items-center gap-1.5 text-[12px]">
              <StatusDot tone={data.enabled ? "ok" : "neutral"} />
              {data.enabled ? "Enabled" : "Disabled"}
            </span>
            {data.description && (
              <span className="text-[12px] text-ink-muted">{data.description}</span>
            )}
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <Button
            size="sm"
            onClick={() => setEnabled.mutate({ id: data.id, enabled: !data.enabled })}
            disabled={setEnabled.isPending}
          >
            {data.enabled ? "Disable" : "Enable"}
          </Button>
          <Button
            size="sm"
            variant="primary"
            onClick={() => runNow.mutate(data.id)}
            disabled={runNow.isPending}
          >
            {runNow.isPending ? "Queueing…" : "Run now"}
          </Button>
          <Link
            href={`/jobs/${data.id}/edit`}
            className="inline-flex h-7 items-center rounded bg-surface px-2 text-[12px] font-medium text-ink ring-1 ring-edge-strong ring-inset hover:bg-surface-hover"
          >
            Edit
          </Link>
          {confirmingDelete ? (
            <span className="inline-flex items-center gap-1.5">
              <Button
                size="sm"
                variant="danger"
                disabled={deleteJob.isPending}
                onClick={() =>
                  deleteJob.mutate(data.id, { onSuccess: () => router.push("/jobs") })
                }
              >
                {deleteJob.isPending ? "Deleting…" : "Confirm delete"}
              </Button>
              <Button size="sm" variant="ghost" onClick={() => setConfirmingDelete(false)}>
                Keep
              </Button>
            </span>
          ) : (
            <Button size="sm" variant="ghost" onClick={() => setConfirmingDelete(true)}>
              Delete
            </Button>
          )}
        </div>
      </div>

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_320px]">
        {/* --- Configuration --------------------------------------------- */}
        <Card>
          <SectionHeading
            title="Configuration"
            description={`Version ${data.version} · created by ${data.createdBy}`}
          />
          <dl className="grid gap-x-6 gap-y-1 px-4 py-3 sm:grid-cols-2">
            <DetailRow label="Schedule">
              {describeSchedule(data)}
              {data.cronExpression && (
                <div className="mt-0.5">
                  <Mono>{data.cronExpression}</Mono>
                </div>
              )}
              {data.runAt && (
                <div className="mt-0.5 text-[12px] text-ink-muted">
                  {formatAbsolute(data.runAt, data.timezone)}
                </div>
              )}
            </DetailRow>

            <DetailRow label="Timezone">
              {data.timezone}
              {data.timezone !== DEFAULT_TIMEZONE && (
                <span className="ml-1.5 text-[11px] text-ink-subtle">
                  console shows {DEFAULT_TIMEZONE}
                </span>
              )}
            </DetailRow>

            <DetailRow label="Next run">
              {data.nextRunAt ? (
                <>
                  <time dateTime={toIsoAttribute(data.nextRunAt)}>
                    {formatAbsolute(data.nextRunAt)}
                  </time>
                  <span className="ml-1.5 text-[11px] text-ink-subtle">
                    {formatRelative(data.nextRunAt)}
                  </span>
                </>
              ) : (
                <span className="text-ink-subtle">{data.enabled ? "Not scheduled" : "Paused"}</span>
              )}
            </DetailRow>

            <DetailRow label="Retries">
              {data.maxAttempts} attempts · backoff base {data.backoffBaseSeconds}s
            </DetailRow>

            <DetailRow label="Concurrency">{data.maxConcurrent} at a time</DetailRow>

            <DetailRow label="Misfire policy">
              {data.misfirePolicy === "RUN_ONCE" ? "Run once, then resume" : "Skip missed runs"}
            </DetailRow>

            <DetailRow label="Payload" className="sm:col-span-2">
              <pre className="mt-0.5 overflow-x-auto rounded border border-edge bg-surface-sunken p-2 font-mono text-[11px] text-ink">
                {JSON.stringify(data.payload, null, 2)}
              </pre>
            </DetailRow>

            <DetailRow label="Created">{formatAbsolute(data.createdAt)}</DetailRow>
            <DetailRow label="Last updated">{formatAbsolute(data.updatedAt)}</DetailRow>
          </dl>
        </Card>

        {/* --- Next five runs, server-computed ---------------------------- */}
        <Card className="h-fit">
          <SectionHeading
            title="Next 5 runs"
            description="Computed by the scheduler from the stored schedule."
          />
          <div className="p-4">
            {data.upcomingRuns.length === 0 ? (
              <p className="text-[12px] text-ink-subtle">
                {data.enabled
                  ? "No upcoming runs — this schedule has no future fire times."
                  : "The job is disabled, so nothing is scheduled."}
              </p>
            ) : (
              <ol className="space-y-1.5">
                {data.upcomingRuns.map((run, index) => (
                  <li key={run} className="flex items-baseline justify-between gap-3">
                    <time
                      dateTime={toIsoAttribute(run)}
                      className="text-[12px] text-ink tabular"
                    >
                      {formatAbsolute(run, data.timezone)}
                    </time>
                    <span className="shrink-0 text-[11px] text-ink-subtle">
                      {index === 0 ? formatRelative(run) : ""}
                    </span>
                  </li>
                ))}
              </ol>
            )}
          </div>
        </Card>
      </div>

      {/* --- History ------------------------------------------------------ */}
      <Card className="overflow-hidden">
        <SectionHeading
          title="Execution history"
          description={
            pollInterval === false
              ? "Paused while this tab is in the background."
              : `Refreshing every ${pollInterval / 1000}s.`
          }
          action={
            <div className="flex items-center gap-2">
              <label className="sr-only" htmlFor="history-status">
                Filter by status
              </label>
              <select
                id="history-status"
                value={statusFilter}
                onChange={(event) => {
                  setStatusFilter(event.target.value as "" | ExecutionStatus);
                  setPage(0);
                }}
                className={`${controlClassName} h-7 w-auto text-[12px]`}
              >
                <option value="">All statuses</option>
                {EXECUTION_STATUSES.map((status) => (
                  <option key={status} value={status}>
                    {EXECUTION_STATUS_LABELS[status]}
                  </option>
                ))}
              </select>
            </div>
          }
        />

        <ExecutionsTable
          executions={executions}
          isPending={history.isPending}
          isError={history.isError}
          error={history.error}
          onRetry={() => void history.refetch()}
          retrying={history.isFetching}
          filtered={statusFilter !== ""}
          emptyAction={
            statusFilter === "" ? (
              <Button size="sm" onClick={() => runNow.mutate(data.id)} disabled={runNow.isPending}>
                Run it now
              </Button>
            ) : (
              <Button size="sm" onClick={() => setStatusFilter("")}>
                Clear filter
              </Button>
            )
          }
          onCancel={(execution) => cancel.mutate(execution)}
          cancellingId={cancel.isPending ? (cancel.variables?.id ?? null) : null}
          footer={
            history.data && history.data.totalElements > 0 ? (
              <Pagination
                page={history.data.page}
                size={history.data.size}
                totalPages={history.data.totalPages}
                totalElements={history.data.totalElements}
                busy={history.isFetching}
                noun="execution"
                nounPlural="executions"
                onPage={setPage}
              />
            ) : null
          }
        />
      </Card>
    </div>
  );
}

/** The loading state: the real page shape, not a spinner (§10.4). */
function JobDetailSkeleton() {
  return (
    <div className="space-y-4">
      <Skeleton className="h-6 w-64" />
      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_320px]">
        <Card className="space-y-2 p-4">
          {Array.from({ length: 8 }, (_, index) => (
            <Skeleton key={index} className="w-full" />
          ))}
        </Card>
        <Card className="space-y-2 p-4">
          {Array.from({ length: 5 }, (_, index) => (
            <Skeleton key={index} className="w-full" />
          ))}
        </Card>
      </div>
      <Card className="space-y-2 p-4">
        {Array.from({ length: 5 }, (_, index) => (
          <Skeleton key={index} className="w-full" />
        ))}
      </Card>
      <span className="sr-only" role="status">
        Loading the job…
      </span>
    </div>
  );
}
