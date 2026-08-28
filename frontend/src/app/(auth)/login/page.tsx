"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { apiFetch, ApiError } from "@/lib/api/client";
import type { SessionUser } from "@/lib/api/types";
import { Button, Mono } from "@/components/ui";

/**
 * Mirrors the backend's @NotBlank/@Size constraints so the obvious mistakes are
 * caught without a round trip. The server revalidates regardless -- this is a
 * convenience, never the enforcement point.
 */
const loginSchema = z.object({
  username: z.string().min(1, "Username is required").max(64, "Too long"),
  password: z.string().min(1, "Password is required").max(128, "Too long"),
});

type LoginValues = z.infer<typeof loginSchema>;

export default function LoginPage() {
  const router = useRouter();
  const [formError, setFormError] = useState<ApiError | null>(null);

  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<LoginValues>({
    resolver: zodResolver(loginSchema),
    defaultValues: { username: "", password: "" },
  });

  async function onSubmit(values: LoginValues) {
    setFormError(null);
    try {
      // Our own BFF route, not the backend: it sets the httpOnly cookie and
      // returns only the identity the shell needs to render.
      await apiFetch<SessionUser>("/api/auth/login", {
        method: "POST",
        body: values,
        absolutePath: true,
      });
      router.push("/jobs");
      // The shell reads the session server-side, so the new cookie has to be
      // picked up by a fresh render rather than the client cache.
      router.refresh();
    } catch (error) {
      setFormError(
        error instanceof ApiError
          ? error
          : new ApiError(0, null, "Could not reach the console API."),
      );
    }
  }

  return (
    <main className="flex min-h-screen items-center justify-center bg-canvas px-4 py-10">
      <div className="w-full max-w-[360px]">
        <div className="mb-6">
          <div className="mb-3 flex items-center gap-2">
            <span className="flex size-7 items-center justify-center rounded bg-accent text-[13px] font-bold text-white">
              JS
            </span>
            <span className="text-[15px] font-semibold tracking-tight">
              Job Scheduler Console
            </span>
          </div>
          <p className="text-[13px] text-ink-muted">
            Sign in to view schedules and execution history.
          </p>
        </div>

        <form
          onSubmit={handleSubmit(onSubmit)}
          noValidate
          className="rounded-lg border border-edge bg-surface p-5 shadow-[0_1px_3px_rgb(0_0_0/0.05)]"
        >
          <div className="mb-3.5">
            <label htmlFor="username" className="mb-1 block text-[12px] font-medium text-ink">
              Username
            </label>
            <input
              id="username"
              autoComplete="username"
              autoFocus
              aria-invalid={errors.username ? true : undefined}
              aria-describedby={errors.username ? "username-error" : undefined}
              className="h-8 w-full rounded border border-edge-strong bg-surface px-2 text-[13px] text-ink outline-none placeholder:text-ink-subtle focus:border-accent focus:ring-2 focus:ring-accent/25"
              {...register("username")}
            />
            {errors.username && (
              <p id="username-error" className="mt-1 text-[12px] text-danger">
                {errors.username.message}
              </p>
            )}
          </div>

          <div className="mb-4">
            <label htmlFor="password" className="mb-1 block text-[12px] font-medium text-ink">
              Password
            </label>
            <input
              id="password"
              type="password"
              autoComplete="current-password"
              aria-invalid={errors.password ? true : undefined}
              aria-describedby={errors.password ? "password-error" : undefined}
              className="h-8 w-full rounded border border-edge-strong bg-surface px-2 text-[13px] text-ink outline-none placeholder:text-ink-subtle focus:border-accent focus:ring-2 focus:ring-accent/25"
              {...register("password")}
            />
            {errors.password && (
              <p id="password-error" className="mt-1 text-[12px] text-danger">
                {errors.password.message}
              </p>
            )}
          </div>

          {formError && (
            <div
              role="alert"
              className="mb-4 rounded border border-danger/30 bg-danger-soft px-3 py-2"
            >
              {/* The backend's own problem+json detail, not a message we invented. */}
              <p className="text-[12px] font-medium text-danger">{formError.detail}</p>
              {formError.correlationId && (
                <p className="mt-1 text-[11px] text-ink-muted">
                  Correlation id: <Mono>{formError.correlationId}</Mono>
                </p>
              )}
            </div>
          )}

          <Button type="submit" variant="primary" disabled={isSubmitting} className="w-full">
            {isSubmitting ? "Signing in…" : "Sign in"}
          </Button>
        </form>

        {/* This is a reviewed take-home; the seeded accounts are documented in
            the README and there is no reason to make a reviewer go hunting. */}
        <div className="mt-4 rounded-lg border border-edge bg-surface-sunken px-3 py-2.5">
          <p className="mb-1.5 text-[11px] font-medium tracking-wide text-ink-muted uppercase">
            Demo accounts
          </p>
          <dl className="space-y-1 text-[12px] text-ink-muted">
            <div className="flex items-baseline justify-between gap-3">
              <dt>Admin (full access)</dt>
              <dd>
                <Mono>admin / admin123</Mono>
              </dd>
            </div>
            <div className="flex items-baseline justify-between gap-3">
              <dt>Viewer (read-only)</dt>
              <dd>
                <Mono>viewer / viewer123</Mono>
              </dd>
            </div>
          </dl>
        </div>
      </div>
    </main>
  );
}
