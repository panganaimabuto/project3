"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { api } from "@/lib/api/client";
import type {
  ExecutionResponse,
  ExecutionStatus,
  JobType,
  PageResponse,
} from "@/lib/api/types";
import {
  EXECUTION_STATUSES,
  EXECUTION_STATUS_LABELS,
  JOB_TYPES,
  JOB_TYPE_LABELS,
} from "@/lib/api/types";
import { queryKeys, useCancelExecution } from "@/lib/api/queries";
import { hasActiveExecution, useAdaptivePollInterval } from "@/lib/hooks/useAdaptivePolling";
import { DEFAULT_TIMEZONE, wallTimeToInstant } from "@/lib/time";
import ExecutionsTable from "@/components/ExecutionsTable";
import Pagination from "@/components/Pagination";
import { Button, Card, SectionHeading, controlClassName } from "@/components/ui";

const PAGE_SIZE = 20;

/**
 * Every execution, across every job.
 *
 * Filters live in the query string, not in component state: an operator who
 * finds "all the failures since Tuesday" needs to be able to paste that view
 * into a ticket, and a reviewer needs it to survive a reload.
 */
export interface ExecutionsQuery {
  status: "" | ExecutionStatus;
  jobType: "" | JobType;
  /** Plain YYYY-MM-DD in the URL; widened to instants on the wire. */
  from: string;
  to: string;
  page: number;
}

export function parseExecutionsQuery(params: URLSearchParams): ExecutionsQuery {
  const status = params.get("status");
  const jobType = params.get("jobType");
  const page = Number(params.get("page") ?? "0");
  const isDate = (value: string | null): value is string =>
    value !== null && /^\d{4}-\d{2}-\d{2}$/.test(value);

  return {
    status: EXECUTION_STATUSES.includes(status as ExecutionStatus)
      ? (status as ExecutionStatus)
      : "",
    jobType: JOB_TYPES.includes(jobType as JobType) ? (jobType as JobType) : "",
    from: isDate(params.get("from")) ? (params.get("from") as string) : "",
    to: isDate(params.get("to")) ? (params.get("to") as string) : "",
    page: Number.isFinite(page) && page > 0 ? Math.floor(page) : 0,
  };
}

/**
 * A date in the URL is a wall date in the console's zone; the API takes
 * instants. The window is inclusive of both endpoints, which is what "from the
 * 3rd to the 5th" means to everyone who is not a computer.
 */
function windowBounds(query: ExecutionsQuery): { from?: string; to?: string } {
  return {
    from: query.from
      ? (wallTimeToInstant(`${query.from}T00:00:00`, DEFAULT_TIMEZONE) ?? undefined)
      : undefined,
    to: query.to
      ? (wallTimeToInstant(`${query.to}T23:59:59`, DEFAULT_TIMEZONE) ?? undefined)
      : undefined,
  };
}

