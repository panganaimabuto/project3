import type { Metadata } from "next";
import JobForm from "../JobForm";

export const metadata: Metadata = {
  title: "New job · Job Scheduler Console",
};

/** Create. The form is shared with edit; without a `job` prop it creates. */
export default function NewJobPage() {
  return <JobForm />;
}
