import { describe, expect, it } from "vitest";
import { sessionCookieOptions } from "@/lib/auth/cookie";

/**
 * The Secure flag decides whether anyone can log in at all.
 *
 * A Secure cookie is silently discarded by the browser over plain HTTP, and
 * localhost is the only address browsers exempt. Keying this off NODE_ENV meant
 * the production image set Secure unconditionally, so the console worked for
 * everyone testing on localhost and failed for the first person who opened it on
 * a machine name — login returned 200, the cookie was dropped, and the next
 * request bounced back to sign-in looking exactly like a wrong password.
 */
describe("sessionCookieOptions", () => {
  const req = (url: string, headers: Record<string, string> = {}) =>
    new Request(url, { headers });

  it("does not set Secure over plain HTTP", () => {
    expect(sessionCookieOptions(3600, req("http://192.168.1.51:3000/api/auth/login")).secure)
      .toBe(false);
  });

  it("does not set Secure on plain-HTTP localhost either", () => {
    expect(sessionCookieOptions(3600, req("http://localhost:3000/api/auth/login")).secure)
      .toBe(false);
  });

  it("sets Secure over HTTPS", () => {
    expect(sessionCookieOptions(3600, req("https://scheduler.example.com/api/auth/login")).secure)
      .toBe(true);
  });

  it("trusts X-Forwarded-Proto, since TLS terminates at the proxy", () => {
    // The hop from the proxy to Next is plain HTTP; the browser still used TLS.
    const r = req("http://frontend:3000/api/auth/login", { "x-forwarded-proto": "https" });
    expect(sessionCookieOptions(3600, r).secure).toBe(true);
  });

  it("reads the first entry when proxies chain the header", () => {
    const r = req("http://frontend:3000/api/auth/login", { "x-forwarded-proto": "https,http" });
    expect(sessionCookieOptions(3600, r).secure).toBe(true);
  });

  it("does not set Secure when the proxy reports http", () => {
    const r = req("http://frontend:3000/api/auth/login", { "x-forwarded-proto": "http" });
    expect(sessionCookieOptions(3600, r).secure).toBe(false);
  });

  it("fails closed when there is no request to judge from", () => {
    expect(sessionCookieOptions(0).secure).toBe(false);
  });

  it("always keeps the flags that are not scheme-dependent", () => {
    const o = sessionCookieOptions(3600, req("https://scheduler.example.com/x"));
    expect(o.httpOnly).toBe(true);
    expect(o.sameSite).toBe("lax");
    expect(o.path).toBe("/");
    expect(o.maxAge).toBe(3600);
  });
});
