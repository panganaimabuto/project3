"use client";

import { useCallback, useMemo, useState } from "react";
import { useRouter } from "next/navigation";
import Link from "next/link";
import {
  useForm,
  type FieldErrors,
  type Resolver,
  type UseFormRegister,
} from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { api, ApiError } from "@/lib/api/client";
import type {
  CreateJobRequest,
  JobResponse,
  SchedulePreviewResponse,
  UpdateJobRequest,
} from "@/lib/api/types";
import { JOB_TYPES, JOB_TYPE_LABELS } from "@/lib/api/types";
import { queryKeys } from "@/lib/api/queries";
import { useDebouncedValue } from "@/lib/hooks/useAdaptivePolling";
import { timezoneOptionsIncluding } from "@/lib/timezones";
import ScheduleAssistant from "./ScheduleAssistant";
import {
  DEFAULT_TIMEZONE,
  formatAbsolute,
  formatRelative,
  instantToWallTime,
  toDateInputValue,
  wallTimeToInstant,
  zoneAbbreviation,
} from "@/lib/time";
import { useToast } from "@/components/Toast";
import {
  Button,
  Card,
  Field,
  Mono,
  SectionHeading,
  Skeleton,
  controlClassName,
} from "@/components/ui";

/**
 * Create and edit, one component.
 *
 * The two differ in exactly three ways -- edit cannot change the job type
 * (the payload shape is bound to it and the backend's update DTO has no such
 * field), edit carries the optimistic-lock `version`, and edit has to handle
 * the 409 that version exists to produce. Everything else is identical, and
 * two copies of a form this size would drift within a week.
 *
 * Validation mirrors the backend's Jakarta constraints so the obvious mistakes
 * cost no round trip. It is never the enforcement point: the server revalidates
 * every field, and the cron preview below is *entirely* server-computed. This
 * console does not own a cron parser, on purpose -- two parsers means two
 * answers, and the operator would have no way to know which one the scheduler
 * will actually use.
 */

// --- Schema ----------------------------------------------------------------

/**
 * Numbers travel as strings through the form: an empty number input yields NaN
 * with `valueAsNumber`, and "expected number, received nan" is not a message
 * anybody should read. Strings let each rule carry the backend's own wording.
 */
function integerIn(min: number, max: number, label: string) {
  return z
    .string()
    .trim()
    .refine((value) => value !== "", `${label} is required`)
    .refine((value) => value === "" || /^\d+$/.test(value), `${label} must be a whole number`)
    .refine(
      (value) => value === "" || !/^\d+$/.test(value) || Number(value) >= min,
      `${label} must be at least ${min}`,
    )
    .refine(
      (value) => value === "" || !/^\d+$/.test(value) || Number(value) <= max,
      `${label} must be at most ${max}`,
    );
}

