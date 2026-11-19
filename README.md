# NoteTaker

A personal handwriting notes app for the **Xiaomi Pad 7 + Xiaomi Focus Pen**, built with the same feature set as Notein, paired with a real-time web whiteboard client.

- **Repo**: [https://github.com/Anik-tB/notetaker](https://github.com/Anik-tB/notetaker) (private)
- **Live Web App**: [https://notetaker-live.ote-aker.workers.dev](https://notetaker-live.ote-aker.workers.dev)

---

## Commands

All commands are run from the project root unless noted:

```bash
cd ~/Projects/NoteTaker
```

`adb` lives at `~/Android/Sdk/platform-tools/adb`. To run `adb` directly from anywhere, add it to your PATH:

```bash
echo 'export PATH="$HOME/Android/Sdk/platform-tools:$PATH"' >> ~/.bashrc && source ~/.bashrc
```

---

### Quick Update: Put the Latest Build on the Pad

After pushing to `main`, wait for the cloud build to finish, then install it. Connect the pad via USB (with USB debugging enabled) and run:

```bash
cd ~/Projects/NoteTaker

# 1. Wait for the newest main build to finish (exits with error if it fails)
gh run watch -R Anik-tB/notetaker --exit-status \
  $(gh run list -R Anik-tB/notetaker -b main -L 1 --json databaseId -q '.[0].databaseId')

# 2. Download the APK from the latest successful main build
RUN=$(gh run list -R Anik-tB/notetaker -b main -s success -L 1 --json databaseId -q '.[0].databaseId')
rm -rf /tmp/notetaker-apk && (
  gh run download "$RUN" -R Anik-tB/notetaker -n NoteTaker-apk -D /tmp/notetaker-apk 2>/dev/null || \
  gh run download "$RUN" -R Anik-tB/notetaker -n NoteTaker-apks -D /tmp/notetaker-apk
)

# 3. Locate the release APK and install over the old app (keeps all notes)
APK=$(find /tmp/notetaker-apk -name "*release*.apk" | head -n 1)
~/Android/Sdk/platform-tools/adb devices -l
~/Android/Sdk/platform-tools/adb install -r "$APK"
```

`Success` means it's installed. If something goes wrong, see steps 4–5 below.
> **Note**: Never uninstall the app to fix an install error. Uninstalling deletes local notes stored on the pad.

---

### 1. Build in the Cloud (No Laptop CPU Load)

Every push to `main` automatically triggers GitHub Actions to build the APKs.

```bash
git add -A
git commit -m "describe the change"
git push origin main
```

To trigger a manual build on GitHub without modifying code:

```bash
gh workflow run "Build APK" -R Anik-tB/notetaker
```

---

### 2. Monitor Cloud Builds

```bash
gh run list  -R Anik-tB/notetaker -L 5           # View recent builds and their statuses
gh run watch -R Anik-tB/notetaker                # Stream live progress of running build
gh run view  -R Anik-tB/notetaker --log-failed   # Inspect failure logs if a build failed
```

Or view directly in the browser: [GitHub Actions Builds](https://github.com/Anik-tB/notetaker/actions).
- 🟡 Yellow: Running
- 🟢 Green: Succeeded
- 🔴 Red: Failed

---

### 3. Download the Built APK

Artifacts available from each successful build:
- `NoteTaker-apk`: Contains the optimized `app-release.apk`
- `NoteTaker-apks`: Contains the release APK (for compatibility with legacy download scripts)

```bash
rm -rf /tmp/notetaker-apk

# Download release APK directly
RUN=$(gh run list -R Anik-tB/notetaker -b main -s success -L 1 --json databaseId -q '.[0].databaseId')
gh run download "$RUN" -R Anik-tB/notetaker -n NoteTaker-apk -D /tmp/notetaker-apk

# Verify downloaded APK
ls -la /tmp/notetaker-apk/app-release.apk
```

---

### 4. Install on the Pad (USB Debugging)

**One-time Pad setup**:
1. Open **Settings** → **About tablet**.
2. Tap **OS version** 7 times to enable Developer Options.
3. Go to **Additional settings** → **Developer options**.
4. Enable **USB debugging** and **Install via USB**.
5. Connect USB cable, allow USB debugging on the prompt, and check *"Always allow from this computer"*.

```bash
# Check connection (should show as "device", not "unauthorized")
adb devices -l

# Install update (retains user data and notebooks)
adb install -r /tmp/notetaker-apk/app-release.apk

# Launch NoteTaker
adb shell am start -n com.anik.notetaker/.MainActivity
```

If install is blocked by system permission (`INSTALL_FAILED_USER_RESTRICTED`), push the APK directly to internal storage and tap it in the **Files** app:

```bash
adb push /tmp/notetaker-apk/app-release.apk /sdcard/Download/NoteTaker.apk
```

If the device shows as `unauthorized`:
1. In Developer options, tap **Revoke USB debugging authorizations**.
2. Re-plug USB cable and tap **Allow**.
3. Reset adb server:
   ```bash
   adb kill-server && adb start-server && adb devices -l
   ```

---

### 5. Debugging & Performance Profiling

```bash
adb logcat -d -b crash | head -50                       # View recent crash backtrace
adb logcat -s NoteTaker                                 # Stream live app logs (including pen button events)
adb shell dumpsys gfxinfo com.anik.notetaker | grep -E 'Total frames|Janky|percentile' # 144Hz frame stats
adb shell dumpsys gfxinfo com.anik.notetaker reset      # Reset gfx counters before benchmarking
adb shell dumpsys meminfo com.anik.notetaker | grep -E 'TOTAL PSS|Graphics'            # Memory consumption
adb shell am force-stop com.anik.notetaker              # Force stop app
```

---

### 6. Build on Laptop (Optional / Emergency)

Requires JDK 21 and Android SDK configured in `local.properties` (`sdk.dir=/home/anik/Android/Sdk`). Configured with gentle limits to avoid laptop heating:

```bash
export JAVA_HOME=~/.local/share/mise/installs/java/temurin-21.0.13+9.0.LTS
nice -n 19 ./gradlew :app:assembleRelease --no-daemon --max-workers=2 \
  -Dorg.gradle.jvmargs=-Xmx2g -Pkotlin.compiler.execution.strategy=in-process
adb install -r app/build/outputs/apk/release/app-release.apk
```

To cleanly terminate leftover Gradle daemons:

```bash
./gradlew --stop
```

---

### 7. Keystore & App Signing

Both local and cloud builds share the same signing key so that every newly built APK seamlessly installs over the existing app without requiring an uninstall:

- **Cloud Secret**: Encrypted in repo secrets as `KEYSTORE_B64`.
- **Local Keystore**: `~/.android/debug.keystore` (or generated on demand in CI).

```bash
base64 -w0 ~/.android/debug.keystore | gh secret set KEYSTORE_B64 -R Anik-tB/notetaker
gh secret list -R Anik-tB/notetaker
```

---

## Web Whiteboard & Collaboration

The web client (`web/`) is an Excalidraw-style vector whiteboard with live collaboration, local file support, and offline PWA capability.

- **Hosted URL**: [https://notetaker-live.ote-aker.workers.dev](https://notetaker-live.ote-aker.workers.dev)
- **Deployment**: Powered by Cloudflare Workers (static asset pipeline via `wrangler.jsonc`):
  ```bash
  npx wrangler deploy
  # Or with mise:
  PATH="$HOME/.local/share/mise/shims:$PATH" npx wrangler deploy
  ```

### Web Client Features:
- **Drawing Tools**: Free draw (Pen), Highlighter, Eraser (with continuous size slider & preset dots), Shapes (Rectangle, Diamond, Ellipse, Arrow, Line), Text editor, and Selection tool.
- **Dynamic Viewport Inset**: Topbar-aware camera positioning (`topInset`) keeping note pages floating neatly below the fixed topbar with comfortable breathing room across desktop and mobile viewports.
- **Dual-Pass Gaussian Drop Shadow**: Photorealistic ambient contact halo and directional key elevation shadow with adaptive contrast for light/dark desk and paper modes plus crisp edge framing.
- **Tool Locking**: Click the padlock tool icon (or double-click any tool) to lock the active tool for continuous drawing without switching back to selection.
- **Custom Pixel Art Pen Cursor**: Distinctive pixel-art pen cursor with live tip indicator matching user stylus/mouse movement.
- **Advanced Text Boxes**: Multi-handle controls supporting both horizontal box-width resizing with auto-wrapping (side handle) and proportional font size scaling (corner handle).
- **Canvas Customization**: 5 canvas background swatches with dark mode support; Light, Dark, and System theme switches.
- **Import & Export**:
  - **Open / Import**: Supports `.notetaker`, `.excalidraw`, `.json` vector files, and `.pdf` documents.
  - **Export**: Instant export to PNG, vector PDF, or JSON format.
- **Navigation**: Integrated interactive minimap navigator with live viewport indicator and pan/zoom coordinates.
- **Offline PWA**: Service Worker caching (`sw.js`, cache `v41`) enables full offline editing, background syncing, and standalone desktop installation.
- **Zero-Jank Live Supabase Sync**: Real-time vector stroke synchronization, collaborator presence indicators, multiplayer cursors, and conflict-free background serialization.

---

## Xiaomi Focus Pen Button Configuration

The Xiaomi Focus Pen sends Bluetooth key events (default keycode `157`). By default, HyperOS assigns this button to Mi Canvas, which intercepts the signal.

1. Open pad **Settings** → search for **Focus Pen** → set button shortcut to **None / Off**.
2. In NoteTaker: **Settings** → **Pen & touch** → **Focus Pen button**:
   - **Click**: Toggle between current drawing tool and eraser (or lasso/highlighter).
   - **Hold while writing**: Temporarily activate the tool until released.
3. Test button detection via ADB:
   ```bash
   adb logcat -s NoteTaker
   ```
   Pressing the button will output `pen key 157 ...` in the log.

---

## Keyboard Shortcuts

| Shortcut | Action (Android & Web) |
|---|---|
| `V` / `1` | Select tool |
| `P` / `7` | Pen / Freehand brush |
| `H` / `8` | Highlighter brush |
| `E` / `0` | Eraser tool |
| `R` / `2` | Rectangle shape |
| `D` / `3` | Diamond shape |
| `O` / `4` | Ellipse / Circle shape |
| `A` / `5` | Arrow tool |
| `L` / `6` | Line tool |
| `T` / `9` | Text tool |
| `Ctrl + Z` | Undo |
| `Ctrl + Y` / `Ctrl + Shift + Z` | Redo |
| `Ctrl + C` / `Ctrl + X` / `Ctrl + V` | Copy / Cut / Paste |
| `Ctrl + D` | Duplicate selection |
| `Delete` / `Backspace` | Delete selection |
| `Ctrl + O` | Open / Import file (`.notetaker`, `.excalidraw`, `.pdf`, `.json`) |
| `Ctrl + Shift + E` | Export image (PNG) |
| `Ctrl + F` | Find on canvas |
| `?` | Show Help & Shortcuts cheatsheet |
| `Space + Drag` | Pan canvas |

---

## Feature Comparison Matrix

| Area | Features & Specifications |
|---|---|
| **Display & Performance** | Native 144 Hz display refresh lock; zero-allocation stylus event loop; RGB_565 PDF render cache (50% RAM savings); predictive tile lookahead caching. |
| **Stylus & Ink Engine** | Low-latency wet ink via Jetpack Ink front-buffer and motion prediction; pressure and tilt sensitivity from Xiaomi Focus Pen at 144 Hz. |
| **Tiled Rendering** | GPU-cached tile system; panning and scrolling translate cached textures without full canvas re-draws. |
| **Canvas & Page Architecture** | Dynamic top inset (`topInset`) preventing topbar page clipping; 9-slice Gaussian shadow on Android and dual-pass physical Gaussian shadow on Web with adaptive contrast; mutable slot pages for live paper and theme switching. |
| **Editor UI & Ergonomics** | Streamlined top bar with deduplicated tool icons; unified live collaboration status pill with presence avatars; redesigned properties panel; interactive minimap synced with canvas viewport. |
| **Brushes & Presets** | Fountain pen, ballpoint, pencil, marker, dashed line, highlighter (rendered beneath ink layer); hex palette + custom color picker; 5 fast presets. |
| **Straightedge Ruler** | Acrylic straightedge with metric millimeter/centimeter scale ticks, 360° rotation dial with 45° magnetic snap, 0 ms front-buffered edge constraint. |
| **Lecture Audio Sync** | Synchronized audio recording (AAC `.m4a`); per-stroke timestamp indexing; tap any handwritten stroke to jump playback to that moment; interactive scrubber. |
| **Eraser** | Object/whole-stroke erasing or precision pixel erasing; adjustable size slider; "highlighter only" filter mode. |
| **Palm Rejection** | Multi-touch rejection: pen draws while fingers navigate, pinch-zoom, and pan; hovering stylus suppresses stray capacitive touches; strict rejection in Lasso and Shape modes when "Finger drawing" is disabled so hands freely scroll instead of making unwanted selections. |
| **Typography & Text Editing** | Professional text box manipulation: dual-mode bounding box with side-handle for horizontal width reflow and corner-handle for proportional font-size scaling; rich font, size, and color presets across Pad and Web. |
| **PDF Annotation** | Import multi-page PDFs; hierarchical Table of Contents (TOC) outline tree with jump-to-chapter; vector ink overlays; text search within PDFs. |
| **Document Scanner** | Integrated camera document scanner with edge perspective correction. |
| **On-Device OCR** | Offline handwriting recognition via Google ML Kit (including English, Bengali, and multi-language support). |
| **AI Study Assistant** | Summarization, quiz generation, study flashcards, note cleanup, and query assistant (Claude API integration via personal API key). |
| **Export Formats** | High-fidelity vector PDF export (infinite pages automatically sliced into A4 sheets), PNG image export, and JSON backups. |
| **Cloud Collaboration** | Real-time Supabase integration with multiplayer presence, live wet-ink streaming, deferred mid-stroke relayouts/redraws, and asynchronous JSON serialization on background dispatchers for completely stutter-free writing. |

---

## Project Structure

```
NoteTaker/
├── app/src/main/java/com/anik/notetaker/
│   ├── ink/          # NoteCanvasView (input, tiled rendering, straightedge ruler, brushes, shapes)
│   ├── audio/        # AudioSyncManager (MediaRecorder AAC, stroke timestamp index, MediaPlayer seek)
│   ├── data/         # Room database, repository, PdfSource (RGB_565 cache), PdfOutlineParser
│   ├── recognition/  # ML Kit on-device handwriting recognition
│   ├── ai/           # Claude study assistant integration
│   ├── collab/       # Supabase real-time client & sync engine
│   └── ui/           # Jetpack Compose UI: library split-view, canvas editor, toolbar, settings
├── web/              # Standalone web whiteboard PWA (sw.js, manifest.json, live collaboration)
├── supabase/         # PostgreSQL schema and real-time publication definitions (schema.sql)
└── .github/workflows/
    └── build.yml     # Automated cloud build pipeline for release & debug APKs
```

- **Notebook Storage**: Per-page binary stroke data is stored in `files/notebooks/<id>/pages/<pageId>.ink`.
- **Database & Indices**: Notebook metadata, page ordering, and OCR search indices are maintained in Room (`notes.db`).
