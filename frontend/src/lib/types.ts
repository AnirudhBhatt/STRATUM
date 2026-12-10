/**
 * Response shapes of the STRATUM API, taken from the running backend (Phase 8). Fields the API omits when null are
 * optional here, because the server is configured with non_null JSON inclusion.
 */

export interface PageInfo {
  number: number;
  size: number;
  totalItems: number;
  totalPages: number;
}

export interface Page<T> {
  items: T[];
  page: PageInfo;
}

export interface Failure {
  code: string;
  failureClass: 'TRANSIENT' | 'PERMANENT' | string;
  message: string;
}

export const transactionStatuses = [
  'CREATED', 'VALIDATING', 'PROCESSING', 'COMPLETED', 'FAILED', 'COMPENSATING', 'COMPENSATED', 'PENDING_RECOVERY',
] as const;
export type TransactionStatus = (typeof transactionStatuses)[number];
export const finalStatuses: ReadonlySet<string> = new Set(['COMPLETED', 'FAILED', 'COMPENSATED']);

export const scenarios = [
  { value: 'PAYMENT_DECLINED', label: 'Payment declined', detail: 'The simulated processor refuses the card. Earlier steps are undone.' },
  { value: 'INVENTORY_FAILURE', label: 'Inventory failure', detail: 'Stock cannot be reserved. Payment is voided and the order cancelled.' },
  { value: 'COMPENSATION_FAILURE', label: 'Compensation failure', detail: 'The undo of the payment fails for its first three attempts, so the transaction is parked for recovery.' },
  { value: 'SLOW_PAYMENT', label: 'Slow payment', detail: 'The payment step answers slowly, close to its timeout.' },
  { value: 'TRANSIENT_INVENTORY_OUTAGE', label: 'Transient inventory outage', detail: 'Inventory fails briefly, then recovers on retry.' },
] as const;

export interface TransactionSummary {
  id: string;
  reference: string;
  type: string;
  status: TransactionStatus;
  customerRef: string;
  amount: number;
  currency: string;
  createdAt: string;
  updatedAt: string;
  durationMs?: number;
  stepCount: number;
  failure?: Failure;
  scenario?: string;
}

export interface Step {
  sequence: number;
  stepType: string;
  serviceCode: string;
  status: string;
  compensable: boolean;
  attempts: number;
  startedAt?: string;
  completedAt?: string;
  durationMs?: number;
  failure?: Failure;
  compensationAttempts: number;
  compensatedAt?: string;
  output?: Record<string, unknown>;
}

export interface TransactionDetail extends Omit<TransactionSummary, 'stepCount'> {
  customerName?: string;
  correlationId: string;
  request: {
    items: { sku: string; name?: string; quantity: number; unitPrice?: number }[];
    payment: { tokenRef: string };
  };
  startedAt?: string;
  completedAt?: string;
  recoveryAttempts: number;
  allowedTransitions: string[];
  steps: Step[];
}

export interface TimelineEntry {
  at: string;
  kind: string;
  title: string;
  detail?: string;
  status?: string;
}

export interface RecoveryAttempt {
  id: string;
  transactionId: string;
  trigger: 'AUTOMATIC' | 'MANUAL';
  action: 'RESUME' | 'COMPENSATE' | 'RETRY_STEP';
  fromStatus: string;
  outcome?: 'SUCCEEDED' | 'FAILED' | 'REJECTED' | string;
  reason?: string;
  requestedBy?: string;
  startedAt: string;
  finishedAt?: string;
}

export interface RecoveryAccepted {
  transactionId: string;
  attemptId: string;
  action: string;
  from: string;
}

export interface Catalogue {
  customers: { ref: string; name: string; status: string; creditLimit: number }[];
  products: { sku: string; name: string; unitPrice: number; digital: boolean; available?: number }[];
}

export interface CreateTransactionBody {
  type: string;
  customerRef: string;
  items: { sku: string; quantity: number }[];
  payment: { tokenRef: string };
  scenario?: string;
}

export interface ConsumedEvent {
  id: string;
  eventId: string;
  eventType: string;
  topic: string;
  partition?: number;
  offset?: number;
  consumer: string;
  transactionId?: string;
  correlationId?: string;
  status: string;
  attempt: number;
  lagMs?: number;
  error?: string;
  occurredAt: string;
  recordedAt: string;
}

export interface EventDetail {
  eventId: string;
  eventType: string;
  topic: string;
  publishStatus?: string;
  publishAttempts?: number;
  createdAt?: string;
  publishedAt?: string;
  envelope?: Record<string, unknown>;
  processing: ConsumedEvent[];
}

