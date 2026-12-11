#!/usr/bin/env bash
# Puts the local stack online at a temporary https://<random>.trycloudflare.com address, free and without an account.
#
#   scripts/share-online.sh          start the stack and the tunnel, print the public address
#   scripts/share-online.sh status   print the address if the tunnel is running
#   scripts/share-online.sh stop     close the tunnel (the stack keeps running on localhost)
#
# Needs Docker, a filled-in .env with STRATUM_DEMO_ADMIN_PASSWORD, and cloudflared on the PATH or in ~/bin
# (https://github.com/cloudflare/cloudflared/releases). The address changes on every start.
set -euo pipefail

cd "$(dirname "$0")/.."
PATH="$PATH:$HOME/bin"
STATE="$HOME/.stratum"
PID_FILE="$STATE/tunnel.pid"
LOG_FILE="$STATE/tunnel.log"
ORIGIN=http://127.0.0.1:8090
COMPOSE=(docker compose -f docker-compose.yml -f docker-compose.tunnel.yml)

fail() { echo "share-online: $*" >&2; exit 1; }

running() {
  [ -f "$PID_FILE" ] && ps -p "$(cat "$PID_FILE")" -o command= 2>/dev/null | grep -q 'cloudflared.*tunnel'
}

address() { grep -oE 'https://[a-z0-9-]+\.trycloudflare\.com' "$LOG_FILE" 2>/dev/null | grep -v '//api\.' | head -n 1 || true; }

# A new name takes from a few seconds to a few minutes to appear in DNS, and opening it too early makes this machine remember "not found" for
# minutes. So ask Cloudflare's resolver over HTTPS, which leaves the local DNS cache alone.
wait_for_dns() {
  local host; host=$(address); host=${host#https://}
  echo "Tunnel open. Waiting for the address to appear in DNS (up to 5 minutes)..."
  for _ in $(seq 1 150); do
    if curl -fsS -m 5 -H 'accept: application/dns-json' "https://1.1.1.1/dns-query?name=$host&type=A" 2>/dev/null | grep -q '"data"'; then
      sleep 3
      return
    fi
    sleep 2
  done
  echo "The address is not in DNS yet; wait a few minutes before opening it."
}

setting() { sed -n "s/^$1=//p" .env | tail -n 1; }

start() {
  command -v cloudflared >/dev/null || fail "cloudflared not found; put it on the PATH or in ~/bin"
  [ -f .env ] || fail ".env not found; copy .env.example and fill it in"
  local admin; admin=$(setting STRATUM_DEMO_ADMIN_PASSWORD)
  [ "${#admin}" -ge 12 ] || fail "set STRATUM_DEMO_ADMIN_PASSWORD (12+ characters) in .env first"
  [ "$admin" != "$(setting STRATUM_DEMO_PASSWORD)" ] || fail "STRATUM_DEMO_ADMIN_PASSWORD must differ from STRATUM_DEMO_PASSWORD"

  if running; then
    echo "Already online: $(address)"
    return
  fi

  "${COMPOSE[@]}" up -d --wait

  mkdir -p "$STATE"
  : > "$LOG_FILE"
  nohup cloudflared tunnel --no-autoupdate --url "$ORIGIN" > "$LOG_FILE" 2>&1 < /dev/null &
  echo $! > "$PID_FILE"

  for _ in $(seq 1 60); do
    running || fail "the tunnel stopped; see $LOG_FILE"
    if [ -n "$(address)" ] && grep -q 'Registered tunnel connection' "$LOG_FILE"; then
      wait_for_dns
      echo
      echo "STRATUM is online: $(address)"
      echo "It stays up while this machine is awake and online. Stop with: scripts/share-online.sh stop"
      return
    fi
    sleep 1
  done
  stop >/dev/null
  fail "no tunnel after 60 s; see $LOG_FILE"
}

stop() {
  if running; then kill "$(cat "$PID_FILE")"; fi
  rm -f "$PID_FILE"
  "${COMPOSE[@]}" rm -sf tunnel-proxy >/dev/null 2>&1 || true
  echo "Offline. The stack is still running at http://localhost:8088"
}

case "${1:-start}" in
  start) start ;;
  stop) stop ;;
  status) if running; then echo "Online: $(address)"; else echo "Offline"; fi ;;
  *) fail "unknown command '$1' (start, status, stop)" ;;
esac
