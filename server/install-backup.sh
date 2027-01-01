#!/usr/bin/env bash
# Installs the nightly backup as a systemd user timer. Safe to run again.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
UNITS="$HOME/.config/systemd/user"
mkdir -p "$UNITS"

cat >"$UNITS/notetaker-backup.service" <<UNIT
[Unit]
Description=NoteTaker backup of shared notebooks

[Service]
Type=oneshot
ExecStart=${SCRIPT_DIR}/backup.sh
Nice=10
IOSchedulingClass=idle
UNIT

cat >"$UNITS/notetaker-backup.timer" <<UNIT
[Unit]
Description=Nightly NoteTaker backup

[Timer]
OnCalendar=*-*-* 03:00:00
# Laptop off or asleep at 3:00: run as soon as it's back.
Persistent=true

[Install]
WantedBy=timers.target
UNIT

systemctl --user daemon-reload
systemctl --user enable --now notetaker-backup.timer
echo "Nightly backup is on. Next run: $(systemctl --user show notetaker-backup.timer -p NextElapseUSecRealtime --value)"
