import type { ProblemDetail, ProblemFieldError } from "./types";

/**
 * The browser's only route to the backend.
 *
 * Every call goes to the Next.js BFF at /api/backend/*, which attaches the
 * bearer token from the httpOnly cookie server-side. There is no code path in
 * this app that puts a token in JavaScript's reach, which is the point (§10.2).
 */
const BFF_PREFIX = "/api/backend";

/**
 * A non-2xx response, carrying the parsed problem+json.
 *
 * `correlationId` is surfaced in the UI on purpose: it is the string a reviewer
 * greps for in the backend logs, and an error message without it is a dead end.
 */
export class ApiError extends Error {
  readonly status: number;
  readonly title: string;
  readonly detail: string;
  readonly correlationId: string | null;
  readonly fieldErrors: ProblemFieldError[];
  readonly problem: ProblemDetail | null;

  constructor(status: number, problem: ProblemDetail | null, fallbackDetail?: string) {
    const detail =
      problem?.detail ?? fallbackDetail ?? `Request failed with status ${status}.`;
    super(detail);
    this.name = "ApiError";
    this.status = status;
    this.title = problem?.title ?? "Request failed";
    this.detail = detail;
    this.correlationId = problem?.correlationId ?? null;
    this.fieldErrors = problem?.errors ?? [];
    this.problem = problem;
  }

  /** The session is gone -- the UI redirects to login rather than retrying. */
  get isUnauthorized(): boolean {
    return this.status === 401;
  }

  get isForbidden(): boolean {
    return this.status === 403;
  }

  /** A stale optimistic-lock write. The form offers reload-and-reapply. */
  get isConflict(): boolean {
    return this.status === 409;
  }

  /** Field errors keyed for react-hook-form's setError. */
  fieldErrorMap(): Record<string, string> {
    const map: Record<string, string> = {};
    for (const error of this.fieldErrors) map[error.field] = error.message;
    return map;
  }
}

export type QueryValue = string | number | boolean | null | undefined;

/** Drops empty params so the URL reflects only the filters actually applied. */
export function buildQuery(params: Record<string, QueryValue>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === null || value === undefined || value === "") continue;
    search.set(key, String(value));
  }
  const query = search.toString();
  return query ? `?${query}` : "";
}

export interface RequestOptions {
  method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
  body?: unknown;
  query?: Record<string, QueryValue>;
  signal?: AbortSignal;
  /** Bypass the BFF prefix -- used only for the local /api/auth/* routes. */
  absolutePath?: boolean;
}

function isProblemDetail(value: unknown): value is ProblemDetail {
  return typeof value === "object" && value !== null && "status" in value;
}

/**
 * Typed fetch. Non-2xx always throws an ApiError; callers only ever handle the
 * success shape, which is what keeps TanStack Query's error state honest.
 */
export async function apiFetch<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { method = "GET", body, query, signal, absolutePath = false } = options;

  const url = `${absolutePath ? "" : BFF_PREFIX}${path}${query ? buildQuery(query) : ""}`;

  const response = await fetch(url, {
    method,
    signal,
    headers: {
      Accept: "application/json, application/problem+json",
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
    // Same-origin: the BFF cookie rides along, the backend token never does.
    credentials: "same-origin",
  });

  if (!response.ok) {
    let problem: ProblemDetail | null = null;
    try {
      const parsed: unknown = await response.json();
      if (isProblemDetail(parsed)) problem = parsed;
    } catch {
      // A gateway or proxy error may not be JSON at all. The status still is.
    }
    throw new ApiError(response.status, problem, response.statusText);
  }

  // 204 No Content, and 205, carry no body to parse.
  if (response.status === 204 || response.status === 205) {
    return undefined as unknown as T;
  }

  return (await response.json()) as T;
}

export const api = {
  get: <T>(path: string, options?: Omit<RequestOptions, "method" | "body">) =>
    apiFetch<T>(path, { ...options, method: "GET" }),
  post: <T>(path: string, body?: unknown, options?: Omit<RequestOptions, "method" | "body">) =>
    apiFetch<T>(path, { ...options, method: "POST", body }),
  put: <T>(path: string, body?: unknown, options?: Omit<RequestOptions, "method" | "body">) =>
    apiFetch<T>(path, { ...options, method: "PUT", body }),
  patch: <T>(path: string, body?: unknown, options?: Omit<RequestOptions, "method" | "body">) =>
    apiFetch<T>(path, { ...options, method: "PATCH", body }),
  delete: <T>(path: string, options?: Omit<RequestOptions, "method" | "body">) =>
    apiFetch<T>(path, { ...options, method: "DELETE" }),
};
