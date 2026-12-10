import { vi } from 'vitest';
import type { Session } from '@/lib/api';

export type Handler = (url: string, init: RequestInit) => Response | Promise<Response>;

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': status >= 400 ? 'application/problem+json' : 'application/json' },
  });
}

export function problem(status: number, code: string, detail: string): Response {
  return json({ status, title: code, code, detail, correlationId: 'corr-1' }, status);
}

/** Routes fetch calls to "METHOD path" handlers; unmatched calls fail the test loudly. */
export function mockFetch(routes: Record<string, Handler>) {
  const spy = vi.fn(async (input: RequestInfo | URL, init: RequestInit = {}) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.pathname : input.url;
    const key = `${(init.method ?? 'GET').toUpperCase()} ${url}`;
    const handler = routes[key];
    if (!handler) throw new Error(`Unexpected fetch: ${key}`);
    return handler(url, init);
  });
  vi.stubGlobal('fetch', spy);
  return spy;
}

export function session(permissions: string[], roles = ['VIEWER'], token = 'access-1'): Session {
  return {
    accessToken: token,
    tokenType: 'Bearer',
    expiresIn: 900,
    expiresAt: new Date(Date.now() + 900_000).toISOString(),
    user: { id: 'u-1', email: 'viewer@stratum.local', displayName: 'Vic Viewer', roles, permissions },
  };
}
