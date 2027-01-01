#!/usr/bin/env bash
set -euo pipefail

export PATH="$HOME/.local/share/mise/shims:$HOME/.local/bin:/usr/local/bin:$PATH"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ENV_FILE="$SCRIPT_DIR/.env"
TUNNEL_NAME="notetaker-api"
CF_CONFIG="$HOME/.cloudflared/notetaker-config.yml"

echo "==> [1/7] Checking packages (postgresql, cloudflared, npm)..."
MISSING=()
command -v postgres >/dev/null 2>&1 || [ -x /usr/bin/postgres ] || MISSING+=(postgresql)
command -v rsync >/dev/null 2>&1 || MISSING+=(rsync)
command -v cloudflared >/dev/null 2>&1 || MISSING+=(cloudflared)
if ! command -v wrangler >/dev/null 2>&1 && ! command -v npx >/dev/null 2>&1; then
  MISSING+=(npm)
fi
if [ ${#MISSING[@]} -gt 0 ]; then
  echo "Installing missing Arch packages: ${MISSING[*]}"
  sudo pacman -S --needed --noconfirm "${MISSING[@]}"
fi

echo "==> [2/7] Initializing & tuning local PostgreSQL (low-RAM mode)..."
if ! sudo test -f /var/lib/postgres/data/PG_VERSION; then
  sudo -u postgres initdb -D /var/lib/postgres/data --locale=C.UTF-8 --encoding=UTF8
fi

sudo mkdir -p /var/lib/postgres/data/conf.d
sudo tee /var/lib/postgres/data/conf.d/notetaker-low-mem.conf >/dev/null <<'CONF'
# Tuned for low laptop memory & battery usage
shared_buffers = 64MB
work_mem = 4MB
maintenance_work_mem = 32MB
max_connections = 25
max_parallel_workers_per_gather = 1
CONF
sudo chown postgres:postgres /var/lib/postgres/data/conf.d /var/lib/postgres/data/conf.d/notetaker-low-mem.conf

if ! sudo grep -qE "^[[:space:]]*include_dir[[:space:]]*=[[:space:]]*'conf\.d'" /var/lib/postgres/data/postgresql.conf; then
  echo "include_dir = 'conf.d'" | sudo tee -a /var/lib/postgres/data/postgresql.conf >/dev/null
fi

sudo systemctl enable postgresql
sudo systemctl restart postgresql

echo "==> [3/7] Configuring .env..."
if [ -f "$ENV_FILE" ]; then
  set -a
  # shellcheck disable=SC1090
  source "$ENV_FILE"
  set +a
fi

DB_PASS="${DB_PASS:-}"
if [ -z "${DATABASE_URL:-}" ]; then
  DB_PASS="$(openssl rand -hex 20)"
  DATABASE_URL="postgres://notetaker:${DB_PASS}@127.0.0.1:5432/notetaker?sslmode=disable"
elif [ -z "$DB_PASS" ]; then
  DB_PASS="$(python3 -c 'import urllib.parse, sys; print(urllib.parse.urlparse(sys.argv[1]).password or "")' "$DATABASE_URL")"
fi

API_KEY="${API_KEY:-nt_pub_$(openssl rand -hex 16)}"
JWT_SECRET="${JWT_SECRET:-$(openssl rand -hex 32)}"
WEB_URL="${WEB_URL:-https://notetaker-live.ote-aker.workers.dev}"
GOOGLE_CLIENT_ID="${GOOGLE_CLIENT_ID:-659108664306-oo101pbcagjgvaqmfkhaj47pdt6s3gdh.apps.googleusercontent.com}"

echo ""
echo "Choose tunnel mode:"
echo "  1) Free Cloudflare Quick Tunnel (no domain needed, auto-updates web/Android) [Recommended]"
echo "  2) Custom domain already in Cloudflare DNS"
read -r -p "Select [1/2] (default 1): " MODE_CHOICE

PUBLIC_URL=""
GOOGLE_CLIENT_SECRET="${GOOGLE_CLIENT_SECRET:-}"
API_DOMAIN=""

if [ "${MODE_CHOICE:-1}" = "2" ]; then
  read -r -p "Enter your Cloudflare API subdomain (e.g. nt-api.yourdomain.com): " API_DOMAIN
  API_DOMAIN="${API_DOMAIN#https://}"
  API_DOMAIN="${API_DOMAIN#http://}"
  API_DOMAIN="${API_DOMAIN%%/*}"
  if [ -z "$API_DOMAIN" ]; then
    echo "Domain is required for custom domain mode." >&2
    exit 1
  fi
  PUBLIC_URL="https://${API_DOMAIN}"
  if [ -z "$GOOGLE_CLIENT_SECRET" ]; then
    read -r -p "Optional GOOGLE_CLIENT_SECRET (press Enter to skip): " GOOGLE_CLIENT_SECRET
  fi
fi

cat >"$ENV_FILE" <<ENV
LISTEN_ADDR=127.0.0.1:8787
PUBLIC_URL=${PUBLIC_URL}
WEB_URL=${WEB_URL}
DATABASE_URL=${DATABASE_URL}
API_KEY=${API_KEY}
JWT_SECRET=${JWT_SECRET}
GOOGLE_CLIENT_ID=${GOOGLE_CLIENT_ID}
GOOGLE_CLIENT_SECRET=${GOOGLE_CLIENT_SECRET}
ALLOWED_ORIGINS=${WEB_URL},http://localhost:8080,http://127.0.0.1:8080,http://localhost:3000
DATA_DIR=${SCRIPT_DIR}/data
MAX_UPLOAD_BYTES=15728640
ENV
chmod 600 "$ENV_FILE"

echo "==> [4/7] Creating PostgreSQL user, database & schema..."
DB_PASS_SQL="${DB_PASS//\'/\'\'}"
sudo -u postgres psql -v ON_ERROR_STOP=1 <<SQL
DO \$\$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'notetaker') THEN
    CREATE ROLE notetaker WITH LOGIN PASSWORD '${DB_PASS_SQL}';
  ELSE
    ALTER ROLE notetaker WITH PASSWORD '${DB_PASS_SQL}';
  END IF;
END \$\$;
SQL

if ! sudo -u postgres psql -tAc "SELECT 1 FROM pg_database WHERE datname='notetaker'" | grep -q 1; then
  sudo -u postgres createdb -O notetaker notetaker
fi
sudo -u postgres psql -d notetaker -c "ALTER SCHEMA public OWNER TO notetaker;" >/dev/null
PGPASSWORD="$DB_PASS" psql -h 127.0.0.1 -U notetaker -d notetaker -v ON_ERROR_STOP=1 -f "$SCRIPT_DIR/schema.sql" >/dev/null
echo "PostgreSQL schema applied cleanly."

echo "==> [5/7] Building Go backend binary..."
if command -v go >/dev/null 2>&1; then
  (cd "$SCRIPT_DIR" && go build -trimpath -ldflags="-s -w" -o notetaker-server .)
elif [ ! -x "$SCRIPT_DIR/notetaker-server" ]; then
  echo "Go is not in PATH and server/notetaker-server binary was not found." >&2
  exit 1
fi

echo "==> [6/7] Configuring Cloudflare Tunnel & Workers deploy..."
if [ -n "$API_DOMAIN" ]; then
  if [ ! -f "$HOME/.cloudflared/cert.pem" ]; then
    cloudflared tunnel login
  fi
  TUNNEL_ID="$(cloudflared tunnel list --output json | python3 -c 'import json,sys; ts=json.load(sys.stdin) or []; print(next((t["id"] for t in ts if t["name"]=="notetaker-api"), ""))')"
  if [ -z "$TUNNEL_ID" ]; then
    cloudflared tunnel create "$TUNNEL_NAME"
    TUNNEL_ID="$(cloudflared tunnel list --output json | python3 -c 'import json,sys; ts=json.load(sys.stdin) or []; print(next((t["id"] for t in ts if t["name"]=="notetaker-api"), ""))')"
  fi
  cloudflared tunnel route dns --overwrite-dns "$TUNNEL_NAME" "$API_DOMAIN"
  CRED_FILE="$HOME/.cloudflared/${TUNNEL_ID}.json"
  cat >"$CF_CONFIG" <<YAML
tunnel: ${TUNNEL_ID}
credentials-file: ${CRED_FILE}

ingress:
  - hostname: ${API_DOMAIN}
    service: http://127.0.0.1:8787
  - service: http_status:404
YAML
else
  rm -f "$CF_CONFIG"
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

  # Ensure wrangler auth works so tunnel-runner.sh can auto-deploy web/config.js.
  (cd "$ROOT_DIR" && (run_wrangler whoami >/dev/null 2>&1 || run_wrangler login))
fi

echo "==> [7/7] Installing systemd user services & starting..."
chmod +x "$SCRIPT_DIR/apply-client-config.sh" "$SCRIPT_DIR/tunnel-runner.sh" "$SCRIPT_DIR/start.sh" "$SCRIPT_DIR/stop.sh"

mkdir -p "$HOME/.config/systemd/user"
cat >"$HOME/.config/systemd/user/notetaker-server.service" <<UNIT
[Unit]
Description=NoteTaker Local Postgres Backend
After=network-online.target

[Service]
WorkingDirectory=${SCRIPT_DIR}
ExecStart=${SCRIPT_DIR}/notetaker-server
Restart=on-failure
RestartSec=3

[Install]
WantedBy=default.target
UNIT

cat >"$HOME/.config/systemd/user/notetaker-tunnel.service" <<UNIT
[Unit]
Description=NoteTaker Cloudflare Tunnel
After=notetaker-server.service network-online.target
Wants=notetaker-server.service

[Service]
WorkingDirectory=${SCRIPT_DIR}
ExecStart=${SCRIPT_DIR}/tunnel-runner.sh
SuccessExitStatus=SIGTERM 143
TimeoutStopSec=5s
Restart=on-failure
RestartSec=5

[Install]
WantedBy=default.target
UNIT

rm -f "$SCRIPT_DIR/.current_tunnel_url"

if systemctl --user show-environment >/dev/null 2>&1; then
  systemctl --user daemon-reload
  systemctl --user restart notetaker-server.service notetaker-tunnel.service
  "$SCRIPT_DIR/install-backup.sh"
else
  "$SCRIPT_DIR/start.sh"
fi

# Wait up to 30s for tunnel-runner to write .current_tunnel_url
LIVE_URL=""
for _ in $(seq 1 60); do
  if [ -s "$SCRIPT_DIR/.current_tunnel_url" ]; then
    LIVE_URL="$(cat "$SCRIPT_DIR/.current_tunnel_url")"
    break
  fi
  sleep 0.5
done

if systemctl --user show-environment >/dev/null 2>&1; then
  read -r -p "Auto-start NoteTaker server + tunnel when you log in? [y/N]: " AUTO_START
  if [[ "${AUTO_START,,}" == "y" || "${AUTO_START,,}" == "yes" ]]; then
    systemctl --user enable notetaker-server.service notetaker-tunnel.service
  fi
fi

echo ""
echo "================================================================"
echo "Setup complete! Local Postgres + Go Server + Tunnel are running."
[ -n "$LIVE_URL" ] && echo "Active API URL : ${LIVE_URL}"
echo "Hosted Web URL : ${WEB_URL}"
echo ""
echo "Remaining 2 manual steps (ONE TIME ONLY):"
echo "1) Google Cloud Console -> Google Auth Platform -> Clients -> NoteTaker web:"
if [ -n "$API_DOMAIN" ]; then
  echo "   - Authorised JavaScript origins: ${PUBLIC_URL} and ${WEB_URL}"
  echo "   - Authorised redirect URIs: ${PUBLIC_URL}/auth/v1/callback"
else
  echo "   - Authorised JavaScript origins: ${WEB_URL}"
  echo "   - Authorised redirect URIs: (leave empty / delete unused empty row)"
fi
echo "2) Install updated Android APK once (future tunnel URL changes sync automatically!):"
echo "   cd ${ROOT_DIR} && ./gradlew installRelease"
echo "================================================================"