const jobFormSchema = z
  .object({
    // Mirrors @NotBlank @Size(max=120) @Pattern on CreateJobRequest.name.
    name: z
      .string()
      .trim()
      .min(1, "Name is required")
      .max(120, "Name must be 120 characters or fewer")
      .regex(
        /^[\w .:/-]+$/,
        "May contain letters, digits, spaces and the characters . : / _ -",
      ),
    description: z.string().max(1000, "Description must be 1000 characters or fewer"),
    jobType: z.enum(["DELAYED_TASK", "DATA_SUMMARY"]),
    scheduleType: z.enum(["ONE_OFF", "RECURRING"]),
    cronExpression: z.string(),
    runAt: z.string(),
    timezone: z.string().min(1, "A timezone is required"),
    enabled: z.boolean(),
    maxAttempts: integerIn(1, 10, "Max attempts"),
    backoffBaseSeconds: integerIn(1, 3600, "Backoff base"),
    maxConcurrent: integerIn(1, 20, "Max concurrent"),
    misfirePolicy: z.enum(["RUN_ONCE", "SKIP"]),
    delayedTask: z.object({
      durationSeconds: z.string(),
      steps: z.string(),
      failAtStep: z.string(),
    }),
    dataSummary: z.object({
      from: z.string(),
      to: z.string(),
      groupBy: z.enum(["day", "status", "region"]),
    }),
  })
  /**
   * The conditional half. Which fields are required depends on two selects, so
   * it cannot live in the field schemas -- and a discriminated union would
   * change every field path as the user switches type, which react-hook-form
   * would then have to re-register.
   */
  .superRefine((values, ctx) => {
    if (values.scheduleType === "RECURRING") {
      const cron = values.cronExpression.trim();
      if (cron === "") {
        ctx.addIssue({
          code: "custom",
          path: ["cronExpression"],
          message: "A cron expression is required for a recurring job",
        });
      } else if (cron.split(/\s+/).length !== 6) {
        // Field count only. Whether the expression is *valid* is the server's
        // call, and the preview below reports its answer verbatim.
        ctx.addIssue({
          code: "custom",
          path: ["cronExpression"],
          message: "Spring cron has six fields: second minute hour day-of-month month day-of-week",
        });
      }
    } else if (values.runAt.trim() === "") {
      ctx.addIssue({
        code: "custom",
        path: ["runAt"],
        message: "A one-off job needs a date and time to run at",
      });
    } else if (wallTimeToInstant(values.runAt, values.timezone) === null) {
      ctx.addIssue({ code: "custom", path: ["runAt"], message: "Not a valid date and time" });
    }

    if (values.jobType === "DELAYED_TASK") {
      const { durationSeconds, steps, failAtStep } = values.delayedTask;
      checkInteger(ctx, ["delayedTask", "durationSeconds"], durationSeconds, 1, 300, "Duration");
      checkInteger(ctx, ["delayedTask", "steps"], steps, 1, 100, "Steps");
      if (failAtStep.trim() !== "") {
        checkInteger(ctx, ["delayedTask", "failAtStep"], failAtStep, 1, 100, "Fail at step");
        // The backend rejects this pairing too; catching it here saves the
        // operator a round trip to learn something we already know.
        if (/^\d+$/.test(failAtStep) && /^\d+$/.test(steps) && Number(failAtStep) > Number(steps)) {
          ctx.addIssue({
            code: "custom",
            path: ["delayedTask", "failAtStep"],
            message: "Fail at step must not exceed the number of steps",
          });
        }
      }
    } else {
      const { from, to } = values.dataSummary;
      if (from.trim() === "") {
        ctx.addIssue({ code: "custom", path: ["dataSummary", "from"], message: "A start date is required" });
      }
      if (to.trim() === "") {
        ctx.addIssue({ code: "custom", path: ["dataSummary", "to"], message: "An end date is required" });
      }
      if (from && to && from > to) {
        ctx.addIssue({
          code: "custom",
          path: ["dataSummary", "from"],
          message: "The start date must not be after the end date",
        });
      }
    }
  });

function checkInteger(
  ctx: z.RefinementCtx,
  path: (string | number)[],
  value: string,
  min: number,
  max: number,
  label: string,
): void {
  const trimmed = value.trim();
  if (trimmed === "") {
    ctx.addIssue({ code: "custom", path, message: `${label} is required` });
    return;
  }
  if (!/^\d+$/.test(trimmed)) {
    ctx.addIssue({ code: "custom", path, message: `${label} must be a whole number` });
    return;
  }
  const parsed = Number(trimmed);
  if (parsed < min || parsed > max) {
    ctx.addIssue({ code: "custom", path, message: `${label} must be between ${min} and ${max}` });
  }
}

export type JobFormValues = z.infer<typeof jobFormSchema>;

// --- Defaults --------------------------------------------------------------

function todayIn(timezone: string): string {
  return toDateInputValue(new Date(), timezone);
}

/**
 * @param seed a cron and timezone proposed by the assistant and accepted by the
 *   operator. It only pre-fills the fields -- the job is still created by an
 *   explicit submit, which the server revalidates.
 */
function emptyValues(seed?: { cron?: string; timezone?: string }): JobFormValues {
  const today = todayIn(seed?.timezone ?? DEFAULT_TIMEZONE);
  return {
    name: "",
    description: "",
    jobType: "DELAYED_TASK",
    scheduleType: "RECURRING",
    // A sane, visibly-frequent default: the demo wants to see progress.
    cronExpression: seed?.cron ?? "0 */2 * * * *",
    runAt: "",
    timezone: seed?.timezone ?? DEFAULT_TIMEZONE,
    enabled: true,
    maxAttempts: "3",
    backoffBaseSeconds: "30",
    maxConcurrent: "1",
    misfirePolicy: "RUN_ONCE",
    delayedTask: { durationSeconds: "30", steps: "10", failAtStep: "" },
    dataSummary: { from: today, to: today, groupBy: "day" },
  };
}

