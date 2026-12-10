// Shared helpers for the STRATUM k6 scenarios. Configuration comes from the environment, never from the scripts:
//   STRATUM_BASE_URL (default http://localhost:8080), STRATUM_LOAD_USER (default ops@stratum.local),
//   STRATUM_LOAD_PASSWORD (required: the demo password of the dev profile).
import http from 'k6/http';
import { fail } from 'k6';

export const BASE = __ENV.STRATUM_BASE_URL || 'http://localhost:8080';
export const API = `${BASE}/api/v1`;

export function login() {
  const password = __ENV.STRATUM_LOAD_PASSWORD;
  if (!password) fail('Set STRATUM_LOAD_PASSWORD to the demo password');
  const email = __ENV.STRATUM_LOAD_USER || 'ops@stratum.local';
  const res = http.post(`${API}/auth/login`, JSON.stringify({ email, password }), { headers: { 'Content-Type': 'application/json' } });
  if (res.status !== 200) fail(`login failed: ${res.status} ${res.body}`);
  return res.json('accessToken');
}

export function headers(token, extra = {}) {
  return { headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', ...extra } };
}

// Digital goods need no stock, so a long run does not drain inventory and turn into compensations.
const DIGITAL = ['STR-SUB-01', 'STR-SUB-02'];
const CUSTOMERS = ['CUS-10001', 'CUS-10002', 'CUS-10005', 'CUS-10006'];

export function orderBody(i) {
  return JSON.stringify({
    type: 'DIGITAL_ORDER',
    customerRef: CUSTOMERS[i % CUSTOMERS.length],
    items: [{ sku: DIGITAL[i % DIGITAL.length], quantity: 1 }],
    payment: { tokenRef: 'tok_sim_visa' },
  });
}

// __VU and __ITER do not exist in setup(), so the key relies on time plus randomness there.
export function idempotencyKey() {
  const vu = typeof __VU === 'undefined' ? 0 : __VU;
  const iter = typeof __ITER === 'undefined' ? 0 : __ITER;
  return `k6-${vu}-${iter}-${Date.now()}-${Math.floor(Math.random() * 1e9)}`;
}
