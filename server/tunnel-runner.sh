#!/usr/bin/env bash
set -euo pipefail

export PATH="$HOME/.local/share/mise/shims:$HOME/.local/bin:/usr/local/bin:$PATH"
# Drain active tunnel connections within 1s on shutdown so user systemd's 2s DefaultTimeoutStopSec doesn't SIGKILL cloudflared.
export TUNNEL_GRACE_PERIOD="${TUNNEL_GRACE_PERIOD:-1s}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ENV_FILE="$SCRIPT_DIR/.env"
LOG_FILE="$SCRIPT_DIR/tunnel.log"
URL_FILE="$SCRIPT_DIR/.current_tunnel_url"

if [ ! -f "$ENV_FILE" ]; then
  echo "Missing $ENV_FILE. Run ./server/setup.sh first." >&2
  exit 1
fi

set -a
# shellcheck disable=SC1090
source "$ENV_FILE"
set +a

if [ -n "${CLOUD_URL:-}" ]; then
  echo "The server moved to $CLOUD_URL: no tunnel needed, and this must not redeploy the old site."
  exit 0
fi

CF_PID=""
STOP_REQUESTED=0
# shellcheck disable=SC2329
cleanup() {
  if [ -n "$CF_PID" ] && kill -0 "$CF_PID" 2>/dev/null; then
    kill "$CF_PID" 2>/dev/null || true
    wait "$CF_PID" 2>/dev/null || true
  fi
}
# shellcheck disable=SC2329
on_signal() {
  STOP_REQUESTED=1
  cleanup
  exit 0
}
wait_for_cloudflared() {
  local rc=0
  wait "$CF_PID" || rc=$?
  if [ "$STOP_REQUESTED" -eq 1 ] || [ "$rc" -eq 143 ]; then
    exit 0
  fi
  exit "$rc"
}
trap cleanup EXIT
trap on_signal INT TERM

# Wait briefly for local Go server to be ready before opening tunnel.
for _ in $(seq 1 30); do
  if curl -sf http://127.0.0.1:8787/healthz >/dev/null 2>&1; then
    break
  fi
  sleep 0.5
done

# Wait briefly for network/DNS on boot (user systemd's network-online.target does not wait for Wi-Fi).
for _ in $(seq 1 60); do
  if getent hosts region1.v2.argotunnel.com >/dev/null 2>&1; then
    break
  fi
  sleep 0.5
done

# Custom domain mode (if ~/.cloudflared/notetaker-config.yml exists and PUBLIC_URL is set).
CF_CONFIG="$HOME/.cloudflared/notetaker-config.yml"
if [ -n "${PUBLIC_URL:-}" ] && [ -f "$CF_CONFIG" ]; then
  echo "$PUBLIC_URL" >"$URL_FILE"
  /usr/bin/cloudflared tunnel --no-autoupdate --protocol http2 --config "$CF_CONFIG" run &
  CF_PID=$!
  wait_for_cloudflared
fi

# Zero-domain Free Quick Tunnel mode (HTTP/2 avoids UDP QUIC NAT timeouts on laptops).
: >"$LOG_FILE"
/usr/bin/cloudflared tunnel --no-autoupdate --protocol http2 --url http://127.0.0.1:8787 >"$LOG_FILE" 2>&1 &
CF_PID=$!

TUNNEL_URL=""
for _ in $(seq 1 60); do
  if ! kill -0 "$CF_PID" 2>/dev/null; then
    echo "cloudflared exited early. Check $LOG_FILE" >&2
    exit 1
  fi
  TUNNEL_URL="$(grep -Eo 'https://[a-z0-9-]+\.trycloudflare\.com' "$LOG_FILE" | head -n1 || true)"
  if [ -n "$TUNNEL_URL" ]; then
    break
  fi
  sleep 0.5
done

if [ -z "$TUNNEL_URL" ]; then
  echo "Timed out waiting for Quick Tunnel URL. Check $LOG_FILE" >&2
  exit 1
fi

echo "$TUNNEL_URL" >"$URL_FILE"
echo "Quick Tunnel active: $TUNNEL_URL"

"$SCRIPT_DIR/apply-client-config.sh" "$TUNNEL_URL" "$API_KEY" "${GOOGLE_CLIENT_ID:-659108664306-oo101pbcagjgvaqmfkhaj47pdt6s3gdh.apps.googleusercontent.com}"

run_wrangler() {
  local cand
  for cand in "$HOME"/.local/share/mise/installs/node/*/bin/wrangler; do
    if [ -x "$cand" ]; then
      PATH="$(dirname "$cand"):$PATH" "$cand" "$@"
      return $?
    fi
  done
  if wrangler --version >/dev/null 2>&1; then
    wrangler "$@"
    return $?
  fi
  if command -v npx >/dev/null 2>&1; then
    npx --yes wrangler "$@"
    return $?
  fi
  return 127
}

deploy_site() { (cd "$ROOT_DIR" && run_wrangler deploy); }

# Push updated web/config.js to Cloudflare Workers so web + Android pick it up automatically.
DEPLOYED=1
if ! deploy_site; then
  DEPLOYED=0
  echo "Warning: wrangler deploy failed; will retry." >&2
fi

# Quick Tunnels can die for good after sleep or a long network drop while cloudflared keeps running.
# If the internet and the local server are fine but the public URL isn't, exit: systemd then starts a new tunnel.
FAILS=0
while kill -0 "$CF_PID" 2>/dev/null; do
  sleep 20 &
  wait $! || true
  if [ "$DEPLOYED" -eq 0 ] && deploy_site; then
    DEPLOYED=1
  fi
  if curl -sf -m 10 "$TUNNEL_URL/healthz" >/dev/null 2>&1; then
    FAILS=0
  elif curl -sf -m 5 http://127.0.0.1:8787/healthz >/dev/null 2>&1 &&
    curl -sf -m 10 https://www.cloudflare.com/cdn-cgi/trace >/dev/null 2>&1; then
    FAILS=$((FAILS + 1))
    echo "Public URL check failed ($FAILS/4)" >&2
    if [ "$FAILS" -ge 4 ]; then
      echo "Tunnel is dead; restarting with a new URL." >&2
      exit 1
    fi
  fi
done

wait_for_cloudflared
