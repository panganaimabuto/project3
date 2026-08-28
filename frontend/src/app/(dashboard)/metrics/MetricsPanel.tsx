"use client";

import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { api } from "@/lib/api/client";
import type { ExecutionStatus, MetricsSummary } from "@/lib/api/types";
import { EXECUTION_STATUSES, EXECUTION_STATUS_LABELS } from "@/lib/api/types";
import { queryKeys } from "@/lib/api/queries";
import { useAdaptivePollInterval } from "@/lib/hooks/useAdaptivePolling";
import { formatDuration } from "@/lib/time";
import { EXECUTION_STATUS_TONE } from "@/components/StatusPill";
import { Card, EmptyState, ErrorState, SectionHeading, Skeleton } from "@/components/ui";

/**
 * The metrics panel.
 *
 * Four numbers and a breakdown, no charting library. `/actuator/prometheus` is
 * where the real time series lives (§12.2); this screen exists so an operator
 * can answer "is anything on fire?" without leaving the console, and adding a
 * charting dependency for that would be a poor trade.
 *
 * Nothing here is PENDING or RUNNING specific, so it polls at the idle rate --
 * and stops when the tab is hidden, like everything else.
 */
export default function MetricsPanel() {
  const refetchInterval = useAdaptivePollInterval(false);

  const metrics = useQuery({
    queryKey: queryKeys.metrics(),
    queryFn: () => api.get<MetricsSummary>("/api/v1/metrics/summary"),
    refetchInterval,
  });

  if (metrics.isPending) {
    return (
      <div className="space-y-4">
        <Skeleton className="h-6 w-40" />
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          {Array.from({ length: 4 }, (_, index) => (
            <Card key={index} className="space-y-2 p-4">
              <Skeleton className="w-20" />
              <Skeleton className="h-6 w-24" />
            </Card>
          ))}
        </div>
        <Card className="space-y-2 p-4">
          {Array.from({ length: 5 }, (_, index) => (
            <Skeleton key={index} className="w-full" />
          ))}
        </Card>
        <span className="sr-only" role="status">
          Loading metrics…
        </span>
      </div>
    );
  }

  if (metrics.isError) {
    return (
      <Card>
        <ErrorState
          error={metrics.error}
          title="Could not load metrics"
          onRetry={() => void metrics.refetch()}
          retrying={metrics.isFetching}
        />
      </Card>
    );
  }

  const data = metrics.data;
  const byStatus = data.byStatus ?? {};
  const total = data.totalExecutions;
  const failureRatePct = `${(data.failureRate * 100).toFixed(1)}%`;

  return (
    <div className="space-y-4">
      <div>
        <h1 className="text-[17px] font-semibold tracking-tight">Metrics</h1>
        <p className="mt-0.5 text-[12px] text-ink-muted">
          Across all executions. The full time series is on{" "}
          <span className="font-mono text-[11px]">/actuator/prometheus</span>.
        </p>
      </div>

      {total === 0 ? (
        <Card>
          <EmptyState
            title="Nothing has run yet"
            hint="Metrics appear once the scheduler has executed something. Trigger a run from any job to see the first numbers."
            action={
              <Link
                href="/jobs"
                className="inline-flex h-8 items-center rounded bg-accent px-3 text-[13px] font-medium text-white hover:bg-accent-hover"
              >
                Go to jobs
              </Link>
            }
          />
        </Card>
      ) : (
        <>
          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
            <Stat label="Total executions" value={String(total)} />
            <Stat
              label="Average duration"
              value={formatDuration(data.averageDurationMs)}
              hint="Across completed attempts."
            />
            <Stat
              label="Failure rate"
              value={failureRatePct}
              tone={data.failureRate > 0.1 ? "danger" : "ok"}
              hint="Failed attempts as a share of all attempts."
            />
            <Stat
              label="Currently running"
              value={String(byStatus.RUNNING ?? 0)}
              hint={`${byStatus.PENDING ?? 0} pending`}
            />
          </div>

          <Card>
            <SectionHeading title="By status" description="Every execution ever recorded." />
            <div className="space-y-2.5 p-4">
              {EXECUTION_STATUSES.map((status) => (
                <StatusBar
                  key={status}
                  status={status}
                  count={byStatus[status] ?? 0}
                  total={total}
                />
              ))}
            </div>
          </Card>
        </>
      )}
    </div>
  );
}

function Stat({
  label,
  value,
  hint,
  tone = "neutral",
}: {
  label: string;
  value: string;
  hint?: string;
  tone?: "neutral" | "ok" | "danger";
}) {
  return (
    <Card className="p-4">
      <p className="text-[11px] tracking-wide text-ink-subtle uppercase">{label}</p>
      <p
        className={
          tone === "danger"
            ? "mt-1 text-[22px] font-semibold text-danger tabular"
            : tone === "ok"
              ? "mt-1 text-[22px] font-semibold text-ok tabular"
              : "mt-1 text-[22px] font-semibold text-ink tabular"
        }
      >
        {value}
      </p>
      {hint && <p className="mt-0.5 text-[11px] text-ink-subtle">{hint}</p>}
    </Card>
  );
}

/** A bar per status. Proportion is easier to read than five bare integers. */
function StatusBar({
  status,
  count,
  total,
}: {
  status: ExecutionStatus;
  count: number;
  total: number;
}) {
  const pct = total === 0 ? 0 : (count / total) * 100;
  const tone = EXECUTION_STATUS_TONE[status];
  const fill: Record<string, string> = {
    neutral: "bg-idle",
    ok: "bg-ok",
    warn: "bg-warn",
    danger: "bg-danger",
    info: "bg-info",
  };

  return (
    <div>
      <div className="flex items-baseline justify-between text-[12px]">
        <span className="text-ink">{EXECUTION_STATUS_LABELS[status]}</span>
        <span className="text-ink-muted tabular">
          {count} · {pct.toFixed(1)}%
        </span>
      </div>
      <div className="mt-1 h-1.5 w-full overflow-hidden rounded-full bg-idle-soft">
        <div
          className={`h-full rounded-full ${fill[tone] ?? "bg-idle"}`}
          style={{ width: `${Math.max(pct, count > 0 ? 1 : 0)}%` }}
        />
      </div>
    </div>
  );
}
