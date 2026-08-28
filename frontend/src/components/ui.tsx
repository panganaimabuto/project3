import type { ButtonHTMLAttributes, ReactNode } from "react";
import clsx from "clsx";
import { ApiError } from "@/lib/api/client";

/**
 * The small shared vocabulary this console is built from. Deliberately a handful
 * of primitives rather than a component library: an ops UI needs consistent
 * density and status colour far more than it needs breadth.
 */

type Tone = "neutral" | "ok" | "warn" | "danger" | "info" | "accent";

const TONE_CLASSES: Record<Tone, string> = {
  neutral: "bg-idle-soft text-ink-muted ring-edge",
  ok: "bg-ok-soft text-ok ring-ok/25",
  warn: "bg-warn-soft text-warn ring-warn/25",
  danger: "bg-danger-soft text-danger ring-danger/25",
  info: "bg-info-soft text-info ring-info/25",
  accent: "bg-accent-soft text-accent-text ring-accent/25",
};

export function Badge({
  tone = "neutral",
  children,
  className,
}: {
  tone?: Tone;
  children: ReactNode;
  className?: string;
}) {
  return (
    <span
      className={clsx(
        "inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] font-medium",
        "leading-4 whitespace-nowrap ring-1 ring-inset",
        TONE_CLASSES[tone],
        className,
      )}
    >
      {children}
    </span>
  );
}

/** A filled status dot. Pairs with Badge for at-a-glance row scanning. */
export function StatusDot({ tone = "neutral" }: { tone?: Tone }) {
  const color: Record<Tone, string> = {
    neutral: "bg-idle",
    ok: "bg-ok",
    warn: "bg-warn",
    danger: "bg-danger",
    info: "bg-info",
    accent: "bg-accent",
  };
  return <span className={clsx("size-1.5 shrink-0 rounded-full", color[tone])} aria-hidden />;
}

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "primary" | "secondary" | "ghost" | "danger";
  size?: "sm" | "md";
};

export function Button({
  variant = "secondary",
  size = "md",
  className,
  ...props
}: ButtonProps) {
  return (
    <button
      {...props}
      className={clsx(
        "inline-flex items-center justify-center gap-1.5 rounded font-medium",
        "transition-colors disabled:cursor-not-allowed disabled:opacity-50",
        size === "sm" ? "h-7 px-2 text-[12px]" : "h-8 px-3 text-[13px]",
        variant === "primary" &&
          "bg-accent text-white hover:bg-accent-hover",
        variant === "secondary" &&
          "bg-surface text-ink ring-1 ring-inset ring-edge-strong hover:bg-surface-hover",
        variant === "ghost" && "text-ink-muted hover:bg-surface-hover hover:text-ink",
        variant === "danger" && "bg-danger text-white hover:bg-danger-hover",
        className,
      )}
    />
  );
}

/** Monospaced inline code -- cron expressions, ids, correlation ids. */
export function Mono({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <code className={clsx("font-mono text-[12px] tracking-tight", className)}>{children}</code>
  );
}

export function Card({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <div
      className={clsx(
        "rounded-lg border border-edge bg-surface shadow-[0_1px_2px_rgb(0_0_0/0.04)]",
        className,
      )}
    >
      {children}
    </div>
  );
}

/** A skeleton block. Width is passed by the caller so rows keep real shape. */
export function Skeleton({ className }: { className?: string }) {
  return <div className={clsx("skeleton h-3.5", className)} />;
}

/**
 * A determinate progress bar, used while an execution is RUNNING. Rendered as a
 * real progressbar role so the value is available to assistive tech -- a bare
 * div would announce nothing at all.
 */
export function ProgressBar({
  value,
  label,
  className,
}: {
  value: number | null | undefined;
  label?: string;
  className?: string;
}) {
  const pct = Math.max(0, Math.min(100, Math.round(value ?? 0)));
  return (
    <div
      role="progressbar"
      aria-valuenow={pct}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-label={label ?? "Execution progress"}
      className={clsx("h-1 w-full overflow-hidden rounded-full bg-idle-soft", className)}
    >
      <div
        className="h-full rounded-full bg-info transition-[width] duration-500 ease-out"
        style={{ width: `${pct}%` }}
      />
    </div>
  );
}

