"use client";

import { useCallback, useMemo, type ReactNode } from "react";
import Link from "next/link";
import { useRouter, usePathname, useSearchParams } from "next/navigation";
import { useQuery, keepPreviousData } from "@tanstack/react-query";
import clsx from "clsx";
import { api, ApiError } from "@/lib/api/client";
import type { JobResponse, JobType, PageResponse } from "@/lib/api/types";
import { JOB_TYPES, JOB_TYPE_LABELS } from "@/lib/api/types";
import { describeSchedule } from "@/lib/schedule";
import {
  DEFAULT_TIMEZONE,
  formatAbsolute,
  formatRelative,
  toIsoAttribute,
} from "@/lib/time";
import { Badge, Button, Card, Mono, Skeleton, StatusDot } from "@/components/ui";

const PAGE_SIZE = 20;

/** The filter state, which lives in the URL rather than in component state. */
export interface JobsQuery {
  q: string;
  enabled: "" | "true" | "false";
  jobType: "" | JobType;
  page: number;
}

export function parseJobsQuery(params: URLSearchParams): JobsQuery {
  const enabled = params.get("enabled");
  const jobType = params.get("jobType");
  const page = Number(params.get("page") ?? "0");

  return {
    q: params.get("q") ?? "",
    enabled: enabled === "true" || enabled === "false" ? enabled : "",
    jobType: JOB_TYPES.includes(jobType as JobType) ? (jobType as JobType) : "",
    page: Number.isFinite(page) && page > 0 ? Math.floor(page) : 0,
  };
}

export default function JobsTable() {
  const router = useRouter();
  const pathname = usePathname();
  const searchParams = useSearchParams();

  const query = useMemo(
    () => parseJobsQuery(new URLSearchParams(searchParams.toString())),
    [searchParams],
  );

  /**
   * Filters are URL state, not component state: a filtered view is then
   * shareable, survives a reload, and the back button does what it should.
   */
  const setParam = useCallback(
    (updates: Record<string, string | number | null>) => {
      const next = new URLSearchParams(searchParams.toString());
      for (const [key, value] of Object.entries(updates)) {
        if (value === null || value === "") next.delete(key);
        else next.set(key, String(value));
      }
      // Any filter change invalidates the current page offset.
      if (!("page" in updates)) next.delete("page");
      const search = next.toString();
      router.replace(search ? `${pathname}?${search}` : pathname, { scroll: false });
    },
    [pathname, router, searchParams],
  );

  const jobsQuery = useQuery({
    queryKey: ["jobs", query],
    queryFn: () =>
      api.get<PageResponse<JobResponse>>("/api/v1/jobs", {
        query: {
          q: query.q || undefined,
          enabled: query.enabled || undefined,
          jobType: query.jobType || undefined,
          page: query.page,
          size: PAGE_SIZE,
          sort: "nextRunAt",
        },
      }),
    // Keeps the previous page on screen while the next one loads, so paging
    // and filtering do not flash an empty table.
    placeholderData: keepPreviousData,
  });

  const hasFilters = Boolean(query.q || query.enabled || query.jobType);

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-[17px] font-semibold tracking-tight">Jobs</h1>
          <p className="mt-0.5 text-[12px] text-ink-muted">
            Schedules and their next run, in {DEFAULT_TIMEZONE.split("/")[1]?.replace("_", " ")}{" "}
            time.
          </p>
        </div>
        <Link
          href="/jobs/new"
          className="inline-flex h-8 items-center rounded bg-accent px-3 text-[13px] font-medium text-white hover:bg-accent-hover"
        >
          New job
        </Link>
      </div>

      <Filters query={query} onChange={setParam} />

      <Card className="overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full min-w-[900px] border-collapse text-left">
            <thead>
              <tr className="border-b border-edge bg-surface-sunken">
                <Th className="w-[26%]">Name</Th>
                <Th className="w-[12%]">Type</Th>
                <Th className="w-[24%]">Schedule</Th>
                <Th className="w-[22%]">Next run</Th>
                <Th className="w-[9%]">State</Th>
                <Th className="w-[7%] text-right">Actions</Th>
              </tr>
            </thead>
            <tbody>
              {jobsQuery.isPending && <LoadingRows />}

              {!jobsQuery.isPending && jobsQuery.isError && (
                <ErrorRow
                  error={jobsQuery.error}
                  onRetry={() => void jobsQuery.refetch()}
                  retrying={jobsQuery.isFetching}
                />
              )}

              {!jobsQuery.isPending &&
                !jobsQuery.isError &&
                jobsQuery.data.content.length === 0 && (
                  <EmptyRow
                    filtered={hasFilters}
                    onClear={() => setParam({ q: null, enabled: null, jobType: null })}
                  />
                )}

              {!jobsQuery.isPending &&
                !jobsQuery.isError &&
                jobsQuery.data.content.map((job) => <JobRow key={job.id} job={job} />)}
            </tbody>
          </table>
        </div>

        {!jobsQuery.isPending && !jobsQuery.isError && jobsQuery.data.totalElements > 0 && (
          <Pagination
            page={jobsQuery.data.page}
            totalPages={jobsQuery.data.totalPages}
            totalElements={jobsQuery.data.totalElements}
            size={jobsQuery.data.size}
            busy={jobsQuery.isFetching}
            onPage={(page) => setParam({ page })}
          />
        )}
      </Card>
    </div>
  );
}

