import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App } from '@/app/App';
import { router } from '@/app/routes';
import { setSession } from '@/lib/api';
import { formatPercent, formatRate } from '@/lib/format';
import { withQuery } from '@/lib/queries';
import type { Alert, AlertDetail, Step, TransactionDetail } from '@/lib/types';
import { json, session } from '@/test/fetch';
import { recoveryOptions } from './transactions/TransactionDetailPage';

const ADMIN = [
  'TRANSACTION_READ', 'TRANSACTION_CREATE', 'TRANSACTION_RECOVER', 'SIMULATION_SCENARIO', 'EVENT_READ', 'EVENT_REPLAY',
  'SERVICE_READ', 'SERVICE_CONFIGURE', 'ALERT_READ', 'ALERT_MANAGE', 'ANALYTICS_READ', 'AUDIT_READ', 'USER_MANAGE',
];
const VIEWER = ['TRANSACTION_READ', 'SERVICE_READ', 'ALERT_READ', 'ANALYTICS_READ'];
const emptyPage = { items: [], page: { number: 0, size: 25, totalItems: 0, totalPages: 0 } };

type Call = { method: string; url: string; body?: unknown };

/** Routes every API call through one function; anything it does not answer gets an empty page. */
function mockApi(permissions: string[], answer: (call: Call) => Response | undefined) {
  const calls: Call[] = [];
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init: RequestInit = {}) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const call = { method: (init.method ?? 'GET').toUpperCase(), url, body: init.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    if (url === '/api/v1/auth/refresh') return json(session(permissions, ['ADMINISTRATOR']));
    return answer(call) ?? json(emptyPage);
  }));
  return calls;
}

beforeAll(async () => {
  await router.navigate('/overview');
});

afterEach(async () => {
  setSession(null);
  await router.navigate('/overview');
});

const step = (sequence: number, stepType: string, status: string, extra: Partial<Step> = {}): Step => ({
  sequence, stepType, serviceCode: stepType.split('_')[0]!, status, compensable: stepType !== 'CUSTOMER_VALIDATION',
  attempts: 1, compensationAttempts: 0, ...extra,
});

const parked: TransactionDetail = {
  id: 'tx-1', reference: 'STR-PARKED01', type: 'ORDER_FULFILLMENT', status: 'PENDING_RECOVERY', customerRef: 'CUS-10001',
  customerName: 'Northwind Studio', amount: 129, currency: 'USD', correlationId: 'corr-1',
  request: { items: [{ sku: 'STR-KBD-02', name: 'Keyboard', quantity: 1, unitPrice: 129 }], payment: { tokenRef: 'tok_sim_visa' } },
  createdAt: '2026-12-10T04:00:00Z', updatedAt: '2026-12-10T04:00:02Z', recoveryAttempts: 0, allowedTransitions: [],
  failure: { code: 'COMPENSATION_FAILED', failureClass: 'TRANSIENT', message: 'Compensation of PAYMENT_AUTHORIZATION failed' },
  scenario: 'COMPENSATION_FAILURE',
  steps: [
    step(1, 'CUSTOMER_VALIDATION', 'SUCCEEDED'),
    step(2, 'ORDER_CREATION', 'SUCCEEDED'),
    step(3, 'PAYMENT_AUTHORIZATION', 'COMPENSATION_FAILED', { compensationAttempts: 3 }),
    step(4, 'INVENTORY_RESERVATION', 'FAILED'),
    step(5, 'NOTIFICATION', 'PENDING'),
  ],
};

describe('recovery options', () => {
  it('offers only compensation once the undo has begun', () => {
    expect(recoveryOptions(parked)).toEqual({ resume: false, compensate: true });
  });

  it('offers only resume once every step up to the pivot succeeded', () => {
    const paid = { ...parked, failure: undefined, steps: parked.steps.map((s) => ({ ...s, status: s.sequence < 5 ? 'SUCCEEDED' : 'FAILED' })) };
    expect(recoveryOptions(paid)).toEqual({ resume: true, compensate: false });
  });

  it('offers both before the pivot when nothing was undone', () => {
    const early = { ...parked, failure: undefined, steps: parked.steps.map((s) => ({ ...s, status: s.sequence < 3 ? 'SUCCEEDED' : s.sequence === 3 ? 'FAILED' : 'PENDING' })) };
    expect(recoveryOptions(early)).toEqual({ resume: true, compensate: true });
  });
});

describe('formatting', () => {
  it('never shows a missing ratio as zero and keeps small rates readable', () => {
    expect(formatPercent(undefined)).toBe('—');
    expect(formatPercent(0.5)).toMatch(/50/);
    expect(formatRate(0.02847)).toBe('0.028');
    expect(formatRate(0)).toBe('0');
  });

  it('builds query strings with repeated keys and without empty values', () => {
    expect(withQuery('/x', { status: ['OPEN', 'ACKNOWLEDGED'], q: '', page: 0, size: undefined })).toBe('/x?status=OPEN&status=ACKNOWLEDGED&page=0');
  });
});

