# NoteTaker

A personal handwriting notes app for the **Xiaomi Pad 7 + Xiaomi Focus Pen**, built with the same feature set as Notein.

Repo: https://github.com/Anik-tB/notetaker (private)

---

## Commands

All commands are run from the project folder unless noted:

```bash
cd ~/Projects/NoteTaker
```

`adb` lives at `~/Android/Sdk/platform-tools/adb`. To type just `adb`, add it to your PATH once:

```bash
echo 'export PATH="$HOME/Android/Sdk/platform-tools:$PATH"' >> ~/.bashrc && source ~/.bashrc
```

### Quick update: put the latest build on the pad

After a push to `main`, wait for the cloud build, then install it. Plug in the pad (USB debugging on) and run:

```bash
cd ~/Projects/NoteTaker

# wait for the newest main build to finish (exits with an error if it failed)
gh run watch -R Anik-tB/notetaker --exit-status \
  $(gh run list -R Anik-tB/notetaker -b main -L 1 --json databaseId -q '.[0].databaseId')

# download the APK from the newest successful main build
RUN=$(gh run list -R Anik-tB/notetaker -b main -s success -L 1 --json databaseId -q '.[0].databaseId')
rm -rf /tmp/notetaker-apk && gh run download "$RUN" -R Anik-tB/notetaker -n NoteTaker-apk -D /tmp/notetaker-apk

# install over the old app (keeps all notes)
~/Android/Sdk/platform-tools/adb devices -l
~/Android/Sdk/platform-tools/adb install -r /tmp/notetaker-apk/app-release.apk
```

`Success` means it's installed. If something goes wrong, see steps 4–5 below.
Never uninstall to fix an install error: uninstalling deletes the notes on the pad.

### 1. Build in the cloud (no load on the laptop)

Every push to `main` builds the APK on GitHub Actions.

```bash
git add -A
git commit -m "describe the change"
git push                                   # starts the cloud build
```

Run a build without changing code:

```bash
gh workflow run "Build APK" -R Anik-tB/notetaker
```

### 2. Watch the build

```bash
gh run list  -R Anik-tB/notetaker -L 5     # recent builds and their status
gh run watch -R Anik-tB/notetaker          # live progress of the running build
gh run view  -R Anik-tB/notetaker --log-failed   # errors, if a build failed
```

Or in the browser: https://github.com/Anik-tB/notetaker/actions
(yellow dot = running, green check = done, red ✗ = failed)

### 3. Download the built APK

```bash
rm -rf /tmp/notetaker-apk
gh run download <run-id> -R Anik-tB/notetaker -n NoteTaker-apk -D /tmp/notetaker-apk   # run ID from `gh run list`
ls -la /tmp/notetaker-apk/app-release.apk
```

### 4. Install on the pad (USB debugging)

Pad setup, once: Settings → About tablet → tap **OS version** 7 times → Additional settings →
Developer options → turn on **USB debugging** and **Install via USB**. Plug in and tap **Allow**
(tick "Always allow from this computer").

```bash
adb devices -l                             # pad should show as "device" (not "unauthorized")
adb install -r /tmp/notetaker-apk/app-release.apk     # -r = update, keeps all notes
adb shell am start -n com.anik.notetaker/.MainActivity # open the app
```

If the install is blocked (`INSTALL_FAILED_USER_RESTRICTED`), copy it to the pad and tap it in Files → Downloads:

```bash
adb push /tmp/notetaker-apk/app-release.apk /sdcard/Download/NoteTaker.apk
```

If the pad shows "unauthorized": Developer options → **Revoke USB debugging authorizations**, replug, tap Allow, then:

```bash
adb kill-server && adb start-server && adb devices -l
```

### 5. Debugging on the pad

```bash
adb logcat -d -b crash | head -50                      # last crash, if the app closed itself
adb logcat -s NoteTaker                                # live app log (Focus Pen button presses show here)
adb shell dumpsys gfxinfo com.anik.notetaker | grep -E 'Total frames|Janky|percentile'   # smoothness
adb shell dumpsys gfxinfo com.anik.notetaker reset     # reset smoothness counters before a test
adb shell dumpsys meminfo com.anik.notetaker | grep -E 'TOTAL PSS|Graphics'             # app memory
adb shell am force-stop com.anik.notetaker             # close the app
```

