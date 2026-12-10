import { keepPreviousData, useMutation, useQuery, useQueryClient, type UseQueryOptions } from '@tanstack/react-query';
import { api } from './api';
import type {
  AdminUser, Alert, AlertDetail, AnalyticsOverview, AuditEntry, Catalogue, ConsumedEvent, CreateTransactionBody,
  DeadLetter, EventDetail, FailureRates, FaultProfile, HealthPoint, Latency, MetricPoint, OutboxSummary, Page,
  RecoveryAccepted, RecoveryAttempt, RecoveryStats, RetryPolicy, Role, Service, ThroughputPoint, TimelineEntry,
  TransactionDetail, TransactionSummary,
} from './types';
import { finalStatuses } from './types';

/** Builds `path?a=1&b=2`, dropping empty values and repeating keys for arrays (Spring binds them as a set). */
export function withQuery(path: string, params: Record<string, string | number | boolean | string[] | undefined | null>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') continue;
    if (Array.isArray(value)) value.forEach((v) => search.append(key, v));
    else search.set(key, String(value));
  }
  const qs = search.toString();
  return qs ? `${path}?${qs}` : path;
}

type Extra<T> = Omit<UseQueryOptions<T>, 'queryKey' | 'queryFn'>;

/** One GET, keyed by its URL so identical requests share a cache entry. */
export function useGet<T>(path: string | null, options: Extra<T> = {}) {
  return useQuery<T>({
    queryKey: [path],
    queryFn: () => api<T>(path!),
    enabled: path !== null && (options.enabled ?? true),
    ...options,
  });
}

const V1 = '/api/v1';
/** Live pages refresh on this interval; it matches the service-health window the backend records (15 s). */
export const LIVE_INTERVAL = 15_000;

// Transactions
export const useTransactions = (params: Record<string, string | number | boolean | string[] | undefined>) =>
  useGet<Page<TransactionSummary>>(withQuery(`${V1}/transactions`, params), { placeholderData: keepPreviousData, refetchInterval: LIVE_INTERVAL });
/** Polls every 1.5 s until the transaction reaches a final status. */
export const useTransaction = (id: string) =>
  useGet<TransactionDetail>(`${V1}/transactions/${id}`, {
    refetchInterval: (q) => (q.state.data && finalStatuses.has(q.state.data.status) ? false : 1500),
  });
export const useTimeline = (id: string, poll: boolean) =>
  useGet<TimelineEntry[]>(`${V1}/transactions/${id}/timeline`, { refetchInterval: poll ? 1500 : false });
export const useRecoveryAttempts = (id: string, poll: boolean) =>
  useGet<RecoveryAttempt[]>(`${V1}/transactions/${id}/recovery-attempts`, { refetchInterval: poll ? 3000 : false });
export const useTransactionEvents = (id: string, poll: boolean) =>
  useGet<Page<ConsumedEvent>>(withQuery(`${V1}/events`, { transactionId: id, size: 100 }), { refetchInterval: poll ? 3000 : false });
export const useCatalogue = (enabled: boolean) => useGet<Catalogue>(`${V1}/catalogue`, { enabled, staleTime: 30_000 });

// Events
export const useEvents = (params: Record<string, string | number | undefined>) =>
  useGet<Page<ConsumedEvent>>(withQuery(`${V1}/events`, params), { placeholderData: keepPreviousData, refetchInterval: LIVE_INTERVAL });
export const useEventDetail = (eventId: string | null) => useGet<EventDetail>(eventId ? `${V1}/events/${eventId}` : null);
export const useDeadLetters = (params: Record<string, string | number | undefined>) =>
  useGet<Page<DeadLetter>>(withQuery(`${V1}/events/dead-letter`, params), { placeholderData: keepPreviousData, refetchInterval: LIVE_INTERVAL });
export const useOutboxSummary = (enabled = true) =>
  useGet<OutboxSummary>(`${V1}/events/outbox/summary`, { enabled, refetchInterval: LIVE_INTERVAL });

// Services
export const useServices = (enabled = true) => useGet<Service[]>(`${V1}/services`, { enabled, refetchInterval: LIVE_INTERVAL });
export const useServiceHealth = (code: string | null, window: string) =>
  useGet<HealthPoint[]>(code ? withQuery(`${V1}/services/${code}/health`, { window }) : null, { refetchInterval: LIVE_INTERVAL });
export const useServiceMetrics = (code: string | null, window: string) =>
  useGet<MetricPoint[]>(code ? withQuery(`${V1}/services/${code}/metrics`, { window }) : null, { refetchInterval: LIVE_INTERVAL });
export const useRetryPolicies = () => useGet<RetryPolicy[]>(`${V1}/admin/retry-policies`);

// Analytics
export const useOverview = (window: string, enabled = true) =>
  useGet<AnalyticsOverview>(withQuery(`${V1}/analytics/overview`, { window }), { enabled, refetchInterval: LIVE_INTERVAL });
