"use client";

import { useQuery } from "@tanstack/react-query";
import { api } from "@/lib/api/client";
import type { JobResponse } from "@/lib/api/types";
import { queryKeys } from "@/lib/api/queries";
import JobForm from "../../JobForm";
import { Card, ErrorState, Skeleton } from "@/components/ui";

/** Loads the job, then hands it to the shared form. Four states, as ever. */
export default function EditJobForm({ jobId }: { jobId: string }) {
  const job = useQuery({
    queryKey: queryKeys.job(jobId),
    queryFn: () => api.get<JobResponse>(`/api/v1/jobs/${jobId}`),
    // The form is a long-lived edit surface; refetching under the operator
    // while they type would silently change what they are editing.
    refetchOnWindowFocus: false,
    staleTime: Infinity,
  });

  if (job.isPending) {
    return (
      <div className="space-y-4">
        <Skeleton className="h-5 w-56" />
        <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_360px]">
          <Card className="space-y-3 p-4">
            {Array.from({ length: 6 }, (_, index) => (
              <Skeleton key={index} className="h-8 w-full" />
            ))}
          </Card>
          <Card className="space-y-3 p-4">
            {Array.from({ length: 4 }, (_, index) => (
              <Skeleton key={index} className="h-8 w-full" />
            ))}
          </Card>
        </div>
        <span className="sr-only" role="status">
          Loading the job…
        </span>
      </div>
    );
  }

  if (job.isError) {
    return (
      <Card>
        <ErrorState
          error={job.error}
          title="Could not load this job"
          onRetry={() => void job.refetch()}
          retrying={job.isFetching}
        />
      </Card>
    );
  }

  // `key` remounts the form when the stored job is replaced by a reload after a
  // conflict, so no stale defaultValues survive.
  return <JobForm key={`${job.data.id}:${job.data.version}`} job={job.data} />;
}