### 6. Build on the laptop (optional)

Needs JDK 21 and the Android SDK (`local.properties` → `sdk.dir=/home/anik/Android/Sdk`).
This build is gentle: lowest CPU priority, 2 cores, no background daemons left behind.

```bash
export JAVA_HOME=~/.local/share/mise/installs/java/temurin-21.0.13+9.0.LTS
nice -n 19 ./gradlew :app:assembleRelease --no-daemon --max-workers=2 \
  -Dorg.gradle.jvmargs=-Xmx2g -Pkotlin.compiler.execution.strategy=in-process
adb install -r app/build/outputs/apk/release/app-release.apk
```

If laptop RAM stays high after a build, stop leftover build processes:

```bash
./gradlew --stop
```

### 7. Signing key (one-time, already done)

Local and cloud builds share one signing key, so each new APK installs over the old one and keeps your notes.
The cloud copy is stored as an encrypted repo secret:

```bash
base64 -w0 ~/.android/debug.keystore | gh secret set KEYSTORE_B64 -R Anik-tB/notetaker
gh secret list -R Anik-tB/notetaker
```

Keep `~/.android/debug.keystore` backed up: if it's lost, a new APK can't update the installed app
(you'd have to back up notes in the app, uninstall, reinstall, and restore).

---

## Live collaboration (Supabase, free tier)

Share a notebook and write in it together in real time: ink appears while it's being drawn, with named
cursors and "follow" (tap someone's avatar). Your friend uses a browser (`web/`) or this app (New → Join shared notebook).

| Part | Where |
|---|---|
| Database + access rules | `supabase/schema.sql` (run once in Supabase → SQL Editor) |
| Android sync | `app/.../collab/` (keys in `CollabConfig.kt`) |
| Web app | `web/` (keys in `web/config.js`), static files, no build step |

One-time setup:

```bash
# 1. supabase.com → New project. SQL Editor → paste supabase/schema.sql → Run.
# 2. Project Settings → API: copy Project URL + anon/publishable key into
#    collab/CollabConfig.kt and web/config.js (both are public by design).
# 3. Host the web app (free) and put its URL in CollabConfig.WEB_URL:
npx wrangler deploy        # uses wrangler.jsonc → https://notetaker-live.ote-aker.workers.dev
```

Use: in a notebook, ⋮ → **Collaborate live…** → Start sharing → Share… the link.
Ink and text sync; images and PDF backgrounds stay on the pad. A shared notebook reconnects by itself when opened,
and edits made offline are sent when the connection comes back.
Free-tier notes: projects pause after ~7 days unused (Restore in the dashboard); realtime is capped at 2M messages/month,
and the app sends at most ~16 messages/s per person, and only while their pen or view is moving.

## Xiaomi Focus Pen button

The button reaches apps as a key from a Bluetooth device called "Xiaomi Focus Pen".
HyperOS uses it for **Mi Canvas** by default, which blocks other apps from getting it.

1. Open the pad's **Settings** app, search **"Focus Pen"**, open the button/shortcut options, set the button to **None / Off**.
2. In NoteTaker: **Settings → Pen & touch → Focus Pen button** chooses the tool (eraser by default).
   - **Click** = switch to that tool; click again to switch back.
   - **Hold while writing** = use it temporarily.

Check that presses arrive: `adb logcat -s NoteTaker`, then press the button. You should see `pen key 157 ...` lines.

---

## Using the app

| Action | How |
|---|---|
| Tool options (pen type, colour, size) | Tap the active tool again |
| Pen presets | Tap a dot right of the tools; **long-press** to save the current pen into it |
| Undo / redo | Buttons, or 2-finger tap / 3-finger tap, or Ctrl+Z / Ctrl+Y |
| Zoom, go to page | Tap the page counter at the bottom; pinch to zoom; double-tap to toggle zoom |
| Perfect shapes | Hold the pen still at the end of a stroke, or use the Shapes tool |
| Straightedge Ruler | Tap the ruler icon in the toolbar: drag to move, drag center dial to rotate (snaps at 45°); pen snaps to the edge |
| Synchronized Audio Recording | Tap the mic icon: records lecture audio synced with your writing; tap any stroke or use the scrubber to seek audio |
| PDF Outline / TOC | Pages panel (bottom bar) → **Outline** tab: hierarchical bookmarks with tap-to-jump |
| Select & move | Select tool: tap an object, or drag a box over several; drag to move, corner dot to resize |
| Infinite page | New notebook → page size **Infinite**, or ⋮ → Page template & paper → Infinite page |
| Laser pointer | ⋮ → Laser pointer |
| Library sidebar | Tap the top-left menu icon to toggle the docked sidebar in both portrait and landscape |
| Keyboard | Ctrl+Z/Y, Ctrl+Shift+Z, Ctrl+C/X/V/D, Delete, Esc, PgUp/PgDn; Web: single keys (V, L, P, H, E, N, T, S, Space+drag) |
| Backup | Settings → Backup & restore → Back up now (pick Google Drive to keep a copy off the pad) |

## Features

| Area | What you get |
|---|---|
| Performance | Native 144 Hz display refresh rate locked, zero-allocation stylus stream, RGB_565 PDF caching (50% RAM savings), tile lookahead prefetch |
| Writing | Low-latency wet ink (Jetpack Ink front-buffer + motion prediction), pressure/tilt from the Focus Pen, 144 Hz |
| Rendering | Pages drawn in GPU-cached tiles: scrolling moves cached textures, a stroke only redraws its tile |
| Pens | Fountain, ballpoint, pencil, marker, dashed, highlighter (drawn under ink); palette + custom colours; 5 presets |
| Ruler | Acrylic straightedge with scale ticks (mm/cm), 360° angle dial with 45° magnetic snap, 0 ms front-buffered edge snapping |
| Audio Sync | Synchronized lecture audio (AAC `.m4a`), per-stroke timestamp indexing, tap stroke to seek audio, floating scrubber bar |
| Eraser | Whole-stroke or precise (pixel) erasing, size, "highlighter only" |
| Pen button | Click to toggle eraser (or lasso/highlighter), hold for temporary use |
| Palm rejection | Pen writes, fingers scroll and pinch-zoom; touches near a hovering pen are ignored |
| Shapes | Line, arrow, circle, ellipse, rectangle, triangle, polygon |
| Select tool | Select, move, resize, recolour, cut/copy/paste (across notebooks), duplicate, delete, convert handwriting to text |
| Text & images | Text boxes (size, colour, bold), insert photos, move/resize them |
| Pages | Continuous scrolling, infinite pages, 10 templates, 7 paper colours, page panel with thumbnails & PDF outline |
| PDF | Import & annotate PDFs, PDF Table of Contents outline parser with chapter navigation, "Open with" PDFs, searchable text |
| Scan | Camera document scanner into new or existing notebooks |
| Search | Handwriting (on-device ML Kit, incl. Bengali), PDF text and typed text |
| Export | Share/save as PDF (ink stays vector; infinite pages split into A4 sheets), page as PNG |
| AI | Summarize, explain, quiz, flashcards, clean up, ask (Claude, your own API key in Settings) |
| Library | Adaptive vertical/portrait tablet layouts, collapsible docked sidebar, folders, favourites, trash, sort, covers |
| Web PWA | Installable standalone Web PWA with offline service worker, desktop single-key shortcuts, live Supabase collaboration |
| Safety | Autosave, atomic page writes, full backup/restore zip |

## Project layout

```
app/src/main/java/com/anik/notetaker/
  ink/          NoteCanvasView (input, tiled rendering, straightedge ruler), EditorSession, brushes, templates, shapes
  audio/        AudioSyncManager (MediaRecorder AAC, stroke timestamp indexing, MediaPlayer seek)
  data/         Room database, repository, PdfSource (RGB_565 cache), PdfOutlineParser, export/backup
  recognition/  ML Kit handwriting recognition
  ai/           Claude study assistant
  ui/           Compose screens: library (responsive tablet split-view), editor (toolbar, panels, audio bar), settings
web/            Static HTML/JS PWA client with offline service worker (sw.js), manifest.json, live collaboration
.github/workflows/build.yml   cloud build
```

Page content is stored per page in `files/notebooks/<id>/pages/<pageId>.ink` (binary, versioned).
Metadata and the search index live in Room (`notes.db`, schema history in `app/schemas/`).
