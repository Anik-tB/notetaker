# NoteTaker Self-Hosted Backend (Local PostgreSQL + Go + Free Cloudflare Quick Tunnel)

> **Since 1 January 2027 the live server is on Cloudflare (`../cloud`), not on this computer.** `CLOUD_URL` in
> `server/.env` says so: the tunnel stays off, and the nightly backup fetches everything from Cloudflare.
> The code here still works for hosting it yourself, and the tests compare the two servers.
>
> Put a backup back (replaces everything on the server): with `ADMIN_TOKEN` and `API_KEY` from `server/.env`,
> `node cloud/data.mjs load https://notetaker-live.ote-aker.workers.dev ~/Backups/NoteTaker/<date>`.
> Backups from before the move contain `db.dump` instead and belong to `./server/restore.sh`.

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

## Backups

Every night at 3:00 (or as soon as the laptop is on again) the database and the uploaded images are
saved to `~/Backups/NoteTaker/`; the newest 14 backups are kept. `setup.sh` turns this on, or run
`./server/install-backup.sh`. Set `BACKUP_DIR` in `server/.env` to use another disk or a synced folder.

```bash
./server/backup.sh                       # back up now
./server/restore.sh                      # list backups
./server/restore.sh 2027-01-01_030000    # go back to one (the current state is backed up first)
```

## Upload limits

The API key is public, so the server limits what it allows: images go only into notebooks that exist,
at most 1 GB per notebook and 20 GB in all, uploads stop when less than 5 GB of the disk is free, and
each address has a budget that refills. Change the sizes in `server/.env` (see `.env.example`).
