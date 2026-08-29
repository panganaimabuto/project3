import { NextResponse } from "next/server";
import { cookies } from "next/headers";
import { SESSION_COOKIE, backendUrl, sessionCookieOptions } from "@/lib/auth/cookie";
import type { LoginResponse, ProblemDetail } from "@/lib/api/types";

/**
 * Exchange credentials for a session.
 *
 * The backend returns a bearer token; this handler is where it stops. The token
 * goes into an httpOnly cookie and only {username, role} continues to the
 * browser -- enough to render the shell, useless to an attacker with script
 * execution.
 */
export async function POST(request: Request) {
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return problem(400, "Malformed request", "The request body was not valid JSON.");
  }

  const { username, password } = (body ?? {}) as Partial<Record<string, unknown>>;
  if (typeof username !== "string" || typeof password !== "string" || !username || !password) {
    return problem(400, "Validation failed", "Username and password are required.");
  }

  let upstream: Response;
  try {
    upstream = await fetch(`${backendUrl()}/api/v1/auth/login`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ username, password }),
      cache: "no-store",
    });
  } catch {
    // The backend being down is an operational fact, not a credential problem.
    return problem(503, "Backend unavailable", "The scheduler API is not reachable. Try again shortly.");
  }

  if (!upstream.ok) {
    // Forward the backend's problem body and status untouched, so the login
    // form shows the real reason rather than a guess.
    const text = await upstream.text();
    return new NextResponse(text || null, {
      status: upstream.status,
      headers: { "Content-Type": upstream.headers.get("content-type") ?? "application/problem+json" },
    });
  }

  const login = (await upstream.json()) as LoginResponse;

  const jar = await cookies();
  jar.set(SESSION_COOKIE, login.token,
    sessionCookieOptions(login.expiresInSeconds, request));

  return NextResponse.json({ username: login.username, role: login.role });
}

function problem(status: number, title: string, detail: string) {
  const body: ProblemDetail = {
    type: "about:blank",
    title,
    status,
    detail,
    instance: "/api/auth/login",
    correlationId: null,
  };
  return NextResponse.json(body, {
    status,
    headers: { "Content-Type": "application/problem+json" },
  });
}
