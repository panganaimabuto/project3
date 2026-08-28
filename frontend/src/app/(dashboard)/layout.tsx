import type { ReactNode } from "react";
import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth/session";
import AppHeader from "@/components/AppHeader";
import AssistantDock from "@/components/AssistantDock";

/**
 * The authenticated shell. Session resolution happens here, once, on the server
 * -- so no dashboard page ever renders for an unauthenticated caller, and no
 * page needs its own auth guard.
 *
 * <p>The assistant is docked beside the content rather than living on its own
 * page, so an operator can ask about the job they are looking at. It is ADMIN
 * only, matching the endpoint: showing it to a VIEWER would offer a panel that
 * can only produce a 403.
 */
export default async function DashboardLayout({ children }: { children: ReactNode }) {
  const user = await getSessionUser();
  if (!user) redirect("/login");

  const isAdmin = user.role === "ADMIN";

  return (
    <div className="flex h-screen flex-col bg-canvas">
      <AppHeader user={user} />
      <div className="flex min-h-0 flex-1">
        <main className="min-w-0 flex-1 overflow-y-auto">
          <div className="mx-auto w-full max-w-[1400px] px-5 py-5">{children}</div>
        </main>
        {isAdmin ? <AssistantDock /> : null}
      </div>
    </div>
  );
}
