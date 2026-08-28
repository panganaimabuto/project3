"use client";

import { useState, type ReactNode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ApiError } from "@/lib/api/client";

/**
 * TanStack Query owns all server state in this app (§2). Defaults are tuned for
 * an operations console: data goes stale fast because job state changes
 * underneath us, but we do not retry errors the user needs to see.
 */
export default function QueryProvider({ children }: { children: ReactNode }) {
  // Created in state, not at module scope: a module-level client would be
  // shared across requests on the server and leak one user's cache into another.
  const [client] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            // A job's next-run time is only ever a few seconds from wrong.
            staleTime: 5_000,
            retry: (failureCount, error) => {
              // 4xx means the request was wrong, not unlucky. Retrying a 401
              // or a 403 just delays the redirect the user actually needs.
              if (error instanceof ApiError && error.status < 500) return false;
              return failureCount < 1;
            },
            refetchOnWindowFocus: true,
            // A hidden tab polling every 2s is pure waste (§10.3).
            refetchIntervalInBackground: false,
          },
          mutations: {
            retry: 0,
          },
        },
      }),
  );

  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}
