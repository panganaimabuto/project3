/**
 * Hand-maintained mirrors of the backend DTOs.
 *
 * These correspond 1:1 with `JobDtos`, `AuthDtos`, `PageResponse` and the
 * problem+json shape produced by `GlobalExceptionHandler`. Every `Instant` on
 * the Java side is a UTC ISO-8601 string here -- see `lib/time.ts` for how they
 * are rendered.
 */

// --- Enumerations (mirror the Java enums exactly) --------------------------

/**
 * The closed set of runnable things. Deliberately an enum on both sides: the
 * scheduler never executes a command string.
 */
export type JobType = "DELAYED_TASK" | "DATA_SUMMARY";

export type ScheduleType = "ONE_OFF" | "RECURRING";

/** What to do about fire times missed while the scheduler was down. */
export type MisfirePolicy = "RUN_ONCE" | "SKIP";

export type Role = "ADMIN" | "VIEWER";

export type ExecutionStatus = "PENDING" | "RUNNING" | "SUCCESS" | "FAILED" | "CANCELLED";

export const JOB_TYPES: readonly JobType[] = ["DELAYED_TASK", "DATA_SUMMARY"];
export const EXECUTION_STATUSES: readonly ExecutionStatus[] = [
  "PENDING",
  "RUNNING",
  "SUCCESS",
  "FAILED",
  "CANCELLED",
];

/** Human labels. The wire format stays SCREAMING_CASE; the UI does not. */
export const JOB_TYPE_LABELS: Record<JobType, string> = {
  DELAYED_TASK: "Delayed task",
  DATA_SUMMARY: "Data summary",
};

// --- Jobs ------------------------------------------------------------------

export interface JobResponse {
  id: string;
  name: string;
  description: string | null;
  jobType: JobType;
  /** Typed per job type on the server; opaque here until a form narrows it. */
  payload: Record<string, unknown>;
  scheduleType: ScheduleType;
  /** Six-field Spring cron. Null for ONE_OFF. */
  cronExpression: string | null;
  /** Null for RECURRING. */
  runAt: string | null;
  /** IANA zone id the cron fields are interpreted in. */
  timezone: string;
  enabled: boolean;
  nextRunAt: string | null;
  maxAttempts: number;
  backoffBaseSeconds: number;
  maxConcurrent: number;
  misfirePolicy: MisfirePolicy;
  /** Optimistic-lock token. Send it back on update or get a 409. */
  version: number;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
  /** Server-computed fire times. Never supplied by a client or a model. */
  upcomingRuns: string[];
}

export interface CreateJobRequest {
  name: string;
  description?: string | null;
  jobType: JobType;
  payload: Record<string, unknown>;
  scheduleType: ScheduleType;
  cronExpression?: string | null;
  runAt?: string | null;
  timezone: string;
  enabled?: boolean;
  maxAttempts?: number;
  backoffBaseSeconds?: number;
  maxConcurrent?: number;
  misfirePolicy?: MisfirePolicy;
}

export interface UpdateJobRequest extends Omit<CreateJobRequest, "jobType" | "enabled"> {
  version: number;
}

export interface SchedulePreviewResponse {
  cronExpression: string;
  timezone: string;
  upcomingRuns: string[];
}

// --- Auth ------------------------------------------------------------------

export interface LoginRequest {
  username: string;
  password: string;
}

/**
 * What the backend returns. The `token` never reaches the browser: the BFF
 * route handler strips it into an httpOnly cookie (see §10.2).
 */
export interface LoginResponse {
  token: string;
  tokenType: string;
  expiresInSeconds: number;
  username: string;
  role: Role;
}

/** What our own /api/auth/login hands back to the browser. */
export interface SessionUser {
  username: string;
  role: Role;
}

// --- Envelopes -------------------------------------------------------------

export interface PageResponse<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/** One invalid field, from the validation branch of the error advice. */
export interface ProblemFieldError {
  field: string;
  message: string;
}

/** RFC 9457 problem+json, plus the correlation id this API always attaches. */
export interface ProblemDetail {
  type: string;
  title: string;
  status: number;
  detail: string;
  instance: string;
  correlationId: string | null;
  errors?: ProblemFieldError[];
}
