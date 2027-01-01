#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if grep -q '^CLOUD_URL=.' "$SCRIPT_DIR/.env" 2>/dev/null; then
  echo "The server runs on Cloudflare now, so there is nothing to start here. Remove CLOUD_URL from server/.env to use this computer again."
  exit 0
fi

if ! pg_isready -h 127.0.0.1 -p 5432 >/dev/null 2>&1; then
  sudo systemctl start postgresql
fi

rm -f "$SCRIPT_DIR/.current_tunnel_url"

if systemctl --user list-unit-files notetaker-server.service >/dev/null 2>&1; then
  systemctl --user restart notetaker-server.service notetaker-tunnel.service
else
  if [ ! -x "$SCRIPT_DIR/notetaker-server" ]; then
    (cd "$SCRIPT_DIR" && go build -trimpath -ldflags="-s -w" -o notetaker-server .)
  fi
  if [ ! -f "$SCRIPT_DIR/.pid.server" ] || ! kill -0 "$(cat "$SCRIPT_DIR/.pid.server")" 2>/dev/null; then
    (cd "$SCRIPT_DIR" && nohup ./notetaker-server >"$SCRIPT_DIR/server.log" 2>&1 & echo $! >"$SCRIPT_DIR/.pid.server")
    echo "Started notetaker-server (PID $(cat "$SCRIPT_DIR/.pid.server"))"
  fi
  if [ ! -f "$SCRIPT_DIR/.pid.tunnel" ] || ! kill -0 "$(cat "$SCRIPT_DIR/.pid.tunnel")" 2>/dev/null; then
    nohup "$SCRIPT_DIR/tunnel-runner.sh" >"$SCRIPT_DIR/tunnel-runner.log" 2>&1 & echo $! >"$SCRIPT_DIR/.pid.tunnel"
    echo "Started tunnel-runner (PID $(cat "$SCRIPT_DIR/.pid.tunnel"))"
  fi
fi

echo "Waiting for tunnel URL and web config deploy..."
for _ in $(seq 1 40); do
  if [ -s "$SCRIPT_DIR/.current_tunnel_url" ]; then
    echo "Live API URL: $(cat "$SCRIPT_DIR/.current_tunnel_url")"
    exit 0
  fi
  sleep 0.5
done
echo "Server started; check $SCRIPT_DIR/tunnel.log for tunnel status."
