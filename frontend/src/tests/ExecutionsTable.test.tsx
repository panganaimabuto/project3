import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import ExecutionsTable from "@/components/ExecutionsTable";
import type { ExecutionResponse, ProblemDetail } from "@/lib/api/types";
import { ApiError } from "@/lib/api/client";

/**
 * The four states §10.4 requires, on the table both the job detail page and the
 * cross-job feed render. The component is presentational, so each state is
 * reachable by props alone -- no query client, no network, no timers.
 */

vi.mock("next/link", () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));

function execution(overrides: Partial<ExecutionResponse> = {}): ExecutionResponse {
  return {
    id: "9a2f0e10-0000-4000-8000-000000000001",
    jobId: "6f1c2b7e-0000-4000-8000-000000000001",
    jobName: "Nightly reconciliation",
    jobType: "DATA_SUMMARY",
    status: "SUCCESS",
    triggerType: "SCHEDULED",
    scheduledFor: "2026-08-28T16:30:00Z",
    startedAt: "2026-08-28T16:30:01Z",
    finishedAt: "2026-08-28T16:30:04Z",
    durationMs: 3_140,
    attempt: 1,
    progressPct: 100,
    workerId: "scheduler-2",
    resultJson: null,
    failureType: null,
    failureReason: null,
    correlationId: "1f8a4c2d-9e11-4f3b-8a77-2c5d9b0e7a31",
    triggeredBy: null,
    ...overrides,
  };
}

afterEach(cleanup);

describe("ExecutionsTable", () => {
  it("renders skeleton rows while loading, and neither empty nor error copy", () => {
    const { container } = render(
      <ExecutionsTable executions={undefined} isPending isError={false} />,
    );

    expect(container.querySelectorAll(".skeleton").length).toBeGreaterThan(0);
    expect(screen.getByRole("status")).toHaveTextContent("Loading executions");
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(screen.queryByText(/no executions yet/i)).not.toBeInTheDocument();
  });

  it("says the job has not run when there is nothing to show", () => {
    render(<ExecutionsTable executions={[]} isPending={false} isError={false} />);

    expect(
      screen.getByText("No executions yet — this job has not run"),
    ).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("distinguishes an empty filter result from a job that has never run", () => {
    render(<ExecutionsTable executions={[]} isPending={false} isError={false} filtered />);

    expect(screen.getByText("No executions match these filters")).toBeInTheDocument();
  });

  it("shows the failure detail, the correlation id and a retry on error", async () => {
    const problem: ProblemDetail = {
      type: "https://example.com/errors/internal",
      title: "Internal server error",
      status: 500,
      detail: "The execution history could not be read.",
      instance: "/api/v1/executions",
      correlationId: "1f8a4c2d-9e11-4f3b-8a77-2c5d9b0e7a31",
    };
    const onRetry = vi.fn();

    render(
      <ExecutionsTable
        executions={undefined}
        isPending={false}
        isError
        error={new ApiError(500, problem)}
        onRetry={onRetry}
      />,
    );

    const alert = screen.getByRole("alert");
    expect(alert).toHaveTextContent("Internal server error");
    expect(alert).toHaveTextContent("The execution history could not be read.");
    // The only string that ties this screen to a backend log line.
    expect(alert).toHaveTextContent("1f8a4c2d-9e11-4f3b-8a77-2c5d9b0e7a31");

    await userEvent.click(screen.getByRole("button", { name: /retry/i }));
    expect(onRetry).toHaveBeenCalledOnce();
  });

  it("renders a successful row with CAT times and a human duration", () => {
    render(
      <ExecutionsTable executions={[execution()]} isPending={false} isError={false} />,
    );

    const table = within(screen.getByRole("table"));
    expect(table.getByText("Success")).toBeInTheDocument();
    expect(table.getByText("Scheduled")).toBeInTheDocument();
    // 16:30Z is 18:30 CAT, and the zone is named so nobody has to guess.
    expect(table.getAllByText(/28 Aug 2026, 18:30 CAT/).length).toBeGreaterThan(0);
    expect(table.getByText("3.1s")).toBeInTheDocument();
    expect(table.getByRole("link", { name: "View" })).toHaveAttribute(
      "href",
      "/executions/9a2f0e10-0000-4000-8000-000000000001",
    );
  });

  it("shows a progress bar and a cancel action while an execution is running", async () => {
    const onCancel = vi.fn();
    const running = execution({
      status: "RUNNING",
      progressPct: 40,
      finishedAt: null,
      durationMs: null,
    });

    render(
      <ExecutionsTable
        executions={[running]}
        isPending={false}
        isError={false}
        onCancel={onCancel}
      />,
    );

    const progress = screen.getByRole("progressbar");
    expect(progress).toHaveAttribute("aria-valuenow", "40");
    expect(screen.getByText("running…")).toBeInTheDocument();

    await userEvent.click(screen.getByRole("button", { name: /cancel execution/i }));
    expect(onCancel).toHaveBeenCalledWith(running);
  });

  it("offers no cancel for a terminal row", () => {
    render(
      <ExecutionsTable
        executions={[execution({ status: "FAILED", failureType: "HANDLER_ERROR" })]}
        isPending={false}
        isError={false}
        onCancel={vi.fn()}
      />,
    );

    expect(screen.queryByRole("button", { name: /cancel/i })).not.toBeInTheDocument();
    expect(screen.getByText("HANDLER_ERROR")).toBeInTheDocument();
  });
});
