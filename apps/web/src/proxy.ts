import { NextResponse, type NextRequest } from "next/server.js";

const LOOPBACK_HOST = /^(?:localhost|127\.0\.0\.1)(?::\d{1,5})?$/i;

function isAllowedHost(host: string): boolean {
  if (LOOPBACK_HOST.test(host)) return true;
  if (process.env.NODE_ENV !== "production") return false;
  const hostname = (host.split(":")[0] ?? "").toLowerCase();
  if (hostname.endsWith(".vercel.app")) return true;
  const configured = (process.env.ALLOWED_HOSTS ?? "")
    .split(",")
    .map((h) => h.trim().toLowerCase())
    .filter(Boolean);
  return configured.includes(hostname);
}

export function proxy(request: NextRequest) {
  const host = request.headers.get("host") ?? "";
  if (!isAllowedHost(host)) {
    return new NextResponse("Invalid host", { status: 403 });
  }
  return NextResponse.next();
}

export const config = {
  matcher: ["/api/:path*", "/oauth2/:path*", "/login/oauth2/:path*", "/logout"],
};
