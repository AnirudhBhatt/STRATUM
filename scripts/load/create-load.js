// Create-transaction load (docs/01 target: p95 < 150 ms at 100 req/s).
// Measures the API call only: the Saga then runs asynchronously from Kafka. Saga completion is checked separately
// with saga-throughput.js, and the backend's own metrics.
import http from 'k6/http';
import { check } from 'k6';
import { API, headers, idempotencyKey, login, orderBody } from './lib.js';

const RATE = Number(__ENV.RATE || 100);
const DURATION = __ENV.DURATION || '2m';

export const options = {
  scenarios: {
    create: { executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: DURATION, preAllocatedVUs: 50, maxVUs: 200 },
  },
  thresholds: {
    'http_req_duration{name:create}': ['p(95)<150'],
    'checks{name:create}': ['rate>0.999'],
    dropped_iterations: ['count<1'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  return { token: login() };
}

export default function (data) {
  const res = http.post(`${API}/transactions`, orderBody(__ITER), {
    ...headers(data.token, { 'Idempotency-Key': idempotencyKey() }),
    tags: { name: 'create' },
  });
  check(res, { 'accepted (202)': (r) => r.status === 202 }, { name: 'create' });
}
