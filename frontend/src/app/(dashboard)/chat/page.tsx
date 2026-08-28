import type { Metadata } from "next";
import OpsChat from "./OpsChat";

export const metadata: Metadata = {
  title: "Assistant · Job Scheduler Console",
};

export default function ChatPage() {
  return <OpsChat />;
}
