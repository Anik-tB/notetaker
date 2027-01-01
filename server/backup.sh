#!/usr/bin/env bash
# Backs up the shared notebooks (database + uploaded images) into $BACKUP_DIR/<date>_<time>/
# and keeps the newest $BACKUP_KEEP. Runs every night (see install-backup.sh); safe to run any time.
set -euo pipefail
umask 077

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ -f "$SCRIPT_DIR/.env" ]; then
  set -a
  # shellcheck disable=SC1091
  source "$SCRIPT_DIR/.env"
  set +a
fi
BACKUP_DIR="${BACKUP_DIR:-$HOME/Backups/NoteTaker}"
BACKUP_KEEP="${BACKUP_KEEP:-14}"
DATA_DIR="${DATA_DIR:-$SCRIPT_DIR/data}"
NAME_RE='^[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{6}$'
if ! [[ "$BACKUP_KEEP" =~ ^[1-9][0-9]*$ ]]; then
  echo "BACKUP_KEEP must be a number above 0." >&2
  exit 1
fi

mkdir -p "$BACKUP_DIR"
exec 9>"$BACKUP_DIR/.lock"
flock -n 9 || { echo "Another backup is running." >&2; exit 1; }

NEW="$BACKUP_DIR/$(date +%Y-%m-%d_%H%M%S)"
WORK="$NEW.partial"
finish() {
  local rc=$?
  if [ "$rc" -ne 0 ]; then
    rm -rf -- "$WORK"
    echo "Backup FAILED." >&2
    notify-send -u critical "NoteTaker backup failed" "See: journalctl --user -u notetaker-backup" 2>/dev/null || true
  fi
}
trap finish EXIT

# After a restart PostgreSQL may still be starting.
for _ in $(seq 1 30); do
  pg_isready -q -d "$DATABASE_URL" && break
  sleep 1
done

mapfile -t OLD < <(find "$BACKUP_DIR" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' | grep -E "$NAME_RE" | sort)
mkdir "$WORK"
pg_dump --format=custom --no-owner --no-privileges --file="$WORK/db.dump" "$DATABASE_URL"
# Unreadable or incomplete dumps fail here, before any old backup is removed.
pg_restore --file=/dev/null "$WORK/db.dump"

# Images after the database, so every image the dump mentions is included. They never change once
# uploaded: files the last backup already has are hard links, which take no extra space.
LINK=()
if [ ${#OLD[@]} -gt 0 ] && [ -d "$BACKUP_DIR/${OLD[-1]}/uploads" ]; then
  LINK=(--link-dest="$BACKUP_DIR/${OLD[-1]}/uploads")
fi
mkdir -p "$DATA_DIR/uploads"
rsync -a --exclude='.up-*' "${LINK[@]}" "$DATA_DIR/uploads/" "$WORK/uploads/"
mv "$WORK" "$NEW"

OLD+=("$(basename "$NEW")")
while [ ${#OLD[@]} -gt "$BACKUP_KEEP" ]; do
  rm -rf -- "${BACKUP_DIR:?}/${OLD[0]:?}"
  OLD=("${OLD[@]:1}")
done
# Left over from a backup that was cut off (power loss).
find "$BACKUP_DIR" -mindepth 1 -maxdepth 1 -type d -name '????-??-??_??????.partial' -exec rm -rf -- {} +

echo "Backup done: $NEW ($(du -sh "$NEW" | cut -f1), ${#OLD[@]} kept)"
