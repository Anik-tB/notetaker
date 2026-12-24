#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ENV_FILE="$SCRIPT_DIR/.env"

if [ -f "$ENV_FILE" ]; then
  set -a
  # shellcheck disable=SC1090
  source "$ENV_FILE"
  set +a
fi

PUBLIC_URL="${1:-${PUBLIC_URL:-}}"
API_KEY="${2:-${API_KEY:-}}"
GOOGLE_CLIENT_ID="${3:-${GOOGLE_CLIENT_ID:-659108664306-oo101pbcagjgvaqmfkhaj47pdt6s3gdh.apps.googleusercontent.com}}"

if [ -z "$PUBLIC_URL" ] || [ -z "$API_KEY" ]; then
  echo "Usage: $0 <PUBLIC_URL> <API_KEY> [GOOGLE_CLIENT_ID]" >&2
  exit 1
fi

PUBLIC_URL="${PUBLIC_URL%/}"

python3 - "$ROOT_DIR/web/config.js" "$ROOT_DIR/app/src/main/java/com/anik/notetaker/collab/CollabConfig.kt" "$PUBLIC_URL" "$API_KEY" "$GOOGLE_CLIENT_ID" <<'PY'
import pathlib, re, sys

web_cfg = pathlib.Path(sys.argv[1])
kt_cfg = pathlib.Path(sys.argv[2])
url = sys.argv[3]
key = sys.argv[4]
gid = sys.argv[5]

web_cfg.write_text(
    "// Same values as app/src/main/java/com/anik/notetaker/collab/CollabConfig.kt (both are public by design).\n"
    "window.NT_CONFIG = {\n"
    f'  SUPABASE_URL: "{url}",\n'
    f'  SUPABASE_KEY: "{key}",\n'
    f'  GOOGLE_CLIENT_ID: "{gid}",\n'
    "};\n"
)

kt = kt_cfg.read_text()
kt, n1 = re.subn(r'(const val (?:DEFAULT_)?SUPABASE_URL = )".*?"', rf'\1"{url}"', kt, count=1)
kt, n2 = re.subn(r'(const val (?:DEFAULT_)?SUPABASE_KEY = )".*?"', rf'\1"{key}"', kt, count=1)
if n1 != 1 or n2 != 1:
    raise SystemExit(f"Failed updating CollabConfig.kt (n1={n1}, n2={n2})")
kt_cfg.write_text(kt)
print(f"Updated {web_cfg} and {kt_cfg}")
PY
