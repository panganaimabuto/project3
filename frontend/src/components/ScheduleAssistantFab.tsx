"use client";

import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import ScheduleAssistant from "@/app/(dashboard)/jobs/ScheduleAssistant";
import { DEFAULT_TIMEZONE } from "@/lib/time";

/**
 * Always-available entry point to the schedule assistant.
 *
 * <p>The inline "Describe it instead" link inside the job form is the
 * contextual route: you are already editing a schedule, so the assistant fills
 * the field in front of you. But that link is only reachable once you have
 * decided to create a job and found the right panel, which makes the feature
 * easy to miss entirely.
 *
 * <p>This button is the discoverable route. It is present on every dashboard
 * screen and, on accept, hands the proposal to the create form as query
 * parameters rather than saving anything. The safety property is unchanged: the
 * assistant still cannot activate a schedule. It pre-fills a form that the
 * operator must then submit, and the server revalidates from scratch.
 *
 * <p>ADMIN only, because the proposal endpoint is. Rendering it for a VIEWER
 * would be offering a button that can only produce a 403.
 */
export default function ScheduleAssistantFab() {
  const [open, setOpen] = useState(false);
  const router = useRouter();
  const dialogRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);

  // Escape closes, and focus returns to the trigger rather than the page body.
  useEffect(() => {
    if (!open) return;
    function onKey(e: KeyboardEvent) {
      if (e.key === "Escape") {
        setOpen(false);
        triggerRef.current?.focus();
      }
    }
    document.addEventListener("keydown", onKey);
    dialogRef.current?.querySelector<HTMLElement>("button, textarea")?.focus();
    return () => document.removeEventListener("keydown", onKey);
  }, [open]);

  function handleAccept(cronExpression: string, timezone: string) {
    setOpen(false);
    // Hand off, do not persist. The create form is where a human confirms.
    const params = new URLSearchParams({
      cron: cronExpression,
      tz: timezone,
      from: "assistant",
    });
    router.push(`/jobs/new?${params.toString()}`);
  }

  return (
    <>
      <button
        ref={triggerRef}
        type="button"
        onClick={() => setOpen(true)}
        aria-haspopup="dialog"
        aria-expanded={open}
        data-testid="assistant-fab"
        className="fixed bottom-6 right-6 z-40 flex items-center gap-2 rounded-full bg-accent px-4 py-3
                   text-[13px] font-medium text-white shadow-lg transition hover:brightness-110
                   focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2"
      >
        <span aria-hidden="true">✨</span>
        Schedule assistant
      </button>

      {open ? (
        <div
          className="fixed inset-0 z-50 flex items-start justify-center bg-black/50 p-4 pt-[10vh]"
          onClick={(e) => {
            if (e.target === e.currentTarget) setOpen(false);
          }}
        >
          <div
            ref={dialogRef}
            role="dialog"
            aria-modal="true"
            aria-labelledby="assistant-dialog-title"
            className="w-full max-w-xl rounded-lg border border-line bg-canvas p-4 shadow-xl"
          >
            <div className="mb-1 flex items-start justify-between gap-4">
              <h2 id="assistant-dialog-title" className="text-[15px] font-semibold">
                Schedule assistant
              </h2>
              <button
                type="button"
                onClick={() => setOpen(false)}
                className="text-[13px] text-muted hover:underline"
              >
                Close
              </button>
            </div>
            <p className="mb-3 text-[13px] text-muted">
              Describe a schedule in plain English. The assistant proposes a cron
              expression; you review it and create the job yourself.
            </p>

            <ScheduleAssistant
              timezone={DEFAULT_TIMEZONE}
              onAccept={handleAccept}
              startOpen
              acceptLabel="Continue to new job"
            />
          </div>
        </div>
      ) : null}
    </>
  );
}
