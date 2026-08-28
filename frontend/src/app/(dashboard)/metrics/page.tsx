import type { Metadata } from "next";
import MetricsPanel from "./MetricsPanel";

export const metadata: Metadata = {
  title: "Metrics · Job Scheduler Console",
};

/** The operational summary. Deliberately small -- Prometheus is the real one. */
export default function MetricsPage() {
  return <MetricsPanel />;
}
