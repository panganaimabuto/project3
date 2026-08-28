import { NextResponse } from "next/server";
import { cookies } from "next/headers";
import { SESSION_COOKIE, backendUrl } from "@/lib/auth/cookie";
import type { ProblemDetail } from "@/lib/api/types";

/**
 * The BFF proxy. Every browser call to the scheduler API passes through here.
 *
 * Its job is small and deliberately dumb:
 *   - read the httpOnly session cookie and turn it into an Authorization header
 *   - mint or forward an X-Correlation-Id so a UI error can be traced into the
 *     backend logs (the backend's CorrelationIdFilter puts it in the MDC)
 *   - forward method, query string and body unchanged
 *   - return the backend's status and body *unchanged*, so problem+json arrives
 *     at the client intact and the typed ApiError can read detail and
 *     correlationId off it
 *
 * It deliberately does not interpret responses. Any transformation here would
 * be a second place where the API contract lives.
 */

const HOP_BY_HOP = new Set([
  "connection",
  "keep-alive",
  "transfer-encoding",
  "upgrade",
  "host",
  "content-length",
  // Never let a client-supplied Authorization header through; the cookie is
  // the only accepted source of identity.
  "authorization",
  "cookie",
]);

type RouteContext = { params: Promise<{ path: string[] }> };

async function proxy(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const jar = await cookies();
  const token = jar.get(SESSION_COOKIE)?.value;

  const targetPath = `/${(path ?? []).join("/")}`;

  if (!token) {
    return unauthorized(targetPath);
  }

  const correlationId = request.headers.get("x-correlation-id") ?? crypto.randomUUID();

  const headers = new Headers();
  request.headers.forEach((value, key) => {
    if (!HOP_BY_HOP.has(key.toLowerCase())) headers.set(key, value);
  });
  headers.set("Authorization", `Bearer ${token}`);
  headers.set("X-Correlation-Id", correlationId);

  const search = new URL(request.url).search;

  // GET and HEAD must not carry a body; everything else forwards it verbatim.
  const method = request.method.toUpperCase();
  const body =
    method === "GET" || method === "HEAD" ? undefined : await request.arrayBuffer();

  let upstream: Response;
  try {
    upstream = await fetch(`${backendUrl()}/${targetPath.replace(/^\/+/, "")}${search}`, {
      method,
      headers,
      body: body && body.byteLength > 0 ? body : undefined,
      cache: "no-store",
      redirect: "manual",
    });
  } catch {
    // A dead backend must not surface as an opaque Next.js 500 -- the console
    // should say the API is unreachable and offer retry.
    return problemResponse(
      {
        type: "about:blank",
        title: "Backend unavailable",
        status: 503,
        detail: "The scheduler API is not reachable. It may still be starting up.",
        instance: targetPath,
        correlationId,
      },
      503,
    );
  }

  const responseBody = await upstream.arrayBuffer();
  const responseHeaders = new Headers();
  const contentType = upstream.headers.get("content-type");
  if (contentType) responseHeaders.set("Content-Type", contentType);
  // Echo it back so the browser devtools network tab shows the same id the
  // backend logged under.
  responseHeaders.set("X-Correlation-Id", correlationId);
  responseHeaders.set("Cache-Control", "no-store");

  return new NextResponse(responseBody.byteLength > 0 ? responseBody : null, {
    status: upstream.status,
    headers: responseHeaders,
  });
}

function unauthorized(instance: string): Response {
  return problemResponse(
    {
      type: "about:blank",
      title: "Unauthorized",
      status: 401,
      detail: "Your session has expired. Sign in again.",
      instance,
      correlationId: null,
    },
    401,
  );
}

function problemResponse(problem: ProblemDetail, status: number): Response {
  return NextResponse.json(problem, {
    status,
    headers: { "Content-Type": "application/problem+json" },
  });
}

export const GET = proxy;
export const POST = proxy;
export const PUT = proxy;
export const PATCH = proxy;
export const DELETE = proxy;

// Auth state changes per request; nothing here is ever cacheable.
export const dynamic = "force-dynamic";