export interface DeadLetter {
  id: string;
  eventId?: string;
  originalTopic: string;
  consumer: string;
  errorClass?: string;
  errorMessage?: string;
  attempts: number;
  status: 'OPEN' | 'REPLAYED' | 'DISCARDED';
  deadLetteredAt: string;
  resolvedAt?: string;
  payload?: unknown;
}

export interface OutboxSummary {
  pending: number;
  failed: number;
  publishedLastHour: number;
  oldestPendingAgeMs?: number;
  oldestFailureReason?: string;
}

export interface FaultProfile {
  mode: 'NORMAL' | 'DEGRADED' | 'DOWN';
  errorRate?: number;
  latencyMs?: number;
  latencyJitterMs?: number;
}

export interface ServiceWindow {
  requests: number;
  errors: number;
  throughputPerSecond: number;
  errorRate?: number;
  p50Ms?: number;
  p95Ms?: number;
  p99Ms?: number;
  start: string;
  end: string;
}

export interface Service {
  code: string;
  name: string;
  description: string;
  simulated: boolean;
  status: string;
  circuitState: string;
  faultProfile: FaultProfile;
  lastWindow?: ServiceWindow;
  updatedAt: string;
}

export interface HealthPoint {
  serviceCode: string;
  status: string;
  circuitState: string;
  requests: number;
  errors: number;
  windowStart: string;
  windowEnd: string;
}

export interface MetricPoint {
  at: string;
  throughputPerSecond: number;
  errorRate?: number;
  p50Ms?: number;
  p95Ms?: number;
  p99Ms?: number;
}

export interface RetryPolicy {
  serviceCode: string;
  maxAttempts: number;
  initialBackoffMs: number;
  backoffMultiplier: number;
  maxBackoffMs: number;
  timeoutMs: number;
}

export interface Percentiles {
  p50Ms?: number;
  p95Ms?: number;
  p99Ms?: number;
  sampleSize: number;
}

export interface AnalyticsOverview {
  from: string;
  to: string;
  accepted: number;
  byStatus: Record<string, number>;
  finished: number;
  successRate?: number;
  throughputPerMinute: number;
  duration: Percentiles;
  pendingRecoveryNow: number;
  inFlightNow: number;
  openDeadLetters: number;
  outboxPending: number;
  openAlerts: number;
  alertsBySeverity: Record<string, number>;
}

export interface ThroughputPoint {
  bucketStart: string;
  accepted: number;
  completed: number;
  failed: number;
  compensated: number;
}

export interface LatencyPoint extends Percentiles {
  bucketStart: string;
}

export interface Latency {
  overall: Percentiles;
  series: LatencyPoint[];
  bySteps: (Percentiles & { stepType: string; serviceCode: string })[];
}

export interface FailureRates {
  finished: number;
  failedOrCompensated: number;
  failureRate?: number;
  byFailure: { stepType: string; serviceCode: string; failureCode: string; failureClass: string; count: number }[];
  retries: { stepType: string; executions: number; retriedExecutions: number; extraAttempts: number }[];
}

export interface RecoveryStats {
  attempts: number;
  succeeded: number;
  failed: number;
  rejected: number;
  inFlight: number;
  successRate?: number;
  timeToRecover: Percentiles;
  breakdown: { trigger: string; action: string; outcome: string; count: number }[];
}

export const alertStatuses = ['OPEN', 'ACKNOWLEDGED', 'INVESTIGATING', 'RESOLVED'] as const;
export type AlertStatus = (typeof alertStatuses)[number];
export const alertSeverities = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'] as const;

export interface Alert {
  id: string;
  ruleCode: string;
  severity: string;
  category: string;
  title: string;
  description: string;
  investigation?: string;
  serviceCode?: string;
  transactionId?: string;
  transactionReference?: string;
  status: AlertStatus;
  evidence?: Record<string, unknown>;
  assigneeId?: string;
  assigneeName?: string;
  firstSeenAt: string;
  lastSeenAt: string;
  resolvedAt?: string;
  occurrences: number;
  version: number;
}

export interface AlertDetail {
  alert: Alert;
  history: { at: string; fromStatus?: string; toStatus: string; note?: string; actorId?: string; actorName?: string }[];
  allowedTransitions: AlertStatus[];
}

export interface AuditEntry {
  id: string;
  occurredAt: string;
  actorType: string;
  actorId?: string;
  action: string;
  resourceType: string;
  resourceId?: string;
  correlationId?: string;
  traceId?: string;
  details?: Record<string, unknown>;
  ipAddress?: string;
}

export interface AdminUser {
  id: string;
  email: string;
  displayName: string;
  roles: string[];
  enabled: boolean;
  locked: boolean;
  lastLoginAt?: string;
  createdAt: string;
}

export interface Role {
  code: string;
  name: string;
  description: string;
  permissions: string[];
}