/** Seeds the edit form from the job as the server currently has it. */
function valuesFromJob(job: JobResponse): JobFormValues {
  const base = emptyValues();
  const payload = job.payload ?? {};
  const text = (key: string): string => {
    const value = payload[key];
    return value === null || value === undefined ? "" : String(value);
  };

  return {
    ...base,
    name: job.name,
    description: job.description ?? "",
    jobType: job.jobType,
    scheduleType: job.scheduleType,
    cronExpression: job.cronExpression ?? "",
    // The stored instant, shown back as the wall time in the job's own zone --
    // which is the time the operator originally typed.
    runAt: job.runAt ? instantToWallTime(job.runAt, job.timezone) : "",
    timezone: job.timezone,
    enabled: job.enabled,
    maxAttempts: String(job.maxAttempts),
    backoffBaseSeconds: String(job.backoffBaseSeconds),
    maxConcurrent: String(job.maxConcurrent),
    misfirePolicy: job.misfirePolicy,
    delayedTask:
      job.jobType === "DELAYED_TASK"
        ? {
            durationSeconds: text("durationSeconds") || base.delayedTask.durationSeconds,
            steps: text("steps") || base.delayedTask.steps,
            failAtStep: text("failAtStep"),
          }
        : base.delayedTask,
    dataSummary:
      job.jobType === "DATA_SUMMARY"
        ? {
            from: text("from") || base.dataSummary.from,
            to: text("to") || base.dataSummary.to,
            groupBy: (["day", "status", "region"] as const).includes(
              text("groupBy") as "day" | "status" | "region",
            )
              ? (text("groupBy") as "day" | "status" | "region")
              : "day",
          }
        : base.dataSummary,
  };
}

function buildPayload(values: JobFormValues): Record<string, unknown> {
  if (values.jobType === "DELAYED_TASK") {
    const failAtStep = values.delayedTask.failAtStep.trim();
    return {
      durationSeconds: Number(values.delayedTask.durationSeconds),
      steps: Number(values.delayedTask.steps),
      // Omitted rather than sent as null: absent means "do not fail".
      ...(failAtStep === "" ? {} : { failAtStep: Number(failAtStep) }),
    };
  }
  return {
    from: values.dataSummary.from,
    to: values.dataSummary.to,
    groupBy: values.dataSummary.groupBy,
  };
}

function buildSchedule(values: JobFormValues) {
  const recurring = values.scheduleType === "RECURRING";
  return {
    scheduleType: values.scheduleType,
    cronExpression: recurring ? values.cronExpression.trim() : null,
    // The wall time the operator typed, read in the job's own zone, sent as an
    // instant. The wire format is UTC in both directions.
    runAt: recurring ? null : wallTimeToInstant(values.runAt, values.timezone),
  };
}

/** Form paths the backend's field errors can be mapped onto directly. */
const MAPPABLE_FIELDS = new Set([
  "name",
  "description",
  "cronExpression",
  "runAt",
  "timezone",
  "maxAttempts",
  "backoffBaseSeconds",
  "maxConcurrent",
  "misfirePolicy",
]);

// --- Component -------------------------------------------------------------

