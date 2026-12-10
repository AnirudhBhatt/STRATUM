import { afterEach, beforeAll, describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App } from './App';
import { setSession } from '@/lib/api';
import { router } from './routes';
import { json, mockFetch, problem, session } from '@/test/fetch';

const ALL = [
  'TRANSACTION_READ', 'TRANSACTION_CREATE', 'TRANSACTION_RECOVER', 'SIMULATION_SCENARIO', 'EVENT_READ', 'EVENT_REPLAY',
  'SERVICE_READ', 'SERVICE_CONFIGURE', 'ALERT_READ', 'ALERT_MANAGE', 'ANALYTICS_READ', 'AUDIT_READ', 'USER_MANAGE',
];
const VIEWER = ['TRANSACTION_READ', 'SERVICE_READ', 'ALERT_READ', 'ANALYTICS_READ'];

beforeAll(async () => {
  await router.navigate('/overview');
});

afterEach(async () => {
  setSession(null);
  await router.navigate('/overview');
});

describe('App', () => {
  it('sends a visitor without a session to sign-in, then into the console after login', async () => {
    const user = userEvent.setup();
    mockFetch({
      'POST /api/v1/auth/refresh': () => problem(401, 'INVALID_REFRESH_TOKEN', 'No active session'),
      'POST /api/v1/auth/login': (_u, init) => {
        const body = JSON.parse(String(init.body)) as { password: string };
        return body.password === 'right' ? json(session(VIEWER)) : problem(401, 'INVALID_CREDENTIALS', 'Invalid credentials');
      },
    });
    render(<App />);

    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
    await user.type(screen.getByLabelText('Email'), 'viewer@stratum.local');
    await user.type(screen.getByLabelText('Password'), 'wrong');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Email or password is incorrect.');

    await user.clear(screen.getByLabelText('Password'));
    await user.type(screen.getByLabelText('Password'), 'right');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Overview' })).toBeInTheDocument();
  });

  it('shows a viewer only the sections their role can use', async () => {
    mockFetch({ 'POST /api/v1/auth/refresh': () => json(session(VIEWER)) });
    render(<App />);
    const nav = await screen.findByRole('navigation', { name: 'Primary' });
    for (const label of ['Overview', 'Transactions', 'Topology', 'Services', 'Alerts', 'Analytics']) {
      expect(nav).toHaveTextContent(label);
    }
    for (const label of ['Events', 'Audit', 'Administration']) {
      expect(nav).not.toHaveTextContent(label);
    }
  });

  it('refuses a page the role cannot open even by direct URL', async () => {
    await router.navigate('/audit');
    mockFetch({ 'POST /api/v1/auth/refresh': () => json(session(VIEWER)) });
    render(<App />);
    expect(await screen.findByText('Your role cannot open this page')).toBeInTheDocument();
  });

  it('gives an administrator every section and labels simulated services', async () => {
    mockFetch({ 'POST /api/v1/auth/refresh': () => json(session(ALL, ['ADMINISTRATOR'])) });
    render(<App />);
    const nav = await screen.findByRole('navigation', { name: 'Primary' });
    expect(nav).toHaveTextContent('Audit');
    expect(nav).toHaveTextContent('Administration');
    expect(screen.getByText('Simulated services')).toBeInTheDocument();
  });

  it('opens the command palette with Ctrl+K and navigates', async () => {
    const user = userEvent.setup();
    mockFetch({ 'POST /api/v1/auth/refresh': () => json(session(ALL, ['ADMINISTRATOR'])) });
    render(<App />);
    await screen.findByRole('navigation', { name: 'Primary' });
    await user.keyboard('{Control>}k{/Control}');
    const input = await screen.findByPlaceholderText('Search pages and actions…');
    await user.type(input, 'Services');
    await user.keyboard('{Enter}');
    expect(await screen.findByRole('heading', { level: 1, name: 'Services' })).toBeInTheDocument();
  });

  it('switches theme from the top bar and remembers it', async () => {
    const user = userEvent.setup();
    mockFetch({ 'POST /api/v1/auth/refresh': () => json(session(VIEWER)) });
    render(<App />);
    await user.click(await screen.findByRole('button', { name: 'Switch to light theme' }));
    expect(document.documentElement.dataset.theme).toBe('light');
    expect(localStorage.getItem('stratum.theme')).toBe('light');
    await user.click(screen.getByRole('button', { name: 'Switch to dark theme' }));
    expect(document.documentElement.dataset.theme).toBe('dark');
  });

  it('signs out through the account menu and returns to sign-in', async () => {
    const user = userEvent.setup();
    const fetch = mockFetch({
      'POST /api/v1/auth/refresh': () => json(session(VIEWER)),
      'POST /api/v1/auth/logout': () => new Response(null, { status: 204 }),
    });
    render(<App />);
    await user.click(await screen.findByRole('button', { name: /Account menu/ }));
    await user.click(await screen.findByRole('menuitem', { name: 'Sign out' }));
    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
    const logout = fetch.mock.calls.find(([u]) => u === '/api/v1/auth/logout');
    expect((logout![1]!.headers as Headers).get('Authorization')).toBe('Bearer access-1');
  });

  it('renders the design system reference, labelled as sample content', async () => {
    await router.navigate('/design-system');
    mockFetch({ 'POST /api/v1/auth/refresh': () => json(session(VIEWER)) });
    render(<App />);
    expect(await screen.findByRole('heading', { level: 1, name: 'Design system' })).toBeInTheDocument();
    expect(screen.getByText(/not system data/)).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Sample transactions' })).toBeInTheDocument();
  });
});
