"use client";

import { Button } from "@/components/ui";

/**
 * Page footer for every paged table in the console.
 *
 * Offset paging, matching the backend's `{content, page, size, totalElements,
 * totalPages}` envelope. Range and total are spelled out rather than showing
 * bare arrows: on an ops screen "1–20 of 337" is the difference between
 * knowing the size of a problem and guessing at it.
 */
export default function Pagination({
  page,
  size,
  totalPages,
  totalElements,
  busy,
  noun,
  nounPlural,
  onPage,
}: {
  page: number;
  size: number;
  totalPages: number;
  totalElements: number;
  busy?: boolean;
  noun: string;
  nounPlural: string;
  onPage: (page: number) => void;
}) {
  const first = page * size + 1;
  const last = Math.min((page + 1) * size, totalElements);

  return (
    <div className="flex items-center justify-between border-t border-edge bg-surface-sunken px-3 py-2">
      <p className="text-[12px] text-ink-muted tabular">
        {first}–{last} of {totalElements} {totalElements === 1 ? noun : nounPlural}
        {busy && <span className="ml-2 text-ink-subtle">updating…</span>}
      </p>
      <div className="flex items-center gap-1.5">
        <Button size="sm" onClick={() => onPage(page - 1)} disabled={page <= 0 || busy}>
          Previous
        </Button>
        <span className="px-1 text-[12px] text-ink-muted tabular">
          Page {page + 1} of {Math.max(totalPages, 1)}
        </span>
        <Button
          size="sm"
          onClick={() => onPage(page + 1)}
          disabled={page >= totalPages - 1 || busy}
        >
          Next
        </Button>
      </div>
    </div>
  );
}
