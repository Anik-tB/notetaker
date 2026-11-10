# NoteTaker

A personal handwriting notes app for the **Xiaomi Pad 7 + Xiaomi Focus Pen**, built with the same feature set as Notein.

## Install on the Pad

1. Build: `./gradlew :app:assembleRelease` (needs JDK 21 and the Android SDK in `local.properties`).
2. Copy `app/build/outputs/apk/release/app-release.apk` to the pad and open it, allowing installs from that app.
   Or, with USB debugging on: `adb install -r app/build/outputs/apk/release/app-release.apk`.

The release build is signed with the local debug key. That's fine for a personal sideload, but keep the same machine/key for updates (Android refuses an update signed with a different key).

## Features

| Area | What you get |
|---|---|
| Writing | Low-latency wet ink (Jetpack Ink front-buffer + motion prediction), pressure/tilt from the Focus Pen, 144 Hz |
| Pens | Fountain, ballpoint, pencil, marker, dashed, highlighter (drawn under ink); palette + custom colours; per-pen sizes |
| Eraser | Whole-stroke or precise (pixel) erasing, size, "highlighter only" |
| Pen button | Hold the side button for eraser / lasso / highlighter (configurable) |
| Palm rejection | Pen writes, fingers scroll and pinch-zoom; touches near a hovering pen are ignored |
| Gestures | 2-finger tap = undo, 3-finger tap = redo, double-tap = zoom toggle |
| Shapes | Shape tool, or hold the pen at the end of any stroke → clean line, arrow, circle, ellipse, rectangle, triangle, polygon |
| Lasso | Select, move, resize, recolour, cut/copy/paste (across notebooks), duplicate, delete, convert handwriting to text |
| Text & images | Text boxes (size, colour, bold), insert photos, move/resize them |
| Pages | Continuous vertical scrolling, 10 templates (lined, grid, dotted, Cornell, to-do, music, isometric, planner…), 7 paper colours, page sizes, page panel with thumbnails, add/duplicate/move/delete/clear |
| PDF | Import & annotate PDFs, insert PDF pages into any notebook, "Open with" PDFs from other apps, PDF text is searchable |
| Scan | Camera document scanner (edge detection/crop) into new or existing notebooks |
| Search | Full-text search across handwriting (on-device ML Kit recognition, incl. Bengali), PDF text and typed text |
| Export | Share/save as PDF (ink stays vector), page as PNG |
| AI | Summarize, explain, quiz, flashcards, clean up, ask questions (Claude, with your own API key) |
| Library | Folders, favourites, trash, sort, cover colours, thumbnails, duplicate |
| Safety | Autosave (1.2 s after edits and on leaving), atomic page writes, full backup/restore zip (save it to Google Drive) |
| Presenting | Laser pointer with fading trail, read-only mode |

## Project layout

```
app/src/main/java/com/anik/notetaker/
  ink/          NoteCanvasView (input, rendering), EditorSession (undo, autosave), items, brushes, templates, shapes
  data/         Room database, repository, PDF rendering, export/backup
  recognition/  ML Kit handwriting recognition
  ai/           Claude study assistant
  ui/           Compose screens: library, editor (toolbars, panels), settings
```

Page content is stored per page in `files/notebooks/<id>/pages/<pageId>.ink` (binary, versioned). Metadata and the search index live in Room (`notes.db`).
