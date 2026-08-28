"use client";

import { useMutation, useQueryClient } from "@tanstack/react-query";
import { api, ApiError } from "@/lib/api/client";
import type { ExecutionResponse, JobResponse } from "@/lib/api/types";
import { useToast } from "@/components/Toast";

/**
 * Query keys and the mutations shared by more than one screen.
 *
 * Keys are built here rather than inline so an invalidation cannot miss a
 * cache entry because two files spelled the same key differently -- the classic
 * "the table did not refresh" bug.
 */
export const queryKeys = {
  jobs: (filters: unknown) => ["jobs", filters] as const,
  job: (id: string) => ["job", id] as const,
  jobExecutions: (jobId: string, filters: unknown) =>
    ["job-executions", jobId, filters] as const,
  executions: (filters: unknown) => ["executions", filters] as const,
  execution: (id: string) => ["execution", id] as const,
  schedulePreview: (cron: string, timezone: string) =>
    ["schedule-preview", cron, timezone] as const,
  metrics: () => ["metrics-summary"] as const,
};

/** Everything that could be showing this job's executions. */
function invalidateExecutionViews(
  queryClient: ReturnType<typeof useQueryClient>,
  jobId?: string,
): void {
  void queryClient.invalidateQueries({ queryKey: ["executions"] });
  void queryClient.invalidateQueries({ queryKey: ["execution"] });
  void queryClient.invalidateQueries({ queryKey: ["job-executions"] });
  if (jobId) void queryClient.invalidateQueries({ queryKey: queryKeys.job(jobId) });
}

function errorToast(error: unknown): {
  description: string;
  correlationId: string | null;
} {
  const apiError = error instanceof ApiError ? error : null;
  return {
    description:
      apiError?.detail ??
      (error instanceof Error ? error.message : "The request did not complete."),
    correlationId: apiError?.correlationId ?? null,
  };
}

/**
 * Enable/disable, applied optimistically.
 *
 * This is the one mutation where optimism is clearly right: it is a boolean the
 * user just clicked, the round trip is short, and a rollback restores exactly
 * the state they were looking at. The previous cache value is captured so the
 * rollback is the real prior state, not a guess.
 */
export function useSetJobEnabled() {
  const queryClient = useQueryClient();
  const toast = useToast();

  return useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      api.patch<JobResponse>(`/api/v1/jobs/${id}/enabled`, { enabled }),

    onMutate: async ({ id, enabled }) => {
      await queryClient.cancelQueries({ queryKey: queryKeys.job(id) });
      const previous = queryClient.getQueryData<JobResponse>(queryKeys.job(id));
      if (previous) {
        queryClient.setQueryData<JobResponse>(queryKeys.job(id), { ...previous, enabled });
      }
      return { previous };
    },

    onError: (error, { id }, context) => {
      if (context?.previous) queryClient.setQueryData(queryKeys.job(id), context.previous);
      const { description, correlationId } = errorToast(error);
      toast.push({ tone: "danger", title: "Could not change the job state", description, correlationId });
    },

    onSuccess: (job) => {
      queryClient.setQueryData(queryKeys.job(job.id), job);
      toast.push({
        tone: "ok",
        title: job.enabled ? "Job enabled" : "Job disabled",
        description: job.enabled
          ? "The scheduler will pick it up on the next tick."
          : "Scheduled runs are paused. In-flight executions are unaffected.",
      });
    },

    onSettled: () => {
      void queryClient.invalidateQueries({ queryKey: ["jobs"] });
    },
  });
}

/**
 * Run now. The backend returns 201 immediately with a PENDING execution -- the
 * work happens on a worker, so there is nothing to wait for here. The polling
 * on the surrounding table is what makes the new row appear and then move.
 */
export function useRunJobNow() {
  const queryClient = useQueryClient();
  const toast = useToast();

  return useMutation({
    mutationFn: (jobId: string) =>
      api.post<ExecutionResponse>(`/api/v1/jobs/${jobId}/run`),

    onSuccess: (execution) => {
      invalidateExecutionViews(queryClient, execution.jobId);
      toast.push({
        tone: "ok",
        title: "Run queued",
        description: "A worker will claim it within a few seconds. This view is polling.",
      });
    },

    onError: (error) => {
      const { description, correlationId } = errorToast(error);
      toast.push({ tone: "danger", title: "Could not queue the run", description, correlationId });
    },
  });
}

/**
 * Cancel. Deliberately *not* optimistic.
 *
 * A PENDING execution is cancelled outright, but a RUNNING one only has cancel
 * *requested* -- the worker stops at its next step boundary and may still
 * finish successfully. Flipping the pill to "Cancelled" straight away would
 * state something the system has not agreed to yet, so the row keeps its real
 * status and the next poll shows what actually happened.
 */
export function useCancelExecution() {
  const queryClient = useQueryClient();
  const toast = useToast();

  return useMutation({
    mutationFn: (execution: ExecutionResponse) =>
      api.post<void>(`/api/v1/executions/${execution.id}/cancel`),

    onSuccess: (_result, execution) => {
      invalidateExecutionViews(queryClient, execution.jobId);
      toast.push({
        tone: "ok",
        title: execution.status === "RUNNING" ? "Cancellation requested" : "Execution cancelled",
        description:
          execution.status === "RUNNING"
            ? "The worker stops at its next step boundary."
            : "It was removed from the queue before any worker claimed it.",
      });
    },

    onError: (error) => {
      const { description, correlationId } = errorToast(error);
      toast.push({ tone: "danger", title: "Could not cancel", description, correlationId });
    },
  });
}

/** Soft delete. History is retained server-side, which the UI says out loud. */
export function useDeleteJob() {
  const queryClient = useQueryClient();
  const toast = useToast();

  return useMutation({
    mutationFn: (jobId: string) => api.delete<void>(`/api/v1/jobs/${jobId}`),

    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["jobs"] });
      toast.push({
        tone: "ok",
        title: "Job deleted",
        description: "Its execution history has been kept.",
      });
    },

    onError: (error) => {
      const { description, correlationId } = errorToast(error);
      toast.push({ tone: "danger", title: "Could not delete the job", description, correlationId });
    },
  });
}
