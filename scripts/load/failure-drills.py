#!/usr/bin/env python3
"""STRATUM failure drills: break one piece of the running stack at a time and record what the platform does.

Uses only the Python standard library. Configuration comes from the environment, never from this file:

  STRATUM_BASE_URL          default http://localhost:8080
  STRATUM_DRILL_USER        default admin@stratum.local (needs SERVICE_CONFIGURE and create rights)
  STRATUM_DRILL_PASSWORD    required: the demo password of the dev profile
  STRATUM_DB_CONTAINER      default stratum-db
  STRATUM_REDIS_CONTAINER   default stratum-redis
  STRATUM_KAFKA_CONTAINER   default stratum-kafka
  STRATUM_KILL_BACKEND      shell command that kills the backend with SIGKILL (the crash drill is skipped if unset)
  STRATUM_START_BACKEND     shell command that starts the backend again (needed with STRATUM_KILL_BACKEND)

Run a subset with arguments, e.g. `python3 scripts/load/failure-drills.py payment kafka`. Drills: payment, kafka, redis, db, crash.
Every drill puts the stack back the way it found it, also when a check fails.
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = os.environ.get('STRATUM_BASE_URL', 'http://localhost:8080')
API = BASE + '/api/v1'
FINAL = {'COMPLETED', 'FAILED', 'COMPENSATED', 'PENDING_RECOVERY'}
RESULTS = []
NO_PROXY = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def check(name, ok, detail=''):
    RESULTS.append((name, bool(ok)))
    print(('  PASS ' if ok else '  FAIL ') + name + (f'  ({detail})' if detail else ''), flush=True)
    return ok


def note(text):
    print('  ... ' + text, flush=True)


def call(method, path, body=None, token=None, headers=None, timeout=15):
    """Returns (status, parsed body or text, seconds). Status 0 means the request did not get an HTTP answer."""
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(API + path if path.startswith('/') else path, data=data, method=method)
    req.add_header('Content-Type', 'application/json')
    if token:
        req.add_header('Authorization', 'Bearer ' + token)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    started = time.monotonic()
    try:
        with NO_PROXY.open(req, timeout=timeout) as res:
            raw = res.read().decode()
            status = res.status
    except urllib.error.HTTPError as e:
        raw, status = e.read().decode(), e.code
    except (urllib.error.URLError, ConnectionError, TimeoutError, OSError) as e:
        return 0, str(e), time.monotonic() - started
    try:
        parsed = json.loads(raw) if raw else None
    except ValueError:
        parsed = raw
    return status, parsed, time.monotonic() - started


def login():
    password = os.environ.get('STRATUM_DRILL_PASSWORD')
    if not password:
        sys.exit('Set STRATUM_DRILL_PASSWORD to the demo password')
    email = os.environ.get('STRATUM_DRILL_USER', 'admin@stratum.local')
    status, body, _ = call('POST', '/auth/login', {'email': email, 'password': password})
    if status != 200:
        sys.exit(f'login failed: {status} {body}')
    return body['accessToken']


def order():
    return {'type': 'DIGITAL_ORDER', 'customerRef': 'CUS-10001', 'items': [{'sku': 'STR-SUB-01', 'quantity': 1}],
            'payment': {'tokenRef': 'tok_sim_visa'}}


def create(token):
    status, body, secs = call('POST', '/transactions', order(), token, {'Idempotency-Key': 'drill-' + uuid.uuid4().hex})
    return status, (body or {}).get('id') if isinstance(body, dict) else None, secs


def tx(token, tid):
    status, body, _ = call('GET', f'/transactions/{tid}', token=token)
    return body if status == 200 else None


def wait_final(token, ids, timeout):
    """Waits until every transaction is final; returns ({id: detail}, seconds waited)."""
    started = time.monotonic()
    done = {}
    while time.monotonic() - started < timeout and len(done) < len(ids):
        for tid in ids:
            if tid not in done:
                d = tx(token, tid)
                if d and d['status'] in FINAL:
                    done[tid] = d
        time.sleep(0.5)
    return done, time.monotonic() - started


def wait_until(predicate, timeout, step=0.5):
    started = time.monotonic()
    while time.monotonic() - started < timeout:
        if predicate():
            return time.monotonic() - started
        time.sleep(step)
    return None


def fault(token, service, **profile):
    body = {'mode': 'NORMAL', 'errorRate': 0, 'latencyMs': 0, 'latencyJitterMs': 0, **profile}
    status, resp, _ = call('PUT', f'/services/{service}/fault-profile', body, token)
    if status != 200:
        raise RuntimeError(f'fault profile for {service} not applied: {status} {resp}')


def service(token, code):
    status, body, _ = call('GET', '/services', token=token)
    items = body['items'] if isinstance(body, dict) and 'items' in body else body
    return next(s for s in items if s['code'] == code)


def docker(*args):
    subprocess.run(['docker', *args], check=True, capture_output=True)


def healthy():
    # Any answer from the API counts (401 without a token). Actuator is not used: in the prod profile it is on a
    # separate, unpublished port.
    return call('GET', '/auth/me', timeout=3)[0] in (200, 401)


def leaks_internals(body):
    text = json.dumps(body) if not isinstance(body, str) else body
    return any(marker in text for marker in ('Exception', '\tat ', 'at com.', 'at org.', 'SQLState', 'jdbc:'))


# ------------------------------------------------------------------------------------------------------------------

def drill_payment(token):
    print('\nDrill: the payment provider goes down')
    try:
        fault(token, 'PAYMENT', mode='DOWN')
        ids = []
        for _ in range(12):
            status, tid, _ = create(token)
            ids.append(tid)
            time.sleep(0.2)
        check('API keeps accepting orders while PAYMENT is down', all(ids))
        done, secs = wait_final(token, ids, 120)
        statuses = sorted({d['status'] for d in done.values()})
        check('every order stops in a final or parked state', len(done) == len(ids), f'{len(done)}/{len(ids)} in {secs:.1f} s, {statuses}')
        check('no order is reported COMPLETED', all(d['status'] != 'COMPLETED' for d in done.values()), str(statuses))
        breaker = service(token, 'PAYMENT')['circuitState']
        check('PAYMENT circuit breaker opened', breaker == 'OPEN', breaker)
        codes = sorted({(st.get('failure') or {}).get('code') for d in done.values() for st in d.get('steps', [])} - {None})
        note(f'failure codes on the payment step: {codes}')
    finally:
        fault(token, 'PAYMENT')
    restored = time.monotonic()
    recovered = wait_until(lambda: all((tx(token, t) or {}).get('status') == 'COMPLETED' for t in ids), 180, 3)
    check('parked orders are recovered automatically once the provider is back', recovered is not None,
          f'all {len(ids)} COMPLETED {recovered:.0f} s after restore' if recovered else 'not within 180 s')
    _, tid, _ = create(token)
    done, secs = wait_final(token, [tid], 30)
    check('a new order completes normally', done.get(tid, {}).get('status') == 'COMPLETED', f'{secs:.1f} s')


def drill_kafka(token):
    name = os.environ.get('STRATUM_KAFKA_CONTAINER', 'stratum-kafka')
    print('\nDrill: the Kafka broker stops')
    docker('stop', name)
    try:
        results = [create(token) for _ in range(5)]
        ok = [r for r in results if r[0] == 202]
        check('orders are still accepted (202) with Kafka down', len(ok) == 5,
              f'{len(ok)}/5, slowest {max(r[2] for r in results) * 1000:.0f} ms')
        ids = [r[1] for r in ok]
        time.sleep(5)
        stuck = [tx(token, t)['status'] for t in ids]
        check('accepted orders wait in CREATED (nothing lost, nothing half-run)', all(s == 'CREATED' for s in stuck), str(set(stuck)))
        status, summary, _ = call('GET', '/events/outbox/summary', token=token)
        check('outbox holds the unpublished events', status == 200 and summary.get('pending', 0) >= 5, str(summary))
        status, _, secs = call('GET', '/transactions?size=1', token=token, timeout=10)
        note(f'reads during the outage: {status} in {secs * 1000:.0f} ms')
        time.sleep(15)
    finally:
        docker('start', name)
    started = time.monotonic()
    done, secs = wait_final(token, ids, 180)
    check('all orders complete after Kafka returns', len(done) == len(ids) and all(d['status'] == 'COMPLETED' for d in done.values()),
          f'{len(done)}/{len(ids)} final {secs:.1f} s after docker start')


def drill_redis(token):
    name = os.environ.get('STRATUM_REDIS_CONTAINER', 'stratum-redis')
    print('\nDrill: Redis stops')
    docker('stop', name)
    try:
        status, body, secs = call('POST', '/auth/login', {'email': os.environ.get('STRATUM_DRILL_USER', 'admin@stratum.local'),
                                                           'password': os.environ['STRATUM_DRILL_PASSWORD']})
        check('sign-in still works (rate limit fails open)', status == 200, f'{status} in {secs * 1000:.0f} ms')
        status, tid, secs = create(token)
        check('orders are still accepted', status == 202, f'{status} in {secs * 1000:.0f} ms')
        timings = [call('GET', '/transactions?size=5', token=token)[2] * 1000 for _ in range(20)]
        check('reads stay fast once Redis is known to be down', sorted(timings)[18] < 100,
              f'p95 of 20 reads {sorted(timings)[18]:.0f} ms, first {timings[0]:.0f} ms')
        done, waited = wait_final(token, [tid], 60)
        check('the order completes without Redis', done.get(tid, {}).get('status') == 'COMPLETED', f'{waited:.1f} s')
        status, _, secs = call('GET', f'/transactions/{tid}', token=token)
        note(f'detail read without Redis: {status} in {secs * 1000:.0f} ms')
    finally:
        docker('start', name)


def drill_db(token):
    name = os.environ.get('STRATUM_DB_CONTAINER', 'stratum-db')
    print('\nDrill: PostgreSQL restarts with Sagas in flight')
    fault(token, 'PAYMENT', mode='DEGRADED', latencyMs=2000)   # under the 2.5 s call timeout
    ids = [create(token)[1] for _ in range(5)]
    time.sleep(1.5)
    docker('stop', name)
    try:
        status, body, secs = call('GET', '/transactions?size=5', token=token, timeout=20)
        check('API answers 503 quickly, not a hang, while the database is down', status == 503 and secs < 5,
              f'{status} in {secs:.1f} s')
        check('the error body does not expose internals', not leaks_internals(body), str(body)[:200])
        if isinstance(body, dict):
            note(f'error code {body.get("code")}, title "{body.get("title")}"')
        time.sleep(5)
    finally:
        docker('start', name)
    back = wait_until(lambda: call('GET', '/transactions?size=1', token=token)[0] == 200, 120)
    check('API serves reads again after the database returns', back is not None, f'{back:.1f} s after docker start' if back else 'no')
    fault(token, 'PAYMENT')
    done, secs = wait_final(token, ids, 240)
    parked = [t for t, d in done.items() if d['status'] == 'PENDING_RECOVERY']
    note(f'{len(done)}/5 settled {secs:.0f} s after the restart; {len(parked)} parked in PENDING_RECOVERY on the way')
    recovered = wait_until(lambda: all((tx(token, t) or {}).get('status') == 'COMPLETED' for t in ids), 240, 3)
    check('every in-flight order ends COMPLETED (automatic recovery included)', recovered is not None,
          f'{secs + recovered:.0f} s after the database returned' if recovered is not None else 'not within 8 min')


def drill_crash(token):
    kill, start = os.environ.get('STRATUM_KILL_BACKEND'), os.environ.get('STRATUM_START_BACKEND')
    print('\nDrill: the backend is killed (SIGKILL) in the middle of a Saga')
    if not kill or not start:
        print('  SKIP set STRATUM_KILL_BACKEND and STRATUM_START_BACKEND to run this drill')
        return token
    fault(token, 'PAYMENT', mode='DEGRADED', latencyMs=2000)
    ids = [create(token)[1] for _ in range(3)]
    in_flight = lambda: [t for t in ids if (tx(token, t) or {}).get('status') == 'PROCESSING']
    reached = wait_until(lambda: len(in_flight()) > 0, 20, 0.1)
    check('the kill lands while the orders are mid-Saga', reached is not None)
    subprocess.run(kill, shell=True)
    killed = time.monotonic()
    subprocess.Popen(start, shell=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
    up = wait_until(healthy, 180, 1)
    check('backend comes back', up is not None, f'healthy {time.monotonic() - killed:.1f} s after the kill')
    token = login()
    fault(token, 'PAYMENT')
    done, secs = wait_final(token, ids, 300)
    parked = sum(1 for d in done.values() if d['status'] == 'PENDING_RECOVERY')
    note(f'{len(done)}/3 settled {time.monotonic() - killed:.0f} s after the kill; {parked} parked by stall detection')
    recovered = wait_until(lambda: all((tx(token, t) or {}).get('status') == 'COMPLETED' for t in ids), 300, 3)
    check('every interrupted order ends COMPLETED (stall detection and automatic recovery)', recovered is not None,
          f'{time.monotonic() - killed:.0f} s after the kill' if recovered is not None else 'not within 10 min')
    done = {t: tx(token, t) for t in ids}
    for d in done.values():
        payment = next((s for s in d.get('steps', []) if s.get('stepType') == 'PAYMENT_AUTHORIZATION'), {})
        note(f'{d["reference"]}: payment step {payment.get("status")}, attempts {payment.get("attempts")}, '
             f'recovery attempts {d.get("recoveryAttempts")}')
    return token


def main():
    chosen = sys.argv[1:] or ['payment', 'kafka', 'redis', 'db', 'crash']
    token = login()
    for name in chosen:
        result = globals()['drill_' + name](token)
        token = result or token
    failed = [n for n, ok in RESULTS if not ok]
    print(f'\n{len(RESULTS) - len(failed)}/{len(RESULTS)} checks passed')
    sys.exit(1 if failed else 0)


if __name__ == '__main__':
    main()