export default function JobForm({
  job,
  onReloaded,
  seed,
}: {
  /** Present for edit, absent for create. */
  job?: JobResponse;
  /** Lets the page refetch the job when the operator resolves a conflict. */
  onReloaded?: (job: JobResponse) => void;
  /** A schedule handed over by the assistant. Pre-fills only; never saves. */
  seed?: { cron?: string; timezone?: string; fromAssistant?: boolean };
}) {
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const isEdit = job !== undefined;

  /**
   * The optimistic-lock token, held outside the form. It is not something the
   * operator edits -- it is the version of the row they were looking at when
   * they started typing, and resolving a conflict is the only thing that
   * changes it.
   */
  const [version, setVersion] = useState<number>(job?.version ?? 0);
  const [conflict, setConflict] = useState<ApiError | null>(null);
  const [formError, setFormError] = useState<ApiError | null>(null);

  const {
    register,
    handleSubmit,
    watch,
    reset,
    setValue,
    setError,
    formState: { errors, isSubmitting },
  } = useForm<JobFormValues>({
    resolver: zodResolver(jobFormSchema) as Resolver<JobFormValues>,
    defaultValues: job ? valuesFromJob(job) : emptyValues(seed),
    mode: "onSubmit",
  });

  const jobType = watch("jobType");
  const scheduleType = watch("scheduleType");
  const timezone = watch("timezone");
  const cronExpression = watch("cronExpression");
  const runAt = watch("runAt");

  const timezoneOptions = useMemo(() => timezoneOptionsIncluding(job?.timezone), [job?.timezone]);

  /** Maps a problem+json field error onto the form, or onto the banner. */
  const applyFieldErrors = useCallback(
    (apiError: ApiError): boolean => {
      let mapped = false;
      for (const [field, message] of Object.entries(apiError.fieldErrorMap())) {
        if (MAPPABLE_FIELDS.has(field)) {
          setError(field as keyof JobFormValues, { type: "server", message });
          mapped = true;
        }
      }
      return mapped;
    },
    [setError],
  );

  const save = useMutation({
    mutationFn: async (values: JobFormValues): Promise<JobResponse> => {
      const common = {
        name: values.name.trim(),
        description: values.description.trim() === "" ? null : values.description.trim(),
        payload: buildPayload(values),
        ...buildSchedule(values),
        timezone: values.timezone,
        maxAttempts: Number(values.maxAttempts),
        backoffBaseSeconds: Number(values.backoffBaseSeconds),
        maxConcurrent: Number(values.maxConcurrent),
        misfirePolicy: values.misfirePolicy,
      };

      if (isEdit && job) {
        const body: UpdateJobRequest = { ...common, version };
        return api.put<JobResponse>(`/api/v1/jobs/${job.id}`, body);
      }

      const body: CreateJobRequest = {
        ...common,
        jobType: values.jobType,
        enabled: values.enabled,
      };
      return api.post<JobResponse>("/api/v1/jobs", body);
    },

    onSuccess: (saved) => {
      setVersion(saved.version);
      setConflict(null);
      setFormError(null);
      queryClient.setQueryData(queryKeys.job(saved.id), saved);
      void queryClient.invalidateQueries({ queryKey: ["jobs"] });
      toast.push({
        tone: "ok",
        title: isEdit ? "Job saved" : "Job created",
        description: saved.nextRunAt
          ? `Next run ${formatRelative(saved.nextRunAt)} — ${formatAbsolute(saved.nextRunAt)}.`
          : "The job is saved but has no scheduled run.",
      });
      router.push(`/jobs/${saved.id}`);
    },

    onError: (error) => {
      const apiError =
        error instanceof ApiError ? error : new ApiError(0, null, "Could not reach the API.");

      // The whole reason `version` is on the wire (§7.2). Never a silent
      // last-write-wins, and never a bare "409" the operator cannot act on.
      if (apiError.isConflict) {
        setConflict(apiError);
        setFormError(null);
        return;
      }

      const mapped = applyFieldErrors(apiError);
      setFormError(mapped ? null : apiError);
    },
  });

  /** Discard local edits and start again from what the server currently holds. */
  const reload = useMutation({
    mutationFn: () => api.get<JobResponse>(`/api/v1/jobs/${job?.id}`),
    onSuccess: (latest) => {
      reset(valuesFromJob(latest));
      setVersion(latest.version);
      setConflict(null);
      queryClient.setQueryData(queryKeys.job(latest.id), latest);
      onReloaded?.(latest);
      toast.push({
        tone: "info",
        title: "Reloaded",
        description: "The form now shows the current stored version.",
      });
    },
    onError: (error) => {
      const apiError =
        error instanceof ApiError ? error : new ApiError(0, null, "Could not reload the job.");
      toast.push({
        tone: "danger",
        title: "Could not reload",
        description: apiError.detail,
        correlationId: apiError.correlationId,
      });
    },
  });

  /** Keep what is on screen, but take the current version so the save lands. */
  const takeOver = useMutation({
    mutationFn: () => api.get<JobResponse>(`/api/v1/jobs/${job?.id}`),
    onSuccess: (latest) => {
      setVersion(latest.version);
      setConflict(null);
      toast.push({
        tone: "info",
        title: "Version updated",
        description: "Saving now will overwrite the other operator's change.",
      });
    },
  });

  return (
    <form
      onSubmit={handleSubmit((values) => save.mutate(values))}
      noValidate
      className="space-y-4"
    >
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-[17px] font-semibold tracking-tight">
            {isEdit ? `Edit ${job.name}` : "New job"}
          </h1>
          <p className="mt-0.5 text-[12px] text-ink-muted">
            {isEdit
              ? "Changes take effect on the next materialisation tick. In-flight executions are unaffected."
              : "Define what runs, when it runs, and how it behaves when it fails."}
          </p>
        </div>
        <div className="flex items-center gap-2">
          <Link
            href={isEdit ? `/jobs/${job.id}` : "/jobs"}
            className="inline-flex h-8 items-center rounded px-3 text-[13px] text-ink-muted hover:bg-surface-hover hover:text-ink"
          >
            Cancel
          </Link>
          <Button type="submit" variant="primary" disabled={isSubmitting || save.isPending}>
            {save.isPending ? "Saving…" : isEdit ? "Save changes" : "Create job"}
          </Button>
        </div>
      </div>

      {conflict && (
        <ConflictBanner
          conflict={conflict}
          onReload={() => reload.mutate()}
          reloading={reload.isPending}
          onTakeOver={() => takeOver.mutate()}
          takingOver={takeOver.isPending}
        />
      )}

      {formError && (
        <Card className="border-danger/30 bg-danger-soft">
          <div role="alert" className="px-4 py-3">
            <p className="text-[13px] font-medium text-danger">{formError.title}</p>
            <p className="mt-0.5 text-[12px] text-ink">{formError.detail}</p>
            {formError.correlationId && (
              <p className="mt-1.5 text-[11px] text-ink-muted">
                Correlation id: <Mono>{formError.correlationId}</Mono>
              </p>
            )}
          </div>
        </Card>
      )}

      <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_360px]">
        <div className="space-y-4">
          {/* --- Identity ------------------------------------------------- */}
          <Card>
            <SectionHeading title="Definition" />
            <div className="space-y-3 p-4">
              <Field label="Name" htmlFor="name" required error={errors.name?.message}>
                <input
                  id="name"
                  {...register("name")}
                  className={controlClassName}
                  aria-invalid={errors.name ? true : undefined}
                  placeholder="Nightly reconciliation"
                />
              </Field>

              <Field
                label="Description"
                htmlFor="description"
                error={errors.description?.message}
                hint="Shown in the jobs list. What does an operator need to know at 3am?"
              >
                <textarea
                  id="description"
                  rows={2}
                  {...register("description")}
                  className={`${controlClassName} h-auto py-1.5`}
                />
              </Field>

              <Field
                label="Job type"
                htmlFor="jobType"
                required
                error={errors.jobType?.message}
                hint={
                  isEdit
                    ? "The type is fixed after creation: the payload shape is bound to it."
                    : "Determines the payload below and which handler runs."
                }
              >
                <select
                  id="jobType"
                  {...register("jobType")}
                  disabled={isEdit}
                  className={controlClassName}
                >
                  {JOB_TYPES.map((type) => (
                    <option key={type} value={type}>
                      {JOB_TYPE_LABELS[type]}
                    </option>
                  ))}
                </select>
              </Field>
            </div>
          </Card>

          {/* --- Payload: swapped by job type ----------------------------- */}
          <Card>
            <SectionHeading
              title="Payload"
              description={`Validated against the ${JOB_TYPE_LABELS[jobType]} record on the server before anything is persisted.`}
            />
            <div className="p-4">
              {jobType === "DELAYED_TASK" ? (
                <DelayedTaskFields register={register} errors={errors} />
              ) : (
                <DataSummaryFields register={register} errors={errors} />
              )}
            </div>
          </Card>

          {/* --- Failure behaviour ---------------------------------------- */}
          <Card>
            <SectionHeading
              title="Retries and concurrency"
              description="What happens when an attempt fails, and how many may run at once."
            />
            <div className="grid gap-3 p-4 sm:grid-cols-2">
              <Field
                label="Max attempts"
                htmlFor="maxAttempts"
                required
                error={errors.maxAttempts?.message}
                hint="1–10. Includes the first attempt."
              >
                <input id="maxAttempts" inputMode="numeric" {...register("maxAttempts")} className={controlClassName} />
              </Field>

              <Field
                label="Backoff base (seconds)"
                htmlFor="backoffBaseSeconds"
                required
                error={errors.backoffBaseSeconds?.message}
                hint="1–3600. Exponential with jitter from this base."
              >
                <input
                  id="backoffBaseSeconds"
                  inputMode="numeric"
                  {...register("backoffBaseSeconds")}
                  className={controlClassName}
                />
              </Field>

              <Field
                label="Max concurrent"
                htmlFor="maxConcurrent"
                required
                error={errors.maxConcurrent?.message}
                hint="1–20 executions of this job at the same time."
              >
                <input
                  id="maxConcurrent"
                  inputMode="numeric"
                  {...register("maxConcurrent")}
                  className={controlClassName}
                />
              </Field>

              <Field
                label="Misfire policy"
                htmlFor="misfirePolicy"
                error={errors.misfirePolicy?.message}
                hint="What to do with fire times missed while the scheduler was down."
              >
                <select id="misfirePolicy" {...register("misfirePolicy")} className={controlClassName}>
                  <option value="RUN_ONCE">Run once, then resume</option>
                  <option value="SKIP">Skip the missed runs</option>
                </select>
              </Field>
            </div>
          </Card>
        </div>

        {/* --- Schedule, with the server-computed preview ------------------ */}
        <div className="space-y-4">
          <Card>
            <SectionHeading title="Schedule" />
            <div className="space-y-3 p-4">
              <Field label="Schedule type" htmlFor="scheduleType" required>
                <select id="scheduleType" {...register("scheduleType")} className={controlClassName}>
                  <option value="RECURRING">Recurring (cron)</option>
                  <option value="ONE_OFF">One-off (single run)</option>
                </select>
              </Field>

              <Field
                label="Timezone"
                htmlFor="timezone"
                required
                error={errors.timezone?.message}
                hint={
                  scheduleType === "RECURRING"
                    ? "The zone the cron fields are read in — not the console's display zone."
                    : "The zone the date and time below are read in."
                }
              >
                <select id="timezone" {...register("timezone")} className={controlClassName}>
                  {timezoneOptions.map((zone) => (
                    <option key={zone} value={zone}>
                      {zone}
                      {zone === DEFAULT_TIMEZONE ? " (default)" : ""}
                    </option>
                  ))}
                </select>
              </Field>

              {seed?.fromAssistant && !isEdit ? (
                <p
                  className="mb-3 rounded-md border border-accent/40 bg-accent/10 px-2.5 py-2 text-[13px]"
                  data-testid="assistant-seed-notice"
                >
                  This schedule came from the assistant. Review it and fill in the rest —
                  nothing is saved until you create the job.
                </p>
              ) : null}

              {scheduleType === "RECURRING" ? (
                <div className="mb-3">
                  <ScheduleAssistant
                    timezone={timezone}
                    onAccept={(cron, zone) => {
                      // Fills the fields only. Creating the job is still the
                      // operator's explicit submit, and the server revalidates.
                      setValue("cronExpression", cron, { shouldValidate: true });
                      setValue("timezone", zone, { shouldValidate: true });
                    }}
                  />
                </div>
              ) : null}

              {scheduleType === "RECURRING" ? (
                <Field
                  label="Cron expression"
                  htmlFor="cronExpression"
                  required
                  error={errors.cronExpression?.message}
                  hint="Six fields: second minute hour day-of-month month day-of-week."
                >
                  <input
                    id="cronExpression"
                    {...register("cronExpression")}
                    className={`${controlClassName} font-mono`}
                    aria-invalid={errors.cronExpression ? true : undefined}
                    placeholder="0 30 18 * * MON-FRI"
                    autoComplete="off"
                    spellCheck={false}
                  />
                </Field>
              ) : (
                <Field
                  label="Run at"
                  htmlFor="runAt"
                  required
                  error={errors.runAt?.message}
                  hint={`Read as a wall time in ${timezone}; stored as a UTC instant.`}
                >
                  <input
                    id="runAt"
                    type="datetime-local"
                    {...register("runAt")}
                    className={controlClassName}
                  />
                </Field>
              )}

              {!isEdit && (
                <label className="flex items-center gap-2 pt-1 text-[12px] text-ink">
                  <input type="checkbox" {...register("enabled")} className="size-3.5" />
                  Enable immediately
                </label>
              )}
            </div>
          </Card>

          {scheduleType === "RECURRING" ? (
            <CronPreview cron={cronExpression} timezone={timezone} />
          ) : (
            <OneOffPreview wallTime={runAt} timezone={timezone} />
          )}
        </div>
      </div>
    </form>
  );
}