// --- Filters ---------------------------------------------------------------

function Filters({
  query,
  onChange,
}: {
  query: JobsQuery;
  onChange: (updates: Record<string, string | number | null>) => void;
}) {
  const inputClass =
    "h-8 rounded border border-edge-strong bg-surface px-2 text-[12px] text-ink outline-none focus:border-accent focus:ring-2 focus:ring-accent/25";

  return (
    <form
      className="flex flex-wrap items-center gap-2"
      role="search"
      onSubmit={(event) => {
        event.preventDefault();
        const value = new FormData(event.currentTarget).get("q");
        onChange({ q: typeof value === "string" ? value.trim() : null });
      }}
    >
      <input
        type="search"
        name="q"
        // `key` re-seeds the uncontrolled input when the URL changes from
        // elsewhere (back button, clear-filters) without controlling it.
        key={query.q}
        defaultValue={query.q}
        placeholder="Search jobs…"
        aria-label="Search jobs by name"
        className={clsx(inputClass, "w-56")}
      />

      <label className="sr-only" htmlFor="filter-type">
        Job type
      </label>
      <select
        id="filter-type"
        value={query.jobType}
        onChange={(event) => onChange({ jobType: event.target.value || null })}
        className={inputClass}
      >
        <option value="">All types</option>
        {JOB_TYPES.map((type) => (
          <option key={type} value={type}>
            {JOB_TYPE_LABELS[type]}
          </option>
        ))}
      </select>

      <label className="sr-only" htmlFor="filter-enabled">
        Enabled state
      </label>
      <select
        id="filter-enabled"
        value={query.enabled}
        onChange={(event) => onChange({ enabled: event.target.value || null })}
        className={inputClass}
      >
        <option value="">Any state</option>
        <option value="true">Enabled</option>
        <option value="false">Disabled</option>
      </select>

      <Button type="submit" size="sm">
        Apply
      </Button>

      {(query.q || query.enabled || query.jobType) && (
        <Button
          type="button"
          size="sm"
          variant="ghost"
          onClick={() => onChange({ q: null, enabled: null, jobType: null })}
        >
          Clear
        </Button>
      )}
    </form>
  );
}

// --- Rows ------------------------------------------------------------------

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

function JobRow({ job }: { job: JobResponse }) {
  return (
    <tr className="border-b border-edge last:border-0 hover:bg-surface-hover">
      <td className="px-3 py-2.5 align-top">
        <Link
          href={`/jobs/${job.id}`}
          className="text-[13px] font-medium text-ink hover:text-accent hover:underline"
        >
          {job.name}
        </Link>
        {job.description && (
          <p className="mt-0.5 line-clamp-1 text-[12px] text-ink-subtle">{job.description}</p>
        )}
      </td>

      <td className="px-3 py-2.5 align-top">
        <Badge tone={job.jobType === "DATA_SUMMARY" ? "info" : "neutral"}>
          {JOB_TYPE_LABELS[job.jobType]}
        </Badge>
      </td>

      <td className="px-3 py-2.5 align-top">
        <div className="text-[13px] text-ink">{describeSchedule(job)}</div>
        <div className="mt-0.5 flex flex-wrap items-center gap-1.5 text-[11px] text-ink-subtle">
          {job.cronExpression && <Mono className="text-[11px]">{job.cronExpression}</Mono>}
          {/* The job's own zone, which is what the cron fields are read in --
              not the console's display zone. Conflating the two is the classic
              scheduler bug. */}
          <span>{job.timezone}</span>
        </div>
      </td>

      <td className="px-3 py-2.5 align-top">
        {job.nextRunAt ? (
          <>
            <time dateTime={toIsoAttribute(job.nextRunAt)} className="text-[13px] text-ink">
              {formatAbsolute(job.nextRunAt)}
            </time>
            <div className="mt-0.5 text-[11px] text-ink-subtle">
              {formatRelative(job.nextRunAt)}
            </div>
          </>
        ) : (
          <span className="text-[12px] text-ink-subtle">
            {job.enabled ? "Not scheduled" : "Paused"}
          </span>
        )}
      </td>

      <td className="px-3 py-2.5 align-top">
        <span className="inline-flex items-center gap-1.5">
          <StatusDot tone={job.enabled ? "ok" : "neutral"} />
          <span className={clsx("text-[12px]", job.enabled ? "text-ink" : "text-ink-subtle")}>
            {job.enabled ? "Enabled" : "Disabled"}
          </span>
        </span>
      </td>

      <td className="px-3 py-2.5 text-right align-top">
        <Link
          href={`/jobs/${job.id}`}
          className="text-[12px] font-medium text-accent hover:underline"
        >
          View
        </Link>
      </td>
    </tr>
  );
}

