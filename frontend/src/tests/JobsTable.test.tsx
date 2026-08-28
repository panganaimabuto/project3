import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor, cleanup, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { ReactNode } from "react";
import JobsTable from "@/app/(dashboard)/jobs/JobsTable";
import type { JobResponse, PageResponse, ProblemDetail } from "@/lib/api/types";

/**
 * The four states the brief and §10.4 both require, asserted on the real
 * component: loading, empty, error and success.
 *
 * The component is exercised through `fetch` rather than by stubbing the query
 * hook, so the typed client's problem+json parsing -- and therefore the
 * correlation id reaching the screen -- is covered by the error case too.
 */

const replace = vi.fn();
let currentSearch = "";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push: vi.fn(), refresh: vi.fn() }),
  usePathname: () => "/jobs",
  useSearchParams: () => new URLSearchParams(currentSearch),
}));

vi.mock("next/link", () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));

function renderTable() {
  const client = new QueryClient({
    // Retries would keep the error state off screen for the length of the test.
    defaultOptions: { queries: { retry: false, gcTime: 0 } },
  });
  return render(
    <QueryClientProvider client={client}>
      <JobsTable />
    </QueryClientProvider>,
  );
}

function jsonResponse(body: unknown, status = 200, contentType = "application/json") {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": contentType },
  });
}

function page(content: JobResponse[]): PageResponse<JobResponse> {
  return {
    content,
    page: 0,
    size: 20,
    totalElements: content.length,
    totalPages: content.length === 0 ? 0 : 1,
  };
}

const sampleJob: JobResponse = {
  id: "6f1c2b7e-0000-4000-8000-000000000001",
  name: "Nightly reconciliation",
  description: "Aggregates the previous day's orders",
  jobType: "DATA_SUMMARY",
  payload: { groupBy: "day" },
  scheduleType: "RECURRING",
  cronExpression: "0 30 18 * * MON-FRI",
  runAt: null,
  timezone: "Africa/Harare",
  enabled: true,
  nextRunAt: "2026-08-28T16:30:00Z",
  maxAttempts: 3,
  backoffBaseSeconds: 30,
  maxConcurrent: 1,
  misfirePolicy: "RUN_ONCE",
  version: 4,
  createdBy: "admin",
  createdAt: "2026-08-01T08:00:00Z",
  updatedAt: "2026-08-20T08:00:00Z",
  upcomingRuns: ["2026-08-28T16:30:00Z"],
};

beforeEach(() => {
  currentSearch = "";
  replace.mockClear();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("JobsTable", () => {
  it("shows skeleton rows, not a spinner, while loading", () => {
    // A promise that never settles pins the component in its pending state.
    vi.stubGlobal("fetch", vi.fn(() => new Promise<Response>(() => {})));

    const { container } = renderTable();

    // Skeletons carry the real row shape so the table does not shift on load.
    expect(container.querySelectorAll(".skeleton").length).toBeGreaterThan(0);
    expect(screen.getByRole("status")).toHaveTextContent("Loading jobs");

    // Neither the empty nor the error state may appear while pending.
    expect(screen.queryByText("No jobs yet")).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("shows an empty state with a create CTA when there are no jobs", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(page([]))));

    renderTable();

    expect(await screen.findByText("No jobs yet")).toBeInTheDocument();
    const cta = screen.getByRole("link", { name: /create a job/i });
    expect(cta).toHaveAttribute("href", "/jobs/new");

    // An unfiltered empty list is not an error, and offers nothing to clear.
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /clear filters/i })).not.toBeInTheDocument();
  });

  it("distinguishes 'no results for these filters' from 'no jobs at all'", async () => {
    currentSearch = "q=reconciliation";
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(page([]))));

    renderTable();

    expect(await screen.findByText("No jobs match these filters")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /clear filters/i })).toBeInTheDocument();
  });

  it("shows the error detail, the correlation id and a working retry", async () => {
    const problem: ProblemDetail = {
      type: "https://example.com/errors/internal",
      title: "Internal server error",
      status: 500,
      detail: "An unexpected error occurred. Quote the correlation id when reporting this.",
      instance: "/api/v1/jobs",
      correlationId: "1f8a4c2d-9e11-4f3b-8a77-2c5d9b0e7a31",
    };

    const fetchMock = vi
      .fn()
      // First call fails, second (after Retry) succeeds.
      .mockResolvedValueOnce(jsonResponse(problem, 500, "application/problem+json"))
      .mockResolvedValueOnce(jsonResponse(page([sampleJob])));
    vi.stubGlobal("fetch", fetchMock);

    renderTable();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Internal server error");
    expect(alert).toHaveTextContent("An unexpected error occurred");

    // The correlation id is the only link between this screen and the backend
    // log line, so it has to be on screen verbatim.
    expect(alert).toHaveTextContent("1f8a4c2d-9e11-4f3b-8a77-2c5d9b0e7a31");

    await userEvent.click(screen.getByRole("button", { name: /retry/i }));

    await waitFor(() => {
      expect(screen.getByRole("link", { name: /nightly reconciliation/i })).toBeInTheDocument();
    });
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("renders a job row with a human schedule and CAT next-run time", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(page([sampleJob]))));

    renderTable();

    expect(await screen.findByRole("link", { name: /nightly reconciliation/i })).toBeInTheDocument();

    // The cron in English, with the raw expression still shown beside it.
    expect(screen.getByText("At 18:30, every weekday")).toBeInTheDocument();
    expect(screen.getByText("0 30 18 * * MON-FRI")).toBeInTheDocument();

    // 16:30Z is 18:30 CAT, and the row says which zone that is.
    expect(screen.getByText("28 Aug 2026, 18:30 CAT")).toBeInTheDocument();

    // Scoped to the table: "Enabled" is also a filter option in the toolbar.
    const table = within(screen.getByRole("table"));
    expect(table.getByText("Enabled")).toBeInTheDocument();

    expect(screen.getByText("1–1 of 1 job")).toBeInTheDocument();
  });
});
