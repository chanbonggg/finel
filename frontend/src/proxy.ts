// src/proxy.ts
import { NextRequest, NextResponse } from 'next/server';
import { adminRoutes, adminSegment } from '@/lib/admin-routes';
import { getSiteUrl } from '@/lib/site-url';

const publicHosts = new Set(['www.finel.co.kr', 'finel.co.kr', new URL(getSiteUrl()).hostname.replace(/\.$/, '')]);
const internalRoot = '/' + adminSegment;
const robotsHeader = { 'X-Robots-Tag': 'noindex, nofollow' };
const adminPageHeaders = { ...robotsHeader, 'Cache-Control': 'private, no-store' };

function isAdminHost(request: NextRequest) {
  const hostname = process.env.ADMIN_HOST?.toLowerCase();
  if (!hostname || publicHosts.has(hostname) || hostname.length > 253 || !hostname.includes('.')) return false;
  const labels = hostname.split('.');
  if (labels.some(label => !/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(label))) return false;
  if (!/^[a-z]{2,}$/.test(labels.at(-1)!)) return false;

  return request.headers.get('host')?.toLowerCase().replace(/:\d+$/, '') === hostname;
}

const proxyDebugEnabled = process.env.AUTH_DEBUG_LOGGING === 'true';

function logProxyDebug(event: string, details: Record<string, unknown> = {}) {
  if (!proxyDebugEnabled) return;
  console.info('[finel:auth-proxy]', { event, ...details });
}

function notFound(request: NextRequest, admin: boolean) {
  const destination = admin ? internalRoot + '/missing' : '/_not-found';
  return NextResponse.rewrite(new URL(destination, request.url), {
    status: 404,
    headers: admin ? adminPageHeaders : { 'Cache-Control': 'private, no-cache, no-store, max-age=0, must-revalidate' },
  });
}

export async function proxy(request: NextRequest) {
  const { pathname } = request.nextUrl;
  // App Router only. Next can resolve these aliases after proxy.ts has run.
  if (pathname.startsWith('/_next/data/')) {
    return new NextResponse(null, { status: 404, headers: isAdminHost(request) ? robotsHeader : undefined });
  }

  if (!isAdminHost(request)) {
    if (pathname !== '/' && pathname.endsWith('/')) {
      const canonical = new URL(request.url);
      canonical.pathname = pathname.slice(0, -1);
      return NextResponse.redirect(canonical, 308);
    }
    if (pathname.startsWith(internalRoot) || pathname === adminRoutes.login) {
      return notFound(request, false);
    }
    return NextResponse.next();
  }

  if (pathname.startsWith('/_next/') || pathname === '/favicon.ico' || pathname.startsWith('/api/')) {
    return NextResponse.next({ headers: robotsHeader });
  }
  if (pathname === '/robots.txt') {
    return new NextResponse('User-agent: *\nDisallow: /\n', { headers: robotsHeader });
  }
  if (pathname === adminRoutes.login + '/') {
    const login = new URL(request.url);
    login.pathname = adminRoutes.login;
    return NextResponse.redirect(login, { status: 308, headers: robotsHeader });
  }
  if (pathname !== adminRoutes.home && pathname !== adminRoutes.login) {
    return notFound(request, true);
  }

  // 관리자 호스트의 목록(/)에 접근할 때만 Spring에서 인증을 확인한다.
  if (pathname === adminRoutes.home) {
    try {
      const baseUrl = (process.env.SERVER_API_BASE_URL ?? process.env.NEXT_PUBLIC_API_BASE_URL)?.trim().replace(/\/+$/, '');
      const authCookiePresent = request.cookies.has('auth_token');
      if (!baseUrl) {
        logProxyDebug('verify-configuration-missing', { pathname, authCookiePresent });
        throw new Error('Spring API base URL is not configured');
      }
      if (!authCookiePresent) throw new Error('Authentication cookie is missing');
      logProxyDebug('verify-request-start', { pathname, authCookiePresent, apiConfigured: true });
      const verify = await fetch(`${baseUrl}/api/auth/verify`, {
        headers: { cookie: request.headers.get('cookie') ?? '' },
        cache: 'no-store',
        redirect: 'manual',
        signal: AbortSignal.timeout(3000),
      });
      logProxyDebug('verify-response', { pathname, authCookiePresent, status: verify.status });
      if (verify.status !== 200) throw new Error('Authentication verification failed');
    } catch (error) {
      logProxyDebug('verify-failed', {
        pathname,
        errorType: error instanceof Error ? error.name : typeof error,
        message: error instanceof Error ? error.message : String(error),
      });
      return NextResponse.redirect(new URL(adminRoutes.login, request.url), {
        headers: adminPageHeaders,
      });
    }
  }

  const destination = new URL(request.url);
  destination.pathname = pathname === adminRoutes.home ? internalRoot : internalRoot + adminRoutes.login;
  return NextResponse.rewrite(destination, { headers: adminPageHeaders });
}
