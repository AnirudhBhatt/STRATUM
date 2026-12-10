/**
 * HTTP client for the STRATUM API.
 *
 * The access token is held in memory only (never localStorage). The refresh token is an HttpOnly cookie scoped to
 * /api/v1/auth, so scripts cannot read it. On a 401 the client refreshes once, de-duplicating concurrent refreshes,
 * then retries the original request. Errors are surfaced as {@link ApiError} built from the API's RFC 9457 body.
 */

export interface AuthenticatedUser {
  id: string;
  email: string;
  displayName: string;
  roles: string[];
  permissions: string[];
}

export interface Session {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  expiresAt: string;
  user: AuthenticatedUser;
}

export interface FieldViolation {
  field: string;
  message: string;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly title: string;
  readonly correlationId: string | undefined;
  readonly fieldErrors: FieldViolation[];

  constructor(status: number, code: string, title: string, detail: string, correlationId?: string, fieldErrors: FieldViolation[] = []) {
    super(detail);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.title = title;
    this.correlationId = correlationId;
    this.fieldErrors = fieldErrors;
  }
}

type SessionListener = (session: Session | null) => void;

let accessToken: string | null = null;
let refreshInFlight: Promise<Session | null> | null = null;
const listeners = new Set<SessionListener>();

export function setSession(session: Session | null): void {
  accessToken = session?.accessToken ?? null;
  listeners.forEach((listener) => listener(session));
}

export function onSessionChange(listener: SessionListener): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

async function toApiError(response: Response): Promise<ApiError> {
  const type = response.headers.get('content-type') ?? '';
  if (type.includes('json')) {
    try {
      const body = (await response.json()) as Record<string, unknown>;
      return new ApiError(
        response.status,
        typeof body.code === 'string' ? body.code : 'HTTP_' + response.status,
        typeof body.title === 'string' ? body.title : response.statusText,
        typeof body.detail === 'string' ? body.detail : 'The request failed.',
        typeof body.correlationId === 'string' ? body.correlationId : undefined,
        Array.isArray(body.errors) ? (body.errors as FieldViolation[]) : [],
      );
    } catch {
      // fall through to the generic error
    }
  }
  const unreachable = response.status === 502 || response.status === 503 || response.status === 504;
  return new ApiError(
    response.status,
    unreachable ? 'API_UNREACHABLE' : 'HTTP_' + response.status,
    unreachable ? 'API unreachable' : response.statusText || 'Request failed',
    unreachable ? 'The STRATUM API did not respond. Check that the backend is running.' : 'The request failed.',
  );
}

/** Exchanges the refresh cookie for a new session. Resolves to null when there is no valid session. */
export function refreshSession(): Promise<Session | null> {
  refreshInFlight ??= (async () => {
    try {
      const response = await fetch('/api/v1/auth/refresh', { method: 'POST', credentials: 'same-origin' });
      if (!response.ok) {
        if (response.status === 401 || response.status === 400) {
          setSession(null);
          return null;
        }
        throw await toApiError(response);
      }
      const session = (await response.json()) as Session;
      setSession(session);
      return session;
    } finally {
      refreshInFlight = null;
    }
  })();
  return refreshInFlight;
}

export interface RequestOptions extends Omit<RequestInit, 'body'> {
  body?: unknown;
  /** Skip the refresh-and-retry on 401 (used by the auth endpoints themselves). */
  noRefresh?: boolean;
}

export async function api<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { body, noRefresh, headers, ...init } = options;
  const send = () => {
    const h = new Headers(headers);
    h.set('Accept', 'application/json, application/problem+json');
    if (body !== undefined) h.set('Content-Type', 'application/json');
    if (accessToken) h.set('Authorization', 'Bearer ' + accessToken);
    return fetch(path, {
      ...init,
      headers: h,
      credentials: 'same-origin',
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  };

  let response: Response;
  try {
    response = await send();
  } catch {
    throw new ApiError(0, 'NETWORK_ERROR', 'Network error', 'Could not reach the STRATUM API. Check your connection.');
  }

  if (response.status === 401 && !noRefresh) {
    const session = await refreshSession();
    if (session) response = await send();
  }
  if (!response.ok) throw await toApiError(response);
  if (response.status === 204) return undefined as T;
  return (await response.json()) as T;
}

export const authApi = {
  login: async (email: string, password: string) => {
    const session = await api<Session>('/api/v1/auth/login', { method: 'POST', body: { email, password }, noRefresh: true });
    setSession(session);
    return session;
  },
  logout: async () => {
    try {
      await api<void>('/api/v1/auth/logout', { method: 'POST', noRefresh: true });
    } finally {
      setSession(null);
    }
  },
};