export const useThroughput = (window: string, bucket: string, enabled = true) =>
  useGet<ThroughputPoint[]>(withQuery(`${V1}/analytics/throughput`, { window, bucket }), { enabled, refetchInterval: LIVE_INTERVAL });
export const useLatency = (window: string, bucket: string) =>
  useGet<Latency>(withQuery(`${V1}/analytics/latency`, { window, bucket }), { refetchInterval: LIVE_INTERVAL });
export const useFailureRates = (window: string) =>
  useGet<FailureRates>(withQuery(`${V1}/analytics/failure-rates`, { window }), { refetchInterval: LIVE_INTERVAL });
export const useRecoveryStats = (window: string) =>
  useGet<RecoveryStats>(withQuery(`${V1}/analytics/recovery`, { window }), { refetchInterval: LIVE_INTERVAL });

// Alerts
export const useAlerts = (params: Record<string, string | number | string[] | undefined>, enabled = true) =>
  useGet<Page<Alert>>(withQuery(`${V1}/alerts`, params), { enabled, placeholderData: keepPreviousData, refetchInterval: LIVE_INTERVAL });
export const useAlert = (id: string | null) => useGet<AlertDetail>(id ? `${V1}/alerts/${id}` : null);

// Audit and administration
export const useAudit = (params: Record<string, string | number | undefined>) =>
  useGet<Page<AuditEntry>>(withQuery(`${V1}/audit-logs`, params), { placeholderData: keepPreviousData });
export const useUsers = () => useGet<AdminUser[]>(`${V1}/admin/users`);
export const useRoles = (enabled = true) => useGet<Role[]>(`${V1}/admin/roles`, { enabled, staleTime: 60_000 });

/** Invalidates every cached GET whose URL starts with one of the prefixes. */
function useInvalidate() {
  const client = useQueryClient();
  return (...prefixes: string[]) =>
    client.invalidateQueries({
      predicate: (q) => typeof q.queryKey[0] === 'string' && prefixes.some((p) => (q.queryKey[0] as string).startsWith(V1 + p)),
    });
}

/** Wraps a write so it refreshes the named sections when it succeeds. */
function useWrite<A, R>(send: (args: A) => Promise<R>, refresh: string[]) {
  const invalidate = useInvalidate();
  return useMutation<R, Error, A>({ mutationFn: send, onSuccess: () => invalidate(...refresh) });
}

export const useCreateTransaction = () =>
  useWrite(
    ({ body, key }: { body: CreateTransactionBody; key: string }) =>
      api<TransactionDetail>(`${V1}/transactions`, { method: 'POST', body, headers: { 'Idempotency-Key': key } }),
    ['/transactions', '/analytics'],
  );

export const useRetryTransaction = () =>
  useWrite((id: string) => api<RecoveryAccepted>(`${V1}/transactions/${id}/retry`, { method: 'POST' }), ['/transactions', '/analytics']);

export const useRecoverTransaction = () =>
  useWrite(
    ({ id, action, reason }: { id: string; action: 'RESUME' | 'COMPENSATE'; reason: string }) =>
      api<RecoveryAccepted>(`${V1}/transactions/${id}/recover`, { method: 'POST', body: { action, reason } }),
    ['/transactions', '/analytics'],
  );

export const useReplayDeadLetter = () =>
  useWrite((id: string) => api<unknown>(`${V1}/events/dead-letter/${id}/replay`, { method: 'POST' }), ['/events', '/analytics']);

export const useDiscardDeadLetter = () =>
  useWrite(
    ({ id, reason }: { id: string; reason: string }) =>
      api<unknown>(`${V1}/events/dead-letter/${id}/discard`, { method: 'POST', body: { reason } }),
    ['/events', '/analytics'],
  );

export const useSetFaultProfile = () =>
  useWrite(
    ({ code, profile }: { code: string; profile: FaultProfile }) =>
      api<Service>(`${V1}/services/${code}/fault-profile`, { method: 'PUT', body: profile }),
    ['/services'],
  );

export const useUpdateRetryPolicy = () =>
  useWrite(
    ({ serviceCode, ...body }: RetryPolicy) => api<RetryPolicy>(`${V1}/admin/retry-policies/${serviceCode}`, { method: 'PUT', body }),
    ['/admin/retry-policies'],
  );

export const useChangeAlertStatus = () =>
  useWrite(
    ({ id, status, note, version }: { id: string; status: string; note?: string; version: number }) =>
      api<AlertDetail>(`${V1}/alerts/${id}/status`, { method: 'PATCH', body: { status, note, version } }),
    ['/alerts', '/analytics'],
  );

export const useCreateUser = () =>
  useWrite(
    (body: { email: string; displayName: string; password: string; roles: string[] }) =>
      api<AdminUser>(`${V1}/admin/users`, { method: 'POST', body }),
    ['/admin/users'],
  );

export const useUpdateUser = () =>
  useWrite(
    ({ id, ...body }: { id: string; displayName?: string; roles?: string[]; enabled?: boolean; unlock?: boolean }) =>
      api<AdminUser>(`${V1}/admin/users/${id}`, { method: 'PATCH', body }),
    ['/admin/users'],
  );
