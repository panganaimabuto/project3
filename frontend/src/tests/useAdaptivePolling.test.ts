import { afterEach, describe, expect, it } from "vitest";
import { act, renderHook } from "@testing-library/react";
import {
  ACTIVE_POLL_MS,
  IDLE_POLL_MS,
  hasActiveExecution,
  useAdaptivePollInterval,
  useDocumentVisible,
} from "@/lib/hooks/useAdaptivePolling";
import type { ExecutionResponse } from "@/lib/api/types";

/**
 * The polling policy from §10.3, which is the difference between a console that
 * shows a job progressing and one that shows a stale row: 2s while anything is
 * still moving, 10s when nothing is, and no timer at all behind a hidden tab.
 */

/** jsdom's visibilityState is read-only, so it is redefined per test. */
function setVisibility(state: DocumentVisibilityState): void {
  Object.defineProperty(document, "visibilityState", {
    configurable: true,
    get: () => state,
  });
  document.dispatchEvent(new Event("visibilitychange"));
}

function execution(status: ExecutionResponse["status"]): ExecutionResponse {
  return {
    id: `exec-${status}`,
    jobId: "job-1",
    jobName: "Nightly reconciliation",
    jobType: "DATA_SUMMARY",
    status,
    triggerType: "SCHEDULED",
    scheduledFor: "2026-08-28T16:30:00Z",
    startedAt: null,
    finishedAt: null,
    durationMs: null,
    attempt: 1,
    progressPct: null,
    workerId: null,
    resultJson: null,
    failureType: null,
    failureReason: null,
    correlationId: null,
    triggeredBy: null,
  };
}

afterEach(() => {
  setVisibility("visible");
});

describe("useAdaptivePollInterval", () => {
  it("polls every 2s while something on screen is still moving", () => {
    const { result } = renderHook(() => useAdaptivePollInterval(true));
    expect(result.current).toBe(ACTIVE_POLL_MS);
    expect(ACTIVE_POLL_MS).toBe(2_000);
  });

  it("drops to 10s once everything on screen is terminal", () => {
    const { result } = renderHook(() => useAdaptivePollInterval(false));
    expect(result.current).toBe(IDLE_POLL_MS);
    expect(IDLE_POLL_MS).toBe(10_000);
  });

  it("pauses entirely when the tab is hidden, even with work in flight", () => {
    const { result } = renderHook(() => useAdaptivePollInterval(true));
    expect(result.current).toBe(ACTIVE_POLL_MS);

    act(() => setVisibility("hidden"));

    // `false`, not a long interval: TanStack Query then holds no timer at all,
    // so nothing fires in a burst when the tab comes back.
    expect(result.current).toBe(false);
  });

  it("resumes at the right rate when the tab becomes visible again", () => {
    const { result, rerender } = renderHook(
      ({ active }: { active: boolean }) => useAdaptivePollInterval(active),
      { initialProps: { active: false } },
    );

    act(() => setVisibility("hidden"));
    expect(result.current).toBe(false);

    act(() => setVisibility("visible"));
    expect(result.current).toBe(IDLE_POLL_MS);

    rerender({ active: true });
    expect(result.current).toBe(ACTIVE_POLL_MS);
  });

  it("tracks visibility changes through useDocumentVisible", () => {
    const { result } = renderHook(() => useDocumentVisible());
    expect(result.current).toBe(true);

    act(() => setVisibility("hidden"));
    expect(result.current).toBe(false);
  });
});

describe("hasActiveExecution", () => {
  it("is true when any row is PENDING or RUNNING", () => {
    expect(hasActiveExecution([execution("SUCCESS"), execution("RUNNING")])).toBe(true);
    expect(hasActiveExecution([execution("PENDING")])).toBe(true);
  });

  it("is false for a page of terminal rows, and for no rows at all", () => {
    expect(
      hasActiveExecution([execution("SUCCESS"), execution("FAILED"), execution("CANCELLED")]),
    ).toBe(false);
    expect(hasActiveExecution([])).toBe(false);
    expect(hasActiveExecution(undefined)).toBe(false);
  });
});
