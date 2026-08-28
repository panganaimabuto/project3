import { Suspense } from "react";
import type { Metadata } from "next";
import ExecutionsFeed from "./ExecutionsFeed";

export const metadata: Metadata = {
  title: "Executions · Job Scheduler Console",
};

/**
 * The cross-job feed. Suspense because the filters are URL state read through
 * useSearchParams, which needs a boundary in the App Router.
 */
export default function ExecutionsPage() {
  return (
    <Suspense fallback={null}>
      <ExecutionsFeed />
    </Suspense>
  );
}
