import type { Metadata } from "next";
import JobForm from "../JobForm";

export const metadata: Metadata = {
  title: "New job · Job Scheduler Console",
};

/**
 * Create. The form is shared with edit; without a `job` prop it creates.
 *
 * <p>`cron`, `tz` and `from=assistant` arrive when the operator accepted a
 * proposal from the floating assistant. They pre-fill the schedule fields and
 * nothing more — the job is created by this form's own submit, and the server
 * validates the schedule again regardless of where it came from.
 */
export default async function NewJobPage({
  searchParams,
}: {
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}) {
  const params = await searchParams;
  const one = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);

  return (
    <JobForm
      seed={{
        cron: one(params.cron),
        timezone: one(params.tz),
        fromAssistant: one(params.from) === "assistant",
      }}
    />
  );
}
