#!/usr/bin/env python3
"""STRATUM demo scenarios: drive the running stack through the stories the console is built to tell.

Each scenario prints what it did, what STRATUM did in response, and the console page to open to see it.
Uses only the Python standard library. Configuration comes from the environment:

  STRATUM_BASE_URL      API base, default http://localhost:8080
  STRATUM_CONSOLE_URL   console, default http://localhost:8088 (docker compose) - use http://localhost:5173 with Vite
  STRATUM_DEMO_PASSWORD the demo users' password (required)
  STRATUM_DEMO_ADMIN_PASSWORD  the administrator's own password, if the stack sets one (used by: duplicate)

  python3 scripts/demo/demo.py                  # every scenario, in order (about 3 minutes)
  python3 scripts/demo/demo.py seed outage      # chosen scenarios
Scenarios: seed, compensation, slow-payment, stuck-undo, outage, duplicate.

Everything here runs against simulated customer, order, payment and inventory services. No real payment,
CRM or warehouse system is called.
"""
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = os.environ.get('STRATUM_BASE_URL', 'http://localhost:8080')
CONSOLE = os.environ.get('STRATUM_CONSOLE_URL', 'http://localhost:8088')
API = BASE + '/api/v1'
FINAL = {'COMPLETED', 'FAILED', 'COMPENSATED', 'PENDING_RECOVERY'}
NO_PROXY = urllib.request.build_opener(urllib.request.ProxyHandler({}))
TOKENS = {}


def call(method, path, body=None, user='ops', headers=None):
    req = urllib.request.Request(API + path, data=json.dumps(body).encode() if body is not None else None, method=method)
    req.add_header('Content-Type', 'application/json')
    if user:
        req.add_header('Authorization', 'Bearer ' + token(user))
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with NO_PROXY.open(req, timeout=20) as res:
            raw, status = res.read().decode(), res.status
    except urllib.error.HTTPError as e:
        raw, status = e.read().decode(), e.code
    return status, (json.loads(raw) if raw else None)


def token(user):
    if user not in TOKENS:
        password = os.environ.get('STRATUM_DEMO_PASSWORD') or sys.exit('Set STRATUM_DEMO_PASSWORD')
        if user == 'admin':
            password = os.environ.get('STRATUM_DEMO_ADMIN_PASSWORD') or password
        status, body = call('POST', '/auth/login', {'email': f'{user}@stratum.local', 'password': password}, user=None)
        if status != 200:
            sys.exit(f'Sign-in as {user} failed: {status} {body}')
        TOKENS[user] = body['accessToken']
    return TOKENS[user]


def say(text):
    print('  ' + text, flush=True)


def look(path, what):
    say(f'-> {what}: {CONSOLE}{path}')


def order(customer='CUS-10001', sku='STR-KBD-02', quantity=1, kind='ORDER_FULFILLMENT', scenario=None, card='tok_sim_visa'):
    body = {'type': kind, 'customerRef': customer, 'items': [{'sku': sku, 'quantity': quantity}], 'payment': {'tokenRef': card}}
    if scenario:
        body['scenario'] = scenario
    status, resp = call('POST', '/transactions', body, headers={'Idempotency-Key': 'demo-' + uuid.uuid4().hex})
    if status != 202:
        raise RuntimeError(f'create failed: {status} {resp}')
    return resp['id']


def detail(tid):
    return call('GET', f'/transactions/{tid}')[1]


def wait(tid, until=FINAL, timeout=90):
    end = time.time() + timeout
    while time.time() < end:
        d = detail(tid)
        if d['status'] in until:
            return d
        time.sleep(0.5)
    return detail(tid)


def fault(service, **profile):
    body = {'mode': 'NORMAL', 'errorRate': 0, 'latencyMs': 0, 'latencyJitterMs': 0, **profile}
    status, resp = call('PUT', f'/services/{service}/fault-profile', body)
    if status != 200:
        raise RuntimeError(f'fault profile not applied: {status} {resp}')


def steps(d):
    return ', '.join(f"{s['stepType'].lower()} {s['status'].lower()}" for s in d['steps'])


# ------------------------------------------------------------------------------------------------------------------

def seed():
    print('\n[seed] Ordinary traffic, so the overview, analytics and topology have something to show')
    catalogue = [('ORDER_FULFILLMENT', 'STR-KBD-02'), ('ORDER_FULFILLMENT', 'STR-AUD-01'), ('DIGITAL_ORDER', 'STR-SUB-01'),
                 ('DIGITAL_ORDER', 'STR-SUB-02')]
    customers = ['CUS-10001', 'CUS-10002', 'CUS-10005', 'CUS-10006']
    ids = []
    for i in range(40):
        kind, sku = catalogue[i % len(catalogue)]
        scenario = 'PAYMENT_DECLINED' if i % 13 == 12 else None
        ids.append(order(customers[i % len(customers)], sku, kind=kind, scenario=scenario))
        time.sleep(0.15)
    outcomes = {}
    for tid in ids:
        status = wait(tid)['status']
        outcomes[status] = outcomes.get(status, 0) + 1
    say(f'40 orders: {outcomes}. Every 13th card is declined by the simulated processor, so that order is cancelled.')
    look('/', 'Overview')


