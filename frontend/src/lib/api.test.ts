import { afterEach, describe, expect, it } from 'vitest';
import { api, ApiError, setSession } from './api';
import { json, mockFetch, problem, session } from '@/test/fetch';

afterEach(() => setSession(null));

describe('api client', () => {
  it('sends the in-memory access token as a bearer header', async () => {
    setSession(session([], [], 'token-a'));
    const fetch = mockFetch({ 'GET /api/v1/services': () => json([]) });
    await api('/api/v1/services');
    const headers = fetch.mock.calls[0]![1]!.headers as Headers;
    expect(headers.get('Authorization')).toBe('Bearer token-a');
  });

  it('refreshes once on 401 and retries the request with the new token', async () => {
    setSession(session([], [], 'expired'));
    let calls = 0;
    const fetch = mockFetch({
      'GET /api/v1/services': (_url, init) => {
        calls++;
        const auth = (init.headers as Headers).get('Authorization');
        return auth === 'Bearer fresh' ? json([{ code: 'PAYMENT' }]) : problem(401, 'UNAUTHENTICATED', 'Expired');
      },
      'POST /api/v1/auth/refresh': () => json(session([], [], 'fresh')),
    });
    await expect(api('/api/v1/services')).resolves.toEqual([{ code: 'PAYMENT' }]);
    expect(calls).toBe(2);
    expect(fetch.mock.calls.filter(([u]) => u === '/api/v1/auth/refresh')).toHaveLength(1);
  });

  it('shares one refresh between concurrent 401s', async () => {
    setSession(session([], [], 'expired'));
    let refreshes = 0;
    mockFetch({
      'GET /a': (_u, init) => ((init.headers as Headers).get('Authorization') === 'Bearer fresh' ? json(1) : problem(401, 'X', 'x')),
      'GET /b': (_u, init) => ((init.headers as Headers).get('Authorization') === 'Bearer fresh' ? json(2) : problem(401, 'X', 'x')),
      'POST /api/v1/auth/refresh': async () => {
        refreshes++;
        await new Promise((r) => setTimeout(r, 10));
        return json(session([], [], 'fresh'));
      },
    });
    await expect(Promise.all([api('/a'), api('/b')])).resolves.toEqual([1, 2]);
    expect(refreshes).toBe(1);
  });

  it('turns an RFC 9457 problem body into an ApiError with code and correlation id', async () => {
    mockFetch({ 'POST /api/v1/transactions/t1/recover': () => problem(409, 'RECOVERY_NOT_ALLOWED', 'Past the pivot') });
    const error = await api('/api/v1/transactions/t1/recover', { method: 'POST' }).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ status: 409, code: 'RECOVERY_NOT_ALLOWED', message: 'Past the pivot', correlationId: 'corr-1' });
  });

  it('reports an unreachable API as a network error instead of throwing a TypeError', async () => {
    mockFetch({ 'GET /x': () => { throw new TypeError('Failed to fetch'); } });
    await expect(api('/x')).rejects.toMatchObject({ code: 'NETWORK_ERROR', status: 0 });
  });

  it('gives up when the refresh cookie is no longer valid', async () => {
    setSession(session([], [], 'expired'));
    mockFetch({
      'GET /x': () => problem(401, 'UNAUTHENTICATED', 'Expired'),
      'POST /api/v1/auth/refresh': () => problem(401, 'INVALID_REFRESH_TOKEN', 'Session expired'),
    });
    await expect(api('/x')).rejects.toMatchObject({ status: 401 });
  });
});
