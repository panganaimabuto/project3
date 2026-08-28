import type { NextConfig } from "next";

const config: NextConfig = {
  // Emits a self-contained server bundle for a small runtime image.
  output: "standalone",
  reactStrictMode: true,
  poweredByHeader: false,
};

export default config;