def compensation():
    print('\n[compensation] Stock reservation fails after payment was taken, so the Saga undoes its work')
    tid = order('CUS-10002', 'STR-KBD-02', scenario='INVENTORY_FAILURE')
    d = wait(tid)
    say(f"{d['reference']}: {d['status']}. Steps: {steps(d)}")
    say('The payment authorization was voided and the order cancelled, in reverse order.')
    look(f'/transactions/{tid}', 'Timeline of the undo')


def slow_payment():
    print('\n[slow-payment] The payment provider answers slowly, but inside its 2.5 s call timeout')
    tid = order('CUS-10005', 'STR-AUD-01', scenario='SLOW_PAYMENT')
    d = wait(tid)
    payment = next(s for s in d['steps'] if s['stepType'] == 'PAYMENT_AUTHORIZATION')
    say(f"{d['reference']}: {d['status']} after {d.get('durationMs')} ms; the payment step took {payment.get('durationMs')} ms "
        f"in {payment['attempts']} attempt(s)")
    look(f'/transactions/{tid}', 'Step durations')


def stuck_undo():
    print('\n[stuck-undo] The undo itself fails: the processor ignores the void request, so the order is parked')
    tid = order('CUS-10006', 'STR-KBD-02', scenario='COMPENSATION_FAILURE')
    d = wait(tid)
    say(f"{d['reference']}: {d['status']}. An operator decides what happens next.")
    look(f'/transactions/{tid}', 'Parked transaction with Retry')
    say('Waiting 12 s for the PAYMENT circuit breaker to close, then retrying as the operator would...')
    time.sleep(12)
    status, body = call('POST', f'/transactions/{tid}/retry', {}, headers={'Idempotency-Key': 'demo-' + uuid.uuid4().hex})
    say(f'retry: {status}')
    d = wait(tid, until={'COMPENSATED', 'COMPLETED', 'FAILED'}, timeout=120)
    say(f"{d['reference']}: {d['status']}. The retry finished the undo; the attempt is in the Recovery tab and the audit log.")


def outage():
    print('\n[outage] The payment provider goes down while 10 orders arrive, one per second')
    fault('PAYMENT', mode='DOWN')
    ids = []
    try:
        for i in range(10):
            ids.append(order('CUS-10001', 'STR-SUB-01', kind='DIGITAL_ORDER'))
            time.sleep(1)
        parked = sum(1 for t in ids if wait(t)['status'] == 'PENDING_RECOVERY')
        breaker = next(s for s in call('GET', '/services')[1] if s['code'] == 'PAYMENT')['circuitState']
        say(f'{parked}/10 orders parked in PENDING_RECOVERY; PAYMENT circuit breaker {breaker}')
        look('/topology', 'The payment node turns red')
    finally:
        fault('PAYMENT')
    say('Provider restored. Automatic recovery retries parked orders after 30 s...')
    end = time.time() + 150
    while time.time() < end and any(detail(t)['status'] != 'COMPLETED' for t in ids):
        time.sleep(5)
    done = sum(1 for t in ids if detail(t)['status'] == 'COMPLETED')
    say(f'{done}/10 orders COMPLETED without anyone touching them')
    look('/transactions?status=COMPLETED', 'Transactions')


def duplicate():
    print('\n[duplicate] Kafka delivers an event twice; every consumer must notice')
    tid = order('CUS-10002', 'STR-SUB-02', kind='DIGITAL_ORDER')
    wait(tid)
    end = time.time() + 30
    event = None
    while time.time() < end and not event:
        events = call('GET', f'/events?transactionId={tid}&size=50')[1]['items']
        event = next((e for e in events if e['eventType'] == 'transaction.completed' and e['status'] == 'PROCESSED'), None)
        time.sleep(1)
    if not event:
        say('transaction.completed was not processed within 30 s; skipping')
        return
    status, body = call('POST', f"/admin/simulation/redeliver/{event['eventId']}", user='admin')
    if status == 404:
        say('The simulation harness is off (set stratum.demo.simulation-enabled); skipping')
        return
    say(f"redelivered event {event['eventId']} (simulated): {status}")
    time.sleep(5)
    rows = call('GET', f'/events?transactionId={tid}&size=50')[1]['items']
    dups = [e['consumer'] for e in rows if e['eventId'] == event['eventId'] and e['status'] == 'DUPLICATE']
    say(f"consumers that recorded a DUPLICATE and did nothing: {', '.join(sorted(dups)) or 'none yet'}")
    look(f'/transactions/{tid}', 'Events tab of the transaction (PROCESSED, then DUPLICATE)')


SCENARIOS = {'seed': seed, 'compensation': compensation, 'slow-payment': slow_payment, 'stuck-undo': stuck_undo,
             'outage': outage, 'duplicate': duplicate}

if __name__ == '__main__':
    chosen = sys.argv[1:] or list(SCENARIOS)
    unknown = [c for c in chosen if c not in SCENARIOS]
    if unknown:
        sys.exit(f"Unknown scenario {unknown}; choose from {', '.join(SCENARIOS)}")
    print(f'STRATUM demo against {BASE} (simulated downstream services)')
    for name in chosen:
        SCENARIOS[name]()
    print('\nDone.')
