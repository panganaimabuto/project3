import type { Metadata } from "next";
import EditJobForm from "./EditJobForm";

export const metadata: Metadata = {
  title: "Edit job · Job Scheduler Console",
};

/**
 * Edit. The job is fetched in the browser rather than on the server so the
 * optimistic-lock version the form holds is the one this session actually read,
 * and so "reload the current version" after a 409 is a refetch of the same
 * query rather than a full navigation.
 */
export default async function EditJobPage({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id } = await params;
  return <EditJobForm jobId={id} />;
}
