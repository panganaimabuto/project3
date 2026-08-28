"use client";

import { useEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { apiFetch, ApiError } from "@/lib/api/client";
import type {
  ChatAvailability,
  ChatReply,
  ChatTurn,
  ProposedAction,
} from "@/lib/api/types";
import { EmptyState, SectionHeading, controlClassName } from "@/components/ui";

/** A turn plus the presentation-only details the transcript shows. */
interface Message extends ChatTurn {
  id: string;
  toolsUsed?: string[];
  action?: ProposedAction | null;
  /** Set once the operator has decided, so a card cannot be actioned twice. */
  outcome?: "applied" | "dismissed" | "failed";
  outcomeDetail?: string;
}

const SUGGESTIONS = [
  "Which jobs failed most recently?",
  "What is scheduled to run next?",
  "How is the scheduler doing right now?",
  "Disable the nightly export job",
];

/**
 * Operations chat.
 *
 * <p>The transcript is held here and replayed to the server, which is stateless.
 * That keeps a conversation from outliving the tab it was typed in, and means no
 * chat history is persisted anywhere.
 *
 * <p>The important behaviour is the confirmation card. When the assistant
 * proposes a change, this renders it with its consequence spelled out, and on
 * confirm calls the ordinary REST endpoint the proposal names — the same one the
 * equivalent button uses, with the operator's own cookie. The assistant never
 * applies anything, and there is no endpoint that would let it.
 */
export default function OpsChat({ embedded = false }: { embedded?: boolean }) {
  const [messages, setMessages] = useState<Message[]>([]);
  const [input, setInput] = useState("");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const endRef = useRef<HTMLDivElement>(null);

  const availability = useQuery({
    queryKey: ["chat", "availability"],
    queryFn: () => apiFetch<ChatAvailability>("/api/v1/ai/chat/availability"),
    staleTime: 60_000,
  });

  useEffect(() => {
    endRef.current?.scrollIntoView({ behavior: "smooth" });
  }, [messages, pending]);

  async function send(text: string) {
    const trimmed = text.trim();
    if (!trimmed || pending) return;

    const userMessage: Message = { id: crypto.randomUUID(), role: "user", content: trimmed };
    // Only role and content are replayed; the presentation fields stay local.
    const history: ChatTurn[] = messages
      .slice(-10)
      .map(({ role, content }) => ({ role, content }));

    setMessages((prev) => [...prev, userMessage]);
    setInput("");
    setPending(true);
    setError(null);

    try {
      const reply = await apiFetch<ChatReply>("/api/v1/ai/chat", {
        method: "POST",
        body: { message: trimmed, history },
      });
      setMessages((prev) => [
        ...prev,
        {
          id: crypto.randomUUID(),
          role: "assistant",
          content: reply.reply,
          toolsUsed: reply.toolsUsed,
          action: reply.proposedAction,
        },
      ]);
    } catch (err) {
      const apiError = err instanceof ApiError ? err : null;
      setError(
        apiError?.detail ??
          "The assistant is unavailable. The rest of the console is unaffected.",
      );
    } finally {
      setPending(false);
    }
  }

  /** Applies a proposal through the normal API, exactly as a button would. */
  async function confirm(message: Message) {
    const action = message.action;
    if (!action) return;

    setPending(true);
    try {
      await apiFetch(action.path, {
        method: action.method,
        ...(action.body ? { body: action.body } : {}),
      });
      markOutcome(message.id, "applied", "Applied.");
    } catch (err) {
      const apiError = err instanceof ApiError ? err : null;
      // A VIEWER confirming still gets a 403 here, because the endpoint decides.
      markOutcome(
        message.id,
        "failed",
        apiError?.detail ?? "The change could not be applied.",
      );
    } finally {
      setPending(false);
    }
  }

  function markOutcome(id: string, outcome: Message["outcome"], detail: string) {
    setMessages((prev) =>
      prev.map((m) => (m.id === id ? { ...m, outcome, outcomeDetail: detail } : m)),
    );
  }

  if (availability.data && !availability.data.available) {
    return (
      <div className={embedded ? "p-3" : "mx-auto max-w-3xl"}>
        <SectionHeading title="Assistant" />
        <EmptyState
          title="No AI provider is configured"
          hint={availability.data.reason}
        />
      </div>
    );
  }

  return (
    <div
      className={
        embedded
          ? "flex h-full min-h-0 flex-col"
          : "mx-auto flex h-[calc(100vh-9rem)] max-w-3xl flex-col"
      }
    >
      {embedded ? null : (
        <div className="mb-3">
          <h1 className="text-[19px] font-semibold">Assistant</h1>
          <p className="text-[13px] text-muted">
            Ask about jobs and executions. Changes are always proposed for you to confirm —
            the assistant cannot apply anything itself.
          </p>
        </div>
      )}

      <div className="min-h-0 flex-1 space-y-3 overflow-y-auto rounded-md border border-line bg-raised p-3">
        {messages.length === 0 ? (
          <div className="py-8 text-center">
            <p className="text-[13px] text-muted">Try one of these:</p>
            <div className="mt-3 flex flex-wrap justify-center gap-2">
              {SUGGESTIONS.map((s) => (
                <button
                  key={s}
                  type="button"
                  onClick={() => send(s)}
                  className="rounded-full border border-line px-3 py-1.5 text-[13px] hover:border-accent"
                >
                  {s}
                </button>
              ))}
            </div>
          </div>
        ) : null}

        {messages.map((m) => (
          <div key={m.id} data-testid={`msg-${m.role}`}>
            <div
              className={
                m.role === "user"
                  ? "ml-auto max-w-[85%] rounded-lg bg-accent px-3 py-2 text-[13px] text-white"
                  : "max-w-[95%] rounded-lg border border-line bg-sunken px-3 py-2 text-[13px]"
              }
            >
              <p className="whitespace-pre-wrap">{m.content}</p>

              {m.toolsUsed && m.toolsUsed.length > 0 ? (
                <p className="mt-2 flex flex-wrap gap-1">
                  {m.toolsUsed.map((t) => (
                    <span
                      key={t}
                      className="rounded bg-raised px-1.5 py-0.5 font-mono text-[11px] text-muted"
                      title="Tool the assistant called against the scheduler's own API"
                    >
                      {t}
                    </span>
                  ))}
                </p>
              ) : null}
            </div>

            {m.action ? (
              <div
                className="mt-2 max-w-[95%] rounded-lg border border-accent/50 bg-accent/5 p-3"
                data-testid="proposed-action"
              >
                <p className="text-[11px] font-medium uppercase tracking-wide text-accent">
                  Confirmation required — nothing has happened
                </p>
                <p className="mt-1 text-[14px] font-medium">{m.action.summary}</p>
                <p className="mt-1 text-[13px] text-muted">{m.action.consequence}</p>
                <p className="mt-2 font-mono text-[11px] text-muted">
                  {m.action.method} {m.action.path}
                </p>

                {m.outcome ? (
                  <p
                    className={`mt-2 text-[13px] ${
                      m.outcome === "failed" ? "text-danger" : "text-muted"
                    }`}
                    data-testid="action-outcome"
                  >
                    {m.outcomeDetail}
                  </p>
                ) : (
                  <div className="mt-3 flex gap-2">
                    <button
                      type="button"
                      onClick={() => confirm(m)}
                      disabled={pending}
                      className="rounded-md bg-accent px-3 py-1.5 text-[13px] font-medium text-white disabled:opacity-50"
                    >
                      Confirm
                    </button>
                    <button
                      type="button"
                      onClick={() => markOutcome(m.id, "dismissed", "Dismissed.")}
                      className="rounded-md border border-line px-3 py-1.5 text-[13px]"
                    >
                      Dismiss
                    </button>
                  </div>
                )}
              </div>
            ) : null}
          </div>
        ))}

        {pending ? <p className="text-[13px] text-muted">Thinking…</p> : null}
        {error ? (
          <p role="alert" className="rounded-md border border-line bg-sunken p-2 text-[13px]">
            {error}
          </p>
        ) : null}
        <div ref={endRef} />
      </div>

      <form
        className="mt-3 flex gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          send(input);
        }}
      >
        <input
          value={input}
          onChange={(e) => setInput(e.target.value)}
          maxLength={1000}
          placeholder="Ask about jobs, executions or the schedule…"
          aria-label="Message the assistant"
          className={controlClassName}
        />
        <button
          type="submit"
          disabled={pending || input.trim().length === 0}
          className="rounded-md bg-accent px-4 py-2 text-[13px] font-medium text-white disabled:opacity-50"
        >
          Send
        </button>
      </form>
    </div>
  );
}
