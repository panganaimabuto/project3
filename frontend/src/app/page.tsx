import { redirect } from "next/navigation";

/**
 * There is no marketing surface here. The root is the jobs list; unauthenticated
 * visitors bounce from there to /login.
 */
export default function Home() {
  redirect("/jobs");
}
