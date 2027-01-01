#!/usr/bin/env bash
# Puts the shared notebooks back as they were in a backup made by backup.sh.
#   ./restore.sh                 list the backups
#   ./restore.sh <backup> [-y]   restore one (name or folder); -y doesn't ask
# The current state is backed up first, so a restore can be undone.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ -f "$SCRIPT_DIR/.env" ]; then
  set -a
  # shellcheck disable=SC1091
  source "$SCRIPT_DIR/.env"
  set +a
fi
BACKUP_DIR="${BACKUP_DIR:-$HOME/Backups/NoteTaker}"
DATA_DIR="${DATA_DIR:-$SCRIPT_DIR/data}"

if [ $# -eq 0 ]; then
  echo "Backups in $BACKUP_DIR:"
  find "$BACKUP_DIR" -mindepth 1 -maxdepth 1 -type d -name '????-??-??_??????' -printf '  %f\n' 2>/dev/null | sort
  exit 0
fi
FROM="$1"
[ -d "$FROM" ] || FROM="$BACKUP_DIR/$1"
if [ ! -f "$FROM/db.dump" ]; then
  echo "No backup at $FROM" >&2
  exit 1
fi
pg_restore --file=/dev/null "$FROM/db.dump"

if [ "${2:-}" != "-y" ]; then
  echo "This replaces ALL shared notebooks on the server with the backup $(basename "$FROM")."
  read -r -p "Type yes to continue: " ANSWER
  [ "$ANSWER" = "yes" ] || { echo "Nothing changed."; exit 1; }
fi

# Keep the chosen backup even if the safety backup below makes it the oldest one.
BACKUP_KEEP=1000000 "$SCRIPT_DIR/backup.sh"

RESTART=0
if systemctl --user is-active --quiet notetaker-server.service 2>/dev/null; then
  RESTART=1
  systemctl --user stop notetaker-server.service
fi
start_again() { [ "$RESTART" -eq 0 ] || systemctl --user start notetaker-server.service; }
trap start_again EXIT

# All or nothing: on any error the database stays as it was.
pg_restore --clean --if-exists --no-owner --no-privileges --single-transaction --exit-on-error \
  --dbname="$DATABASE_URL" "$FROM/db.dump"
# The backup may be older than the server: add what the schema got since.
PGOPTIONS="-c client_min_messages=warning" psql "$DATABASE_URL" -q -v ON_ERROR_STOP=1 -f "$SCRIPT_DIR/schema.sql"
mkdir -p "$DATA_DIR/uploads"
rsync -a "$FROM/uploads/" "$DATA_DIR/uploads/"
echo "Restored $(basename "$FROM")."
