import type { JobResponse } from "@/lib/api/types";

/**
 * Human-readable schedule descriptions.
 *
 * A cron expression is precise and unreadable; a sentence is readable and
 * imprecise. The table shows both -- the sentence for scanning, the raw
 * expression underneath it for the operator who needs to be sure. Nothing here
 * ever replaces the real expression.
 *
 * The dialect is Spring's six-field cron (seconds first), which is what the
 * backend's CronScheduleCalculator parses.
 */

const DAY_NAMES: Record<string, string> = {
  "0": "Sun", "1": "Mon", "2": "Tue", "3": "Wed", "4": "Thu", "5": "Fri", "6": "Sat", "7": "Sun",
  SUN: "Sun", MON: "Mon", TUE: "Tue", WED: "Wed", THU: "Thu", FRI: "Fri", SAT: "Sat",
};

function describeDayOfWeek(field: string): string {
  const upper = field.toUpperCase();
  if (upper === "*" || upper === "?") return "every day";
  if (upper === "MON-FRI" || upper === "1-5") return "every weekday";
  if (upper === "SAT,SUN" || upper === "6,0" || upper === "0,6") return "at weekends";

  const range = upper.match(/^([A-Z0-9]+)-([A-Z0-9]+)$/);
  if (range?.[1] && range[2]) {
    const from = DAY_NAMES[range[1]];
    const to = DAY_NAMES[range[2]];
    if (from && to) return `${from} to ${to}`;
  }

  const names = upper.split(",").map((part) => DAY_NAMES[part]);
  if (names.length > 0 && names.every(Boolean)) return `on ${names.join(", ")}`;

  return `on ${field}`;
}

function pad(value: string): string {
  return value.padStart(2, "0");
}

/**
 * Best-effort English for the common expressions the demo and the AI assistant
 * produce. Anything it cannot confidently describe falls back to "Custom
 * schedule" -- a wrong sentence would be worse than none.
 */
export function describeCron(cron: string): string {
  const fields = cron.trim().split(/\s+/);
  if (fields.length !== 6) return "Custom schedule";

  const [second, minute, hour, dayOfMonth, month, dayOfWeek] = fields as [
    string, string, string, string, string, string,
  ];

  // Interval forms: */N in the seconds or minutes field.
  const everyNSeconds = second.match(/^\*\/(\d+)$/);
  if (everyNSeconds?.[1] && minute === "*" && hour === "*") {
    return `Every ${everyNSeconds[1]} seconds`;
  }

  const everyNMinutes = minute.match(/^\*\/(\d+)$/);
  if (everyNMinutes?.[1] && second === "0" && hour === "*") {
    const n = Number(everyNMinutes[1]);
    return n === 1 ? "Every minute" : `Every ${n} minutes`;
  }

  const everyNHours = hour.match(/^\*\/(\d+)$/);
  if (everyNHours?.[1] && second === "0" && /^\d+$/.test(minute)) {
    const n = Number(everyNHours[1]);
    return `Every ${n === 1 ? "hour" : `${n} hours`} at :${pad(minute)}`;
  }

  if (second === "0" && minute === "*" && hour === "*") return "Every minute";

  // Fixed time-of-day forms, the overwhelmingly common case.
  if (/^\d+$/.test(hour) && /^\d+$/.test(minute) && second === "0") {
    const at = `${pad(hour)}:${pad(minute)}`;

    if (dayOfMonth === "*" && month === "*") {
      const days = describeDayOfWeek(dayOfWeek);
      return days === "every day" ? `Daily at ${at}` : `At ${at}, ${days}`;
    }
    if (/^\d+$/.test(dayOfMonth) && month === "*") {
      return `Monthly on day ${dayOfMonth} at ${at}`;
    }
  }

  return "Custom schedule";
}

/** The schedule sentence for a whole job, one-off or recurring. */
export function describeSchedule(job: JobResponse): string {
  if (job.scheduleType === "ONE_OFF") return "Runs once";
  return job.cronExpression ? describeCron(job.cronExpression) : "Custom schedule";
}
