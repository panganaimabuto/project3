import type { ButtonHTMLAttributes, ReactNode } from "react";
import clsx from "clsx";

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