/**
 * Skeleton rows, not a spinner (§10.4). They match the real row height and
 * column widths, so nothing shifts when the data arrives.
 */
function LoadingRows() {
  const widths = ["w-40", "w-32", "w-44", "w-36", "w-28"];
  return (
    <>
      {Array.from({ length: 6 }, (_, rowIndex) => (
        <tr key={rowIndex} className="border-b border-edge last:border-0">
          <td className="px-3 py-2.5">
            <Skeleton className={widths[rowIndex % widths.length]} />
            <Skeleton className="mt-1.5 h-2.5 w-24 opacity-60" />
          </td>
          <td className="px-3 py-2.5">
            <Skeleton className="h-4 w-20 rounded" />
          </td>
          <td className="px-3 py-2.5">
            <Skeleton className="w-28" />
            <Skeleton className="mt-1.5 h-2.5 w-32 opacity-60" />
          </td>
          <td className="px-3 py-2.5">
            <Skeleton className="w-36" />
            <Skeleton className="mt-1.5 h-2.5 w-20 opacity-60" />
          </td>
          <td className="px-3 py-2.5">
            <Skeleton className="w-16" />
          </td>
          <td className="px-3 py-2.5">
            <Skeleton className="ml-auto w-10" />
          </td>
        </tr>
      ))}
      {/* Screen readers get a status, since a skeleton is invisible to them. */}
      <tr>
        <td colSpan={6} className="sr-only" role="status" aria-live="polite">
          Loading jobs…
        </td>
      </tr>
    </>
  );
}

function EmptyRow({ filtered, onClear }: { filtered: boolean; onClear: () => void }) {
  return (
    <tr>
      <td colSpan={6} className="px-3 py-14 text-center">
        <p className="text-[14px] font-medium text-ink">
          {filtered ? "No jobs match these filters" : "No jobs yet"}
        </p>
        <p className="mx-auto mt-1 max-w-sm text-[12px] text-ink-muted">
          {filtered
            ? "Try a broader search, or clear the filters to see every job."
            : "Create a job to give the scheduler something to run. Recurring jobs use a six-field cron expression read in the job's own timezone."}
        </p>
        <div className="mt-3.5">
          {filtered ? (
            <Button size="sm" onClick={onClear}>
              Clear filters
            </Button>
          ) : (
            <Link
              href="/jobs/new"
              className="inline-flex h-8 items-center rounded bg-accent px-3 text-[13px] font-medium text-white hover:bg-accent-hover"
            >
              Create a job
            </Link>
          )}
        </div>
      </td>
    </tr>
  );
}

/**
 * The error state carries the correlation id verbatim. That id is the only
 * thing that connects what the operator saw to the backend log line, so it is
 * shown rather than swallowed (§10.4).
 */
function ErrorRow({
  error,
  onRetry,
  retrying,
}: {
  error: unknown;
  onRetry: () => void;
  retrying: boolean;
}) {
  const apiError = error instanceof ApiError ? error : null;
  const detail =
    apiError?.detail ??
    (error instanceof Error ? error.message : "The jobs could not be loaded.");

  return (
    <tr>
      <td colSpan={6} className="px-3 py-12">
        <div role="alert" className="mx-auto max-w-md text-center">
          <p className="text-[14px] font-medium text-danger">
            {apiError?.title ?? "Could not load jobs"}
          </p>
          <p className="mt-1 text-[12px] text-ink-muted">{detail}</p>

          {apiError?.correlationId && (
            <p className="mt-2 text-[11px] text-ink-subtle">
              Correlation id: <Mono>{apiError.correlationId}</Mono>
            </p>
          )}

          <div className="mt-3.5">
            <Button size="sm" onClick={onRetry} disabled={retrying}>
              {retrying ? "Retrying…" : "Retry"}
            </Button>
          </div>
        </div>
      </td>
    </tr>
  );
}

function Pagination({
  page,
  totalPages,
  totalElements,
  size,
  busy,
  onPage,
}: {
  page: number;
  totalPages: number;
  totalElements: number;
  size: number;
  busy: boolean;
  onPage: (page: number) => void;
}) {
  const first = page * size + 1;
  const last = Math.min((page + 1) * size, totalElements);

  return (
    <div className="flex items-center justify-between border-t border-edge bg-surface-sunken px-3 py-2">
      <p className="text-[12px] text-ink-muted tabular">
        {first}–{last} of {totalElements} {totalElements === 1 ? "job" : "jobs"}
        {busy && <span className="ml-2 text-ink-subtle">updating…</span>}
      </p>
      <div className="flex items-center gap-1.5">
        <Button size="sm" onClick={() => onPage(page - 1)} disabled={page <= 0 || busy}>
          Previous
        </Button>
        <span className="px-1 text-[12px] text-ink-muted tabular">
          Page {page + 1} of {Math.max(totalPages, 1)}
        </span>
        <Button
          size="sm"
          onClick={() => onPage(page + 1)}
          disabled={page >= totalPages - 1 || busy}
        >
          Next
        </Button>
      </div>
    </div>
  );
}
