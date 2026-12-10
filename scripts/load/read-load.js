// Read-transaction-detail load (docs/01 target: p95 < 60 ms). Reads a fixed set of real transactions created in setup.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { API, headers, idempotencyKey, login, orderBody } from './lib.js';

const RATE = Number(__ENV.RATE || 200);
const DURATION = __ENV.DURATION || '2m';

export const options = {
  scenarios: {
    detail: { executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: DURATION, preAllocatedVUs: 50, maxVUs: 200 },
  },
  thresholds: {
    'http_req_duration{name:detail}': ['p(95)<60'],
    'checks{name:detail}': ['rate>0.999'],
    dropped_iterations: ['count<1'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const token = login();
  const ids = [];
  for (let i = 0; i < 50; i++) {
    const res = http.post(`${API}/transactions`, orderBody(i), headers(token, { 'Idempotency-Key': idempotencyKey() }));
    ids.push(res.json('id'));
  }
  sleep(5); // let the Sagas finish so the detail includes every step
  return { token, ids };
}

export default function (data) {
  const id = data.ids[__ITER % data.ids.length];
  const res = http.get(`${API}/transactions/${id}`, { ...headers(data.token), tags: { name: 'detail' } });
  check(res, { 'ok (200)': (r) => r.status === 200 }, { name: 'detail' });
}
