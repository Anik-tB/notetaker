#!/usr/bin/env bash
# Backs up, wrecks and restores a throwaway database, and checks the nightly clean-up.
# Needs DATABASE_URL (never your real one: everything in it is replaced).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [ -f "$ROOT/server/.env" ]; then
  echo "server/.env exists: this looks like the real server. Not running." >&2
  exit 1
fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
export BACKUP_DIR="$TMP/backups" DATA_DIR="$TMP/data" BACKUP_KEEP=3
sql() { psql "$DATABASE_URL" -qAt -v ON_ERROR_STOP=1 -c "$1"; }
state() {
  sql "select md5(string_agg(t::text, '|' order by id)) from board_items t where code = 'backuptest12'"
  (cd "$DATA_DIR/uploads" && find . -type f -exec md5sum {} + | sort)
}
backups() { find "$BACKUP_DIR" -mindepth 1 -maxdepth 1 -type d | sort; }

sql "select nt_create_board('backuptest12', 'Before')"
sql "select nt_apply('backuptest12', '[{\"id\":\"1\",\"page\":\"p\",\"data\":{\"v\":\"আমার নোট\"}},{\"id\":\"2\",\"page\":\"p\",\"data\":{\"x\":1.5}}]', '{}')"
mkdir -p "$DATA_DIR/uploads/backuptest12"
echo image >"$DATA_DIR/uploads/backuptest12/a.png"
"$ROOT/server/backup.sh"
FIRST="$(backups)"
WANT="$(state)"

sql "delete from boards; select nt_create_board('addedlater12', 'After')" >/dev/null
rm "$DATA_DIR/uploads/backuptest12/a.png"
"$ROOT/server/restore.sh" "$(basename "$FIRST")" -y
[ "$(state)" = "$WANT" ] || { echo "FAIL: the restored notebooks differ"; exit 1; }
[ "$(sql "select count(*) from boards where code = 'addedlater12'")" = 0 ] || { echo "FAIL: later data is still there"; exit 1; }
echo "PASS  restore brings everything back"

mkdir "$BACKUP_DIR/my own folder"
for _ in 1 2 3; do sleep 1.1; "$ROOT/server/backup.sh"; done
[ "$(backups | grep -c '/20')" = 3 ] && [ ! -d "$FIRST" ] && [ -d "$BACKUP_DIR/my own folder" ] ||
  { echo "FAIL: clean-up kept the wrong backups"; backups; exit 1; }
[ "$(stat -c %h "$(backups | grep '/20' | tail -1)/uploads/backuptest12/a.png")" -ge 3 ] || { echo "FAIL: images are copied every night"; exit 1; }
echo "PASS  old backups are removed, nothing else is"

if DATABASE_URL="postgres://nobody:x@127.0.0.1:1/none" timeout 60 "$ROOT/server/backup.sh" 2>/dev/null; then
  echo "FAIL: a failed backup reported success"; exit 1
fi
[ "$(backups | grep -c '/20')" = 3 ] || { echo "FAIL: a failed backup left or removed something"; exit 1; }
echo "PASS  a failed backup changes nothing"