/** The shared input chrome. Exported so a bare <select> matches a <Input>. */
export const controlClassName =
  "h-8 w-full rounded border border-edge-strong bg-surface px-2 text-[13px] text-ink " +
  "outline-none focus:border-accent focus:ring-2 focus:ring-accent/25 " +
  "disabled:cursor-not-allowed disabled:opacity-60";

/**
 * A labelled form control with its hint and error message.
 *
 * The error is wired through `aria-describedby` by the caller passing the same
 * id to the control, so a validation failure is announced rather than merely
 * coloured red.
 */
export function Field({
  label,
  htmlFor,
  hint,
  error,
  required,
  children,
  className,
}: {
  label: string;
  htmlFor: string;
  hint?: ReactNode;
  error?: string;
  required?: boolean;
  children: ReactNode;
  className?: string;
}) {
  return (
    <div className={clsx("space-y-1", className)}>
      <label htmlFor={htmlFor} className="block text-[12px] font-medium text-ink">
        {label}
        {required && (
          <span className="ml-0.5 text-danger" aria-hidden>
            *
          </span>
        )}
      </label>
      {children}
      {hint && !error && <p className="text-[11px] text-ink-subtle">{hint}</p>}
      {error && (
        <p id={`${htmlFor}-error`} className="text-[11px] text-danger">
          {error}
        </p>
      )}
    </div>
  );
}

/** Section heading inside a Card. */
export function SectionHeading({
  title,
  action,
  description,
}: {
  title: string;
  description?: ReactNode;
  action?: ReactNode;
}) {
  return (
    <div className="flex items-start justify-between gap-3 border-b border-edge px-4 py-2.5">
      <div>
        <h2 className="text-[13px] font-semibold tracking-tight text-ink">{title}</h2>
        {description && <p className="mt-0.5 text-[11px] text-ink-subtle">{description}</p>}
      </div>
      {action}
    </div>
  );
}

/** A definition row. Ops screens are mostly label/value pairs. */
export function DetailRow({
  label,
  children,
  className,
}: {
  label: string;
  children: ReactNode;
  className?: string;
}) {
  return (
    <div className={clsx("flex flex-col gap-0.5 py-1.5", className)}>
      <dt className="text-[11px] tracking-wide text-ink-subtle uppercase">{label}</dt>
      <dd className="text-[13px] text-ink">{children}</dd>
    </div>
  );
}

/**
 * The error state, in the shape §10.4 requires everywhere: what failed, why,
 * the correlation id verbatim, and a retry. The id is the only thing that
 * connects this screen to a backend log line, so it is never swallowed.
 */
export function ErrorState({
  error,
  title,
  onRetry,
  retrying,
  className,
}: {
  error: unknown;
  title?: string;
  onRetry?: () => void;
  retrying?: boolean;
  className?: string;
}) {
  const apiError = error instanceof ApiError ? error : null;
  const detail =
    apiError?.detail ?? (error instanceof Error ? error.message : "Something went wrong.");

  return (
    <div role="alert" className={clsx("mx-auto max-w-md py-10 text-center", className)}>
      <p className="text-[14px] font-medium text-danger">
        {apiError?.title ?? title ?? "Could not load this view"}
      </p>
      <p className="mt-1 text-[12px] text-ink-muted">{detail}</p>
      {apiError?.correlationId && (
        <p className="mt-2 text-[11px] text-ink-subtle">
          Correlation id: <Mono>{apiError.correlationId}</Mono>
        </p>
      )}
      {onRetry && (
        <div className="mt-3.5">
          <Button size="sm" onClick={onRetry} disabled={retrying}>
            {retrying ? "Retrying…" : "Retry"}
          </Button>
        </div>
      )}
    </div>
  );
}

/** The empty state: what is absent, why that might be, and what to do next. */
export function EmptyState({
  title,
  hint,
  action,
  className,
}: {
  title: string;
  hint?: ReactNode;
  action?: ReactNode;
  className?: string;
}) {
  return (
    <div className={clsx("py-12 text-center", className)}>
      <p className="text-[14px] font-medium text-ink">{title}</p>
      {hint && <p className="mx-auto mt-1 max-w-sm text-[12px] text-ink-muted">{hint}</p>}
      {action && <div className="mt-3.5">{action}</div>}
    </div>
  );
}
