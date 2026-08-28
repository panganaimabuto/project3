import type { Metadata, Viewport } from "next";
import type { ReactNode } from "react";
import QueryProvider from "@/components/QueryProvider";
import ToastProvider from "@/components/Toast";
import "./globals.css";

export const metadata: Metadata = {
  title: "Job Scheduler Console",
  description:
    "Operations console for the distributed job scheduler: schedules, executions and failures.",
};

export const viewport: Viewport = {
  width: "device-width",
  initialScale: 1,
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body className="min-h-full bg-canvas text-ink antialiased">
        <QueryProvider>
          {/* Inside the query provider: mutation callbacks raise toasts. */}
          <ToastProvider>{children}</ToastProvider>
        </QueryProvider>
      </body>
    </html>
  );
}
