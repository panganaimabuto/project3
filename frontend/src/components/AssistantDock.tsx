"use client";

import { useEffect, useState } from "react";
import OpsChat from "@/app/(dashboard)/chat/OpsChat";

const STORAGE_KEY = "assistant-dock-open";

/**
 * The assistant, docked to the right of every dashboard screen.
 *
 * <p>Operators use it while looking at the thing they are asking about — a
 * failing job on the left, the question about it on the right — which a separate
 * page cannot do. It is also the most discoverable place to put the AI feature:
 * always present, on every screen, rather than behind a link.
 *
 * <p>Collapsed it is a narrow rail with a vertical label, so it costs almost no
 * width when unused. The open/closed choice is remembered per browser, because
 * an operator who closed it does not want it back on every navigation.
 *
 * <p>Both states are in normal flow rather than overlaid, so the panel pushes the
 * page rather than covering it. Covering a jobs table with a chat window while
 * someone is trying to read it would defeat the point.
 */
export default function AssistantDock() {
  // Start closed and widen after hydration, so the server and client agree on
  // the first paint and localStorage still gets the final say.
  const [open, setOpen] = useState(false);
  const [hydrated, setHydrated] = useState(false);

  useEffect(() => {
    try {
      setOpen(window.localStorage.getItem(STORAGE_KEY) === "true");
    } catch {
      // Private browsing, or storage disabled. Closed is a fine default.
    }
    setHydrated(true);
  }, []);

  function toggle() {
    setOpen((prev) => {
      const next = !prev;
      try {
        window.localStorage.setItem(STORAGE_KEY, String(next));
      } catch {
        // Non-fatal: the panel simply will not remember next time.
      }
      return next;
    });
  }

  if (!open) {
    return (
      <aside className="hidden shrink-0 border-l border-line bg-raised lg:block">
        <button
          type="button"
          onClick={toggle}
          data-testid="assistant-dock-toggle"
          aria-expanded={false}
          title="Open the operations assistant"
          className="flex h-full w-11 flex-col items-center gap-3 py-4 text-muted hover:text-ink"
        >
          <span aria-hidden="true" className="text-[15px]">✨</span>
          <span className="text-[12px] font-medium [writing-mode:vertical-rl]">
            Assistant
          </span>
        </button>
      </aside>
    );
  }

  return (
    <aside
      data-testid="assistant-dock"
      aria-label="Operations assistant"
      className="hidden w-[400px] shrink-0 flex-col border-l border-line bg-raised lg:flex xl:w-[440px]"
      // Suppress the one frame where the server-rendered closed rail and the
      // restored open panel disagree.
      style={hydrated ? undefined : { visibility: "hidden" }}
    >
      <div className="flex items-center justify-between border-b border-line px-3 py-2">
        <div>
          <p className="text-[13px] font-semibold">Assistant</p>
          <p className="text-[11px] text-muted">Changes are proposed, never applied</p>
        </div>
        <button
          type="button"
          onClick={toggle}
          data-testid="assistant-dock-toggle"
          aria-expanded
          className="rounded px-2 py-1 text-[12px] text-muted hover:text-ink"
          title="Collapse"
        >
          Hide
        </button>
      </div>
      <div className="min-h-0 flex-1 p-3">
        <OpsChat embedded />
      </div>
    </aside>
  );
}