// --- Conflict --------------------------------------------------------------

/**
 * The 409 made actionable.
 *
 * A stale write means someone else changed this row between the read and the
 * save. The two honest resolutions are both offered explicitly, because the
 * choice is the operator's and neither is safe to make for them: take their
 * version, or knowingly overwrite it.
 */
function ConflictBanner({
  conflict,
  onReload,
  reloading,
  onTakeOver,
  takingOver,
}: {
  conflict: ApiError;
  onReload: () => void;
  reloading: boolean;
  onTakeOver: () => void;
  takingOver: boolean;
}) {
  return (
    <Card className="border-warn/40 bg-warn-soft">
      <div role="alert" className="px-4 py-3">
        <p className="text-[13px] font-medium text-warn">
          {conflict.title === "Request failed" ? "Stale version" : conflict.title}
        </p>
        <p className="mt-0.5 text-[12px] text-ink">
          {conflict.detail ||
            "This record was modified by someone else. Reload and reapply your change."}
        </p>
        <p className="mt-1 text-[12px] text-ink-muted">
          Your edits have not been saved and nothing has been overwritten.
        </p>
        {conflict.correlationId && (
          <p className="mt-1.5 text-[11px] text-ink-muted">
            Correlation id: <Mono>{conflict.correlationId}</Mono>
          </p>
        )}
        <div className="mt-3 flex flex-wrap items-center gap-2">
          <Button type="button" size="sm" variant="primary" onClick={onReload} disabled={reloading}>
            {reloading ? "Reloading…" : "Reload the current version"}
          </Button>
          <Button type="button" size="sm" onClick={onTakeOver} disabled={takingOver}>
            {takingOver ? "Updating…" : "Keep my edits and overwrite"}
          </Button>
        </div>
        <p className="mt-2 text-[11px] text-ink-subtle">
          Reloading replaces the form with the stored job. Overwriting keeps what you typed and
          discards the other operator&apos;s change.
        </p>
      </div>
    </Card>
  );
}