export default function ExecutionsFeed() {
  const router = useRouter();
  const pathname = usePathname();
  const searchParams = useSearchParams();

  const query = useMemo(
    () => parseExecutionsQuery(new URLSearchParams(searchParams.toString())),
    [searchParams],
  );

  const setParam = useCallback(
    (updates: Record<string, string | number | null>) => {
      const next = new URLSearchParams(searchParams.toString());
      for (const [key, value] of Object.entries(updates)) {
        if (value === null || value === "") next.delete(key);
        else next.set(key, String(value));
      }
      // Any filter change invalidates the page offset.
      if (!("page" in updates)) next.delete("page");
      const search = next.toString();
      router.replace(search ? `${pathname}?${search}` : pathname, { scroll: false });
    },
    [pathname, router, searchParams],
  );

  // See useAdaptivePolling: the interval is decided a render before the rows
  // that justify it exist, so it lives in state.
  const [active, setActive] = useState(false);
  const refetchInterval = useAdaptivePollInterval(active);

  const feed = useQuery({
    queryKey: queryKeys.executions(query),
    queryFn: () => {
      const bounds = windowBounds(query);
      return api.get<PageResponse<ExecutionResponse>>("/api/v1/executions", {
        query: {
          status: query.status || undefined,
          jobType: query.jobType || undefined,
          from: bounds.from,
          to: bounds.to,
          page: query.page,
          size: PAGE_SIZE,
        },
      });
    },
    placeholderData: keepPreviousData,
    refetchInterval,
  });

  const executions = feed.data?.content;

  useEffect(() => {
    setActive(hasActiveExecution(executions));
  }, [executions]);

  const cancel = useCancelExecution();
  const hasFilters = Boolean(query.status || query.jobType || query.from || query.to);

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-[17px] font-semibold tracking-tight">Executions</h1>
          <p className="mt-0.5 text-[12px] text-ink-muted">
            Every run, across every job. Times in {DEFAULT_TIMEZONE}.
          </p>
        </div>
        <p className="text-[11px] text-ink-subtle" aria-live="polite">
          {refetchInterval === false
            ? "Polling paused — tab in background"
            : `Live · refreshing every ${refetchInterval / 1000}s`}
        </p>
      </div>

      <div className="flex flex-wrap items-end gap-2">
        <div>
          <label className="mb-1 block text-[11px] text-ink-muted" htmlFor="feed-status">
            Status
          </label>
          <select
            id="feed-status"
            value={query.status}
            onChange={(event) => setParam({ status: event.target.value || null })}
            className={`${controlClassName} w-auto`}
          >
            <option value="">All statuses</option>
            {EXECUTION_STATUSES.map((status) => (
              <option key={status} value={status}>
                {EXECUTION_STATUS_LABELS[status]}
              </option>
            ))}
          </select>
        </div>

        <div>
          <label className="mb-1 block text-[11px] text-ink-muted" htmlFor="feed-type">
            Job type
          </label>
          <select
            id="feed-type"
            value={query.jobType}
            onChange={(event) => setParam({ jobType: event.target.value || null })}
            className={`${controlClassName} w-auto`}
          >
            <option value="">All types</option>
            {JOB_TYPES.map((type) => (
              <option key={type} value={type}>
                {JOB_TYPE_LABELS[type]}
              </option>
            ))}
          </select>
        </div>

        <div>
          <label className="mb-1 block text-[11px] text-ink-muted" htmlFor="feed-from">
            From
          </label>
          <input
            id="feed-from"
            type="date"
            value={query.from}
            onChange={(event) => setParam({ from: event.target.value || null })}
            className={`${controlClassName} w-auto`}
          />
        </div>

        <div>
          <label className="mb-1 block text-[11px] text-ink-muted" htmlFor="feed-to">
            To
          </label>
          <input
            id="feed-to"
            type="date"
            value={query.to}
            onChange={(event) => setParam({ to: event.target.value || null })}
            className={`${controlClassName} w-auto`}
          />
        </div>

        {hasFilters && (
          <Button
            size="sm"
            variant="ghost"
            onClick={() => setParam({ status: null, jobType: null, from: null, to: null })}
          >
            Clear filters
          </Button>
        )}
      </div>

      <Card className="overflow-hidden">
        <SectionHeading
          title="Recent executions"
          description="Newest first. Running rows update in place."
        />
        <ExecutionsTable
          executions={executions}
          isPending={feed.isPending}
          isError={feed.isError}
          error={feed.error}
          onRetry={() => void feed.refetch()}
          retrying={feed.isFetching}
          showJobColumn
          filtered={hasFilters}
          emptyTitle={hasFilters ? "No executions match these filters" : "Nothing has run yet"}
          emptyHint={
            hasFilters
              ? "Try a wider date range, or clear the status and type filters."
              : "Executions appear here as soon as the scheduler materialises one, or you trigger a run from a job."
          }
          emptyAction={
            hasFilters ? (
              <Button
                size="sm"
                onClick={() => setParam({ status: null, jobType: null, from: null, to: null })}
              >
                Clear filters
              </Button>
            ) : null
          }
          onCancel={(execution) => cancel.mutate(execution)}
          cancellingId={cancel.isPending ? (cancel.variables?.id ?? null) : null}
          footer={
            feed.data && feed.data.totalElements > 0 ? (
              <Pagination
                page={feed.data.page}
                size={feed.data.size}
                totalPages={feed.data.totalPages}
                totalElements={feed.data.totalElements}
                busy={feed.isFetching}
                noun="execution"
                nounPlural="executions"
                onPage={(page) => setParam({ page })}
              />
            ) : null
          }
        />
      </Card>
    </div>
  );
}
