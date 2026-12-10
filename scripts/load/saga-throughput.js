// End-to-end Saga throughput: creates transactions at a fixed rate, then waits until each one is final and reports
// how long the whole Saga took (accepted → final status as seen through the API, polled every 250 ms).
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend, Counter } from 'k6/metrics';
import { API, headers, idempotencyKey, login, orderBody } from './lib.js';

const sagaTime = new Trend('saga_end_to_end', true);
const unfinished = new Counter('saga_unfinished');
const notCompleted = new Counter('saga_not_completed');
const FINAL = ['COMPLETED', 'FAILED', 'COMPENSATED', 'PENDING_RECOVERY'];

export const options = {
  scenarios: {
    sagas: { executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || 20), timeUnit: '1s', duration: __ENV.DURATION || '1m', preAllocatedVUs: 100, maxVUs: 400 },
  },
  thresholds: { saga_unfinished: ['count<1'], saga_not_completed: ['count<1'] },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  return { token: login() };
}

export default function (data) {
  const started = Date.now();
  const res = http.post(`${API}/transactions`, orderBody(__ITER), headers(data.token, { 'Idempotency-Key': idempotencyKey() }));
  if (!check(res, { 'accepted (202)': (r) => r.status === 202 })) return;
  const id = res.json('id');
  for (let i = 0; i < 120; i++) {
    sleep(0.25);
    const status = http.get(`${API}/transactions/${id}`, { ...headers(data.token), tags: { name: 'poll' } }).json('status');
    if (FINAL.includes(status)) {
      sagaTime.add(Date.now() - started);
      if (status !== 'COMPLETED') notCompleted.add(1);
      return;
    }
  }
  unfinished.add(1);
}
