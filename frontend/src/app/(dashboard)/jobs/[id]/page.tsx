import type { Metadata } from "next";
import JobDetail from "./JobDetail";

export const metadata: Metadata = {
  title: "Job · Job Scheduler Console",
};

/** One job: its configuration, its next runs, and everything it has done. */
export default async function JobPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  return <JobDetail jobId={id} />;
}
