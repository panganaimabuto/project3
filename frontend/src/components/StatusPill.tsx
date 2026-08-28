import type { ExecutionStatus } from "@/lib/api/types";
import { EXECUTION_STATUS_LABELS } from "@/lib/api/types";
import { Badge, StatusDot } from "@/components/ui";

/**
 * Colour is the fastest thing to scan down a column of fifty rows, so the
 * mapping from status to tone is defined once, here, and nowhere else.
 *
 * RUNNING is "info" rather than "ok": it has not succeeded yet, and an operator
 * who reads green as done would be wrong.
 */
export const EXECUTION_STATUS_TONE: Record<
  ExecutionStatus,
  "neutral" | "ok" | "warn" | "danger" | "info"
> = {
  PENDING: "neutral",
  RUNNING: "info",
  SUCCESS: "ok",
  FAILED: "danger",
  CANCELLED: "warn",
};

export function StatusPill({ status }: { status: ExecutionStatus }) {
  const tone = EXECUTION_STATUS_TONE[status];
  return (
    <Badge tone={tone}>
      <StatusDot tone={tone} />
      {EXECUTION_STATUS_LABELS[status]}
    </Badge>
  );
}
