import { Suspense } from "react";
import type { Metadata } from "next";
import JobsTable from "./JobsTable";

export const metadata: Metadata = {
  title: "Jobs · Job Scheduler Console",
};

/**
 * The jobs list. The table itself is a client component because its filters are
 * URL state driven by useSearchParams, which needs a Suspense boundary here so
 * the shell can still be statically shaped.
 */
export default function JobsPage() {
  return (
    <Suspense fallback={null}>
      <JobsTable />
    </Suspense>
  );
}
