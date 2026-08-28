"use client";

import {
  createContext,
  useCallback,
  useContext,
  useMemo,
  useState,
  type ReactNode,
} from "react";
import clsx from "clsx";

/**
 * Mutation feedback (§10.4).
 *
 * Deliberately tiny: an ops console needs "that worked" / "that did not, and
 * here is the correlation id" and nothing else. Toasts are announcements, never
 * the only place an outcome is visible -- every mutation here also updates the
 * table it came from.
 */

export type ToastTone = "ok" | "danger" | "info";

export interface ToastInput {
  tone?: ToastTone;
  title: string;
  description?: string;
  /** Shown as monospace beneath the description, for a failed mutation. */
  correlationId?: string | null;
}

interface Toast extends ToastInput {
  id: number;
}

interface ToastApi {
  push: (toast: ToastInput) => void;
}

/**
 * The default is a no-op rather than a throw. A component that toasts should
 * still render in isolation -- in a test, or in a route that has not been
 * wrapped yet -- instead of exploding on a side effect.
 */
const ToastContext = createContext<ToastApi>({ push: () => {} });

export function useToast(): ToastApi {
  return useContext(ToastContext);
}

const TONE_CLASSES: Record<ToastTone, string> = {
  ok: "border-ok/30 bg-ok-soft text-ok",
  danger: "border-danger/30 bg-danger-soft text-danger",
  info: "border-edge bg-surface text-ink",
};

const DISMISS_AFTER_MS = 6_000;

export default function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);

  const push = useCallback((toast: ToastInput) => {
    const id = Date.now() + Math.random();
    setToasts((current) => [...current.slice(-3), { ...toast, id }]);
    setTimeout(() => {
      setToasts((current) => current.filter((entry) => entry.id !== id));
    }, DISMISS_AFTER_MS);
  }, []);

  const api = useMemo(() => ({ push }), [push]);

  return (
    <ToastContext.Provider value={api}>
      {children}
      {/* aria-live so a screen reader hears the outcome of a mutation it
          cannot see happen elsewhere on the page. */}
      <div
        className="pointer-events-none fixed right-4 bottom-4 z-50 flex w-full max-w-sm flex-col gap-2"
        role="status"
        aria-live="polite"
      >
        {toasts.map((toast) => (
          <div
            key={toast.id}
            className={clsx(
              "pointer-events-auto rounded-lg border px-3 py-2.5 shadow-lg",
              TONE_CLASSES[toast.tone ?? "info"],
            )}
          >
            <div className="flex items-start gap-2">
              <div className="min-w-0 flex-1">
                <p className="text-[13px] font-medium">{toast.title}</p>
                {toast.description && (
                  <p className="mt-0.5 text-[12px] break-words opacity-90">
                    {toast.description}
                  </p>
                )}
                {toast.correlationId && (
                  <p className="mt-1 font-mono text-[11px] opacity-75">
                    {toast.correlationId}
                  </p>
                )}
              </div>
              <button
                type="button"
                aria-label="Dismiss notification"
                onClick={() =>
                  setToasts((current) => current.filter((entry) => entry.id !== toast.id))
                }
                className="shrink-0 rounded px-1 text-[13px] leading-none opacity-60 hover:opacity-100"
              >
                ×
              </button>
            </div>
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  );
}
