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

// --- Executions ------------------------------------------------------------

/** What put this execution on the queue: the scheduler, or an operator. */
export type TriggerType = "SCHEDULED" | "MANUAL";

/**
 * One attempt at running a job. Mirrors `ExecutionResponse` on the Java side;
 * every timestamp is a UTC ISO-8601 string.
 */
export interface ExecutionResponse {
  id: string;
  jobId: string;
  /** Denormalised so the cross-job feed does not need a second request. */
  jobName: string;
  jobType: JobType;
  status: ExecutionStatus;
  triggerType: TriggerType;
  /** The fire time this attempt belongs to -- not when it actually started. */
  scheduledFor: string;
  startedAt: string | null;
  finishedAt: string | null;
  durationMs: number | null;
  /** 1-based. Anything above 1 is a retry of a failed attempt. */
  attempt: number;
  /** 0..100, heartbeated by the handler while RUNNING. */
  progressPct: number | null;
  /** Which instance holds (or held) the lease. */
  workerId: string | null;
  /** Handler output. Shape is per job type; DATA_SUMMARY writes buckets. */
  resultJson: Record<string, unknown> | null;
  failureType: string | null;
  failureReason: string | null;
  /** The string to grep the backend logs with. Always shown on failure. */
  correlationId: string | null;
  triggeredBy: string | null;
}

/** The statuses that mean "this row will change again on its own" (§10.3). */
export const ACTIVE_EXECUTION_STATUSES: readonly ExecutionStatus[] = ["PENDING", "RUNNING"];

export const EXECUTION_STATUS_LABELS: Record<ExecutionStatus, string> = {
  PENDING: "Pending",
  RUNNING: "Running",
  SUCCESS: "Success",
  FAILED: "Failed",
  CANCELLED: "Cancelled",
};

export const TRIGGER_TYPE_LABELS: Record<TriggerType, string> = {
  SCHEDULED: "Scheduled",
  MANUAL: "Manual",
};

/** True when the execution is still moving, so the UI must keep polling. */
export function isExecutionActive(status: ExecutionStatus): boolean {
  return status === "PENDING" || status === "RUNNING";
}

// --- Metrics ---------------------------------------------------------------

export interface MetricsSummary {
  /** Sparse: a status with no executions may be absent rather than zero. */
  byStatus: Record<string, number>;
  averageDurationMs: number;
  /** 0..1, not a percentage. Rendered as one. */
  failureRate: number;
  totalExecutions: number;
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

/**
 * A schedule the assistant proposed. Never authoritative.
 *
 * `nextRuns` is computed by the scheduler, not by the model — whatever the model
 * claimed about when it fires is discarded server-side. That is what makes the
 * operator's confirmation meaningful: they are agreeing to the engine's
 * arithmetic, not to the model's assertion.
 */
export interface ScheduleProposal {
  cronExpression: string;
  timezone: string;
  /** Plain-English reading of the cron, required by the brief. */
  interpretation: string;
  confidence: number;
  nextRuns: string[];
  aiGenerated: boolean;
  providerUsed: string;
  ambiguous: boolean;
  clarification?: string | null;
}

export interface ScheduleProposalRequest {
  request: string;
  timezone?: string;
}

/** Below this the UI asks a question rather than offering a one-click confirm. */
export const MIN_CONFIRMABLE_CONFIDENCE = 0.6;

/** A state change the assistant suggests. Nothing has been applied. */
export interface ProposedAction {
  tool: string;
  method: "POST" | "PATCH" | "PUT" | "DELETE";
  path: string;
  body: Record<string, unknown> | null;
  summary: string;
  consequence: string;
}

export interface ChatTurn {
  role: "user" | "assistant";
  content: string;
}

export interface ChatReply {
  reply: string;
  toolsUsed: string[];
  proposedAction: ProposedAction | null;
}

export interface ChatAvailability {
  available: boolean;
  reason: string;
}
