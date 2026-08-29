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

/**
 * True when the browser reached us over HTTPS.
 *
 * <p>Derived from the request rather than from NODE_ENV, and that distinction
 * is load-bearing. A Secure cookie is silently discarded by the browser over
 * plain HTTP, so keying it on NODE_ENV meant the production image could never
 * log anyone in unless they were on localhost -- which browsers treat as a
 * secure context, so it worked for everyone who tested it that way and failed
 * for the first person who opened the console on a LAN address or a hostname.
 * The login POST returned 200, the cookie was dropped, and the next request
 * bounced back to the sign-in page looking exactly like a wrong password.
 *
 * <p>Behind a TLS-terminating proxy the connection to Next is plain HTTP, so
 * x-forwarded-proto is the authoritative signal and is checked first.
 */
function isHttps(request?: Request): boolean {
  if (!request) {
    return false;
  }
  const forwarded = request.headers.get("x-forwarded-proto");
  if (forwarded) {
    // May be a list ("https,http") when several proxies are chained.
    return forwarded.split(",")[0]!.trim().toLowerCase() === "https";
  }
  try {
    return new URL(request.url).protocol === "https:";
  } catch {
    return false;
  }
}

export function sessionCookieOptions(
  maxAgeSeconds?: number,
  request?: Request,
): SessionCookieOptions {
  return {
    httpOnly: true,
    // Lax, not Strict: the console is navigated to directly and Strict would
    // drop the cookie on a top-level cross-site navigation back into the app.
    sameSite: "lax",
    // Secure only when the browser actually used HTTPS. Setting it otherwise
    // means the cookie is thrown away and nobody can sign in.
    secure: isHttps(request),
    path: "/",
    ...(maxAgeSeconds === undefined ? {} : { maxAge: maxAgeSeconds }),
  };
}

/** Where the BFF reaches Spring. Server-side only; never sent to the browser. */
export function backendUrl(): string {
  return process.env.BACKEND_INTERNAL_URL ?? "http://localhost:8080";
}
