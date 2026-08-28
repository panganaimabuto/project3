import { describe, expect, it } from "vitest";
import {
  DEFAULT_TIMEZONE,
  formatAbsolute,
  formatDateTime,
  formatDuration,
  formatRelative,
  formatTime,
  zoneAbbreviation,
} from "@/lib/time";

/**
 * The timezone contract, asserted rather than assumed.
 *
 * Africa/Harare is UTC+2 all year -- Zimbabwe has never observed DST -- which
 * makes it an unusually clean fixture: every assertion below is the UTC instant
 * plus exactly two hours, with no seasonal branch.
 *
 * The important property under test is that these helpers never consult the
 * runtime's own timezone. Vitest here runs under whatever TZ the developer's
 * machine or CI container has, so a helper that leaked to local time would fail
 * these on some machines and pass on others. Pinning the zone explicitly at the
 * Intl.DateTimeFormat call is what makes them deterministic everywhere.
 */
describe("time formatting in Africa/Harare", () => {
  it("defaults to the operator's zone", () => {
    expect(DEFAULT_TIMEZONE).toBe("Africa/Harare");
  });

  it("renders a UTC instant as CAT wall time (UTC+2)", () => {
    // 16:30 UTC is 18:30 in Harare.
    expect(formatDateTime("2026-08-28T16:30:00Z")).toBe("28 Aug 2026, 18:30");
  });

  it("rolls the date forward when +2 crosses midnight", () => {
    // 23:15 UTC on the 28th is 01:15 on the 29th locally. Getting this wrong
    // shows an operator the previous day's date on a late-night run.
    expect(formatDateTime("2026-08-28T23:15:00Z")).toBe("29 Aug 2026, 01:15");
  });

  it("labels absolute times with the zone abbreviation", () => {
    const formatted = formatAbsolute("2026-08-28T16:30:00Z");
    expect(formatted).toContain("28 Aug 2026, 18:30");
    // The label removes the ambiguity: an unlabelled 18:30 is unactionable.
    expect(formatted).toContain(zoneAbbreviation("2026-08-28T16:30:00Z"));
    expect(formatted).toBe("28 Aug 2026, 18:30 CAT");
  });

  it("reports CAT as the zone abbreviation", () => {
    // Pinned rather than read from ICU locale data, which renders this zone as
    // "GMT+2" under most locales. See FIXED_ZONE_ABBREVIATIONS.
    expect(zoneAbbreviation("2026-08-28T16:30:00Z")).toBe("CAT");
    // Zimbabwe has no DST, so the label must not drift across the year.
    expect(zoneAbbreviation("2026-01-15T10:00:00Z")).toBe("CAT");
  });

  it("still defers to the runtime for zones that do observe DST", () => {
    // The pinned map must not swallow the seasonal cases it does not cover.
    expect(zoneAbbreviation("2026-07-15T10:00:00Z", "Europe/London")).toBe("BST");
    expect(zoneAbbreviation("2026-01-15T10:00:00Z", "Europe/London")).toBe("GMT");
  });

  it("stays at UTC+2 across the northern DST boundary", () => {
    // January and July both land on +2. A helper that fell through to a
    // DST-observing local zone would differ between these two.
    expect(formatTime("2026-01-15T10:00:00Z")).toBe("12:00:00");
    expect(formatTime("2026-07-15T10:00:00Z")).toBe("12:00:00");
  });

  it("honours an explicit per-job zone over the default", () => {
    // A job whose cron is read in Europe/London must display in that zone
    // where the UI asks for it. BST in July is UTC+1.
    expect(formatDateTime("2026-07-15T10:00:00Z", "Europe/London")).toBe("15 Jul 2026, 11:00");
    expect(formatDateTime("2026-07-15T10:00:00Z", "UTC")).toBe("15 Jul 2026, 10:00");
  });

  it("renders empty values as a dash rather than 'Invalid Date'", () => {
    expect(formatDateTime(null)).toBe("—");
    expect(formatAbsolute(undefined)).toBe("—");
    expect(formatDateTime("not-a-date")).toBe("—");
  });
});

describe("formatRelative", () => {
  const now = "2026-08-28T16:30:00Z";

  it("describes a future instant", () => {
    expect(formatRelative("2026-08-28T16:34:00Z", now)).toBe("in 4 minutes");
  });

  it("describes a past instant", () => {
    expect(formatRelative("2026-08-28T14:30:00Z", now)).toBe("2 hours ago");
  });

  it("describes days in both directions", () => {
    expect(formatRelative("2026-08-31T16:30:00Z", now)).toBe("in 3 days");
    expect(formatRelative("2026-08-27T16:30:00Z", now)).toBe("yesterday");
  });

  it("collapses sub-five-second differences to 'just now'", () => {
    expect(formatRelative("2026-08-28T16:30:02Z", now)).toBe("just now");
  });

  it("is independent of the display zone", () => {
    // An elapsed duration is a difference of instants; no zone enters into it.
    expect(formatRelative("2026-08-28T16:34:00Z", now)).toBe(
      formatRelative("2026-08-28T18:34:00+02:00", now),
    );
  });
});

describe("formatDuration", () => {
  it("switches units at sensible boundaries", () => {
    expect(formatDuration(820)).toBe("820ms");
    expect(formatDuration(4500)).toBe("4.5s");
    expect(formatDuration(64_000)).toBe("1m 04s");
    expect(formatDuration(3_723_000)).toBe("1h 02m");
  });

  it("renders a missing duration as a dash", () => {
    expect(formatDuration(null)).toBe("—");
  });
});
