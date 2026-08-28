import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import AssistantDock from "@/components/AssistantDock";

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn() }) }));

function renderDock() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AssistantDock />
    </QueryClientProvider>,
  );
}

describe("AssistantDock", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue({
        ok: true,
        status: 200,
        headers: new Headers({ "content-type": "application/json" }),
        json: async () => ({ available: true, reason: "" }),
        text: async () => "{}",
      }),
    );
  });
  afterEach(() => vi.unstubAllGlobals());

  it("starts collapsed to a narrow rail", () => {
    renderDock();
    expect(screen.getByTestId("assistant-dock-toggle")).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByTestId("assistant-dock")).not.toBeInTheDocument();
  });

  it("opens into a panel and closes again", async () => {
    const user = userEvent.setup();
    renderDock();

    await user.click(screen.getByTestId("assistant-dock-toggle"));
    await waitFor(() => expect(screen.getByTestId("assistant-dock")).toBeInTheDocument());
    expect(screen.getByLabelText(/message the assistant/i)).toBeInTheDocument();

    await user.click(screen.getByTestId("assistant-dock-toggle"));
    await waitFor(() => expect(screen.queryByTestId("assistant-dock")).not.toBeInTheDocument());
  });

  it("remembers that it was left open", async () => {
    const user = userEvent.setup();
    const first = renderDock();
    await user.click(screen.getByTestId("assistant-dock-toggle"));
    await waitFor(() => expect(screen.getByTestId("assistant-dock")).toBeInTheDocument());
    first.unmount();

    renderDock();
    await waitFor(() => expect(screen.getByTestId("assistant-dock")).toBeInTheDocument());
  });

  it("survives localStorage being unavailable", async () => {
    const getItem = vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("storage disabled");
    });
    // Private browsing must not break the shell; closed is an acceptable default.
    expect(() => renderDock()).not.toThrow();
    expect(screen.getByTestId("assistant-dock-toggle")).toBeInTheDocument();
    getItem.mockRestore();
  });
});
