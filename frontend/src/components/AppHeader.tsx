"use client";

import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { useState } from "react";
import type { SessionUser } from "@/lib/api/types";
import { Badge, Button } from "@/components/ui";
import { DEFAULT_TIMEZONE, zoneAbbreviation } from "@/lib/time";

/**
 * `enabled: false` items are screens that exist in the design but not yet in
 * the build. Rendering them disabled rather than as links keeps the shape of
 * the console visible without shipping a nav entry that 404s.
 */
const NAV = [
  { href: "/jobs", label: "Jobs", enabled: true },
  { href: "/executions", label: "Executions", enabled: true },
  { href: "/metrics", label: "Metrics", enabled: true },
  { href: "/chat", label: "Assistant", enabled: true },
];

export default function AppHeader({ user }: { user: SessionUser }) {
  const pathname = usePathname();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [signingOut, setSigningOut] = useState(false);

  async function signOut() {
    setSigningOut(true);
    try {
      await fetch("/api/auth/logout", { method: "POST" });
      // Drop every cached response before leaving: the next user at this
      // browser must not see the previous one's data flash on screen.
      queryClient.clear();
      router.push("/login");
      router.refresh();
    } finally {
      setSigningOut(false);
    }
  }

  return (
    <header className="sticky top-0 z-20 border-b border-edge bg-surface/95 backdrop-blur">
      <div className="mx-auto flex h-12 w-full max-w-[1400px] items-center gap-5 px-5">
        <Link href="/jobs" className="flex shrink-0 items-center gap-2">
          <span className="flex size-6 items-center justify-center rounded bg-accent text-[11px] font-bold text-white">
            JS
          </span>
          <span className="text-[13px] font-semibold tracking-tight">Job Scheduler</span>
        </Link>

        <nav className="flex items-center gap-0.5" aria-label="Main">
          {NAV.map((item) => {
            const active = pathname === item.href || pathname.startsWith(`${item.href}/`);

            if (!item.enabled) {
              return (
                <span
                  key={item.href}
                  aria-disabled
                  title="Execution history lands with the scheduler work"
                  className="cursor-default rounded px-2.5 py-1 text-[13px] text-ink-subtle"
                >
                  {item.label}
                </span>
              );
            }

            return (
              <Link
                key={item.href}
                href={item.href}
                aria-current={active ? "page" : undefined}
                className={clsx(
                  "rounded px-2.5 py-1 text-[13px] transition-colors",
                  active
                    ? "bg-surface-hover font-medium text-ink"
                    : "text-ink-muted hover:bg-surface-hover hover:text-ink",
                )}
              >
                {item.label}
              </Link>
            );
          })}
        </nav>

        <div className="ml-auto flex items-center gap-3">
          {/* The console renders every timestamp in this zone regardless of
              where the browser is. Saying so removes the ambiguity entirely. */}
          <span className="hidden text-[11px] text-ink-subtle sm:inline">
            Times in {zoneAbbreviation(new Date(), DEFAULT_TIMEZONE)} · {DEFAULT_TIMEZONE}
          </span>
          <span className="flex items-center gap-1.5 text-[12px] text-ink-muted">
            <span className="font-medium text-ink">{user.username}</span>
            <Badge tone={user.role === "ADMIN" ? "accent" : "neutral"}>{user.role}</Badge>
          </span>
          <Button size="sm" variant="ghost" onClick={signOut} disabled={signingOut}>
            {signingOut ? "Signing out…" : "Sign out"}
          </Button>
        </div>
      </div>
    </header>
  );
}
