"use client";

import { useEffect, useState, useSyncExternalStore } from "react";
import type { ExecutionResponse } from "@/lib/api/types";
import { isExecutionActive } from "@/lib/api/types";

/**
 * Adaptive polling (§10.3).
 *
 * Polling, not SSE: an SSE stream is pinned to one backend replica and would
 * only ever show that replica's view without a pub/sub fan-out. Polling is
 * trivially correct behind a load balancer, and the cost is bounded by making
 * the interval adaptive rather than constant:
 *
 *   - 2s  while anything on screen is PENDING or RUNNING, so a running job
 *     visibly progresses;
 *   - 10s when everything on screen is terminal and only new work can appear;
 *   - paused entirely when the tab is hidden -- a backgrounded console polling
 *     every 2s is pure load on the API for pixels nobody is looking at.
 *
 * Returning `false` (rather than a large number) when hidden is deliberate:
 * TanStack Query treats it as "no timer at all", so nothing is queued up to
 * fire in a burst when the tab comes back. The refetch on regaining visibility
 * is handled by `refetchOnWindowFocus`, which is already on by default.
 */

export const ACTIVE_POLL_MS = 2_000;
export const IDLE_POLL_MS = 10_000;

/** The value TanStack Query's `refetchInterval` accepts. */
export type PollInterval = number | false;

function subscribeToVisibility(onChange: () => void): () => void {
  document.addEventListener("visibilitychange", onChange);
  return () => document.removeEventListener("visibilitychange", onChange);
}

function visibilitySnapshot(): boolean {
  return document.visibilityState !== "hidden";
}

/** Server render has no document; assume visible so the first paint polls. */
function visibilityServerSnapshot(): boolean {
  return true;
}

/**
 * Whether the tab is currently visible. `useSyncExternalStore` rather than an
 * effect + state: it reads the live value on every render, so there is no
 * window in which the component has mounted with a stale assumption.
 */
export function useDocumentVisible(): boolean {
  return useSyncExternalStore(
    subscribeToVisibility,
    visibilitySnapshot,
    visibilityServerSnapshot,
  );
}

/**
 * The refetch interval for a view, given whether anything on it is still
 * moving. Pass straight into `useQuery({ refetchInterval })`.
 */
export function useAdaptivePollInterval(hasActiveWork: boolean): PollInterval {
  const visible = useDocumentVisible();
  if (!visible) return false;
  return hasActiveWork ? ACTIVE_POLL_MS : IDLE_POLL_MS;
}

/** True when at least one row will change on its own. */
export function hasActiveExecution(
  executions: readonly ExecutionResponse[] | undefined,
): boolean {
  return (executions ?? []).some((execution) => isExecutionActive(execution.status));
}

/**
 * The interval, plus the setter a screen calls once its rows have loaded.
 *
 * The ordering is unavoidable: `refetchInterval` has to be handed to
 * `useQuery` before the query has returned anything, so "is anything running?"
 * can only be answered a render later. Holding it in state rather than reading
 * it out of the query result keeps that one-render lag explicit instead of
 * hiding it behind a hook that appears to read the future.
 *
 *   const [active, setActive] = useState(false);
 *   const refetchInterval = useAdaptivePollInterval(active);
 *   const query = useQuery({ ..., refetchInterval });
 *   useEffect(() => setActive(hasActiveExecution(query.data?.content)), [query.data]);
 */

/**
 * A value that lags its input by `delayMs`.
 *
 * Used for the cron preview field: the preview is computed by the server, and
 * firing a request per keystroke would both hammer the API and flash a
 * validation error for every half-typed expression.
 */
export function useDebouncedValue<T>(value: T, delayMs = 400): T {
  const [debounced, setDebounced] = useState(value);

  useEffect(() => {
    const timer = setTimeout(() => setDebounced(value), delayMs);
    return () => clearTimeout(timer);
  }, [value, delayMs]);

  return debounced;
}
