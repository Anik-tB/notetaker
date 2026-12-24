# NoteTaker Self-Hosted Backend (Local PostgreSQL + Go + Free Cloudflare Quick Tunnel)

Ultra-lightweight replacement for Supabase (~12 MB Go binary + low-RAM tuned local PostgreSQL).
Works **with zero purchased domain** using Cloudflare Quick Tunnel + automatic `config.js` syncing on your Cloudflare Workers site (`https://notetaker-live.ote-aker.workers.dev`).

Provides 100% compatible endpoints for both the Android app and Web app:
- `/rest/v1/rpc/nt_*` -> local PostgreSQL (`server/schema.sql`)
- `/realtime/v1/websocket` -> Phoenix-compatible WebSocket hub (`nt-*` and `user-*`)
- `/storage/v1/object/nt-files/...` -> local disk image/background storage (`server/data/uploads/`)
- `/auth/v1/...` -> Google Sign-In (`grant_type=id_token`) + persistent PostgreSQL sessions

## One-time Setup

```bash
cd server
chmod +x *.sh
./setup.sh
```

Then (one time only):
1. In **Google Cloud Console -> Google Auth Platform -> Clients -> NoteTaker web**:
   - **Authorised JavaScript origins**: `https://notetaker-live.ote-aker.workers.dev`
   - **Authorised redirect URIs**: leave empty (not needed for Quick Tunnel + Google Identity Services)
2. Install the updated Android APK once (future Quick Tunnel URL changes are picked up automatically from `https://notetaker-live.ote-aker.workers.dev/config.js`):
   ```bash
   ./gradlew installRelease
   ```

## Daily Control (to save battery when not collaborating)

```bash
./server/start.sh   # starts Postgres, Go backend, Quick Tunnel & updates web/config.js
./server/stop.sh    # stops Go backend + tunnel cleanly
```
