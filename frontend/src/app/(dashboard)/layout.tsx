import type { ReactNode } from "react";
import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth/session";
import AppHeader from "@/components/AppHeader";
import ScheduleAssistantFab from "@/components/ScheduleAssistantFab";

/**
 * The authenticated shell. Session resolution happens here, once, on the server
 * -- so no dashboard page ever renders for an unauthenticated caller, and no
 * page needs its own auth guard.
 */
export default async function DashboardLayout({ children }: { children: ReactNode }) {
  const user = await getSessionUser();
  if (!user) redirect("/login");

  return (
    <div className="flex min-h-screen flex-col bg-canvas">
      <AppHeader user={user} />
      <main className="mx-auto w-full max-w-[1400px] flex-1 px-5 py-5">{children}</main>
      {/* ADMIN only: the proposal endpoint is, so a VIEWER would only get a 403. */}
      {user.role === "ADMIN" ? <ScheduleAssistantFab /> : null}
    </div>
  );
}
