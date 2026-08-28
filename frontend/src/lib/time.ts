/**
 * Time formatting for the operations console.
 *
 * Two rules, and they are the whole file:
 *
 *  1. Every instant that crosses the API boundary is UTC ISO-8601. We never
 *     parse a "local" string and we never store a wall time.
 *  2. Every instant we *render* is rendered in an explicit IANA zone, passed
 *     to Intl.DateTimeFormat as `timeZone`. The browser's own zone is never
 *     consulted, so a console opened in Harare, London or a UTC container
 *     shows the same wall time for the same row. An operator reading "18:30"
 *     off a screen must not have to ask whose 18:30 it is.
 *
 * The default is Africa/Harare (CAT, UTC+2) because that is where this system
 * is operated from. Per-job zones still render in their own zone where the UI
 * asks for it -- every helper takes an optional override.
 */

export const DEFAULT_TIMEZONE = "Africa/Harare";

/** A value that may or may not be a usable instant. The API sends nulls. */
export type MaybeInstant = string | number | Date | null | undefined;

function toDate(value: MaybeInstant): Date | null {
  if (value === null || value === undefined || value === "") return null;
  const date = value instanceof Date ? value : new Date(value);
  return Number.isNaN(date.getTime()) ? null : date;
}

/**
 * Intl.DateTimeFormat construction is not free and these run once per table
 * cell, so formatters are memoised by their full option set.
 */
const formatterCache = new Map<string, Intl.DateTimeFormat>();

function formatter(timeZone: string, options: Intl.DateTimeFormatOptions): Intl.DateTimeFormat {
  const key = `${timeZone}|${JSON.stringify(options)}`;
  let cached = formatterCache.get(key);
  if (!cached) {
    cached = new Intl.DateTimeFormat("en-GB", { ...options, timeZone });
    formatterCache.set(key, cached);
  }
  return cached;
}

/**
 * Abbreviations we assert rather than ask the runtime for.
 *
 * Intl's "short" zone name is locale- and ICU-dependent: under en-GB, Node
 * renders Africa/Harare as "GMT+2" and only the en-ZW locale produces "CAT",
 * and a small-ICU build would give "GMT+2" for everything. Since the label is
 * the thing that makes a timestamp unambiguous, it cannot be left to the
 * runtime's locale data.
 *
 * Only zones that do not observe DST belong in this map -- a fixed
 * abbreviation for a DST zone would be wrong for half the year. Zimbabwe has
 * never observed DST, so CAT is correct year-round. Everything else falls
 * through to Intl, which gets the seasonal cases right (BST vs GMT).
 */
const FIXED_ZONE_ABBREVIATIONS: Record<string, string> = {
  "Africa/Harare": "CAT",
  "Africa/Lusaka": "CAT",
  "Africa/Maputo": "CAT",
  UTC: "UTC",
  "Etc/UTC": "UTC",
};

/**
 * The short zone name for a given instant -- "CAT" for Africa/Harare, "BST" or
 * "GMT" for Europe/London depending on the date, "GMT+2" where the runtime has
 * nothing better. Computed per instant because DST zones change abbreviation
 * across the year, and a stale label is worse than no label.
 */
export function zoneAbbreviation(
  value: MaybeInstant = new Date(),
  timeZone: string = DEFAULT_TIMEZONE,
): string {
  const fixed = FIXED_ZONE_ABBREVIATIONS[timeZone];
  if (fixed) return fixed;

  const date = toDate(value) ?? new Date();
  const part = formatter(timeZone, { timeZoneName: "short" })
    .formatToParts(date)
    .find((p) => p.type === "timeZoneName");
  return part?.value ?? timeZone;
}

/** "28 Aug 2026, 18:30" -- date and minute precision, no zone suffix. */
export function formatDateTime(value: MaybeInstant, timeZone: string = DEFAULT_TIMEZONE): string {
  const date = toDate(value);
  if (!date) return "—";
  return formatter(timeZone, {
    day: "2-digit",
    month: "short",
    year: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }).format(date);
}

/**
 * The same, with the zone abbreviation appended: "28 Aug 2026, 18:30 CAT".
 * This is the form used anywhere an operator might act on the number.
 */
export function formatAbsolute(value: MaybeInstant, timeZone: string = DEFAULT_TIMEZONE): string {
  const date = toDate(value);
  if (!date) return "—";
  return `${formatDateTime(date, timeZone)} ${zoneAbbreviation(date, timeZone)}`;
}

/** "18:30:05" -- for dense columns where the date is implied by context. */
export function formatTime(value: MaybeInstant, timeZone: string = DEFAULT_TIMEZONE): string {
  const date = toDate(value);
  if (!date) return "—";
  return formatter(timeZone, {
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: false,
  }).format(date);
}

/** Machine-readable, for a <time dateTime={...}> attribute. */
export function toIsoAttribute(value: MaybeInstant): string | undefined {
  return toDate(value)?.toISOString();
}

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

/**
 * "in 4 minutes" / "2 hours ago". Zone-independent by construction -- an
 * elapsed duration is the difference of two instants, so no zone enters into
 * it. `now` is injectable so tests are not racing the wall clock.
 */
export function formatRelative(value: MaybeInstant, now: MaybeInstant = new Date()): string {
  const date = toDate(value);
  const reference = toDate(now) ?? new Date();
  if (!date) return "—";

  const deltaMs = date.getTime() - reference.getTime();
  const absMs = Math.abs(deltaMs);

  // Below a threshold, "in 3 seconds" is noise; the row is effectively now.
  if (absMs < 5_000) return "just now";

  const rtf = new Intl.RelativeTimeFormat("en-GB", { numeric: "auto" });
  const [amount, unit]: [number, Intl.RelativeTimeFormatUnit] =
    absMs < MINUTE
      ? [Math.round(absMs / 1000), "second"]
      : absMs < HOUR
        ? [Math.round(absMs / MINUTE), "minute"]
        : absMs < DAY
          ? [Math.round(absMs / HOUR), "hour"]
          : absMs < 30 * DAY
            ? [Math.round(absMs / DAY), "day"]
            : [Math.round(absMs / (30 * DAY)), "month"];

  return rtf.format(deltaMs < 0 ? -amount : amount, unit);
}

/** "1m 04s" / "820ms" -- execution durations, which span both scales. */
export function formatDuration(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || Number.isNaN(ms)) return "—";
  if (ms < 1000) return `${Math.round(ms)}ms`;
  const totalSeconds = ms / 1000;
  if (totalSeconds < 60) return `${totalSeconds.toFixed(1)}s`;
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = Math.floor(totalSeconds % 60);
  if (minutes < 60) return `${minutes}m ${String(seconds).padStart(2, "0")}s`;
  const hours = Math.floor(minutes / 60);
  return `${hours}h ${String(minutes % 60).padStart(2, "0")}m`;
}
