import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  reactCompiler: true,
  // Keep the original server origin for internal rewrites, including loopback IPs.
  skipProxyUrlNormalize: true,
  // Let proxy.ts handle trailing slashes according to the host.
  skipTrailingSlashRedirect: true,
  async rewrites() {
    const api = process.env.SERVER_API_BASE_URL?.replace(/\/+$/, "");
    return process.env.NODE_ENV === "development" && api
      ? [{ source: "/api/:path*", destination: `${api}/api/:path*` }]
      : [];
  },
  images: {
    unoptimized: true,
    remotePatterns: [
      {
        protocol: "https",
        hostname: "res.cloudinary.com",
      },
    ],
  },
};

export default nextConfig;
