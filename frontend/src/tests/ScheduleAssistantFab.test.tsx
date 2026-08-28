import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import ScheduleAssistantFab from "@/components/ScheduleAssistantFab";

const push = vi.fn();
vi.mock("next/navigation", () => ({ useRouter: () => ({ push }) }));

/**
 * The floating trigger exists to make the feature discoverable. It must not
 * become a second, weaker path to activation — accepting a proposal here still
 * only opens the create form.
 */
describe("ScheduleAssistantFab", () => {
  beforeEach(() => {
    push.mockReset();
    vi.restoreAllMocks();
  });
  afterEach(() => vi.unstubAllGlobals());

  const proposal = {
    cronExpression: "0 30 18 * * MON-FRI",
    timezone: "Africa/Harare",
    interpretation: "Runs at 6:30 PM Monday through Friday.",
    confidence: 0.95,
    nextRuns: ["2026-08-31T16:30:00Z"],
    aiGenerated: true,
    providerUsed: "anthropic",
    ambiguous: false,
  };

  function stubFetch(status: number, body: unknown) {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        ok: status >= 200 && status < 300,
        status,
        headers: new Headers({ "content-type": "application/json" }),
        json: async () => body,
        text: async () => JSON.stringify(body),
      }),
    );
  }

  it("is collapsed to a single button until opened", () => {
    render(<ScheduleAssistantFab />);
    expect(screen.getByTestId("assistant-fab")).toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("opens a dialog with the assistant already expanded", async () => {
    const user = userEvent.setup();
    render(<ScheduleAssistantFab />);
    await user.click(screen.getByTestId("assistant-fab"));

    expect(screen.getByRole("dialog")).toBeInTheDocument();
    // No second click needed: the FAB is already the affordance.
    expect(screen.getByLabelText(/describe the schedule/i)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /describe it instead/i })).not.toBeInTheDocument();
  });

  it("hands an accepted proposal to the create form rather than saving it", async () => {
    stubFetch(200, proposal);
    const user = userEvent.setup();
    render(<ScheduleAssistantFab />);

    await user.click(screen.getByTestId("assistant-fab"));
    await user.type(screen.getByLabelText(/describe the schedule/i), "every weekday at 6:30 PM");
    await user.click(screen.getByRole("button", { name: /suggest schedule/i }));
    await waitFor(() => expect(screen.getByTestId("proposal")).toBeInTheDocument());

    // No POST to /jobs has happened, and none will from here.
    await user.click(screen.getByRole("button", { name: /continue to new job/i }));

    expect(push).toHaveBeenCalledTimes(1);
    const target = push.mock.calls[0]?.[0] as string;
    expect(target).toContain("/jobs/new?");
    expect(target).toContain("cron=0+30+18+*+*+MON-FRI");
    expect(target).toContain("tz=Africa%2FHarare");
    expect(target).toContain("from=assistant");
  });

  it("closes on Escape without proposing anything", async () => {
    const user = userEvent.setup();
    render(<ScheduleAssistantFab />);
    await user.click(screen.getByTestId("assistant-fab"));
    expect(screen.getByRole("dialog")).toBeInTheDocument();

    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(push).not.toHaveBeenCalled();
  });
});
