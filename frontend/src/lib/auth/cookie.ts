/**
 * The one place that knows the session cookie's name and flags.
 *
 * httpOnly is the entire security argument (§10.2): the JWT is never reachable
 * from JavaScript, so an XSS bug cannot exfiltrate it. The cost is that the
 * browser cannot read its own identity -- hence /api/auth/login returning the
 * username and role separately for the shell to display.
 */
export const SESSION_COOKIE = "sjs_token";

export interface SessionCookieOptions {
  httpOnly: true;
  sameSite: "lax";
  secure: boolean;
  path: string;
  maxAge?: number;
}

export function sessionCookieOptions(maxAgeSeconds?: number): SessionCookieOptions {
  return {
    httpOnly: true,
    // Lax, not Strict: the console is navigated to directly and Strict would
    // drop the cookie on a top-level cross-site navigation back into the app.
    sameSite: "lax",
    // Plain http in local dev would silently drop a Secure cookie.
    secure: process.env.NODE_ENV === "production",
    path: "/",
    ...(maxAgeSeconds === undefined ? {} : { maxAge: maxAgeSeconds }),
  };
}

/** Where the BFF reaches Spring. Server-side only; never sent to the browser. */
export function backendUrl(): string {
  return process.env.BACKEND_INTERNAL_URL ?? "http://localhost:8080";
}
