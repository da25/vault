import { NextResponse, type NextRequest } from "next/server.js";

export function proxy(request: NextRequest) {
  const host = request.headers.get("host") ?? "";
  if (!/^(?:localhost|127\.0\.0\.1)(?::\d{1,5})?$/i.test(host)) {
    return new NextResponse("Invalid host", { status: 403 });
  }
  return NextResponse.next();
}

export const config = {
  matcher: ["/api/:path*", "/oauth2/:path*", "/login/oauth2/:path*", "/logout"],
};
