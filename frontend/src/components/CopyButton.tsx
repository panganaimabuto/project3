"use client";

import { useState } from "react";
import clsx from "clsx";
import { Mono } from "@/components/ui";

/**
 * A copyable identifier -- in practice the correlation id.
 *
 * A reviewer greps the backend log with this string, and selecting a 36
 * character UUID out of dense table chrome by hand is exactly the kind of
 * friction that makes people not bother. One click, with a confirmation the
 * copy actually happened.
 */
export default function CopyButton({
  value,
  label,
  className,
}: {
  value: string;
  label?: string;
  className?: string;
}) {
  const [copied, setCopied] = useState(false);

  async function copy() {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(true);
      setTimeout(() => setCopied(false), 1_500);
    } catch {
      // Clipboard access can be refused (insecure origin, denied permission).
      // The value is on screen regardless, so this is a non-event.
      setCopied(false);
    }
  }

  return (
    <button
      type="button"
      onClick={copy}
      title={`Copy ${label ?? "value"}`}
      aria-label={`Copy ${label ?? value}`}
      className={clsx(
        "group inline-flex max-w-full items-center gap-1.5 rounded px-1 py-0.5 text-left",
        "hover:bg-surface-hover",
        className,
      )}
    >
      <Mono className="truncate text-ink">{value}</Mono>
      <span className="shrink-0 text-[10px] text-ink-subtle group-hover:text-accent">
        {copied ? "copied" : "copy"}
      </span>
    </button>
  );
}
