import type { ReactNode } from "react";
import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth/session";
import AppHeader from "@/components/AppHeader";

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
    </div>
  );
}
