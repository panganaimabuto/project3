import { DEFAULT_TIMEZONE } from "@/lib/time";

/**
 * The zone picker's options.
 *
 * A curated list rather than `Intl.supportedValuesOf("timeZone")`: that returns
 * ~450 entries, most of them meaningless to this operator, and the picker is a
 * place where scrolling past 400 wrong answers to find the right one is a real
 * cost. The backend accepts any IANA id -- this list constrains the UI, not the
 * API, and CAT leads because that is where the system is operated from.
 */
export const TIMEZONE_OPTIONS: readonly string[] = [
  DEFAULT_TIMEZONE,
  "Africa/Johannesburg",
  "Africa/Lusaka",
  "Africa/Nairobi",
  "Africa/Lagos",
  "Africa/Cairo",
  "UTC",
  "Europe/London",
  "Europe/Berlin",
  "America/New_York",
  "America/Chicago",
  "America/Los_Angeles",
  "Asia/Dubai",
  "Asia/Kolkata",
  "Asia/Singapore",
  "Australia/Sydney",
];

/**
 * Options plus the job's own zone when it is not in the list -- otherwise
 * editing a job created with an exotic zone would silently rewrite it to the
 * first option, which is exactly the kind of quiet data loss this console must
 * not do.
 */
export function timezoneOptionsIncluding(timezone: string | null | undefined): string[] {
  if (!timezone || TIMEZONE_OPTIONS.includes(timezone)) return [...TIMEZONE_OPTIONS];
  return [timezone, ...TIMEZONE_OPTIONS];
}
