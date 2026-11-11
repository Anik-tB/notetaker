/* NoteTaker Live — web canvas for shared notebooks.
 * Talks to the same Supabase project as the Android app (supabase/schema.sql), with the same
 * item format (collab/Wire.kt) and the same realtime messages (collab/CollabSession.kt):
 *   "ops"  {u, pg, put:[{id,data}], del:[id]}     committed edits
 *   "live" {u, n, c, vp:{pg,y}, cur:{pg,x,y}, s:{id,pg,k,c,sz,p:[x,y,pressure…],e}}
 *   "sync" {u}                                      "something changed, fetch it"
 *   "bye"  {u}
 */
(() => {
  "use strict";
  const CFG = window.NT_CONFIG || {};
  const GAP = 36, TILE = 512, MAX_SCALE = 3, TICK_MS = 60, GROW_MARGIN = 900, GROW_STEP = 600;
  const K = { FOUNTAIN: 0, BALLPOINT: 1, PENCIL: 2, MARKER: 3, HIGHLIGHTER: 4, DASHED: 5 };
  const PEER_COLORS = [0xFF2F6BFF, 0xFFE0504D, 0xFF2BA36B, 0xFFF29D38, 0xFF7B4DE0, 0xFF18A3B5, 0xFFD9578F].map(c => c | 0);
  const PEN_COLORS = ["#111111", "#1F4FD8", "#D93025", "#188038", "#F29900", "#9334E6"];
  const HL_COLORS = ["#FFE135", "#7CFC9A", "#7CD4FF", "#FF9ED8", "#FFB347"];
  const PEN_SIZES = [2, 4, 7, 12];
  const HL_SIZES = [16, 28, 44];

  const $ = id => document.getElementById(id);
  const canvas = $("board");
  const ctx = canvas.getContext("2d");

  // ------------------------------------------------------------------ small helpers

  const store = {
    get(k, d) { try { const v = localStorage.getItem(k); return v == null ? d : JSON.parse(v); } catch { return d; } },
    set(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch { /* private mode */ } },
  };
  const ALPHA = "abcdefghjkmnpqrstuvwxyz23456789";
  const randomKey = n => { const a = new Uint32Array(n); crypto.getRandomValues(a); return [...a].map(v => ALPHA[v % ALPHA.length]).join(""); };
  let idSeq = 0;
  const newId = () => (idSeq = Math.max(idSeq + 1, Date.now() * 1000));
  const hashColor = s => { let h = 0; for (const ch of s) h = (h * 31 + ch.charCodeAt(0)) | 0; return PEER_COLORS[(h & 0x7fffffff) % PEER_COLORS.length]; };
  const css = (argb, alpha) => {
    const c = argb >>> 0;
    const a = alpha != null ? alpha : ((c >>> 24) & 255) / 255;
    return `rgba(${(c >>> 16) & 255},${(c >>> 8) & 255},${c & 255},${a.toFixed(3)})`;
  };
  const hexToArgb = h => (0xFF000000 | parseInt(h.slice(1), 16)) | 0;
  const isDark = argb => { const c = argb >>> 0; return 0.299 * ((c >>> 16) & 255) + 0.587 * ((c >>> 8) & 255) + 0.114 * (c & 255) < 128; };
  const paintAlpha = k => k === K.HIGHLIGHTER ? 0x66 / 255 : k === K.PENCIL ? 0xC8 / 255 : 1;
  const r1 = v => Math.round(v * 10) / 10;
  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
  let toastTimer = 0;
  function toast(msg) {
    const t = $("toast"); t.textContent = msg; t.classList.remove("hidden");
    clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.add("hidden"), 3500);
  }

  // ------------------------------------------------------------------ Supabase

  async function rpc(fn, args) {
    const r = await fetch(`${CFG.SUPABASE_URL.replace(/\/$/, "")}/rest/v1/rpc/${fn}`, {
      method: "POST",
      // New "sb_publishable_…" keys go only in `apikey`; legacy JWT anon keys also as Bearer.
      headers: Object.assign({ apikey: CFG.SUPABASE_KEY, "Content-Type": "application/json" },
        CFG.SUPABASE_KEY.startsWith("eyJ") ? { Authorization: `Bearer ${CFG.SUPABASE_KEY}` } : {}),
      body: JSON.stringify(args),
    });
    const text = await r.text();
    if (!r.ok) throw new Error(`${fn}: ${r.status} ${text}`);
    return text ? JSON.parse(text) : null;
  }

  class Channel {
    constructor(topic, onBroadcast, onStatus) {
      this.topic = "realtime:" + topic; this.onBroadcast = onBroadcast; this.onStatus = onStatus;
      this.ref = 0; this.joined = false; this.attempts = 0; this.ws = null; this.hb = 0; this.lastReply = 0;
    }
    connect() {
      if (this.ws) return;
      const url = CFG.SUPABASE_URL.replace(/\/$/, "").replace(/^http/, "ws") +
        `/realtime/v1/websocket?apikey=${encodeURIComponent(CFG.SUPABASE_KEY)}&vsn=1.0.0`;
      const ws = new WebSocket(url);
      this.ws = ws;
      ws.onopen = () => {
        if (ws !== this.ws) return;
        this.joinRef = String(++this.ref);
        const join = { config: { broadcast: { self: false, ack: false }, presence: { key: "" }, postgres_changes: [], private: false } };
        if (CFG.SUPABASE_KEY.startsWith("eyJ")) join.access_token = CFG.SUPABASE_KEY;
        this.raw(this.topic, "phx_join", join, this.joinRef, this.joinRef);
        this.lastReply = Date.now();
        clearInterval(this.hb);
        this.hb = setInterval(() => {
          if (Date.now() - this.lastReply > 60000) { ws.close(); return; }
          this.raw("phoenix", "heartbeat", {}, null);
        }, 25000);
      };
      ws.onmessage = ev => {
        if (ws !== this.ws) return;
        let m; try { m = JSON.parse(ev.data); } catch { return; }
        this.lastReply = Date.now();
        if (m.event === "phx_reply" && m.topic === this.topic && m.ref === this.joinRef) {
          if (m.payload && m.payload.status === "ok") { this.joined = true; this.attempts = 0; this.onStatus(true); }
        } else if (m.event === "broadcast" && m.payload) {
          try { this.onBroadcast(m.payload.event, m.payload.payload || {}); } catch (e) { console.error(e); }
        } else if ((m.event === "phx_error" || m.event === "phx_close") && m.topic === this.topic) {
          ws.close();
        }
      };
      ws.onclose = () => { if (ws === this.ws) this.dropped(); };
      ws.onerror = () => { };
    }
    dropped() {
      const was = this.joined;
      this.ws = null; this.joined = false; clearInterval(this.hb);
      if (was) this.onStatus(false);
      this.attempts++;
      setTimeout(() => this.connect(), Math.min(15000, 500 * 2 ** Math.min(this.attempts, 5)));
    }
    raw(topic, event, payload, joinRef, ref) {
      if (!this.ws || this.ws.readyState !== 1) return false;
      const m = { topic, event, payload, ref: ref || String(++this.ref) };
      if (joinRef) m.join_ref = joinRef;
      this.ws.send(JSON.stringify(m));
      return true;
    }
    send(event, payload) {
      if (!this.joined) return false;
      return this.raw(this.topic, "broadcast", { type: "broadcast", event, payload }, this.joinRef);
    }
  }

  // ------------------------------------------------------------------ document state

  const me = { id: store.get("nt.id", null) || randomKey(10), name: store.get("nt.name", "") };
  store.set("nt.id", me.id);
  me.color = hashColor(me.id);

  let code = null, title = "", channel = null, since = null;
  let pages = [];                 // [{key,pos,w,h,tpl,paper,inf}] in order
  const items = new Map();        // pageKey -> Map(id -> item)
  let outbox = new Map();         // id -> {page, del}
  const pushed = new Set();       // ids we wrote (skip their echo)
  const waiting = new Map();      // pageKey -> rows that arrived before the page
  const undoStack = [], redoStack = [];

  function pageItems(key) { let m = items.get(key); if (!m) items.set(key, m = new Map()); return m; }
  const pageByKey = key => pages.find(p => p.key === key);

  function makeItem(id, page, data) {
    const it = { id: String(id), n: Number(id), page, data };
    measure(it);
    return it;
  }

  // ------------------------------------------------------------------ geometry & rendering of items

  function inkWidth(d, pressure) {
    switch (d.k) {
      case K.FOUNTAIN: case K.PENCIL: return d.s * (0.3 + 0.7 * clamp(pressure, 0, 1));
      default: return d.s;
    }
  }

  function measure(it) {
    const d = it.data;
    if (d.t === "ink") {
      const p = d.p; let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
      for (let i = 0; i < p.length; i += 4) {
        x0 = Math.min(x0, p[i]); y0 = Math.min(y0, p[i + 1]); x1 = Math.max(x1, p[i]); y1 = Math.max(y1, p[i + 1]);
      }
      const r = d.s / 2 + 1;
      it.b = { x0: x0 - r, y0: y0 - r, x1: x1 + r, y1: y1 + r };
      it.path = null;
    } else if (d.t === "text") {
      it.lines = wrapText(d);
      const h = Math.max(1, it.lines.length) * d.s * 1.35;
      it.b = { x0: d.x, y0: d.y, x1: d.x + d.w, y1: d.y + h };
    } else {
      it.b = { x0: 0, y0: 0, x1: 0, y1: 0 };
    }
  }

  const measureCtx = document.createElement("canvas").getContext("2d");
  function wrapText(d) {
    measureCtx.font = `${d.b ? "bold " : ""}${d.s}px system-ui, -apple-system, Roboto, sans-serif`;
    const out = [];
    for (const para of String(d.v).split("\n")) {
      const words = para.split(/(\s+)/);
      let line = "";
      for (const w of words) {
        const test = line + w;
        if (line && measureCtx.measureText(test).width > d.w) { out.push(line.trimEnd()); line = w.trimStart(); }
        else line = test;
      }
      out.push(line);
    }
    return out;
  }

  /** Union of a disc per point and a quad per segment, all wound the same way: one fill, no double alpha. */
  function inkPath(d) {
    const p = d.p, n = p.length / 4, path = new Path2D();
    if (d.k === K.DASHED || d.k === K.HIGHLIGHTER) {
      for (let i = 0; i < n; i++) i === 0 ? path.moveTo(p[0], p[1]) : path.lineTo(p[i * 4], p[i * 4 + 1]);
      if (n === 1) path.lineTo(p[0] + 0.1, p[1]);
      return path;
    }
    const rad = i => inkWidth(d, p[i * 4 + 2]) / 2;
    for (let i = 0; i < n; i++) {
      const x = p[i * 4], y = p[i * 4 + 1], r = rad(i);
      path.moveTo(x + r, y); path.arc(x, y, r, 0, Math.PI * 2);
    }
    for (let i = 0; i + 1 < n; i++) {
      const ax = p[i * 4], ay = p[i * 4 + 1], bx = p[i * 4 + 4], by = p[i * 4 + 5];
      const dx = bx - ax, dy = by - ay, len = Math.hypot(dx, dy);
      if (len < 0.01) continue;
      const nx = -dy / len, ny = dx / len, ra = rad(i), rb = rad(i + 1);
      const q = [ax + nx * ra, ay + ny * ra, bx + nx * rb, by + ny * rb, bx - nx * rb, by - ny * rb, ax - nx * ra, ay - ny * ra];
      let area = 0;
      for (let j = 0; j < 8; j += 2) { const k2 = (j + 2) % 8; area += q[j] * q[k2 + 1] - q[k2] * q[j + 1]; }
      if (area < 0) for (let j = 0; j < 4; j += 2) { // reverse
        const a0 = q[j], a1 = q[j + 1]; q[j] = q[6 - j]; q[j + 1] = q[7 - j]; q[6 - j] = a0; q[7 - j] = a1;
      }
      path.moveTo(q[0], q[1]); path.lineTo(q[2], q[3]); path.lineTo(q[4], q[5]); path.lineTo(q[6], q[7]); path.closePath();
    }
    return path;
  }

  function drawItem(c, it, darkPaper) {
    const d = it.data;
    if (d.t === "ink") {
      if (!it.path) it.path = inkPath(d);
      if (d.k === K.DASHED || d.k === K.HIGHLIGHTER) {
        c.save();
        c.strokeStyle = css(d.c, paintAlpha(d.k)); c.lineWidth = d.s; c.lineCap = d.k === K.HIGHLIGHTER ? "round" : "butt"; c.lineJoin = "round";
        if (d.k === K.DASHED) c.setLineDash([d.s * 3, d.s * 2.5]);
        c.stroke(it.path);
        c.restore();
      } else {
        c.fillStyle = css(d.c, paintAlpha(d.k));
        c.fill(it.path, "nonzero");
      }
    } else if (d.t === "text") {
      c.fillStyle = darkPaper && (d.c >>> 0) === 0xFF000000 ? "#fff" : css(d.c);
      c.font = `${d.b ? "bold " : ""}${d.s}px system-ui, -apple-system, Roboto, sans-serif`;
      c.textBaseline = "alphabetic";
      it.lines.forEach((ln, i) => c.fillText(ln, d.x, d.y + d.s * (1.0 + i * 1.35)));
    }
  }

  const zOrder = it => (it.data.t === "ink" ? (it.data.k === K.HIGHLIGHTER ? 0 : 1) : 2);
  function sorted(list) { return list.sort((a, b) => zOrder(a) - zOrder(b) || a.n - b.n); }

  // ------------------------------------------------------------------ paper templates (ink/Templates.kt)

  function drawTemplate(c, page, from, to) {
    const w = page.w, h = page.h, dark = isDark(page.paper);
    const line = dark ? "rgba(255,255,255,0.2)" : "rgba(30,58,138,0.18)";
    const accent = dark ? "rgba(255,138,138,0.33)" : "rgba(224,82,82,0.4)";
    const dot = dark ? "rgba(255,255,255,0.33)" : "rgba(30,58,138,0.33)";
    const inR = y => y >= from - 4 && y <= to + 4;
    const L = (x0, y0, x1, y1, col, lw) => { c.strokeStyle = col; c.lineWidth = lw; c.beginPath(); c.moveTo(x0, y0); c.lineTo(x1, y1); c.stroke(); };
    const lines = (sp, top, margin) => {
      for (let y = top; y < h - 40; y += sp) if (inR(y)) L(0, y, w, y, line, 1.6);
      if (margin) L(w * 0.12, Math.max(0, from - 4), w * 0.12, Math.min(h, to + 4), accent, 2);
    };
    const dots = (s, iso) => {
      c.fillStyle = dot;
      const dy = iso ? s * Math.sqrt(3) / 2 : s;
      let row = 0;
      for (let y = iso ? 0 : s; y < h; y += dy, row++) {
        if (!inR(y)) continue;
        for (let x = iso ? (row % 2 ? s / 2 : 0) : s; x < w; x += s) { c.beginPath(); c.arc(x, y, 2.4, 0, 7); c.fill(); }
      }
    };
    const rr = (x0, y0, x1, y1, r) => { c.strokeStyle = line; c.lineWidth = 1.6; c.beginPath(); c.roundRect(x0, y0, x1 - x0, y1 - y0, r); c.stroke(); };
    switch (page.tpl) {
      case "LINED": lines(50, 150, true); break;
      case "NARROW": lines(38, 130, true); break;
      case "GRID":
        for (let x = 40; x < w; x += 40) L(x, Math.max(0, from - 4), x, Math.min(h, to + 4), line, 1.6);
        for (let y = 40; y < h; y += 40) if (inR(y)) L(0, y, w, y, line, 1.6);
        break;
      case "DOTS": dots(40, false); break;
      case "ISOMETRIC": dots(44, true); break;
      case "CORNELL": {
        const cue = w * 0.3, sum = h * 0.8;
        L(0, 140, w, 140, accent, 2);
        for (let y = 190; y < sum; y += 46) if (inR(y)) L(cue, y, w, y, line, 1.6);
        L(cue, 140, cue, sum, accent, 2); L(0, sum, w, sum, accent, 2);
        break;
      }
      case "TODO":
        for (let y = 160; y < h - 60; y += 64) if (inR(y)) { rr(70, y - 32, 98, y - 4, 5); L(120, y, w - 60, y, line, 1.6); }
        break;
      case "MUSIC":
        for (let top = 140; top + 64 < h - 60; top += 150)
          if (inR(top) || inR(top + 64)) for (let i = 0; i < 5; i++) L(70, top + i * 16, w - 70, top + i * 16, line, 1.6);
        break;
      case "PLANNER": {
        L(60, 150, w - 60, 150, accent, 2);
        const split = w * 0.62, step = (h * 0.85 - 210) / 15;
        for (let i = 0, y = 210; i <= 15; i++, y += step) L(60, y, split - 30, y, line, 1.6);
        L(split, 150, split, h - 80, line, 1.6);
        for (let ty = 230; ty < h - 100; ty += 56) { rr(split + 30, ty - 26, split + 54, ty - 2, 4); L(split + 70, ty, w - 60, ty, line, 1.6); }
        break;
      }
    }
  }

  // ------------------------------------------------------------------ camera & layout

  let W = 0, H = 0, dpr = 1;
  let slots = [], docW = 1240, docH = 0;
  let zoom = 1, fitZoom = 1, zoomFactor = 1, camX = 0, camY = 0;
  let gesturing = false, settleTimer = 0;

  function resize() {
    const anchor = H ? (camY + H / 3) / zoom : 0;
    W = window.innerWidth; H = window.innerHeight; dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    canvas.width = Math.round(W * dpr); canvas.height = Math.round(H * dpr);
    updateFit();
    camY = anchor * zoom - H / 3;
    clampCam(); render();
  }
  function updateFit() {
    fitZoom = Math.max(0.05, (W - 2 * (W < 600 ? 6 : 14)) / docW);
    if (W > 1100) fitZoom = Math.min(fitZoom, (Math.min(W, 1400) - 28) / docW * 0.8);
    zoom = fitZoom * zoomFactor;
  }
  function relayout() {
    const anchor = (camY + H / 3) / zoom;
    docW = Math.max(1240, ...pages.map(p => p.w));
    let y = GAP;
    slots = pages.map(p => { const s = { page: p, left: (docW - p.w) / 2, top: y }; y += p.h + GAP; return s; });
    docH = y;
    updateFit();
    if (Number.isFinite(anchor)) camY = anchor * zoom - H / 3;
    clampCam(); render(); updatePageLabel();
  }
  function clampCam() {
    const cw = docW * zoom;
    camX = cw <= W ? -(W - cw) / 2 : clamp(camX, 0, cw - W);
    camY = clamp(camY, 0, Math.max(0, docH * zoom - H * 0.6));
  }
  const slotOf = key => slots.find(s => s.page.key === key);
  function slotAt(x, y) {
    const dx = (x + camX) / zoom, dy = (y + camY) / zoom;
    return slots.find(s => dy >= s.top - GAP / 2 && dy <= s.top + s.page.h + GAP / 2 && dx >= s.left - 40 && dx <= s.left + s.page.w + 40);
  }
  const toPage = (s, x, y) => ({ x: (x + camX) / zoom - s.left, y: (y + camY) / zoom - s.top });
  const toScreen = (s, x, y) => ({ x: (s.left + x) * zoom - camX, y: (s.top + y) * zoom - camY });
  function currentSlot() {
    const mid = (camY + H / 2) / zoom;
    let best = null, bd = Infinity;
    for (const s of slots) { const d = mid < s.top ? s.top - mid : mid > s.top + s.page.h ? mid - s.top - s.page.h : 0; if (d < bd) { bd = d; best = s; } }
    return best;
  }
  function zoomAround(fx, fy, f) {
    const nz = clamp(zoom * f, fitZoom * 0.4, fitZoom * 8);
    const k = nz / zoom;
    camX = (camX + fx) * k - fx; camY = (camY + fy) * k - fy;
    zoom = nz; zoomFactor = zoom / fitZoom;
  }
  function moved() {
    gesturing = true; clampCam(); render(); updatePageLabel();
    clearTimeout(settleTimer); settleTimer = setTimeout(() => { gesturing = false; render(); }, 160);
  }
  function updatePageLabel() {
    const s = currentSlot();
    $("page-label").textContent = s ? `${slots.indexOf(s) + 1} / ${slots.length}` : "–";
  }

  // smooth scrolling (follow mode)
  let anim = null;
  function scrollTo(targetY) {
    anim = { from: camY, to: clamp(targetY, 0, Math.max(0, docH * zoom - H * 0.6)), t0: performance.now() };
    render();
  }

  // ------------------------------------------------------------------ tiles

  const caches = new Map(); // pageKey -> {key, tiles: Map(i -> tile)}
  let frame = 0;

  function pageCache(page) {
    const k = `${page.tpl}|${page.paper}|${page.w}`;
    let pc = caches.get(page.key);
    if (!pc) caches.set(page.key, pc = { key: k, tiles: new Map(), h: page.h });
    if (pc.key !== k) { pc.key = k; pc.tiles.forEach(t => t.valid = false); }
    if (pc.h !== page.h) { invalidate(page.key, Math.min(pc.h, page.h) - TILE, Math.max(pc.h, page.h)); pc.h = page.h; }
    return pc;
  }
  function invalidate(key, y0, y1) {
    const pc = caches.get(key); if (!pc) return;
    for (const [i, t] of pc.tiles) if ((i + 1) * TILE >= y0 - 8 && i * TILE <= y1 + 8) t.valid = false;
  }
  function renderTile(t, page, i, scale) {
    const top = i * TILE, bottom = Math.min(top + TILE, page.h);
    const w = Math.max(1, Math.ceil(page.w * scale)), h = Math.max(1, Math.ceil((bottom - top) * scale));
    if (!t.canvas) { t.canvas = document.createElement("canvas"); t.ctx = t.canvas.getContext("2d"); }
    if (t.canvas.width !== w || t.canvas.height !== h) { t.canvas.width = w; t.canvas.height = h; }
    const c = t.ctx;
    c.setTransform(1, 0, 0, 1, 0, 0);
    c.fillStyle = css(page.paper); c.fillRect(0, 0, w, h); // whole pixels: no seams between tiles
    c.setTransform(scale, 0, 0, scale, 0, -top * scale);
    c.save(); c.beginPath(); c.rect(0, top, page.w, bottom - top); c.clip();
    drawTemplate(c, page, top, bottom);
    const dark = isDark(page.paper);
    const list = [];
    for (const it of pageItems(page.key).values()) if (it.b.y1 >= top && it.b.y0 <= bottom) list.push(it);
    for (const it of sorted(list)) drawItem(c, it, dark);
    c.restore();
    t.scale = scale; t.valid = true;
  }
  /** New ink on top of a valid tile: just draw it, no re-render. */
  function addToTiles(it) {
    const pc = caches.get(it.page); if (!pc) return;
    const page = pageByKey(it.page); if (!page) return;
    for (const [i, t] of pc.tiles) {
      if (!t.valid || (i + 1) * TILE < it.b.y0 || i * TILE > it.b.y1) continue;
      if (it.data.t !== "ink" || it.data.k === K.HIGHLIGHTER) { t.valid = false; continue; }
      const c = t.ctx, top = i * TILE, bottom = Math.min(top + TILE, page.h);
      c.setTransform(t.scale, 0, 0, t.scale, 0, -top * t.scale);
      c.save(); c.beginPath(); c.rect(0, top, page.w, bottom - top); c.clip();
      drawItem(c, it, isDark(page.paper));
      c.restore();
    }
  }

  // ------------------------------------------------------------------ frame

  let pending = false;
  function render() { if (!pending) { pending = true; requestAnimationFrame(draw); } }

  function draw(now) {
    pending = false; frame++;
    if (anim) {
      const k = Math.min(1, (now - anim.t0) / 380), e = 1 - Math.pow(1 - k, 3);
      camY = anim.from + (anim.to - anim.from) * e;
      if (k >= 1) anim = null; else render();
      updatePageLabel();
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.fillStyle = getComputedStyle(document.body).backgroundColor; ctx.fillRect(0, 0, W, H);
    const target = Math.min(zoom * dpr, MAX_SCALE);
    const t0 = performance.now();
    let budgetLeft = true;
    const vTop = camY / zoom, vBot = (camY + H) / zoom;
    for (const s of slots) {
      const p = s.page;
      if (s.top + p.h < vTop || s.top > vBot) continue;
      const pc = pageCache(p);
      const sx = s.left * zoom - camX, sy = s.top * zoom - camY;
      ctx.fillStyle = "rgba(0,0,0,0.07)"; ctx.fillRect(sx - 1, sy, p.w * zoom + 2, p.h * zoom + 3);
      const first = Math.max(0, Math.floor((vTop - s.top) / TILE)), last = Math.min(Math.floor((p.h - 1) / TILE), Math.floor((vBot - s.top) / TILE));
      for (let i = first; i <= last; i++) {
        let t = pc.tiles.get(i);
        if (!t) pc.tiles.set(i, t = { valid: false, scale: 0 });
        const off = Math.abs(t.scale / target - 1) > 0.02;
        if (!t.canvas || ((!t.valid || (off && !gesturing)) && budgetLeft)) {
          renderTile(t, p, i, target);
          if (performance.now() - t0 > 10) budgetLeft = false;
        } else if (!t.valid || off) render(); // finish next frame
        t.used = frame;
        const bh = Math.min(TILE, p.h - i * TILE);
        const y0 = Math.round((sy + i * TILE * zoom) * dpr) / dpr, y1 = Math.round((sy + (i * TILE + bh) * zoom) * dpr) / dpr;
        ctx.drawImage(t.canvas, sx, y0, p.w * zoom, y1 - y0);
      }
    }
    drawOverlay(now);
    if (frame % 90 === 0) evictTiles();
  }

  function evictTiles() {
    let n = 0; caches.forEach(pc => n += pc.tiles.size);
    if (n < 40) return;
    caches.forEach(pc => { for (const [i, t] of pc.tiles) if (frame - t.used > 60) pc.tiles.delete(i); });
  }

  function withPage(key, fn) {
    const s = slotOf(key); if (!s) return;
    ctx.save();
    ctx.setTransform(dpr * zoom, 0, 0, dpr * zoom, dpr * (s.left * zoom - camX), dpr * (s.top * zoom - camY));
    fn(s); ctx.restore();
  }

  function drawLiveStroke(key, k, color, size, pts, step) {
    if (pts.length < step) return;
    withPage(key, () => {
      ctx.strokeStyle = css(color, paintAlpha(k));
      ctx.lineWidth = (k === K.FOUNTAIN || k === K.PENCIL) ? size * 0.8 : size;
      ctx.lineCap = "round"; ctx.lineJoin = "round";
      if (k === K.DASHED) ctx.setLineDash([size * 3, size * 2.5]);
      ctx.beginPath(); ctx.moveTo(pts[0], pts[1]);
      for (let i = step; i < pts.length; i += step) ctx.lineTo(pts[i], pts[i + 1]);
      if (pts.length === step) ctx.lineTo(pts[0] + 0.1, pts[1]);
      ctx.stroke();
    });
  }

  function drawOverlay(now) {
    // my stroke in progress
    if (local) {
      if (local.k === K.FOUNTAIN || local.k === K.PENCIL || local.k === K.BALLPOINT || local.k === K.MARKER) {
        withPage(local.page, () => { ctx.fillStyle = css(local.c, paintAlpha(local.k)); ctx.fill(inkPath({ k: local.k, s: local.s, p: local.p })); });
      } else {
        const xy = []; for (let i = 0; i < local.p.length; i += 4) xy.push(local.p[i], local.p[i + 1]);
        drawLiveStroke(local.page, local.k, local.c, local.s, xy, 2);
      }
    }
    // eraser ring
    if (tool === "eraser" && pointer.x != null && !panning) {
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.beginPath(); ctx.arc(pointer.x, pointer.y, ERASER_PX, 0, 7);
      ctx.fillStyle = "rgba(0,0,0,0.08)"; ctx.fill(); ctx.strokeStyle = "rgba(0,0,0,0.5)"; ctx.lineWidth = 1.2; ctx.stroke();
    }
    // collaborators
    let animating = false;
    for (const peer of peers.values()) {
      for (const st of peer.strokes.values()) {
        const total = st.pts.length / 2;
        st.shown = st.ended ? total : Math.min(total, st.shown + Math.max(1, (total - st.shown) * 0.35));
        if (st.shown < total) animating = true;
        drawLiveStroke(st.pg, st.k, st.c, st.sz, st.pts.slice(0, Math.max(1, Math.floor(st.shown)) * 2), 2);
      }
      if (!peer.cur || now - peer.curAt > 6000) continue;
      const s = slotOf(peer.cur.pg); if (!s) continue;
      const pt = toScreen(s, peer.cur.x, peer.cur.y);
      if (peer.sx == null || Math.hypot(pt.x - peer.sx, pt.y - peer.sy) > 600) { peer.sx = pt.x; peer.sy = pt.y; }
      peer.sx += (pt.x - peer.sx) * 0.3; peer.sy += (pt.y - peer.sy) * 0.3;
      if (Math.hypot(pt.x - peer.sx, pt.y - peer.sy) > 0.5) animating = true;
      drawCursor(peer.sx, peer.sy, peer.c, peer.n);
    }
    if (animating) render();
  }

  function drawCursor(x, y, color, name) {
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.beginPath(); ctx.moveTo(x, y); ctx.lineTo(x + 4, y + 15); ctx.lineTo(x + 7.5, y + 9.5); ctx.lineTo(x + 14, y + 8); ctx.closePath();
    ctx.fillStyle = css(color); ctx.fill(); ctx.strokeStyle = "#fff"; ctx.lineWidth = 1.5; ctx.stroke();
    ctx.font = "bold 12px system-ui, sans-serif";
    const tw = ctx.measureText(name).width;
    ctx.beginPath(); ctx.roundRect(x + 12, y + 14, tw + 14, 20, 10); ctx.fill();
    ctx.fillStyle = "#fff"; ctx.fillText(name, x + 19, y + 28);
  }

  // ------------------------------------------------------------------ applying changes

  /** Local or remote change on one page. put = items (new or replacing same id). */
  function applyChange(key, removeIds, put) {
    const m = pageItems(key);
    let dirty = null;
    const grow = b => { dirty = dirty ? { y0: Math.min(dirty.y0, b.y0), y1: Math.max(dirty.y1, b.y1) } : { y0: b.y0, y1: b.y1 }; };
    let onlyAdds = true;
    for (const id of removeIds) { const old = m.get(id); if (old) { m.delete(id); grow(old.b); onlyAdds = false; } }
    for (const it of put) { const old = m.get(it.id); if (old) { grow(old.b); onlyAdds = false; } m.set(it.id, it); grow(it.b); }
    if (!dirty) return;
    if (onlyAdds) put.forEach(addToTiles); else invalidate(key, dirty.y0, dirty.y1);
    maybeGrow(key, put);
    render();
  }

  function maybeGrow(key, put) {
    const page = pageByKey(key);
    if (!page || !page.inf || !put.length) return;
    const bottom = Math.max(...put.map(it => it.b.y1));
    if (bottom + GROW_MARGIN <= page.h) return;
    page.h = Math.ceil((bottom + GROW_MARGIN) / GROW_STEP) * GROW_STEP;
    relayout();
    pushPages([page]);
  }

  /** rows: [{id, page, data, del}] from a sync or an "ops" broadcast */
  function applyRows(rows) {
    const byPage = new Map();
    for (const r of rows) { if (!byPage.has(r.page)) byPage.set(r.page, []); byPage.get(r.page).push(r); }
    for (const [key, list] of byPage) {
      if (!pageByKey(key)) { if (!waiting.has(key)) waiting.set(key, []); waiting.get(key).push(...list); continue; }
      const m = pageItems(key), rem = [], put = [];
      for (const r of list) {
        const id = String(r.id);
        if (outbox.has(id)) continue;
        if (r.del) { rem.push(id); continue; }
        if (pushed.has(id) && m.has(id)) continue;
        if (!r.data) continue;
        put.push(makeItem(id, key, r.data));
        for (const p of peers.values()) p.strokes.delete(id);
      }
      applyChange(key, rem, put);
    }
  }

  function applyPageRows(rows) {
    if (!rows.length) return;
    for (const r of rows) {
      const i = pages.findIndex(p => p.key === r.key);
      if (r.del) { if (i >= 0) { pages.splice(i, 1); items.delete(r.key); caches.delete(r.key); } continue; }
      const row = { key: r.key, pos: r.pos, w: r.w, h: r.h, tpl: r.tpl, paper: r.paper, inf: r.inf };
      if (i >= 0) { row.h = Math.max(row.h, pages[i].h); Object.assign(pages[i], row); } else pages.push(row);
    }
    pages.sort((a, b) => a.pos - b.pos);
    relayout();
    for (const k of [...waiting.keys()]) if (pageByKey(k)) { const rs = waiting.get(k); waiting.delete(k); applyRows(rs); }
  }

  // ------------------------------------------------------------------ local edits, outbox, undo

  function commit(key, removed, added, record = true) {
    const addedIds = new Set(added.map(i => i.id));
    applyChange(key, removed.map(i => i.id), added);
    if (record) { undoStack.push({ key, removed, added }); if (undoStack.length > 200) undoStack.shift(); redoStack.length = 0; }
    const del = removed.filter(i => !addedIds.has(i.id));
    for (const it of added) outbox.set(it.id, { page: key, del: false });
    for (const it of del) outbox.set(it.id, { page: key, del: true });
    const msg = { u: me.id, pg: key, put: added.map(i => ({ id: i.id, data: i.data })), del: del.map(i => i.id) };
    const big = JSON.stringify(msg).length > 200000;
    if (!big && channel) channel.send("ops", msg);
    scheduleFlush(big);
    updateUndo();
  }
  function undo() {
    const a = undoStack.pop(); if (!a) return;
    redoStack.push(a); commit(a.key, a.added, a.removed, false);
  }
  function redo() {
    const a = redoStack.pop(); if (!a) return;
    undoStack.push(a); commit(a.key, a.removed, a.added, false);
  }
  function updateUndo() { $("undo").disabled = !undoStack.length; $("redo").disabled = !redoStack.length; }

  let flushTimer = 0, flushing = false, hintAfter = false;
  function saveOutbox() { if (code) store.set("nt.outbox." + code, [...outbox]); }
  function scheduleFlush(hint, delay = 250) {
    if (hint) hintAfter = true;
    saveOutbox();
    clearTimeout(flushTimer);
    flushTimer = setTimeout(flush, delay);
  }
  async function flush() {
    if (flushing) { scheduleFlush(false, 300); return; }
    if (!outbox.size) return;
    flushing = true;
    const snap = new Map(outbox);
    try {
      let put = [], del = [];
      const send = async () => {
        if (!put.length && !del.length) return;
        await rpc("nt_apply", { p_code: code, p_put: put, p_del: del });
        put = []; del = [];
      };
      for (const [id, v] of snap) {
        const it = !v.del && pageItems(v.page).get(id);
        if (it) { put.push({ id, page: v.page, data: it.data }); pushed.add(id); } else del.push(id);
        if (put.length + del.length >= 150) await send();
      }
      await send();
      for (const [id, v] of snap) if (outbox.get(id) === v) outbox.delete(id);
      saveOutbox();
      if (hintAfter) { hintAfter = false; channel && channel.send("sync", { u: me.id }); }
    } catch (e) {
      console.warn("flush failed", e);
      flushing = false; scheduleFlush(false, 4000); return;
    }
    flushing = false;
  }

  async function pushPages(list) {
    try {
      await rpc("nt_pages", { p_code: code, p_put: list.map(p => ({ key: p.key, pos: p.pos, w: p.w, h: p.h, tpl: p.tpl, paper: p.paper, inf: p.inf })), p_del: [] });
      channel && channel.send("sync", { u: me.id });
    } catch (e) { console.warn(e); }
  }

  async function addPage() {
    const last = pages[pages.length - 1];
    const p = {
      key: randomKey(10), pos: last ? last.pos + 1 : 0, w: last ? last.w : 1240, h: last && !last.inf ? last.h : 1754,
      tpl: last ? last.tpl : "LINED", paper: last ? last.paper : -1, inf: last ? last.inf : false,
    };
    pages.push(p); relayout();
    await pushPages([p]);
    const s = slotOf(p.key); if (s) scrollTo(s.top * zoom - 12);
  }

  // ------------------------------------------------------------------ sync

  let syncing = false, syncAgain = false;
  async function sync() {
    if (syncing) { syncAgain = true; return; }
    syncing = true;
    try {
      const p_since = since ? new Date(new Date(since.replace(/(\.\d{3})\d+/, "$1")).getTime() - 10000).toISOString() : null;
      const st = await rpc("nt_state", { p_code: code, p_since });
      if (!st) { toast("This shared notebook no longer exists"); return; }
      if (st.title && st.title !== title) { title = st.title; $("title").textContent = title; document.title = title + " · NoteTaker Live"; }
      applyPageRows(st.pages || []);
      applyRows(st.items || []);
      since = st.now;
      if (outbox.size) flush();
    } catch (e) {
      console.warn("sync failed", e);
      setTimeout(sync, 5000);
    } finally {
      syncing = false;
      if (syncAgain) { syncAgain = false; sync(); }
    }
  }

  // ------------------------------------------------------------------ realtime: peers & live

  const peers = new Map(); // u -> {n, c, seen, vp, cur, curAt, strokes: Map}
  let following = null;

  function onBroadcast(event, p) {
    if (!p || p.u === me.id) return;
    if (event === "ops") {
      const rows = (p.put || []).map(o => ({ id: o.id, page: p.pg, data: o.data }))
        .concat((p.del || []).map(id => ({ id, page: p.pg, del: true })));
      applyRows(rows);
    } else if (event === "sync") sync();
    else if (event === "bye") { peers.delete(p.u); renderPeople(); render(); }
    else if (event === "live") onLive(p);
  }

  function onLive(p) {
    let peer = peers.get(p.u);
    const fresh = !peer;
    if (!peer) peers.set(p.u, peer = { strokes: new Map(), sx: null, sy: null });
    const nameChanged = peer.n !== (p.n || "Guest") || peer.c !== p.c;
    peer.n = p.n || "Guest"; peer.c = p.c | 0; peer.seen = Date.now();
    if (p.vp) {
      const changed = !peer.vp || peer.vp.pg !== p.vp.pg || Math.abs(peer.vp.y - p.vp.y) > 1;
      peer.vp = p.vp;
      if (changed && following === p.u) followTo(peer);
      if (changed) renderPeople();
    }
    if (p.cur) { peer.cur = p.cur; peer.curAt = Date.now(); }
    if (p.s) {
      let st = peer.strokes.get(p.s.id);
      if (!st) peer.strokes.set(p.s.id, st = { pg: p.s.pg, k: p.s.k, c: p.s.c, sz: p.s.sz, pts: [], shown: 0, ended: 0 });
      const a = p.s.p || [];
      for (let i = 0; i + 2 < a.length + 1; i += 3) st.pts.push(a[i], a[i + 1]);
      if (st.pts.length >= 2) { peer.cur = { pg: st.pg, x: st.pts[st.pts.length - 2], y: st.pts[st.pts.length - 1] }; peer.curAt = Date.now(); }
      if (p.s.e) st.ended = Date.now();
    }
    if (fresh || nameChanged) renderPeople();
    render();
  }

  function followTo(peer) {
    if (!peer.vp) return;
    const s = slotOf(peer.vp.pg); if (!s) return;
    scrollTo((s.top + peer.vp.y) * zoom - H / 2);
  }
  function setFollow(u) {
    following = u; renderPeople();
    if (u && peers.get(u)) followTo(peers.get(u));
  }
  function stopFollow() { if (following) setFollow(null); }

  function renderPeople() {
    const box = $("people"); box.innerHTML = "";
    const add = (name, color, cls, onClick, tip) => {
      const a = document.createElement("div");
      a.className = "avatar " + cls; a.style.background = css(color); a.textContent = (name || "?").trim().charAt(0).toUpperCase() || "?";
      a.title = tip; if (onClick) a.onclick = onClick; box.appendChild(a);
    };
    for (const [u, p] of peers) {
      const pageIdx = p.vp ? slots.findIndex(s => s.page.key === p.vp.pg) : -1;
      add(p.n, p.c, following === u ? "following" : "", () => setFollow(following === u ? null : u),
        `${p.n}${pageIdx >= 0 ? " · page " + (pageIdx + 1) : ""} — click to ${following === u ? "stop following" : "follow"}`);
    }
    if (peers.size) add(me.name, me.color, "me", null, `${me.name} (you)`);
    if (following && peers.get(following)) {
      const l = document.createElement("span"); l.className = "follow-label";
      l.textContent = "Following " + peers.get(following).n; l.onclick = () => setFollow(null); box.appendChild(l);
    }
  }

  // outgoing live
  let out = null, cur = null, curDirty = false, lastVp = "", lastSent = 0;
  function tick() {
    const now = Date.now();
    // prune
    let changed = false;
    for (const [u, p] of peers) {
      if (now - p.seen > 10000) { peers.delete(u); changed = true; if (following === u) following = null; continue; }
      for (const [id, st] of p.strokes) if (st.ended && now - st.ended > 3000) { p.strokes.delete(id); render(); }
    }
    if (changed) { renderPeople(); render(); }
    if (!channel || !channel.joined) return;
    const s = currentSlot();
    const vp = s ? { pg: s.page.key, y: Math.round((camY + H / 2) / zoom - s.top) } : null;
    const vpStr = JSON.stringify(vp);
    const strokeNews = out && (out.p.length > out.sent || out.ended);
    if (!strokeNews && !curDirty && vpStr === lastVp && now - lastSent < 3000) return;
    const msg = { u: me.id, n: me.name, c: me.color };
    if (vp) msg.vp = vp;
    if (curDirty && cur) msg.cur = cur;
    if (strokeNews) {
      msg.s = { id: out.id, pg: out.pg, k: out.k, c: out.c, sz: out.sz, p: out.p.slice(out.sent), e: out.ended };
      out.sent = out.p.length;
      if (out.ended) out = null;
    }
    curDirty = false; lastVp = vpStr; lastSent = now;
    channel.send("live", msg);
  }

  // ------------------------------------------------------------------ tools & input

  let tool = "pen", penKind = K.FOUNTAIN;
  let penColor = store.get("nt.penColor", PEN_COLORS[0]), hlColor = store.get("nt.hlColor", HL_COLORS[0]);
  let penSize = store.get("nt.penSize", 4), hlSize = store.get("nt.hlSize", 28);
  const ERASER_PX = 14;
  let local = null;              // stroke being drawn
  let panning = null;            // {x, y}
  let spaceDown = false, sawPen = false;
  const pointer = { x: null, y: null };
  const touches = new Map();
  let pinch = null;
  let erasing = null;            // {key, removed: []}

  function setTool(t) {
    tool = t;
    document.querySelectorAll("[data-tool]").forEach(b => b.classList.toggle("active", b.dataset.tool === t));
    $("pen-kinds").classList.add("hidden");
    canvas.style.cursor = t === "hand" ? "grab" : t === "text" ? "text" : t === "eraser" ? "none" : "crosshair";
    buildPalette(); render();
  }
  function buildPalette() {
    const hl = tool === "highlighter";
    const colors = hl ? HL_COLORS : PEN_COLORS, active = hl ? hlColor : penColor;
    const box = $("colors"); box.innerHTML = "";
    for (const c of colors) {
      const b = document.createElement("button"); b.className = "swatch" + (c.toLowerCase() === active.toLowerCase() ? " active" : "");
      b.style.background = c; b.title = c;
      b.onclick = () => { if (hl) { hlColor = c; store.set("nt.hlColor", c); } else { penColor = c; store.set("nt.penColor", c); if (tool !== "text") setTool("pen"); } buildPalette(); };
      box.appendChild(b);
    }
    const sizes = hl ? HL_SIZES : PEN_SIZES, sz = hl ? hlSize : penSize;
    const sb = $("sizes"); sb.innerHTML = "";
    sizes.forEach(v => {
      const b = document.createElement("button"); b.className = "size" + (v === sz ? " active" : "");
      const d = Math.round(4 + (sizes.indexOf(v) / (sizes.length - 1)) * 12);
      b.innerHTML = `<i style="width:${d}px;height:${d}px"></i>`; b.title = `Size ${v}`;
      b.onclick = () => { if (hl) { hlSize = v; store.set("nt.hlSize", v); } else { penSize = v; store.set("nt.penSize", v); } buildPalette(); };
      sb.appendChild(b);
    });
  }

  function startStroke(e) {
    const s = slotAt(e.offsetX, e.offsetY); if (!s) return false;
    const hl = tool === "highlighter";
    const k = hl ? K.HIGHLIGHTER : penKind;
    local = { page: s.page.key, slot: s, id: String(newId()), k, c: hexToArgb(hl ? hlColor : penColor), s: hl ? hlSize : penSize, p: [], t0: e.timeStamp };
    out = { id: local.id, pg: local.page, k, c: local.c, sz: local.s, p: [], sent: 0, ended: false };
    addPoint(e);
    return true;
  }
  function addPoint(e) {
    const pt = toPage(local.slot, e.offsetX, e.offsetY);
    const n = local.p.length;
    if (n && Math.hypot(pt.x - local.p[n - 4], pt.y - local.p[n - 3]) < 0.6 / zoom) return;
    const pr = e.pointerType === "pen" ? (e.pressure || 0.5) : 0.5;
    local.p.push(r1(pt.x), r1(pt.y), Math.round(pr * 100) / 100, Math.max(0, Math.round(e.timeStamp - local.t0)));
    out.p.push(r1(pt.x), r1(pt.y), Math.round(pr * 100) / 100);
    cur = { pg: local.page, x: r1(pt.x), y: r1(pt.y) };
    render();
  }
  function endStroke(cancel) {
    const st = local; local = null;
    if (out) out.ended = true;
    if (!st || cancel || !st.p.length) { render(); return; }
    // monotonic timestamps (Jetpack Ink requires them)
    for (let i = 7; i < st.p.length; i += 4) st.p[i] = Math.max(st.p[i], st.p[i - 4]);
    const it = makeItem(st.id, st.page, { t: "ink", k: st.k, c: st.c, s: st.s, p: st.p });
    commit(st.page, [], [it]);
  }

  function eraseAt(x, y) {
    const s = slotAt(x, y); if (!s) return;
    const pt = toPage(s, x, y), r = ERASER_PX / zoom;
    if (!erasing || erasing.key !== s.page.key) { finishErase(); erasing = { key: s.page.key, removed: [] }; }
    const hits = [];
    for (const it of pageItems(s.page.key).values()) {
      const b = it.b;
      if (pt.x < b.x0 - r || pt.x > b.x1 + r || pt.y < b.y0 - r || pt.y > b.y1 + r) continue;
      if (it.data.t === "text") { hits.push(it); continue; }
      const p = it.data.p, rr = r + it.data.s / 2;
      for (let i = 0; i < p.length; i += 4) if (Math.hypot(p[i] - pt.x, p[i + 1] - pt.y) <= rr) { hits.push(it); break; }
    }
    if (!hits.length) return;
    erasing.removed.push(...hits);
    commit(s.page.key, hits, [], false);
  }
  function finishErase() {
    if (erasing && erasing.removed.length) {
      undoStack.push({ key: erasing.key, removed: erasing.removed, added: [] }); redoStack.length = 0; updateUndo();
    }
    erasing = null;
  }

  // text boxes
  let editing = null; // {key, x, y, existing}
  const ta = $("text-input");
  function openText(x, y) {
    const s = slotAt(x, y); if (!s) return;
    const pt = toPage(s, x, y);
    const hit = [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "text" &&
      pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1);
    const d = hit ? hit.data : null;
    editing = { key: s.page.key, slot: s, x: d ? d.x : clamp(pt.x, 0, s.page.w - 40), y: d ? d.y : clamp(pt.y - 20, 0, s.page.h - 20), existing: hit };
    const size = d ? d.s : 26, width = d ? d.w : Math.max(200, s.page.w - editing.x - 40);
    editing.size = size; editing.w = width;
    const sp = toScreen(s, editing.x, editing.y);
    Object.assign(ta.style, { left: sp.x + "px", top: sp.y + "px", width: Math.min(width * zoom, W - sp.x - 8) + "px", fontSize: size * zoom + "px",
      color: d ? css(d.c) : penColor, fontWeight: d && d.b ? "700" : "400" });
    ta.value = d ? d.v : "";
    ta.classList.remove("hidden");
    setTimeout(() => ta.focus(), 0);
  }
  function closeText(save) {
    if (!editing) return;
    const e = editing; editing = null;
    ta.classList.add("hidden");
    if (!save) return;
    const text = ta.value.replace(/\s+$/, "");
    if (e.existing) {
      if (!text) { commit(e.key, [e.existing], []); return; }
      if (text === e.existing.data.v) return;
      const it = makeItem(e.existing.id, e.key, Object.assign({}, e.existing.data, { v: text }));
      commit(e.key, [e.existing], [it]);
    } else if (text) {
      const it = makeItem(newId(), e.key, { t: "text", x: r1(e.x), y: r1(e.y), w: r1(e.w), s: e.size, c: hexToArgb(penColor), b: false, v: text });
      commit(e.key, [], [it]);
    }
  }
  ta.addEventListener("keydown", e => {
    if (e.key === "Escape") { e.preventDefault(); closeText(true); }
    if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) { e.preventDefault(); closeText(true); }
    e.stopPropagation();
  });
  ta.addEventListener("blur", () => closeText(true));

  function panBy(dx, dy) { camX -= dx; camY -= dy; stopFollow(); anim = null; moved(); }

  canvas.addEventListener("pointerdown", e => {
    canvas.setPointerCapture(e.pointerId);
    if (editing) { closeText(true); return; }
    if (e.pointerType === "pen") sawPen = true;
    if (e.pointerType === "touch") {
      touches.set(e.pointerId, { x: e.offsetX, y: e.offsetY });
      if (touches.size === 2) {
        // second finger: it's a pinch/pan, not writing
        if (local) endStroke(local.p.length < 12);
        finishErase(); panning = null;
        const [a, b] = [...touches.values()];
        pinch = { d: Math.hypot(a.x - b.x, a.y - b.y), cx: (a.x + b.x) / 2, cy: (a.y + b.y) / 2 };
        stopFollow();
        return;
      }
      if (touches.size > 2) return;
    }
    const panTool = tool === "hand" || spaceDown || e.button === 1 || (e.pointerType === "touch" && sawPen);
    if (panTool) { panning = { x: e.offsetX, y: e.offsetY }; canvas.style.cursor = "grabbing"; return; }
    if (e.button !== 0 && e.pointerType === "mouse") return;
    if (tool === "text") { openText(e.offsetX, e.offsetY); return; }
    if (tool === "eraser") { eraseAt(e.offsetX, e.offsetY); return; }
    if (tool === "pen" || tool === "highlighter") startStroke(e);
  });

  canvas.addEventListener("pointermove", e => {
    pointer.x = e.offsetX; pointer.y = e.offsetY;
    if (e.pointerType === "touch" && touches.has(e.pointerId)) {
      touches.set(e.pointerId, { x: e.offsetX, y: e.offsetY });
      if (pinch && touches.size >= 2) {
        const [a, b] = [...touches.values()];
        const d = Math.hypot(a.x - b.x, a.y - b.y), cx = (a.x + b.x) / 2, cy = (a.y + b.y) / 2;
        camX -= cx - pinch.cx; camY -= cy - pinch.cy;
        if (pinch.d > 0) zoomAround(cx, cy, d / pinch.d);
        pinch = { d, cx, cy };
        moved();
        return;
      }
    }
    if (panning) { panBy(e.offsetX - panning.x, e.offsetY - panning.y); panning = { x: e.offsetX, y: e.offsetY }; return; }
    if (local) {
      const evs = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
      const rect = canvas.getBoundingClientRect();
      for (const ce of evs.length ? evs : [e]) addPoint({ offsetX: ce.clientX - rect.left, offsetY: ce.clientY - rect.top, pressure: ce.pressure, pointerType: ce.pointerType || e.pointerType, timeStamp: ce.timeStamp });
      return;
    }
    if (tool === "eraser" && (e.buttons & 1)) eraseAt(e.offsetX, e.offsetY);
    // hover cursor for others
    const s = slotAt(e.offsetX, e.offsetY);
    if (s) { const p = toPage(s, e.offsetX, e.offsetY); cur = { pg: s.page.key, x: r1(p.x), y: r1(p.y) }; curDirty = true; }
    if (tool === "eraser") render();
  });

  const up = e => {
    touches.delete(e.pointerId);
    if (touches.size < 2) pinch = null;
    if (panning) { panning = null; setTool(tool); return; }
    if (local) endStroke(e.type === "pointercancel");
    finishErase();
  };
  canvas.addEventListener("pointerup", up);
  canvas.addEventListener("pointercancel", up);
  canvas.addEventListener("pointerleave", () => { pointer.x = null; render(); });

  canvas.addEventListener("wheel", e => {
    e.preventDefault();
    stopFollow(); anim = null;
    if (e.ctrlKey || e.metaKey) zoomAround(e.offsetX, e.offsetY, Math.exp(-e.deltaY * 0.0022));
    else { camX += e.deltaX; camY += e.deltaY * (e.deltaMode === 1 ? 32 : 1); }
    moved();
  }, { passive: false });

  window.addEventListener("keydown", e => {
    if (editing || e.target.tagName === "INPUT") return;
    const mod = e.ctrlKey || e.metaKey;
    if (mod && e.key.toLowerCase() === "z") { e.preventDefault(); e.shiftKey ? redo() : undo(); return; }
    if (mod && e.key.toLowerCase() === "y") { e.preventDefault(); redo(); return; }
    if (mod) return;
    if (e.key === " ") { spaceDown = true; canvas.style.cursor = "grab"; e.preventDefault(); return; }
    const map = { p: "pen", h: "highlighter", e: "eraser", t: "text" };
    if (map[e.key]) setTool(map[e.key]);
    if (e.key === "PageDown") { scrollTo(camY + H * 0.85); stopFollow(); }
    if (e.key === "PageUp") { scrollTo(camY - H * 0.85); stopFollow(); }
  });
  window.addEventListener("keyup", e => { if (e.key === " ") { spaceDown = false; setTool(tool); } });

  document.querySelectorAll("[data-tool]").forEach(b => b.addEventListener("click", () => {
    if (b.dataset.tool === "pen" && tool === "pen") { $("pen-kinds").classList.toggle("hidden"); return; }
    setTool(b.dataset.tool);
  }));
  document.querySelectorAll("#pen-kinds button").forEach(b => {
    b.classList.toggle("active", Number(b.dataset.kind) === penKind);
    b.addEventListener("click", () => {
      penKind = Number(b.dataset.kind); store.set("nt.penKind", penKind);
      document.querySelectorAll("#pen-kinds button").forEach(x => x.classList.toggle("active", x === b));
      $("pen-kinds").classList.add("hidden");
    });
  });
  penKind = store.get("nt.penKind", K.FOUNTAIN);
  document.querySelectorAll("#pen-kinds button").forEach(x => x.classList.toggle("active", Number(x.dataset.kind) === penKind));
  $("undo").onclick = undo; $("redo").onclick = redo;
  $("zoom-in").onclick = () => { zoomAround(W / 2, H / 2, 1.25); moved(); };
  $("zoom-out").onclick = () => { zoomAround(W / 2, H / 2, 0.8); moved(); };
  $("add-page").onclick = addPage;
  $("page-label").onclick = () => { zoomFactor = 1; updateFit(); moved(); };
  window.addEventListener("resize", resize);

  // ------------------------------------------------------------------ start

  function setStatus(s) {
    const d = $("status-dot"); d.className = "dot " + s;
    d.title = s === "live" ? "Live" : s === "connecting" ? "Connecting…" : "Offline — changes are kept and sent when back";
  }

  async function join(c, name) {
    me.name = name; store.set("nt.name", name);
    const b = await rpc("nt_board", { p_code: c });
    if (!b) throw new Error("No shared notebook with that code.");
    code = c; title = b.title || "Shared notebook";
    if (location.hash.slice(1) !== c) history.replaceState(null, "", "#" + c);
    $("title").textContent = title; document.title = title + " · NoteTaker Live";
    $("join").classList.add("hidden");
    outbox = new Map(store.get("nt.outbox." + code, []));
    setStatus("connecting");
    channel = new Channel("nt-" + code, onBroadcast, ok => { setStatus(ok ? "live" : "offline"); if (ok) { sync(); lastSent = 0; } });
    channel.connect();
    await sync();
    setInterval(tick, TICK_MS);
    window.addEventListener("beforeunload", () => channel && channel.send("bye", { u: me.id }));
    window.addEventListener("online", () => { if (channel && !channel.ws) channel.connect(); });
  }

  function parseCode(s) {
    const t = String(s || "").trim().split("#").pop().split("/").pop().split("=").pop().toLowerCase();
    return /^[a-z0-9]{10,32}$/.test(t) ? t : null;
  }

  function showJoin(err) {
    $("join").classList.remove("hidden");
    $("join-code").value = location.hash.slice(1);
    $("join-name").value = me.name;
    $("join-error").textContent = err || "";
    (location.hash.length > 1 ? $("join-name") : $("join-code")).focus();
  }
  $("join-go").onclick = async () => {
    const c = parseCode($("join-code").value), n = $("join-name").value.trim().slice(0, 24);
    if (!c) { $("join-error").textContent = "That doesn't look like a code."; return; }
    if (!n) { $("join-error").textContent = "Pick a name so the others know who's writing."; return; }
    $("join-go").disabled = true;
    try { await join(c, n); } catch (e) { $("join-error").textContent = e.message; }
    $("join-go").disabled = false;
  };
  ["join-code", "join-name"].forEach(id => $(id).addEventListener("keydown", e => { if (e.key === "Enter") $("join-go").click(); }));

  resize(); setTool("pen"); updateUndo();
  if (!CFG.SUPABASE_URL || !CFG.SUPABASE_KEY) {
    showJoin("This site isn't connected to Supabase yet (web/config.js).");
  } else {
    const c = parseCode(location.hash.slice(1));
    if (c && me.name) join(c, me.name).catch(e => showJoin(e.message));
    else showJoin();
  }
})();
