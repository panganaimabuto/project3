import { cookies } from "next/headers";
import { SESSION_COOKIE, backendUrl } from "./cookie";
import type { SessionUser } from "@/lib/api/types";

/**
 * Resolve the current user on the server.
 *
 * The session cookie is httpOnly, so the browser cannot introspect it -- the
 * shell asks the backend who the caller is instead. This doubles as a liveness
 * check on the token: an expired JWT yields 401 here and the layout redirects
 * to login before rendering a shell the user cannot use.
 */
export async function getSessionUser(): Promise<SessionUser | null> {
  const token = (await cookies()).get(SESSION_COOKIE)?.value;
  if (!token) return null;

  try {
    const response = await fetch(`${backendUrl()}/api/v1/auth/me`, {
      headers: { Authorization: `Bearer ${token}` },
      cache: "no-store",
    });
    if (!response.ok) return null;
    return (await response.json()) as SessionUser;
  } catch {
    // Backend unreachable. Treated as "no session" so the user lands on login
    // rather than a half-rendered shell.
    return null;
  }
}
