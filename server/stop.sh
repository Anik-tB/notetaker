#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if systemctl --user is-active --quiet notetaker-tunnel.service 2>/dev/null || systemctl --user is-active --quiet notetaker-server.service 2>/dev/null; then
  systemctl --user stop notetaker-tunnel.service notetaker-server.service
  echo "Stopped systemd user services."
fi

for f in .pid.tunnel .pid.server; do
  if [ -f "$SCRIPT_DIR/$f" ]; then
    pid="$(cat "$SCRIPT_DIR/$f")"
    if kill -0 "$pid" 2>/dev/null; then
      kill "$pid"
      echo "Stopped PID $pid ($f)"
    fi
    rm -f "$SCRIPT_DIR/$f"
  fi
done
rm -f "$SCRIPT_DIR/.current_tunnel_url"