// --- Payload sub-forms -----------------------------------------------------

/**
 * These two are the "type-driven payload form": swapping the job type swaps the
 * fields entirely, because the payloads have nothing in common. `errors` is
 * typed loosely here rather than threading the full react-hook-form generics
 * through two small presentational components.
 */
interface SubFormProps {
  register: UseFormRegister<JobFormValues>;
  errors: FieldErrors<JobFormValues>;
}

function DelayedTaskFields({ register, errors }: SubFormProps) {
  const fieldErrors = errors.delayedTask;
  return (
    <div className="grid gap-3 sm:grid-cols-3">
      <Field
        label="Duration (seconds)"
        htmlFor="durationSeconds"
        required
        error={fieldErrors?.durationSeconds?.message}
        hint="1–300"
      >
        <input
          id="durationSeconds"
          inputMode="numeric"
          {...register("delayedTask.durationSeconds")}
          className={controlClassName}
        />
      </Field>

      <Field
        label="Steps"
        htmlFor="steps"
        required
        error={fieldErrors?.steps?.message}
        hint="1–100. Progress is reported per step."
      >
        <input
          id="steps"
          inputMode="numeric"
          {...register("delayedTask.steps")}
          className={controlClassName}
        />
      </Field>

      <Field
        label="Fail at step"
        htmlFor="failAtStep"
        error={fieldErrors?.failAtStep?.message}
        hint="Optional. Forces a failure — the demo's failure path."
      >
        <input
          id="failAtStep"
          inputMode="numeric"
          placeholder="never"
          {...register("delayedTask.failAtStep")}
          className={controlClassName}
        />
      </Field>
    </div>
  );
}