describe('transactions', () => {
  it('applies a status filter from the URL and shows it as a removable chip', async () => {
    await router.navigate('/transactions?status=PENDING_RECOVERY');
    const calls = mockApi(ADMIN, ({ url }) =>
      url.startsWith('/api/v1/transactions?')
        ? json({ items: [{ ...parked, stepCount: 5 }], page: { number: 0, size: 25, totalItems: 1, totalPages: 1 } })
        : undefined,
    );
    render(<App />);
    expect(await screen.findByText('STR-PARKED01')).toBeInTheDocument();
    expect(calls.some((c) => c.url.startsWith('/api/v1/transactions?') && c.url.includes('status=PENDING_RECOVERY'))).toBe(true);
    expect(within(screen.getByRole('list', { name: 'Active filters' })).getByText('Pending recovery')).toBeInTheDocument();
  });

  it('lets an operator retry a parked transaction, and offers compensate but not resume', async () => {
    const user = userEvent.setup();
    await router.navigate('/transactions/tx-1');
    const calls = mockApi(ADMIN, ({ method, url }) => {
      if (url === '/api/v1/transactions/tx-1') return json(parked);
      if (url.endsWith('/timeline') || url.endsWith('/recovery-attempts')) return json([]);
      if (method === 'POST' && url === '/api/v1/transactions/tx-1/retry') {
        return json({ transactionId: 'tx-1', attemptId: 'a-1', action: 'RETRY_STEP', from: 'PENDING_RECOVERY' }, 202);
      }
      return undefined;
    });
    render(<App />);
    expect(await screen.findByRole('heading', { level: 1, name: 'STR-PARKED01' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Compensate' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Resume' })).not.toBeInTheDocument();
    expect(screen.getByText('Compensation failure.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Retry started (retry step)')).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST' && c.url.endsWith('/retry'))).toHaveLength(1);
  });

  it('shows a viewer the parked transaction without recovery actions', async () => {
    await router.navigate('/transactions/tx-1');
    mockApi(VIEWER, ({ url }) =>
      url === '/api/v1/transactions/tx-1' ? json(parked) : url.endsWith('/timeline') || url.endsWith('/recovery-attempts') ? json([]) : undefined,
    );
    render(<App />);
    expect(await screen.findByRole('heading', { level: 1, name: 'STR-PARKED01' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
  });
});

describe('alerts', () => {
  const alert: Alert = {
    id: 'al-1', ruleCode: 'COMPENSATION_FAILED', severity: 'CRITICAL', category: 'RECOVERY', title: 'Compensation failed for STR-PARKED01',
    description: 'Undoing PAYMENT_AUTHORIZATION failed.', investigation: '1. Open the transaction.\n2. Retry it.',
    serviceCode: 'PAYMENT', transactionId: 'tx-1', transactionReference: 'STR-PARKED01', status: 'OPEN',
    evidence: { compensationAttempts: 3 }, firstSeenAt: '2026-12-10T04:00:00Z', lastSeenAt: '2026-12-10T04:00:30Z', occurrences: 2, version: 4,
  };
  const detail: AlertDetail = {
    alert, allowedTransitions: ['RESOLVED', 'ACKNOWLEDGED', 'INVESTIGATING'],
    history: [{ at: '2026-12-10T04:00:00Z', toStatus: 'OPEN' }],
  };

  it('acknowledges an alert with the version it was read at', async () => {
    const user = userEvent.setup();
    await router.navigate('/alerts?alert=al-1');
    const calls = mockApi(ADMIN, ({ method, url }) => {
      if (url === '/api/v1/alerts/al-1') return json(detail);
      if (method === 'PATCH') return json({ ...detail, alert: { ...alert, status: 'ACKNOWLEDGED', version: 5 } });
      if (url.startsWith('/api/v1/alerts?')) return json({ items: [alert], page: { number: 0, size: 25, totalItems: 1, totalPages: 1 } });
      return undefined;
    });
    render(<App />);
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('How to investigate')).toBeInTheDocument();
    // Buttons follow the workflow order, whatever order the API lists them in.
    const buttons = within(drawer).getAllByRole('button').map((b) => b.textContent);
    expect(buttons.indexOf('Acknowledge')).toBeLessThan(buttons.indexOf('Resolve'));

    await user.type(within(drawer).getByLabelText('Note (optional)'), 'On it');
    await user.click(within(drawer).getByRole('button', { name: 'Acknowledge' }));
    expect(await screen.findByText('Alert acknowledged')).toBeInTheDocument();
    const patch = calls.find((c) => c.method === 'PATCH');
    expect(patch?.url).toBe('/api/v1/alerts/al-1/status');
    expect(patch?.body).toEqual({ status: 'ACKNOWLEDGED', note: 'On it', version: 4 });
  });
});
