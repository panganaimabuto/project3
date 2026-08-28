import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import ScheduleAssistant from "@/app/(dashboard)/jobs/ScheduleAssistant";

/**
 * The assistant's job is to propose, never to activate. These tests pin the
 * three properties that keep it safe.
 */
describe("ScheduleAssistant", () => {
  const onAccept = vi.fn();

  beforeEach(() => {
    onAccept.mockReset();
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

  async function openAndAsk(text = "every weekday at 6:30 PM") {
    const user = userEvent.setup();
    render(<ScheduleAssistant timezone="Africa/Harare" onAccept={onAccept} />);
    await user.click(screen.getByRole("button", { name: /describe it instead/i }));
    await user.type(screen.getByLabelText(/describe the schedule/i), text);
    await user.click(screen.getByRole("button", { name: /suggest schedule/i }));
    return user;
  }

  it("sends the request as a JSON object, not a double-encoded string", async () => {
    // Regression guard: apiFetch serialises the body itself. Passing an already
    // stringified body double-encodes it and the server rejects it as malformed.
    // The original test stubbed fetch without inspecting the body, so it passed
    // while the real screen was broken.
    stubFetch(200, proposal);
    await openAndAsk();

    await waitFor(() => expect(screen.getByTestId("proposal")).toBeInTheDocument());
    const mock = globalThis.fetch as unknown as ReturnType<typeof vi.fn>;
    const init = mock.mock.calls[0]?.[1] as RequestInit | undefined;
    const parsed = JSON.parse(String(init?.body));
    expect(parsed).toMatchObject({
      request: "every weekday at 6:30 PM",
      timezone: "Africa/Harare",
    });
  });

  it("shows the interpretation, the cron and the AI-generated badge", async () => {
    stubFetch(200, proposal);
    await openAndAsk();

    await waitFor(() => expect(screen.getByTestId("proposal")).toBeInTheDocument());
    // formatAbsolute already appends the zone label; appending it again read
    // as "18:30 CAT CAT" on screen.
    expect(screen.getByTestId("proposal").textContent).not.toMatch(/CAT\s+CAT/);
    expect(screen.getByText(/Runs at 6:30 PM Monday through Friday/)).toBeInTheDocument();
    expect(screen.getByText("0 30 18 * * MON-FRI")).toBeInTheDocument();
    expect(screen.getByText(/AI-generated — review before activating/)).toBeInTheDocument();
  });

  it("does not activate anything on its own — confirming only fills the fields", async () => {
    stubFetch(200, proposal);
    const user = await openAndAsk();

    await waitFor(() => expect(screen.getByTestId("proposal")).toBeInTheDocument());
    // Nothing has been handed to the form before the operator confirms.
    expect(onAccept).not.toHaveBeenCalled();

    await user.click(screen.getByRole("button", { name: /use this schedule/i }));
    expect(onAccept).toHaveBeenCalledWith("0 30 18 * * MON-FRI", "Africa/Harare");
  });

  it("discarding a proposal hands nothing to the form", async () => {
    stubFetch(200, proposal);
    const user = await openAndAsk();

    await waitFor(() => expect(screen.getByTestId("proposal")).toBeInTheDocument());
    await user.click(screen.getByRole("button", { name: /discard/i }));

    expect(onAccept).not.toHaveBeenCalled();
    expect(screen.queryByTestId("proposal")).not.toBeInTheDocument();
  });

  it("asks for clarification instead of a one-click confirm when confidence is low", async () => {
    stubFetch(200, {
      ...proposal,
      confidence: 0.2,
      ambiguous: true,
      clarification: "Did you mean every weekday, or every day?",
    });
    await openAndAsk("sometimes in the evening");

    await waitFor(() => expect(screen.getByTestId("clarification")).toBeInTheDocument());
    expect(screen.getByText(/Did you mean every weekday/)).toBeInTheDocument();
    // The confirm is still reachable, but it no longer reads as the safe default.
    expect(screen.getByRole("button", { name: /use anyway/i })).toBeInTheDocument();
  });

  it("degrades to manual entry when the provider is unavailable", async () => {
    stubFetch(503, {
      type: "https://example.com/errors/ai-unavailable",
      title: "Schedule assistant unavailable",
      status: 503,
      detail: "The scheduling assistant rejected the request. Enter the cron expression manually to continue.",
      correlationId: "abc-123",
    });
    await openAndAsk();

    await waitFor(() => expect(screen.getByRole("alert")).toBeInTheDocument());
    expect(screen.getByText(/Enter the cron expression manually/)).toBeInTheDocument();
    expect(screen.getByText(/abc-123/)).toBeInTheDocument();
    expect(onAccept).not.toHaveBeenCalled();
  });
});
