import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { ReactNode } from "react";
import JobForm from "@/app/(dashboard)/jobs/JobForm";
import type { JobResponse, ProblemDetail } from "@/lib/api/types";

/**
 * Two things are worth a test on this form.
 *
 * First, the payload sub-form is swapped by the job type: the two payloads have
 * no fields in common, so a stale field left on screen would submit a shape the
 * backend must reject.
 *
 * Second, the 409 from the optimistic lock. It is the whole reason `version` is
 * on the wire (§7.2), and a bare "conflict" the operator cannot act on would
 * make the mechanism worthless.
 */

const push = vi.fn();

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn() }),
  usePathname: () => "/jobs/new",
  useSearchParams: () => new URLSearchParams(),
}));

vi.mock("next/link", () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));

function renderForm(job?: JobResponse) {
  const client = new QueryClient({
    defaultOptions: {
      queries: { retry: false, gcTime: 0 },
      mutations: { retry: false },
    },
  });
  return render(
    <QueryClientProvider client={client}>
      <JobForm job={job} />
    </QueryClientProvider>,
  );
}

function jsonResponse(body: unknown, status = 200, contentType = "application/json") {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": contentType },
  });
}

const previewBody = {
  cronExpression: "0 30 18 * * MON-FRI",
  timezone: "Africa/Harare",
  upcomingRuns: ["2026-08-28T16:30:00Z"],
};

const existingJob: JobResponse = {
  id: "6f1c2b7e-0000-4000-8000-000000000001",
  name: "Nightly reconciliation",
  description: "Aggregates the previous day's orders",
  jobType: "DATA_SUMMARY",
  payload: { from: "2026-08-01", to: "2026-08-27", groupBy: "day" },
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
  push.mockClear();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("JobForm payload sub-form", () => {
  it("swaps the payload fields when the job type changes", async () => {
    // The cron preview fires on mount; it is not what this test is about.
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(previewBody)));

    renderForm();

    // DELAYED_TASK is the default: duration, steps, optional fail-at-step.
    expect(screen.getByLabelText(/duration \(seconds\)/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/^steps\*?$/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/fail at step/i)).toBeInTheDocument();
    expect(screen.queryByLabelText(/group by/i)).not.toBeInTheDocument();
    expect(screen.queryByLabelText(/from date/i)).not.toBeInTheDocument();

    await userEvent.selectOptions(screen.getByLabelText(/job type/i), "DATA_SUMMARY");

    // DATA_SUMMARY has nothing in common with it: window plus grouping.
    expect(await screen.findByLabelText(/group by/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/from date/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/to date/i)).toBeInTheDocument();
    expect(screen.queryByLabelText(/duration \(seconds\)/i)).not.toBeInTheDocument();
    expect(screen.queryByLabelText(/^steps\*?$/i)).not.toBeInTheDocument();
  });

  it("locks the job type on edit -- the payload shape is bound to it", () => {
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(previewBody)));

    renderForm(existingJob);

    expect(screen.getByLabelText(/job type/i)).toBeDisabled();
    // The stored payload is what the form starts from, not the defaults.
    expect(screen.getByLabelText(/from date/i)).toHaveValue("2026-08-01");
    expect(screen.getByLabelText(/to date/i)).toHaveValue("2026-08-27");
  });
});

describe("JobForm stale-version conflict", () => {
  it("renders the 409 as an actionable conflict, and offers a reload", async () => {
    const problem: ProblemDetail = {
      type: "https://example.com/errors/stale-version",
      title: "Stale version",
      status: 409,
      detail: "This record was modified by someone else. Reload and reapply your change.",
      instance: `/api/v1/jobs/${existingJob.id}`,
      correlationId: "1f8a4c2d-9e11-4f3b-8a77-2c5d9b0e7a31",
      errors: [{ field: "version", message: "does not match the current version" }],
    };

    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (init?.method === "PUT") return jsonResponse(problem, 409, "application/problem+json");
      // The reload path fetches the job as it now stands, at version 5.
      if (url.includes(`/api/v1/jobs/${existingJob.id}`)) {
        return jsonResponse({ ...existingJob, name: "Renamed by someone else", version: 5 });
      }
      return jsonResponse(previewBody);
    });
    vi.stubGlobal("fetch", fetchMock);

    renderForm(existingJob);

    await userEvent.click(screen.getByRole("button", { name: /save changes/i }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Stale version");
    expect(alert).toHaveTextContent("modified by someone else");
    // Nothing was silently overwritten, and the operator is told so.
    expect(alert).toHaveTextContent("nothing has been overwritten");
    expect(alert).toHaveTextContent("1f8a4c2d-9e11-4f3b-8a77-2c5d9b0e7a31");

    // Both resolutions are offered explicitly; neither is chosen for them.
    const reload = screen.getByRole("button", { name: /reload the current version/i });
    expect(screen.getByRole("button", { name: /keep my edits and overwrite/i })).toBeInTheDocument();

    // The version the form sent is the one it read, not a guess.
    const putCall = fetchMock.mock.calls.find(([, init]) => init?.method === "PUT");
    expect(putCall).toBeDefined();
    expect(JSON.parse(String(putCall?.[1]?.body))).toMatchObject({ version: 4 });

    await userEvent.click(reload);

    // Reloading replaces the form with what the server actually holds.
    await waitFor(() => {
      expect(screen.getByLabelText(/^name\*?$/i)).toHaveValue("Renamed by someone else");
    });
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("sends the version on save and navigates to the job on success", async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      if (init?.method === "PUT") return jsonResponse({ ...existingJob, version: 5 });
      return jsonResponse(previewBody);
    });
    vi.stubGlobal("fetch", fetchMock);

    renderForm(existingJob);

    await userEvent.click(screen.getByRole("button", { name: /save changes/i }));

    await waitFor(() => {
      expect(push).toHaveBeenCalledWith(`/jobs/${existingJob.id}`);
    });
    const putCall = fetchMock.mock.calls.find(([, init]) => init?.method === "PUT");
    expect(JSON.parse(String(putCall?.[1]?.body))).toMatchObject({
      version: 4,
      scheduleType: "RECURRING",
      cronExpression: "0 30 18 * * MON-FRI",
      payload: { from: "2026-08-01", to: "2026-08-27", groupBy: "day" },
    });
  });
});
