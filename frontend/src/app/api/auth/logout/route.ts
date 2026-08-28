import { NextResponse } from "next/server";
import { cookies } from "next/headers";
import { SESSION_COOKIE, sessionCookieOptions } from "@/lib/auth/cookie";

/**
 * Clear the session.
 *
 * The JWT is stateless and stays technically valid until it expires -- there is
 * no revocation list, and that limitation is stated in the architecture doc
 * rather than papered over. Dropping the cookie is what logout means here.
 */
export async function POST() {
  const jar = await cookies();
  jar.set(SESSION_COOKIE, "", { ...sessionCookieOptions(0), maxAge: 0 });
  return NextResponse.json({ ok: true });
}