function DataSummaryFields({ register, errors }: SubFormProps) {
  const fieldErrors = errors.dataSummary;
  return (
    <div className="grid gap-3 sm:grid-cols-3">
      <Field
        label="From date"
        htmlFor="summaryFrom"
        required
        error={fieldErrors?.from?.message}
        hint="Inclusive."
      >
        <input
          id="summaryFrom"
          type="date"
          {...register("dataSummary.from")}
          className={controlClassName}
        />
      </Field>

      <Field
        label="To date"
        htmlFor="summaryTo"
        required
        error={fieldErrors?.to?.message}
        hint="Inclusive — the whole day counts."
      >
        <input
          id="summaryTo"
          type="date"
          {...register("dataSummary.to")}
          className={controlClassName}
        />
      </Field>

      <Field label="Group by" htmlFor="groupBy" required error={fieldErrors?.groupBy?.message}>
        <select id="groupBy" {...register("dataSummary.groupBy")} className={controlClassName}>
          <option value="day">Day</option>
          <option value="status">Status</option>
          <option value="region">Region</option>
        </select>
      </Field>
    </div>
  );
}

// --- Previews --------------------------------------------------------------

/**
 * The live cron preview, computed by the server.
 *
 * Debounced by 400ms so a half-typed expression is neither a request nor a red
 * error, and keyed on the cron *and* the zone because "0 30 18 * * MON-FRI"
 * means a different instant in Harare than in London. A 400 from the endpoint
 * is the authoritative "that expression is not valid", so it is rendered as the
 * field's answer rather than swallowed.
 */
