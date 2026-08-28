import type { Metadata } from "next";
import ExecutionDetail from "./ExecutionDetail";

export const metadata: Metadata = {
  title: "Execution · Job Scheduler Console",
};

/** One execution, in full: what ran, when, where, and what came out. */
export default async function ExecutionPage({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id } = await params;
  return <ExecutionDetail executionId={id} />;
}
