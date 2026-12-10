import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App } from '@/app/App';
import { router } from '@/app/routes';
import { setSession } from '@/lib/api';
import type { TransactionDetail } from '@/lib/types';
import { json, session } from '@/test/fetch';
import { flow, followSteps, statusToken, type Topology } from './model';
import { TopologyView2D } from './TopologyView2D';

const topology: Topology = {
  nodes: [
    { code: 'ORCHESTRATOR', name: 'Orchestration Engine', simulated: false, status: 'UNKNOWN', circuitState: 'CLOSED', layout: { x: 0, y: 0.6, z: 0 } },
    {
      code: 'PAYMENT', name: 'Payment Service', simulated: true, status: 'HEALTHY', circuitState: 'OPEN', layout: { x: 1, y: 0, z: 2.2 },
      lastWindow: { requests: 12, errors: 3, throughputPerSecond: 0.8, start: '2026-12-10T04:00:00Z', end: '2026-12-10T04:00:15Z' },
    },
    { code: 'ANALYTICS', name: 'Analytics Service', simulated: false, status: 'UNKNOWN', circuitState: 'CLOSED', layout: { x: 1.6, y: 0, z: -2.4 } },
  ],
  edges: [
    { from: 'ORCHESTRATOR', to: 'PAYMENT', interaction: 'SYNC' },
    { from: 'ANALYTICS', to: 'ORCHESTRATOR', interaction: 'ASYNC' },
  ],
};

beforeAll(async () => {
  await router.navigate('/overview');
});

afterEach(async () => {
  setSession(null);
  await router.navigate('/overview');
});

describe('topology model', () => {
  it('draws traffic from the engine outward for both kinds of edge', () => {
    expect(flow(topology.edges[0]!)).toEqual({ source: 'ORCHESTRATOR', target: 'PAYMENT' });
    expect(flow(topology.edges[1]!)).toEqual({ source: 'ORCHESTRATOR', target: 'ANALYTICS' });
  });

  it('lets an open circuit outrank a healthy status', () => {
    expect(statusToken('HEALTHY', 'OPEN')).toBe('--danger');
    expect(statusToken('HEALTHY', 'HALF_OPEN')).toBe('--warning');
    expect(statusToken('HEALTHY', 'CLOSED')).toBe('--success');
    expect(statusToken('UNKNOWN', 'CLOSED')).toBe('--text-tertiary');
  });

  it('replays forward steps in order, then the undo in reverse order', () => {
    const step = (sequence: number, stepType: string, serviceCode: string, status: string, extra = {}) => ({
      sequence, stepType, serviceCode, status, compensable: true, attempts: 1, compensationAttempts: 0, startedAt: '2026-12-10T04:00:00Z', durationMs: 10 * sequence, ...extra,
    });
    const tx = {
      steps: [
        step(1, 'CUSTOMER_VALIDATION', 'CUSTOMER', 'SUCCEEDED'),
        step(2, 'ORDER_CREATION', 'ORDER', 'COMPENSATED', { compensatedAt: '2026-12-10T04:00:02Z' }),
        step(3, 'PAYMENT_AUTHORIZATION', 'PAYMENT', 'COMPENSATED', { compensatedAt: '2026-12-10T04:00:01Z' }),
        step(4, 'INVENTORY_RESERVATION', 'INVENTORY', 'FAILED'),
        { ...step(5, 'NOTIFICATION', 'NOTIFICATION', 'PENDING'), startedAt: undefined },
      ],
    } as unknown as TransactionDetail;
    const path = followSteps(tx);
    expect(path.map((s) => `${s.phase}:${s.serviceCode}:${s.status}`)).toEqual([
      'forward:CUSTOMER:SUCCEEDED',
      'forward:ORDER:SUCCEEDED',
      'forward:PAYMENT:SUCCEEDED',
      'forward:INVENTORY:FAILED',
      'compensation:PAYMENT:COMPENSATED',
      'compensation:ORDER:COMPENSATED',
    ]);
    expect(path[0]!.durationMs).toBe(10);
    expect(path[4]!.durationMs).toBeNull();
  });
});

describe('2D topology view', () => {
  it('describes each node for assistive technology and selects it from the keyboard', async () => {
    const user = userEvent.setup();
    const onSelect = vi.fn();
    render(<TopologyView2D topology={topology} particles={{ current: [] }} selected={null} onSelect={onSelect} highlight={null} reduced />);
    const payment = screen.getByRole('button', { name: /^Payment Service, Healthy, circuit open, 12 calls in the last window, simulated$/ });
    payment.focus();
    await user.keyboard('{Enter}');
    expect(onSelect).toHaveBeenCalledWith('PAYMENT');
    expect(screen.getByRole('button', { name: /^Orchestration Engine, Unknown, STRATUM component$/ })).toBeInTheDocument();
  });
});

describe('topology page', () => {
  it('falls back to the 2D view when the browser has no WebGL, and opens the inspector', async () => {
    const user = userEvent.setup();
    await router.navigate('/topology');
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url === '/api/v1/auth/refresh') return json(session(['SERVICE_READ', 'TRANSACTION_READ']));
      if (url === '/api/v1/services/topology') return json(topology);
      if (url === '/api/v1/services') return json([]);
      return json({ items: [], page: { number: 0, size: 50, totalItems: 0, totalPages: 0 } });
    }));
    render(<App />);
    expect(await screen.findByRole('group', { name: /two-dimensional/ })).toBeInTheDocument();
    expect(screen.getByText('This browser cannot draw WebGL, so the 2D view is shown.')).toBeInTheDocument();
    expect(screen.getByText(/Your role cannot read events/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /^Payment Service/ }));
    expect(await screen.findByRole('heading', { level: 2, name: 'Payment Service' })).toBeInTheDocument();
    expect(screen.getByText('12 (3 failed)')).toBeInTheDocument();
  });
});