function CronPreview({ cron, timezone }: { cron: string; timezone: string }) {
  const debouncedCron = useDebouncedValue(cron.trim(), 400);
  const debouncedZone = useDebouncedValue(timezone, 400);

  const preview = useQuery({
    queryKey: queryKeys.schedulePreview(debouncedCron, debouncedZone),
    queryFn: () =>
      api.get<SchedulePreviewResponse>("/api/v1/schedules/preview", {
        query: { cronExpression: debouncedCron, timezone: debouncedZone, count: 5 },
      }),
    enabled: debouncedCron.length > 0,
    // The answer for a given expression and zone does not change minute to
    // minute; only the first entry ages, and the field is short-lived anyway.
    staleTime: 30_000,
    retry: false,
  });

  const settling = debouncedCron !== cron.trim() || debouncedZone !== timezone;

  return (
    <Card>
      <SectionHeading
        title="Next 5 runs"
        description="Computed by the scheduler, not by this browser."
      />
      <div className="p-4">
        {debouncedCron.length === 0 && (
          <p className="text-[12px] text-ink-subtle">
            Enter a cron expression to see when it would fire.
          </p>
        )}

        {debouncedCron.length > 0 && (preview.isPending || settling) && (
          <div className="space-y-2" role="status" aria-live="polite">
            <span className="sr-only">Computing the next runs…</span>
            {Array.from({ length: 5 }, (_, index) => (
              <Skeleton key={index} className="w-full" />
            ))}
          </div>
        )}

        {!settling && !preview.isPending && preview.isError && (
          <div role="alert" className="space-y-1">
            <p className="text-[12px] font-medium text-danger">
              {preview.error instanceof ApiError
                ? preview.error.title
                : "Could not compute the schedule"}
            </p>
            <p className="text-[12px] text-ink-muted">
              {preview.error instanceof ApiError
                ? preview.error.detail
                : "The preview service did not respond."}
            </p>
            {preview.error instanceof ApiError && preview.error.correlationId && (
              <p className="text-[11px] text-ink-subtle">
                Correlation id: <Mono>{preview.error.correlationId}</Mono>
              </p>
            )}
            <Button type="button" size="sm" onClick={() => void preview.refetch()}>
              Retry
            </Button>
          </div>
        )}

        {!settling && !preview.isPending && !preview.isError && (
          <ol className="space-y-1.5">
            {preview.data.upcomingRuns.map((run, index) => (
              <li key={run} className="flex items-baseline justify-between gap-3">
                <span className="text-[12px] text-ink tabular">
                  {formatAbsolute(run, preview.data.timezone)}
                </span>
                <span className="shrink-0 text-[11px] text-ink-subtle">
                  {index === 0 ? formatRelative(run) : ""}
                </span>
              </li>
            ))}
            {preview.data.upcomingRuns.length === 0 && (
              <li className="text-[12px] text-ink-muted">
                This expression has no upcoming fire times.
              </li>
            )}
          </ol>
        )}

        {!settling && !preview.isPending && !preview.isError &&
          preview.data.timezone !== DEFAULT_TIMEZONE && (
            <p className="mt-3 border-t border-edge pt-2 text-[11px] text-ink-subtle">
              Shown in {preview.data.timezone}. The console&apos;s own clock is{" "}
              {zoneAbbreviation(new Date(), DEFAULT_TIMEZONE)} ({DEFAULT_TIMEZONE}).
            </p>
          )}
      </div>
    </Card>
  );
}

/** The one-off equivalent: what instant the wall time actually resolves to. */
function OneOffPreview({ wallTime, timezone }: { wallTime: string; timezone: string }) {
  const instant = wallTime.trim() === "" ? null : wallTimeToInstant(wallTime, timezone);

  return (
    <Card>
      <SectionHeading title="Resolved run time" description="What will be stored, and when it fires." />
      <div className="space-y-1.5 p-4">
        {!instant && (
          <p className="text-[12px] text-ink-subtle">Pick a date and time to see the instant.</p>
        )}
        {instant && (
          <>
            <p className="text-[12px] text-ink tabular">{formatAbsolute(instant, timezone)}</p>
            {timezone !== DEFAULT_TIMEZONE && (
              <p className="text-[12px] text-ink-muted tabular">
                {formatAbsolute(instant, DEFAULT_TIMEZONE)} — console time
              </p>
            )}
            <p className="text-[11px] text-ink-subtle">
              {formatRelative(instant)} · stored as <Mono>{instant}</Mono>
            </p>
          </>
        )}
      </div>
    </Card>
  );
}
