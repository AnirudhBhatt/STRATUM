import { beforeAll, describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { App } from '@/app/App';
import { router } from '@/app/routes';
import { json, mockFetch, problem, session } from '@/test/fetch';
import { ease, span } from './story';

beforeAll(async () => {
  sessionStorage.setItem('stratum.intro', 'seen');
  await router.navigate('/');
});

describe('landing page', () => {
  it('tells the story in chapters and leads into the console without signing in first', async () => {
    mockFetch({ 'POST /api/v1/auth/refresh': () => problem(401, 'INVALID_REFRESH_TOKEN', 'No active session') });
    render(<App />);
    expect(await screen.findByRole('heading', { level: 1, name: /Every transaction/ })).toBeInTheDocument();
    for (const name of [/Five services/, /When payment fails/, /Written once/, /Numbers we measured/, /See it run/]) {
      expect(screen.getByRole('heading', { level: 2, name })).toBeInTheDocument();
    }
    const nav = screen.getByRole('navigation', { name: 'Chapters' });
    expect(nav).toHaveTextContent('Flow');
    for (const link of screen.getAllByRole('link', { name: /Open the console/ })) {
      expect(link).toHaveAttribute('href', '/overview');
    }
    expect(screen.getByText(/Downstream services are simulated in-process/)).toBeInTheDocument();
  });

  it('works with a session too, and never calls the API for its own content', async () => {
    // mockFetch fails the test on any request it was not given, so only the session refresh may happen.
    const fetch = mockFetch({ 'POST /api/v1/auth/refresh': () => json(session(['TRANSACTION_READ'])) });
    render(<App />);
    expect(await screen.findByText('24.9')).toBeInTheDocument();
    expect(fetch.mock.calls.every(([url]) => String(url).includes('/auth/'))).toBe(true);
  });

  it('maps scroll progress into chapter spans with gentle easing', () => {
    expect(span(1.5, 1, 2)).toBe(0.5);
    expect(span(0.5, 1, 2)).toBe(0);
    expect(span(3, 1, 2)).toBe(1);
    expect(ease(0)).toBe(0);
    expect(ease(1)).toBe(1);
    expect(ease(0.5)).toBe(0.5);
  });
});
