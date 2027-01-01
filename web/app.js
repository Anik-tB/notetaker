/* NoteTaker Live — web app for shared notebooks.
 * Same Supabase project as the Android app (supabase/schema.sql), same item format (collab/Wire.kt)
 * and the same realtime messages (collab/CollabSession.kt):
 *   "ops"  {u, pg, put:[{id,data}], del:[id]}     committed edits
 *   "live" {u, n, c, a, vp:{pg,y}, cur:{pg,x,y}, s:{id,pg,k,c,sz,p:[x,y,pressure…],e}}
 *   "sync" {u}                                      "something changed, fetch it"
 *   "bye"  {u}
 * Items: ink {t,k,c,s,p:[x,y,pressure,t…]} · text {t,x,y,w,s,c,b,v} · img {t,u,x0,y0,x1,y1}
 */
(() => {
  "use strict";
  const CFG = window.NT_CONFIG || {};
  let API = (CFG.SUPABASE_URL || "").replace(/\/$/, "");
  let KEY = CFG.SUPABASE_KEY || "";
  let lastConfigFetchAt = 0;
  let configRefreshPromise = null;
  async function refreshWebConfig(force = false) {
    if (configRefreshPromise) return configRefreshPromise;
    const now = Date.now();
    if (!force && now - lastConfigFetchAt < 15000) return false;
    lastConfigFetchAt = now;
    configRefreshPromise = (async () => {
      try {
        const r = await fetch(`./config.js?_t=${now}`, { cache: "no-store" });
        if (!r.ok) return false;
        const text = await r.text();
        const um = text.match(/SUPABASE_URL\s*:\s*"([^"]+)"/);
        const km = text.match(/SUPABASE_KEY\s*:\s*"([^"]+)"/);
        const nextApi = (um ? um[1] : "").replace(/\/$/, "");
        const nextKey = km ? km[1] : "";
        if (!nextApi || nextKey.length <= 20) return false;
        const changed = nextApi !== API || nextKey !== KEY;
        API = nextApi;
        KEY = nextKey;
        CFG.SUPABASE_URL = nextApi;
        CFG.SUPABASE_KEY = nextKey;
        return changed;
      } catch {
        return false;
      } finally {
        configRefreshPromise = null;
      }
    })();
    return configRefreshPromise;
  }
  const BUCKET = "nt-files";
  const GAP = 36, TILE = 512, TILE_W = 512, MAX_SCALE = 2.5, TICK_MS = 10, LIVE_MS = 20, GROW_MARGIN = 900, GROW_STEP = 600;
  // LIVE_MS: wet ink goes out at most this often. Faster floods the connection and arrives later, in bursts.
  // LIVE_BACKLOG: with this many bytes still waiting to be sent, live updates wait and go out together.
  // OPS_GUARD_MS: an edit received live beats older database rows for this long (it is saved a moment later).
  const LIVE_BACKLOG = 8192, OPS_GUARD_MS = 6000;
  // Tile pixels kept in memory; past this, off-screen tiles are dropped first (keeps the GPU from losing canvases).
  const TILE_BUDGET_PX = 48e6;
  const K = { FOUNTAIN: 0, BALLPOINT: 1, PENCIL: 2, MARKER: 3, HIGHLIGHTER: 4, DASHED: 5 };
  const PEER_COLORS = [0xFF2F6BFF, 0xFFE0504D, 0xFF2BA36B, 0xFFF29D38, 0xFF7B4DE0, 0xFF18A3B5, 0xFFD9578F].map(c => c | 0);
  const PEN_COLORS = ["#111111", "#1F4FD8", "#D93025", "#188038", "#F29900", "#9334E6"];
  const HL_COLORS = ["#FFE135", "#7CFC9A", "#7CD4FF", "#FF9ED8", "#FFB347"];
  // Sticky notes: pastel fills like Miro's, with dark text.
  const STICKY_COLORS = [0xFFFFF176, 0xFFFFCC80, 0xFFF8BBD0, 0xFFC5E1A5, 0xFFB3E5FC, 0xFFD1C4E9, 0xFFFFFFFF, 0xFF424242].map(c => c | 0);
  const STICKY_SIZES = [110, 150, 210];
  const PEN_SIZES = [2, 4, 7, 12], HL_SIZES = [16, 28, 44];
  const TEMPLATES = [["BLANK", "Blank"], ["LINED", "Lined"], ["NARROW", "Narrow lined"], ["GRID", "Grid"], ["DOTS", "Dotted"],
    ["CORNELL", "Cornell"], ["TODO", "To-do"], ["MUSIC", "Music"], ["ISOMETRIC", "Isometric"], ["PLANNER", "Planner"]];
  const PAPERS = [0xFFFFFFFF, 0xFFFBF5E6, 0xFFEEEFF1, 0xFFE8F3EA, 0xFFE7F0FA, 0xFF23252B, 0xFF111111].map(c => c | 0);
  const SIZES = [["A4 portrait", 1240, 1754, false], ["Infinite canvas (grows down & sideways)", 1240, 1754, true], ["A4 landscape", 1754, 1240, false], ["Square", 1240, 1240, false]];

  const $ = id => document.getElementById(id);
  const canvas = $("board");
  const ctx = canvas.getContext("2d");
  const overlay = $("overlay");
  const octx = overlay ? overlay.getContext("2d") : ctx;

  // ------------------------------------------------------------------ helpers

  const memStore = new Map();
  const store = {
    get(k, d) {
      try { const v = localStorage.getItem(k); if (v != null) return JSON.parse(v); } catch { }
      try { const v = sessionStorage.getItem(k); if (v != null) return JSON.parse(v); } catch { }
      return memStore.has(k) ? memStore.get(k) : d;
    },
    set(k, v) {
      memStore.set(k, v);
      const s = JSON.stringify(v);
      try { localStorage.setItem(k, s); } catch { /* private mode */ }
      try { sessionStorage.setItem(k, s); } catch { }
    },
    del(k) {
      memStore.delete(k);
      try { localStorage.removeItem(k); } catch { }
      try { sessionStorage.removeItem(k); } catch { }
    },
  };
  const idbMedia = {
    _db: null,
    open() {
      if (this._db) return this._db;
      this._db = new Promise((res, rej) => {
        const req = indexedDB.open("notetaker-media", 1);
        req.onupgradeneeded = () => { if (!req.result.objectStoreNames.contains("blobs")) req.result.createObjectStore("blobs"); };
        req.onsuccess = () => res(req.result);
        req.onerror = () => rej(req.error || new Error("IndexedDB unavailable"));
      });
      return this._db;
    },
    async put(blob) {
      const db = await this.open();
      const key = randomKey(18);
      await new Promise((res, rej) => {
        const tx = db.transaction("blobs", "readwrite");
        tx.objectStore("blobs").put(blob, key);
        tx.oncomplete = res;
        tx.onerror = () => rej(tx.error || new Error("Failed storing local file"));
      });
      return "idb://" + key;
    },
    async get(url) {
      const db = await this.open();
      const key = String(url).slice(6);
      return new Promise((res, rej) => {
        const tx = db.transaction("blobs", "readonly");
        const r = tx.objectStore("blobs").get(key);
        r.onsuccess = () => res(r.result || null);
        r.onerror = () => rej(r.error || new Error("Failed reading local file"));
      });
    },
  };
  /**
   * The copies of notebooks in this browser. They are in IndexedDB, because localStorage has room for
   * about 5 MB in all: one big notebook fills it, and after that nothing else gets saved there either.
   */
  const boardCopies = {
    async run(mode, ask) {
      const db = await idbMedia.open();
      return new Promise((res, rej) => {
        const tx = db.transaction("blobs", mode), r = ask(tx.objectStore("blobs"));
        tx.oncomplete = () => res(r.result);
        tx.onerror = tx.onabort = () => rej(tx.error || new Error("IndexedDB failed"));
      });
    },
    async get(c) {
      const s = await this.run("readonly", o => o.get("board:" + c)).catch(() => null);
      return s ? JSON.parse(s) : store.get("nt.board." + c, null); // older copies, and browsers without IndexedDB
    },
    async set(c, v) {
      const s = JSON.stringify(v);
      try { await this.run("readwrite", o => o.put(s, "board:" + c)); store.del("nt.board." + c); }
      catch (e) { console.warn("IndexedDB unavailable", e); store.set("nt.board." + c, v); }
    },
    async rename(c, title) { const b = await this.get(c); if (b) await this.set(c, Object.assign(b, { title })); },
    async del(c) { store.del("nt.board." + c); await this.run("readwrite", o => o.delete("board:" + c)).catch(() => { }); },
    /** Copies from before this was in IndexedDB. */
    async moveOld() {
      let keys = [];
      try { keys = [...new Set([...Object.keys(localStorage), ...Object.keys(sessionStorage)])].filter(k => k.startsWith("nt.board.")); } catch { }
      for (const k of keys) {
        const c = k.slice("nt.board.".length), v = store.get(k, null);
        if (v && !await this.run("readonly", o => o.getKey("board:" + c)).catch(() => true)) await this.set(c, v);
        else if (!v) store.del(k);
      }
    },
  };
  const idbObjectUrls = new Map();
  function rewriteMediaUrl(url) {
    const s = String(url || "");
    if (!API) return s;
    const m = s.match(/^https:\/\/[^/]+\.trycloudflare\.com(\/storage\/v1\/object\/public\/nt-files\/.+)$/);
    return m ? API + m[1] : s;
  }
  async function resolveMediaUrl(url) {
    if (!String(url || "").startsWith("idb://")) return rewriteMediaUrl(url);
    if (idbObjectUrls.has(url)) return idbObjectUrls.get(url);
    const blob = await idbMedia.get(url);
    if (!blob) throw new Error("Local page media not found");
    const objUrl = URL.createObjectURL(blob);
    idbObjectUrls.set(url, objUrl);
    return objUrl;
  }
  async function saveMediaBlob(blob, ext, onProgress, board = code) {
    if (board && API && KEY && auth.user) {
      try {
        return await upload(blob, ext, onProgress, board);
      } catch (err) {
        console.warn("Cloud upload failed, saving locally:", err);
      }
    }
    const idbUrl = await idbMedia.put(blob);
    if (onProgress) onProgress(1);
    return idbUrl;
  }
  const ALPHA = "abcdefghjkmnpqrstuvwxyz23456789";
  const randomKey = n => { const a = new Uint32Array(n); crypto.getRandomValues(a); return [...a].map(v => ALPHA[v % ALPHA.length]).join(""); };
  let idSeq = 0;
  // time-ordered ids (z-order) with a random part, so two people creating something in the same
  // millisecond (browser or pad) don't get the same id
  const newId = () => String(idSeq = Math.max(idSeq + 1, Date.now() * 1000 + Math.floor(Math.random() * 1000)));
  const hashColor = s => { const str = String(s || "nb"); let h = 0; for (const ch of str) h = (h * 31 + ch.charCodeAt(0)) | 0; return PEER_COLORS[(h & 0x7fffffff) % PEER_COLORS.length]; };
  const css = (argb, alpha) => {
    const c = argb >>> 0;
    const a = alpha != null ? alpha : ((c >>> 24) & 255) / 255;
    return `rgba(${(c >>> 16) & 255},${(c >>> 8) & 255},${c & 255},${a.toFixed(3)})`;
  };
  const hexToArgb = h => (0xFF000000 | parseInt(h.slice(1), 16)) | 0;
  const argbToHex = c => "#" + ((c >>> 0) & 0xFFFFFF).toString(16).padStart(6, "0");
  const isDark = argb => { const c = argb >>> 0; return 0.299 * ((c >>> 16) & 255) + 0.587 * ((c >>> 8) & 255) + 0.114 * (c & 255) < 128; };
  const paintAlpha = k => k === K.HIGHLIGHTER ? 0x66 / 255 : k === K.PENCIL ? 0xC8 / 255 : 1;
  const r1 = v => Math.round(v * 10) / 10;
  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
  const esc = s => String(s).replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
  const sleep = ms => new Promise(r => setTimeout(r, ms));
  let toastTimer = 0;
  function toast(msg, ms = 3500) {
    const t = $("toast"); t.textContent = msg; t.classList.remove("hidden");
    clearTimeout(toastTimer); if (ms) toastTimer = setTimeout(() => t.classList.add("hidden"), ms);
  }
  /** A progress chip at the top: long jobs (uploads, exports, imports) never block the board. */
  function task(title, opts = {}) {
    const el = document.createElement("div"); el.className = "task";
    el.innerHTML = `<span class="mini-spin"></span><div class="tx"><span class="tt"></span><small></small><div class="bar indet"><i></i></div></div>${opts.cancel ? `<button>Cancel</button>` : ""}`;
    $("tasks").appendChild(el);
    const tt = el.querySelector(".tt"), sub = el.querySelector("small"), bar = el.querySelector(".bar"), fill = bar.querySelector("i");
    let closed = false;
    const t = {
      cancelled: false,
      set(text, frac, note) {
        if (closed) return;
        if (text != null) tt.textContent = text;
        sub.textContent = note || "";
        if (frac == null) bar.classList.add("indet");
        else { bar.classList.remove("indet"); fill.style.width = Math.round(clamp(frac, 0, 1) * 100) + "%"; }
      },
      done(msg, ms = 1600) {
        if (closed) return; closed = true;
        el.classList.add("ok"); tt.textContent = msg || "Done"; sub.textContent = ""; bar.remove();
        const b = el.querySelector("button"); if (b) b.remove();
        setTimeout(() => el.remove(), ms);
      },
      fail(msg) {
        if (closed) return; closed = true;
        el.querySelector(".mini-spin").remove(); bar.remove();
        tt.textContent = msg; tt.style.color = "var(--danger)"; sub.textContent = "";
        const b = el.querySelector("button") || el.appendChild(document.createElement("button"));
        b.textContent = "OK"; b.onclick = () => el.remove();
        setTimeout(() => el.remove(), 9000);
      },
    };
    if (opts.cancel) el.querySelector("button").onclick = () => { t.cancelled = true; opts.cancel(); t.done("Cancelled", 900); };
    t.set(title);
    return t;
  }
  function ago(ts) {
    const s = (Date.now() - new Date(ts).getTime()) / 1000;
    if (s < 60) return "just now";
    if (s < 3600) return Math.floor(s / 60) + " min ago";
    if (s < 86400) return Math.floor(s / 3600) + " h ago";
    if (s < 86400 * 7) return Math.floor(s / 86400) + " d ago";
    return new Date(ts).toLocaleDateString();
  }
  function loadScript(src) {
    return new Promise((res, rej) => { const s = document.createElement("script"); s.src = src; s.onload = res; s.onerror = () => rej(new Error("Couldn't load " + src)); document.head.appendChild(s); });
  }

  // ------------------------------------------------------------------ auth (Supabase GoTrue, Google)

  const auth = {
    session: store.get("nt.session", null),
    _refreshing: null,
    get user() {
      const s = this.session; if (!s || !s.access_token) return null;
      try {
        let b64 = s.access_token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/");
        while (b64.length % 4) b64 += "=";
        const bytes = Uint8Array.from(atob(b64), c => c.charCodeAt(0));
        const p = JSON.parse(new TextDecoder().decode(bytes));
        const md = p.user_metadata || {};
        return { id: p.sub, email: p.email, name: md.full_name || md.name || (p.email || "").split("@")[0], avatar: md.avatar_url || md.picture || "" };
      } catch { return null; }
    },
    token() { return this.session ? this.session.access_token : null; },
    save(s) { this.session = s; if (s) store.set("nt.session", s); else store.del("nt.session"); },
    _baseUrl() {
      const path = location.pathname === "/index.html" ? "/" : location.pathname;
      return location.origin + path;
    },
    _useGis() {
      return !!(CFG.GOOGLE_CLIENT_ID && API && (CFG.AUTH_MODE === "gis" || !API.includes(".supabase.co")));
    },
    async _exchangeGoogleIdToken(idToken) {
      const doPost = () => fetch(`${API}/auth/v1/token?grant_type=id_token`, {
        method: "POST",
        headers: { apikey: KEY, "Content-Type": "application/json" },
        body: JSON.stringify({ provider: "google", id_token: idToken }),
      });
      let r;
      try {
        r = await doPost();
        if (r.status === 502 || r.status === 503 || r.status === 530) {
          if (await refreshWebConfig(true)) r = await doPost();
        }
      } catch (err) {
        if (await refreshWebConfig(true)) r = await doPost();
        else throw err;
      }
      const text = await r.text();
      let j = {};
      try { j = text ? JSON.parse(text) : {}; } catch { }
      if (!r.ok || !j.access_token) {
        throw new Error(j.error_description || j.msg || j.message || `Sign-in failed (${r.status})`);
      }
      const expAt = Number(j.expires_at) || (Date.now() / 1000 + Number(j.expires_in || 3600));
      return {
        access_token: j.access_token,
        refresh_token: j.refresh_token || "",
        expires_in: Number(j.expires_in || 3600),
        expires_at: expAt,
        token_type: "bearer",
      };
    },
    _loadGisScript() {
      if (window.google && window.google.accounts && window.google.accounts.id) return Promise.resolve();
      if (!this._gisPromise) {
        this._gisPromise = loadScript("https://accounts.google.com/gsi/client").catch(err => {
          this._gisPromise = null;
          throw err;
        });
      }
      return this._gisPromise;
    },
    _openGisModal(onSession, opts = {}) {
      const m = $("modal"), card = $("modal-card");
      card.className = "card";
      card.innerHTML = `<h3>Sign in with Google</h3><p>${esc(opts.subtitle || "Keep your shared notebooks synced across your tablet and browser.")}</p><div id="gis-btn" style="display:flex;justify-content:center;align-items:center;min-height:48px"><span class="muted">Loading Google Sign-In…</span></div><p id="gis-err" class="error"></p>${opts.hideCancel ? "" : `<div class="row end"><button class="link" id="gis-cancel">Cancel</button></div>`}`;
      m.classList.remove("hidden");
      const close = () => { m.classList.add("hidden"); card.innerHTML = ""; m.onclick = null; };
      if (!opts.hideCancel) {
        $("gis-cancel").onclick = close;
        m.onclick = e => { if (e.target === m) close(); };
      } else {
        m.onclick = null;
      }
      this._loadGisScript().then(() => {
        const box = $("gis-btn");
        if (!box) return;
        box.innerHTML = "";
        this._gisCallback = async res => {
          const errEl = $("gis-err");
          if (errEl) errEl.textContent = "";
          box.innerHTML = `<span class="muted">Signing in…</span>`;
          try {
            const sess = await this._exchangeGoogleIdToken(res.credential);
            if (!opts.keepOpen) close();
            onSession(sess);
          } catch (e) {
            const msg = e && e.message ? e.message : "Google sign-in failed";
            if (errEl) errEl.textContent = msg;
            toast("Sign-in failed: " + msg, 4000);
            google.accounts.id.renderButton(box, { theme: "outline", size: "large", shape: "pill", width: 260 });
          }
        };
        if (!this._gisInited) {
          this._gisInited = true;
          google.accounts.id.initialize({
            client_id: CFG.GOOGLE_CLIENT_ID,
            ux_mode: "popup",
            callback: res => { if (this._gisCallback) this._gisCallback(res); },
          });
        }
        google.accounts.id.renderButton(box, { theme: "outline", size: "large", shape: "pill", width: 260 });
      }).catch(err => {
        const box = $("gis-btn"), errEl = $("gis-err");
        if (box) box.innerHTML = "";
        if (errEl) errEl.textContent = err.message || "Could not load Google Sign-In";
      });
    },
    signIn() {
      if (!API || !KEY) { toast("Backend not connected in web/config.js", 3000); return; }
      store.del("nt.appAuth");
      if (this._useGis()) {
        this._openGisModal(sess => {
          this.save(sess);
          refreshMe();
          initUserChannel();
          toast(`Signed in as ${me.name}`, 2500);
          if (code) {
            rpc("nt_join", { p_code: code }).catch(() => { });
            if (channel) channel.updateToken(sess.access_token);
            if (userChannel) userChannel.updateToken(sess.access_token);
          } else {
            showHome();
          }
        });
        return;
      }
      const curHash = location.hash.slice(1);
      store.set("nt.afterLogin", /^(access_token|error|error_description)=/.test(curHash) ? "" : curHash);
      location.href = `${API}/auth/v1/authorize?provider=google&redirect_to=${encodeURIComponent(this._baseUrl())}`;
    },
    signOut() {
      const t = this.token();
      if (t) fetch(`${API}/auth/v1/logout`, { method: "POST", headers: { apikey: KEY, Authorization: "Bearer " + t } }).catch(() => { });
      this.save(null); store.del("nt.guest");
      location.hash = ""; location.reload();
    },
    /** Handles browser-mediated sign-in launched from the Android Pad app. */
    handleAppAuth() {
      const q = new URLSearchParams(location.search);
      const h = new URLSearchParams(location.hash.slice(1));
      const hasCallback = !!(h.get("access_token") || h.get("error") || h.get("error_description") || q.get("error") || q.get("error_description"));
      const appAuthAt = Number(store.get("nt.appAuth", 0) || 0);
      const isAppFlow = q.get("app_auth") === "1" || (hasCallback && appAuthAt > 0 && Date.now() - appAuthAt < 10 * 60 * 1000);
      if (!isAppFlow) {
        if (!hasCallback) store.del("nt.appAuth");
        return false;
      }
      if (!hasCallback) {
        if (!API || !KEY) { toast("Backend not connected in web/config.js", 4000); return false; }
        if (this._useGis()) {
          $("home").classList.add("hidden");
          $("editor").classList.add("hidden");
          this._openGisModal(sess => {
            history.replaceState(null, "", location.pathname);
            const out = new URLSearchParams({
              nt_auth: "1",
              access_token: sess.access_token,
              refresh_token: sess.refresh_token || "",
              expires_in: String(sess.expires_in || 3600),
              expires_at: String(sess.expires_at || ""),
              token_type: "bearer",
            });
            const deepLink = "notetaker://live/auth#" + out.toString();
            const card = $("modal-card");
            card.className = "card";
            card.innerHTML = `<h3>Signed in to NoteTaker</h3><p>Tap below if the NoteTaker app didn't open automatically.</p><div class="row end"><a class="btn primary" style="text-decoration:none" href="${esc(deepLink)}">Open NoteTaker App</a></div>`;
            location.replace(deepLink);
          }, { subtitle: "Sign in to link your NoteTaker tablet app.", hideCancel: true, keepOpen: true });
          return true;
        }
        store.set("nt.appAuth", Date.now());
        const back = this._baseUrl() + "?app_auth=1";
        location.replace(`${API}/auth/v1/authorize?provider=google&redirect_to=${encodeURIComponent(back)}`);
        return true;
      }
      store.del("nt.appAuth");
      history.replaceState(null, "", location.pathname);
      const out = new URLSearchParams();
      out.set("nt_auth", "1");
      for (const k of ["access_token", "refresh_token", "expires_in", "expires_at", "token_type"]) {
        const v = h.get(k);
        if (v) out.set(k, v);
      }
      const err = h.get("error_description") || h.get("error") || q.get("error_description") || q.get("error");
      if (err) out.set("error_description", err);
      const deepLink = "notetaker://live/auth#" + out.toString();
      $("home").classList.add("hidden");
      $("editor").classList.add("hidden");
      const m = $("modal"), card = $("modal-card");
      card.className = "card";
      card.innerHTML = err
        ? `<h3>Sign-in failed</h3><p>${esc(err)}</p><div class="row end"><a class="btn primary" style="text-decoration:none" href="${esc(deepLink)}">Return to NoteTaker</a></div>`
        : `<h3>Signed in to NoteTaker</h3><p>Tap below if the NoteTaker app didn't open automatically.</p><div class="row end"><a class="btn primary" style="text-decoration:none" href="${esc(deepLink)}">Open NoteTaker App</a></div>`;
      m.onclick = null;
      m.classList.remove("hidden");
      location.replace(deepLink);
      return true;
    },
    /** Called on load: picks up the tokens Supabase puts in the URL after the Google redirect. */
    fromRedirect() {
      const h = new URLSearchParams(location.hash.slice(1));
      const q = new URLSearchParams(location.search);
      const err = h.get("error_description") || h.get("error") || q.get("error_description") || q.get("error");
      if (err) {
        const code = store.get("nt.afterLogin", ""); store.del("nt.afterLogin");
        history.replaceState(null, "", location.pathname + (code ? "#" + code : ""));
        return err;
      }
      const at = h.get("access_token");
      if (!at) return null;
      const expAt = Number(h.get("expires_at")) || (Date.now() / 1000 + Number(h.get("expires_in") || 3600));
      this.save({ access_token: at, refresh_token: h.get("refresh_token") || "", expires_at: expAt });
      const code = store.get("nt.afterLogin", ""); store.del("nt.afterLogin");
      history.replaceState(null, "", location.pathname + (code ? "#" + code : ""));
      return null;
    },
    async refresh(force) {
      if (this._refreshing) return this._refreshing;
      const s = this.session; if (!s) return;
      if (!force && s.expires_at - Date.now() / 1000 > 120) return;
      if (!s.refresh_token) {
        if (s.expires_at <= Date.now() / 1000) this.save(null);
        return;
      }
      this._refreshing = (async () => {
        try {
          const doRefresh = () => fetch(`${API}/auth/v1/token?grant_type=refresh_token`, {
            method: "POST", headers: { apikey: KEY, "Content-Type": "application/json" }, body: JSON.stringify({ refresh_token: s.refresh_token }),
          });
          let r;
          try {
            r = await doRefresh();
            if (r.status === 502 || r.status === 503 || r.status === 530) {
              if (await refreshWebConfig(true)) r = await doRefresh();
            }
          } catch (err) {
            if (await refreshWebConfig(true)) r = await doRefresh();
            else throw err;
          }
          if (r.status === 400 || r.status === 401) { this.save(null); return; }
          if (!r.ok) return;
          const j = await r.json();
          const expAt = Number(j.expires_at) || (Date.now() / 1000 + (j.expires_in || 3600));
          this.save({ access_token: j.access_token, refresh_token: j.refresh_token || s.refresh_token, expires_at: expAt });
          if (channel) channel.updateToken(j.access_token);
          if (userChannel) userChannel.updateToken(j.access_token);
        } catch { /* offline: try later */ }
      })().finally(() => { this._refreshing = null; });
      return this._refreshing;
    },
  };

  function headers(extra) {
    // The client id lets the server tell the others about a save without telling this tab.
    const h = Object.assign({ apikey: KEY, "x-client-info": "nt/" + me.id }, extra || {});
    const t = auth.token();
    if (t) h.Authorization = "Bearer " + t;
    else if (KEY.startsWith("eyJ")) h.Authorization = "Bearer " + KEY;
    return h;
  }

  async function rpc(fn, args) {
    await auth.refresh();
    let used = API;
    const moved = async () => (await refreshWebConfig(true)) || API !== used;
    const doFetch = () => fetch(`${API}/rest/v1/rpc/${fn}`, { method: "POST", headers: headers({ "Content-Type": "application/json" }), body: JSON.stringify(args || {}) });
    let r;
    try {
      r = await doFetch();
      if (r.status === 502 || r.status === 503 || r.status === 530) {
        if (await moved()) r = await doFetch();
      }
    } catch (err) {
      if (await moved()) r = await doFetch();
      else throw err;
    }
    if (r.status === 401 && auth.session) {
      await auth.refresh(true);
      r = await doFetch();
    }
    const text = await r.text();
    if (!r.ok) throw new Error(`${fn}: ${r.status} ${text}`);
    return text ? JSON.parse(text) : null;
  }

  /** Uploads to the shared bucket; [onProgress] gets 0…1. Resolves to the public URL. */
  async function upload(blob, ext, onProgress, board = code) {
    await auth.refresh();
    const path = `${board}/${randomKey(16)}.${ext}`;
    return new Promise((res, rej) => {
      const x = new XMLHttpRequest();
      x.open("POST", `${API}/storage/v1/object/${BUCKET}/${path}`);
      const h = headers({ "Content-Type": blob.type || "application/octet-stream", "x-upsert": "false" });
      for (const k in h) x.setRequestHeader(k, h[k]);
      if (onProgress) x.upload.onprogress = e => { if (e.lengthComputable) onProgress(e.loaded / e.total); };
      x.onload = () => x.status >= 200 && x.status < 300 ? res(`${API}/storage/v1/object/public/${BUCKET}/${path}`)
        : rej(new Error("Upload failed: " + x.status + " " + String(x.responseText || "").slice(0, 160)));
      x.onerror = () => rej(new Error("Upload failed — check your connection"));
      x.ontimeout = () => rej(new Error("Upload timed out"));
      x.timeout = 120000;
      x.send(blob);
    });
  }

  class Channel {
    constructor(topic, onBroadcast, onStatus) {
      this.topic = "realtime:" + topic; this.onBroadcast = onBroadcast; this.onStatus = onStatus;
      this.ref = 0; this.joined = false; this.attempts = 0; this.ws = null; this.hb = 0; this.lastReply = 0;
      this.skipToken = false; this.joinedWithToken = false; this.joinTimeout = 0;
    }
    async connect() {
      if (this.ws || this.opening || this.closed) return;
      // An expired login token makes the server refuse the join, so refresh it first
      // (it expires while the tab sits in the background).
      this.opening = true;
      try {
        if (this.attempts > 0) await refreshWebConfig(this.attempts >= 2);
        if (!this.skipToken) await auth.refresh();
      } catch { }
      this.opening = false;
      if (this.ws || this.closed) return;
      const ws = new WebSocket(API.replace(/^http/, "ws") + `/realtime/v1/websocket?apikey=${encodeURIComponent(KEY)}&vsn=1.0.0`);
      this.ws = ws;
      ws.onopen = () => {
        if (ws !== this.ws) return;
        this.joinRef = String(++this.ref);
        const join = { config: { broadcast: { self: false, ack: false }, presence: { key: "" }, postgres_changes: [], private: false } };
        const t = this.skipToken ? null : (auth.token() || (KEY.startsWith("eyJ") ? KEY : null));
        this.joinedWithToken = !!t;
        if (t) join.access_token = t;
        this.raw(this.topic, "phx_join", join, this.joinRef, this.joinRef);
        this.lastReply = Date.now();
        clearTimeout(this.joinTimeout);
        this.joinTimeout = setTimeout(() => { if (ws === this.ws && !this.joined) this.restart(); }, 10000);
        clearInterval(this.hb);
        // A beat that got no answer by the next one means the socket is dead (it can look open for minutes).
        // Compared with the time of the beat itself, so slowed-down timers in a hidden tab don't matter.
        let beatAt = 0;
        this.hb = setInterval(() => {
          if (beatAt && this.lastReply < beatAt && Date.now() - beatAt > 8000) { this.restart(); return; }
          beatAt = Date.now();
          this.raw("phoenix", "heartbeat", {}, null);
        }, 10000);
      };
      ws.onmessage = ev => {
        if (ws !== this.ws) return;
        let m; try { m = JSON.parse(ev.data); } catch { return; }
        this.lastReply = Date.now();
        if (m.event === "phx_reply" && m.topic === this.topic && m.ref === this.joinRef) {
          clearTimeout(this.joinTimeout);
          if (m.payload && m.payload.status === "ok") { this.joined = true; this.skipToken = false; this.attempts = 0; this.onStatus(true); }
          else { // refused (usually an expired token): get a fresh one and start over (fall back anonymously if unchanged)
            console.warn("realtime join refused", m.payload);
            if (readOnly && this === channel) sync(); // the link may have been turned off
            const oldT = auth.token();
            const usedAuth = this.joinedWithToken;
            auth.refresh(true).finally(() => {
              if (usedAuth && (!auth.token() || auth.token() === oldT)) this.skipToken = true;
              if (ws === this.ws) ws.close();
            });
          }
        } else if (m.event === "broadcast" && m.payload) {
          try { this.onBroadcast(m.payload.event, m.payload.payload || {}); } catch (e) { console.error(e); }
        } else if ((m.event === "phx_error" || m.event === "phx_close") && m.topic === this.topic) ws.close();
      };
      ws.onclose = () => { if (ws === this.ws) this.dropped(); };
      ws.onerror = () => { if (ws === this.ws) { try { ws.close(); } catch { } } };
    }
    /** Back in the foreground / network back: a socket that looks open may be dead — check now. */
    check() {
      if (this.closed) return;
      const ws = this.ws;
      if (!ws) { clearTimeout(this.retry); this.attempts = 0; this.connect(); return; }
      if (ws.readyState > 1 || (this.joined && Date.now() - this.lastReply > 30000)) { this.restart(); return; }
      if (!this.joined && ws.readyState === 1 && Date.now() - this.lastReply > 8000) { this.restart(); return; }
      // Ping; no answer in 5 s = dead socket.
      const before = this.lastReply;
      this.raw("phoenix", "heartbeat", {}, null);
      clearTimeout(this.probe);
      this.probe = setTimeout(() => { if (this.ws === ws && this.lastReply === before) this.restart(); }, 5000);
    }
    restart() {
      const ws = this.ws; this.ws = null;
      if (ws) { ws.onclose = null; try { ws.close(); } catch { } }
      const was = this.joined; this.joined = false; clearTimeout(this.joinTimeout); clearInterval(this.hb);
      if (was) this.onStatus(false);
      clearTimeout(this.retry); this.attempts = 0; this.connect();
    }
    dropped() {
      const was = this.joined;
      this.ws = null; this.joined = false; clearTimeout(this.joinTimeout); clearInterval(this.hb);
      if (was) this.onStatus(false);
      this.attempts++;
      clearTimeout(this.retry);
      this.retry = setTimeout(() => this.connect(), Math.min(8000, 300 * 2 ** Math.min(this.attempts - 1, 5)));
    }
    raw(topic, event, payload, joinRef, ref) {
      if (!this.ws || this.ws.readyState !== 1) return false;
      const m = { topic, event, payload, ref: ref || String(++this.ref) };
      if (joinRef) m.join_ref = joinRef;
      try { this.ws.send(JSON.stringify(m)); return true; } catch { return false; }
    }
    /** Too much still waiting to go out: live updates should wait and be sent together. */
    get busy() { return !!this.ws && this.ws.bufferedAmount > LIVE_BACKLOG; }
    send(event, payload) { return this.joined && this.raw(this.topic, "broadcast", { type: "broadcast", event, payload }, this.joinRef); }
    updateToken(t) { this.skipToken = false; if (this.joined) this.raw(this.topic, "access_token", { access_token: t }, this.joinRef); }
  }

  // ------------------------------------------------------------------ Realtime User WebSocket Channel
  let userChannel = null;
  const userOutbox = [];
  function initUserChannel() {
    if (!auth.user || userChannel) return;
    userChannel = new Channel("user-" + auth.user.id, (event, p) => {
      if (event === "board_added" || event === "board_sync") {
        if (p && p.code) {
          if (event === "board_sync" && code === p.code && isEditing() && (!channel || !channel.joined)) {
            sync();
          }
          const idx = boardsCache.findIndex(b => b.code === p.code);
          if (idx < 0) {
            boardsCache.unshift({
              code: p.code,
              title: p.title || "Shared notebook",
              pages: p.pages || 1,
              updated: p.updated || Date.now(),
              people: []
            });
            renderBoards();
            toast(`Live notebook synced: “${p.title || p.code}”`, 2500);
          } else {
            boardsCache[idx].updated = p.updated || Date.now();
            if (p.title) boardsCache[idx].title = p.title;
            renderBoards();
          }
        }
      } else if (event === "board_renamed") {
        if (p && p.code && p.title) {
          const b = boardsCache.find(x => x.code === p.code);
          if (b) {
            b.title = p.title;
            renderBoards();
          }
        }
      }
    }, ok => {
      if (ok && userChannel && userChannel.joined) {
        while (userOutbox.length) {
          const m = userOutbox.shift();
          userChannel.send(m.event, m.payload);
        }
      }
    });
    userChannel.connect();
  }

  function broadcastUserLive(event, payload) {
    initUserChannel();
    if (userChannel && userChannel.joined) {
      userChannel.send(event, payload);
    } else {
      userOutbox.push({ event, payload });
    }
  }

  // ------------------------------------------------------------------ identity

  const me = { id: store.get("nt.id", null) || randomKey(10), name: "", avatar: "" };
  store.set("nt.id", me.id);
  me.color = hashColor(me.id);
  function refreshMe() {
    const u = auth.user;
    me.name = u ? u.name : store.get("nt.name", "Guest");
    me.avatar = u ? u.avatar : "";
    const ma = $("menu-account");
    if (ma) {
      const lbl = ma.querySelector(".menu-account-label");
      if (lbl) lbl.textContent = u ? `Sign out (${u.name})` : "Sign in with Google";
    }
  }

  // ================================================================== HOME

  async function showHome(err) {
    document.body.classList.remove("editing");
    $("home").classList.remove("hidden"); $("editor").classList.add("hidden");
    const user = auth.user, guest = store.get("nt.guest", true);
    renderAccount(user, guest);
    $("signin").classList.add("hidden"); $("library").classList.remove("hidden");
    const h = new Date().getHours(), first = (me.name || "").split(" ")[0];
    $("greet").textContent = `${h < 5 ? "Working late" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening"}${first && first !== "Guest" ? ", " + first : ""}`;
    $("join-error").textContent = err || "";
    renderQuickStarts();
    await loadLibrary();
  }

  function renderAccount(user, guest) {
    const acc = $("account");
    if (!user && !guest) { acc.innerHTML = ""; return; }
    const face = user && user.avatar ? `<img src="${esc(user.avatar)}" alt="" referrerpolicy="no-referrer">`
      : `<span class="ini" style="background:${css(me.color)}">${esc((me.name || "?").charAt(0).toUpperCase())}</span>`;
    acc.innerHTML = `<button class="acct-btn" id="acct-btn">${face}<span class="name">${esc(user ? user.name : me.name + " (guest)")}</span>
      <svg class="i" viewBox="0 0 24 24" style="width:16px;height:16px;color:var(--muted)"><path d="M6 9l6 6 6-6"/></svg></button>
      <div id="acct-menu" class="popover acct-menu hidden">
        <div class="who"><b>${esc(user ? user.name : me.name)}</b><small>${esc(user ? user.email || "" : "Notebooks are remembered in this browser only")}</small></div>
        ${user ? `<button id="signout"><svg class="i" viewBox="0 0 24 24"><path d="M15 3h4a2 2 0 012 2v14a2 2 0 01-2 2h-4M10 17l-5-5 5-5M5 12h12"/></svg>Sign out</button>`
          : `<button id="signout"><svg class="i" viewBox="0 0 24 24"><circle cx="12" cy="8" r="4"/><path d="M4 21a8 8 0 0116 0"/></svg>Sign in with Google</button>`}
      </div>`;
    $("acct-btn").onclick = e => { e.stopPropagation(); $("acct-menu").classList.toggle("hidden"); };
    $("signout").onclick = () => user ? auth.signOut() : auth.signIn();
  }
  document.addEventListener("click", e => { const m = $("acct-menu"); if (m && !e.target.closest("#account")) m.classList.add("hidden"); });

  // refined 4x2 quick-start template previews
  const ART = {
    blank: `<svg viewBox="0 0 220 92">
      <rect x="77" y="10" width="66" height="72" rx="6" fill="rgba(0,0,0,0.14)"/>
      <rect x="75" y="8" width="66" height="72" rx="6" fill="#ffffff" stroke="#d5dbe4" stroke-width="1.2"/>
      <line x1="89" y1="8" x2="89" y2="80" stroke="#fca5a5" stroke-width="1.2"/>
      <line x1="75" y1="22" x2="141" y2="22" stroke="#bfdbfe" stroke-width="1.2"/>
      ${[32, 42, 52, 62, 72].map(y => `<line x1="80" x2="134" y1="${y}" y2="${y}" stroke="#dbeafe" stroke-width="1.3" stroke-linecap="round"/>`).join("")}
    </svg>`,
    scan: `<svg viewBox="0 0 220 92">
      <rect x="70" y="11" width="80" height="70" rx="8" fill="#0f172a" fill-opacity="0.26"/>
      <path d="M84 21l44-4 7 50-46 5z" fill="#ffffff" stroke="#e2e8f0" stroke-width="1"/>
      <g stroke="#cbd5e1" stroke-width="2.2" stroke-linecap="round">
        <path d="M92 32l30-3M93 41l32-3M94 50l24-2M95 59l28-3"/>
      </g>
      <g stroke="#3b82f6" stroke-width="2.8" fill="none" stroke-linecap="round" stroke-linejoin="round">
        <path d="M68 24V13h11M141 13h11v11M152 68v11h-11M79 79H68V68"/>
      </g>
    </svg>`,
    canvas: `<svg viewBox="0 0 220 92">
      ${Array.from({ length: 65 }, (_, i) => `<circle cx="${16 + (i % 13) * 15.5}" cy="${12 + Math.floor(i / 13) * 16.5}" r="1.35" fill="#94a3b8" fill-opacity="0.55"/>`).join("")}
      <path d="M40 60 C68 20, 96 68, 126 36 S162 56, 182 28" stroke="#3b82f6" stroke-opacity="0.24" stroke-width="8" fill="none" stroke-linecap="round"/>
      <path d="M40 60 C68 20, 96 68, 126 36 S162 56, 182 28" stroke="#3b82f6" stroke-width="3.2" fill="none" stroke-linecap="round"/>
      <circle cx="182" cy="28" r="4" fill="#60a5fa" stroke="#ffffff" stroke-width="1.5"/>
    </svg>`,
    kanban: `<svg viewBox="0 0 220 92">
      ${[34, 88, 142].map((x, i) => `
        <rect x="${x}" y="11" width="44" height="70" rx="6" fill="#ffffff" stroke="#d5dbe4" stroke-width="1.2"/>
        <rect x="${x + 6}" y="17" width="22" height="4.5" rx="2.2" fill="${["#94a3b8", "#3b82f6", "#22c55e"][i]}"/>
        <rect x="${x + 6}" y="27" width="32" height="16" rx="3.5" fill="${["#FEF08A", "#BAE6FD", "#BBF7D0"][i]}"/>
        ${i < 2 ? `<rect x="${x + 6}" y="47" width="32" height="16" rx="3.5" fill="${["#FDE68A", "#93C5FD"][i]}"/>` : `<rect x="${x + 6}" y="47" width="32" height="10" rx="3" fill="#e2e8f0" fill-opacity="0.65"/>`}
      `).join("")}
    </svg>`,
    mindmap: `<svg viewBox="0 0 220 92">
      <g stroke="#94a3b8" stroke-width="1.8" fill="none" stroke-linecap="round">
        <path d="M110 46 Q80 46 58 22"/>
        <path d="M110 46 Q140 46 162 22"/>
        <path d="M110 46 Q80 46 54 70"/>
        <path d="M110 46 Q140 46 166 70"/>
      </g>
      <rect x="86" y="34" width="48" height="24" rx="8" fill="#93C5FD" stroke="#60a5fa" stroke-width="1"/>
      <rect x="38" y="12" width="34" height="18" rx="5" fill="#FEF08A"/>
      <rect x="148" y="12" width="34" height="18" rx="5" fill="#FBCFE8"/>
      <rect x="34" y="60" width="34" height="18" rx="5" fill="#BBF7D0"/>
      <rect x="152" y="60" width="34" height="18" rx="5" fill="#FED7AA"/>
    </svg>`,
    brainstorm: `<svg viewBox="0 0 220 92">
      ${[0, 1, 2, 3, 4, 5, 6, 7].map(i => {
        const x = 44 + (i % 4) * 34, y = 13 + Math.floor(i / 4) * 35;
        const colors = ["#FEF08A", "#FED7AA", "#FBCFE8", "#BBF7D0", "#BAE6FD", "#DDD6FE", "#FECDD3", "#A7F3D0"];
        const ang = ((i % 3) - 1) * 3.5;
        return `<g transform="rotate(${ang} ${x + 13} ${y + 13})">
          <rect x="${x + 1.5}" y="${y + 2}" width="26" height="26" rx="3.5" fill="rgba(0,0,0,0.12)"/>
          <rect x="${x}" y="${y}" width="26" height="26" rx="3.5" fill="${colors[i]}"/>
          <path d="M${x + 19} ${y + 26} l7-7 h-7 z" fill="rgba(0,0,0,0.09)"/>
        </g>`;
      }).join("")}
    </svg>`,
    retro: `<svg viewBox="0 0 220 92">
      ${[34, 88, 142].map((x, i) => `
        <rect x="${x}" y="11" width="44" height="70" rx="6" fill="#ffffff" stroke="#d5dbe4" stroke-width="1.2"/>
        <rect x="${x}" y="11" width="44" height="6" rx="3" fill="${["#22c55e", "#f59e0b", "#3b82f6"][i]}"/>
        <text x="${x + 22}" y="31" font-size="11.5" text-anchor="middle">${["😊", "🤔", "🚀"][i]}</text>
        <rect x="${x + 7}" y="38" width="30" height="15" rx="3" fill="${["#BBF7D0", "#FBCFE8", "#BAE6FD"][i]}"/>
        <rect x="${x + 7}" y="57" width="30" height="14" rx="3" fill="${["#DCFCE7", "#FCE7F3", "#E0F2FE"][i]}"/>
      `).join("")}
    </svg>`,
    flow: `<svg viewBox="0 0 220 92">
      <g stroke="#94a3b8" stroke-width="1.7" fill="none" stroke-linecap="round">
        <line x1="110" y1="24" x2="110" y2="33"/>
        <path d="M90 47 H52 V61"/>
        <path d="M130 47 H168 V61"/>
      </g>
      <rect x="88" y="8" width="44" height="16" rx="8" fill="#BBF7D0"/>
      <polygon points="110,32 132,47 110,62 88,47" fill="#FEF08A" stroke="#eab308" stroke-width="1"/>
      <rect x="34" y="61" width="36" height="18" rx="4" fill="#BAE6FD"/>
      <rect x="150" y="61" width="36" height="18" rx="4" fill="#FBCFE8"/>
    </svg>`,
  };
  const QUICK = [
    { art: "blank", name: "Blank notebook", sub: "Lined A4 pages", make: { tpl: "LINED", w: 1240, h: 1754, inf: false } },
    { art: "scan", name: "Scan document", sub: "Camera or photo scan", scan: true },
    { art: "canvas", name: "Infinite canvas", sub: "Grows as you go", make: { tpl: "DOTS", w: 1240, h: 1754, inf: true } },
    { art: "kanban", name: "Kanban board", sub: "To do · Doing · Done", make: { tpl: "DOTS", w: 1240, h: 1754, inf: true }, tplb: "Kanban board" },
    { art: "mindmap", name: "Mind map", sub: "Ideas around a topic", make: { tpl: "DOTS", w: 1240, h: 1754, inf: true }, tplb: "Mind map" },
    { art: "brainstorm", name: "Brainstorm", sub: "Sticky notes grid", make: { tpl: "DOTS", w: 1240, h: 1754, inf: true }, tplb: "Brainstorm" },
    { art: "retro", name: "Retrospective", sub: "Team look-back", make: { tpl: "DOTS", w: 1240, h: 1754, inf: true }, tplb: "Retrospective" },
    { art: "flow", name: "Flowchart", sub: "Steps and decisions", make: { tpl: "DOTS", w: 1240, h: 1754, inf: true }, tplb: "Flowchart" },
  ];
  function renderQuickStarts() {
    const box = $("quick"); box.innerHTML = "";
    for (const q of QUICK) {
      const b = document.createElement("button"); b.className = "qs";
      b.innerHTML = `<div class="art">${ART[q.art]}</div><div class="lbl">${esc(q.name)}<small>${esc(q.sub)}</small></div>`;
      b.onclick = async () => {
        if (q.scan) { scanToNewBoard(); return; }
        b.disabled = true;
        try {
          const c = await createBoard(q.tplb || "", q.make);
          if (q.tplb) store.set("nt.pendingTpl", q.tplb);
          openBoard(c);
        } catch (e) { toast(e.message); b.disabled = false; }
      };
      box.appendChild(b);
    }
  }
  /** Home → Scan: photos become a new notebook whose pages are the cleaned scans. */
  function scanToNewBoard() {
    const inp = $("file-scan");
    inp.onchange = async e => {
      const files = [...e.target.files]; e.target.value = ""; if (!files.length) return;
      const res = await scanEditor(files); if (!res) return;
      const tk = task("Creating notebook from scan…");
      try {
        const c = randomKey(12);
        const scanTitle = "Scan · " + new Date().toLocaleDateString(undefined, { month: "short", day: "numeric" });
        let isServer = false;
        if (API && KEY && auth.user) {
          try {
            await rpc("nt_create_board", { p_code: c, p_title: scanTitle });
            isServer = true;
          } catch (err) { console.warn("Server scan create skipped:", err); }
        }
        const rows = [];
        for (let i = 0; i < res.length; i++) {
          const url = await saveMediaBlob(res[i].blob, "jpg", p => tk.set(`Preparing page ${i + 1} of ${res.length}`, (i + p) / res.length), c);
          rows.push({ key: randomKey(10), pos: i, w: 1240, h: Math.round(1240 * res[i].h / res[i].w), tpl: "BLANK", paper: PAPERS[0], inf: false, bg: url });
        }
        if (isServer && rows.every(r => !String(r.bg).startsWith("idb://"))) {
          await rpc("nt_pages", { p_code: c, p_put: rows, p_del: [] });
          broadcastUserLive("board_added", { code: c, title: scanTitle, pages: res.length });
        }
        await boardCopies.set(c, { code: c, title: scanTitle, pages: rows, items: [], updated: Date.now(), opened: Date.now(), isLocal: !isServer });
        const recent = store.get("nt.recent", []) || [];
        store.set("nt.recent", [{ code: c, title: scanTitle, pages: rows.length, updated: Date.now(), opened: Date.now(), isLocal: !isServer }, ...recent.filter(b => b.code !== c)]);
        tk.done("Opening…"); openBoard(c);
      } catch (err) { tk.fail("Scan failed: " + err.message); }
    };
    inp.click();
  }
  /** Home → Open PDF: imports every page into a new notebook ready to read and annotate. */
  async function openPdfFromHome(file) {
    if (!file) return;
    const tk = task("Opening PDF…", { cancel: () => { } });
    try {
      await loadPdfJs();
      const pdf = await window.pdfjsLib.getDocument({ data: await file.arrayBuffer() }).promise;
      if (tk.cancelled) return;
      const c = randomKey(12);
      const pdfTitle = (file.name.replace(/\.pdf$/i, "").trim() || "PDF Notes").slice(0, 64);
      let isServer = false;
      if (API && KEY && auth.user) {
        try {
          await rpc("nt_create_board", { p_code: c, p_title: pdfTitle });
          isServer = true;
        } catch (err) { console.warn("Server PDF create skipped, using local storage:", err); }
      }
      const rows = [];
      for (let i = 1; i <= pdf.numPages; i++) {
        if (tk.cancelled) break;
        tk.set(`Preparing PDF — page ${i} of ${pdf.numPages}`, (i - 1) / pdf.numPages, "High-res annotation pages");
        const { blob, vp1 } = await renderPdfPageBlob(pdf, i);
        const url = await saveMediaBlob(blob, "jpg", p => tk.set(null, (i - 1 + p) / pdf.numPages), c);
        rows.push({ key: randomKey(10), pos: i - 1, w: 1240, h: Math.round(1240 * vp1.height / vp1.width), tpl: "BLANK", paper: PAPERS[0], inf: false, bg: url });
      }
      if (tk.cancelled || !rows.length) return;
      if (isServer && rows.every(r => !String(r.bg).startsWith("idb://"))) {
        await rpc("nt_pages", { p_code: c, p_put: rows, p_del: [] });
        broadcastUserLive("board_added", { code: c, title: pdfTitle, pages: rows.length });
      }
      await boardCopies.set(c, { code: c, title: pdfTitle, pages: rows, items: [], updated: Date.now(), opened: Date.now(), isLocal: !isServer });
      const recent = store.get("nt.recent", []) || [];
      store.set("nt.recent", [{ code: c, title: pdfTitle, pages: rows.length, updated: Date.now(), opened: Date.now(), isLocal: !isServer }, ...recent.filter(b => b.code !== c)]);
      tk.done(`Ready — ${rows.length} page${rows.length > 1 ? "s" : ""}`, 800);
      openBoard(c);
    } catch (err) { tk.fail("Could not open PDF: " + err.message); }
  }
  /** Creates a notebook with one page; returns its code. Supports offline / local storage. */
  async function createBoard(title, { tpl, paper = PAPERS[0], w, h, inf }) {
    const c = randomKey(12);
    const finalTitle = title || "Notes · " + new Date().toLocaleDateString(undefined, { month: "short", day: "numeric" });
    let isServer = false;
    if (API && KEY && auth.user) {
      try {
        await rpc("nt_create_board", { p_code: c, p_title: finalTitle });
        await rpc("nt_pages", { p_code: c, p_put: [{ key: randomKey(10), pos: 0, w, h, tpl, paper, inf }], p_del: [] });
        broadcastUserLive("board_added", { code: c, title: finalTitle, pages: 1 });
        isServer = true;
      } catch (e) {
        console.warn("Server create failed, falling back to local:", e);
      }
    }
    const initPage = { key: randomKey(10), pos: 0, w: w || 2400, h: h || 1600, tpl: tpl || "BLANK", paper, inf: !!inf };
    const boardState = { code: c, title: finalTitle, pages: [initPage], items: [], updated: Date.now(), opened: Date.now(), isLocal: !isServer };
    await boardCopies.set(c, boardState);
    const recent = store.get("nt.recent", []) || [];
    store.set("nt.recent", [{ code: c, title: finalTitle, pages: 1, updated: Date.now(), opened: Date.now(), isLocal: !isServer }, ...recent.filter(b => b.code !== c)]);
    return c;
  }

  let boardsCache = [], nbSort = store.get("nt.sort", "recent"), nbFilter = "all", nbView = store.get("nt.view", "grid");
  async function loadLibrary() {
    initUserChannel();
    const list = $("nb-list");
    list.innerHTML = `<div class="skeleton"></div><div class="skeleton"></div><div class="skeleton"></div>`;
    try {
      const recent = store.get("nt.recent", []) || [];
      boardsCache = recent;
      if (auth.user) {
        // Notebooks opened with a view-only link are remembered in this browser only.
        const at = b => Math.max(new Date(b.updated || 0), new Date(b.opened || 0));
        boardsCache = (await rpc("nt_my_boards") || []).concat(recent.filter(b => b.view)).sort((a, b) => at(b) - at(a));
      }
    } catch (e) { list.innerHTML = `<p class="error">${esc(e.message)}</p>`; return; }
    renderBoards();
  }
  /** "Today", "This week"… for the recent-first list. */
  function whenGroup(ts) {
    const d = new Date(ts), now = new Date(), day = 86400000;
    const start = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
    if (d >= start) return "Today";
    if (d >= start - day) return "Yesterday";
    if (d >= start - 6 * day) return "This week";
    if (d >= start - 30 * day) return "This month";
    return "Earlier";
  }
  function renderBoards() {
    const list = $("nb-list"), q = ($("nb-search").value || "").trim().toLowerCase();
    let boards = boardsCache.filter(b => !q || (b.title || "").toLowerCase().includes(q));
    if (nbFilter === "shared") boards = boards.filter(b => (b.people || []).length);
    if (nbFilter === "solo") boards = boards.filter(b => !(b.people || []).length);
    if (nbSort === "name") boards = boards.slice().sort((a, b) => (a.title || "").localeCompare(b.title || ""));
    document.querySelectorAll("#nb-sort button").forEach(x => x.classList.toggle("on", x.dataset.sort === nbSort));
    document.querySelectorAll("#nb-view button").forEach(x => x.classList.toggle("on", x.dataset.view === nbView));
    document.querySelectorAll("#nb-filter button").forEach(x => x.classList.toggle("on", x.dataset.f === nbFilter));
    $("nb-filter").classList.toggle("hidden", !auth.user || !boardsCache.length);
    list.classList.toggle("list", nbView === "list");
    list.innerHTML = "";
    $("nb-empty").classList.toggle("hidden", boardsCache.length > 0);
    if (!boards.length && boardsCache.length) list.innerHTML = `<p class="muted">${q ? `No notebooks match “${esc(q)}”.` : "Nothing here yet."}</p>`;
    let group = null;
    for (const b of boards) {
      if (nbSort === "recent") {
        const g = whenGroup(b.updated || b.opened || Date.now());
        if (g !== group) { group = g; const h = document.createElement("div"); h.className = "group-title"; h.textContent = g; list.appendChild(h); }
      }
      const el = document.createElement("div"); el.className = "nb"; el.tabIndex = 0;
      const c1 = hashColor(b.code || b.title || "nb"), c2 = hashColor((b.code || b.title || "nb") + "x");
      const people = b.people || [];
      const faces = people.slice(0, 4).map(p => p.avatar
        ? `<img src="${esc(p.avatar)}" alt="" title="${esc(p.name || "")}" referrerpolicy="no-referrer">`
        : `<span style="background:${css(hashColor(p.name || "?"))}" title="${esc(p.name || "")}">${esc((p.name || "?").charAt(0).toUpperCase())}</span>`).join("");
      el.innerHTML = `<div class="cover" style="background:linear-gradient(135deg, ${css(c1)}, ${css(c2)})"><div class="glyph">${esc((b.title || "U").trim().charAt(0).toUpperCase())}</div></div>
        <button class="more" title="Options" aria-label="Options"><svg class="i" viewBox="0 0 24 24"><circle cx="5" cy="12" r="1.3"/><circle cx="12" cy="12" r="1.3"/><circle cx="19" cy="12" r="1.3"/></svg></button>
        <div class="body"><div class="t">${esc(b.title || "Untitled")}</div>
          <div class="meta">${b.pages != null ? b.pages + (b.pages === 1 ? " page · " : " pages · ") : ""}edited ${esc(ago(b.updated || b.opened || Date.now()))}</div>
          <div class="foot">${b.view ? `<span class="shared">View only</span>` : ""}<div class="faces">${faces}</div>${people.length ? `<span class="shared"><svg class="i" viewBox="0 0 24 24" style="width:14px;height:14px"><circle cx="9" cy="8" r="3.5"/><path d="M2 20a7 7 0 0114 0M16 11a3 3 0 100-6M22 20a6 6 0 00-5-5.9"/></svg>Shared with ${people.length}</span>` : ""}</div></div>`;
      el.onclick = e => { if (e.target.closest(".more")) return; openBoard(b.code); };
      el.onkeydown = e => { if (e.key === "Enter") openBoard(b.code); };
      el.oncontextmenu = e => { e.preventDefault(); boardMenu(b); };
      el.querySelector(".more").onclick = e => { e.stopPropagation(); boardMenu(b); };
      list.appendChild(el);
    }
  }
  document.querySelectorAll("#nb-view button").forEach(x => x.onclick = () => { nbView = x.dataset.view; store.set("nt.view", nbView); renderBoards(); });
  document.querySelectorAll("#nb-filter button").forEach(x => x.onclick = () => { nbFilter = x.dataset.f; renderBoards(); });
  $("nb-search").addEventListener("input", renderBoards);
  document.querySelectorAll("#nb-sort button").forEach(x => x.onclick = () => { nbSort = x.dataset.sort; store.set("nt.sort", nbSort); renderBoards(); });
  $("join-btn").onclick = () => {
    const close = modal(`<h3>Join a notebook</h3><p>Paste the invite link or type the code your friend sent you.</p>
      <input id="join-code" placeholder="Code or link" autocomplete="off" spellcheck="false"><p id="join-err" class="error"></p>
      <div class="row end"><button class="link" data-a="close">Cancel</button><button class="primary" data-a="join">Join</button></div>`, a => {
      if (a === "close") close();
      if (a === "join") go();
    });
    const go = () => { const c = parseCode($("join-code").value); if (!c) { $("join-err").textContent = "That doesn't look like a notebook code or link."; return; } close(); openBoard(c); };
    const inp = $("join-code"); inp.focus(); inp.onkeydown = e => { if (e.key === "Enter") go(); };
  };

  function boardMenu(b) {
    modal(`<h3>${esc(b.title || "Untitled")}</h3>
      <div class="results" style="margin:0">
        <button data-a="open"><b>Open</b><small>${b.view ? "View only" : "Continue writing"}</small></button>
        ${b.view ? `<button data-a="copy"><b>Copy view-only link</b><small>Anyone with the link can look, not edit</small></button>`
          : `<button data-a="copy"><b>Copy invite link</b><small>Anyone with the link can join and edit</small></button>
        <button data-a="rename"><b>Rename</b></button>`}
        <button data-a="leave"><b style="color:var(--danger)">Remove from my list</b><small>The notebook stays for everyone else</small></button>
      </div>
      <div class="row end"><button class="link" data-a="close">Close</button></div>`, async (a, close) => {
      if (a === "open") { close(); openBoard(b.code); }
      if (a === "copy") { await copyText(linkFor(b.code)); toast("Link copied"); close(); }
      if (a === "rename") {
        close();
        const t = await prompt2("Rename notebook", b.title);
        if (t && t !== b.title) {
          if (auth.user && !b.isLocal && API && KEY) {
            try { await rpc("nt_rename_board", { p_code: b.code, p_title: t }); } catch {}
          }
          b.title = t;
          await boardCopies.rename(b.code, t);
          const recent = store.get("nt.recent", []) || [];
          const idx = recent.findIndex(r => r.code === b.code);
          if (idx >= 0) { recent[idx].title = t; store.set("nt.recent", recent); }
          broadcastUserLive("board_renamed", { code: b.code, title: t });
          loadLibrary();
        }
      }
      if (a === "leave") {
        close();
        if (auth.user && !b.isLocal && !b.view && API && KEY) {
          try { await rpc("nt_leave_board", { p_code: b.code }); } catch {}
        }
        await boardCopies.del(b.code);
        store.set("nt.recent", (store.get("nt.recent", []) || []).filter(r => r.code !== b.code));
        broadcastUserLive("board_removed", { code: b.code });
        loadLibrary();
      }
      if (a === "close") close();
    });
  }

  function newNotebookDialog() {
    let tpl = "LINED", paper = PAPERS[0], size = 0;
    const html = () => `<h3>New notebook</h3>
      <label>Title</label><input id="nn-title" placeholder="e.g. Physics revision" maxlength="120">
      <label>Paper</label><div class="row">${TEMPLATES.map(([k, l]) => `<button class="choice ${k === tpl ? "on" : ""}" data-tpl="${k}">${l}</button>`).join("")}</div>
      <label>Colour</label><div class="row">${PAPERS.map(c => `<button class="paper ${c === paper ? "on" : ""}" data-paper="${c}" style="background:${css(c)}"></button>`).join("")}</div>
      <label>Page size</label><div class="row">${SIZES.map((s, i) => `<button class="choice ${i === size ? "on" : ""}" data-size="${i}">${s[0]}</button>`).join("")}</div>
      <div class="row end"><button class="link" data-a="close">Cancel</button><button class="primary" data-a="create">Create</button></div>`;
    modal(html(), async (a, close, card, target) => {
      if (a === "close") return close();
      const keepTitle = $("nn-title").value;
      if (target.dataset.tpl) tpl = target.dataset.tpl;
      if (target.dataset.paper) paper = Number(target.dataset.paper);
      if (target.dataset.size) size = Number(target.dataset.size);
      if (a === "create") {
        target.disabled = true;
        try {
          const s = SIZES[size];
          const c = await createBoard(keepTitle.trim(), { tpl, paper, w: s[1], h: s[2], inf: s[3] });
          close(); openBoard(c);
        } catch (e) { toast(e.message); target.disabled = false; }
        return;
      }
      if (target.dataset.tpl || target.dataset.paper || target.dataset.size) { card.innerHTML = html(); $("nn-title").value = keepTitle; }
    });
    setTimeout(() => $("nn-title").focus(), 30);
  }

  function parseCode(s) {
    const t = String(s || "").trim().split("#").pop().split("/").pop().split("=").pop().toLowerCase();
    return /^(v-)?[a-z0-9]{10,32}$/.test(t) ? t : null;
  }
  /** View-only links use a code of their own; the server refuses changes made with it. */
  const isViewCode = c => c.startsWith("v-");
  const linkFor = c => location.origin + location.pathname + "#" + c;
  function openBoard(c) { location.hash = c; location.reload(); }

  async function copyText(t) {
    try { await navigator.clipboard.writeText(t); }
    catch { const ta = document.createElement("textarea"); ta.value = t; document.body.appendChild(ta); ta.select(); document.execCommand("copy"); ta.remove(); }
  }

  // ------------------------------------------------------------------ modal helpers

  function modal(html, onAction) {
    const m = $("modal"), card = $("modal-card");
    card.className = "card"; card.innerHTML = html; m.classList.remove("hidden");
    const onKey = e => { if (e.key === "Escape") { e.stopPropagation(); close(); } };
    const close = () => { m.classList.add("hidden"); card.innerHTML = ""; m.onclick = null; document.removeEventListener("keydown", onKey, true); };
    document.addEventListener("keydown", onKey, true);
    m.onclick = e => {
      if (e.target === m) return close();
      const t = e.target.closest("button"); if (!t) return;
      onAction(t.dataset.a, close, card, t);
    };
    return close;
  }
  function prompt2(title, value, label) {
    return new Promise(res => {
      const close = modal(`<h3>${esc(title)}</h3>${label ? `<p>${esc(label)}</p>` : ""}<input id="p2" value="${esc(value || "")}">
        <div class="row end"><button class="link" data-a="no">Cancel</button><button class="primary" data-a="ok">OK</button></div>`,
        (a, c) => { if (a === "ok") { const v = $("p2").value.trim(); c(); res(v); } if (a === "no") { c(); res(null); } });
      const inp = $("p2"); inp.focus(); inp.select();
      inp.onkeydown = e => { if (e.key === "Enter") { const v = inp.value.trim(); close(); res(v); } if (e.key === "Escape") { close(); res(null); } };
    });
  }

  // ================================================================== EDITOR STATE

  let code = null, title = "", channel = null, since = null;
  let readOnly = false; // opened through a view-only link, or showing an older version
  function setReadOnly(on) { readOnly = on; document.body.classList.toggle("viewing", on); }
  let canvasBg = store.get("nt.canvasBg", "");
  let pages = [];                 // [{key,pos,w,h,tpl,paper,inf,bg}] in order
  const items = new Map();        // pageKey -> Map(id -> item)
  let outbox = new Map();         // id -> {page, del}
  const waiting = new Map();
  const undoStack = [], redoStack = [];

  function pageItems(key) { let m = items.get(key); if (!m) items.set(key, m = new Map()); return m; }
  const pageByKey = key => pages.find(p => p.key === key);
  function makeItem(id, page, data) { const it = { id: String(id), n: Number(id), page, data }; measure(it); return it; }

  // ------------------------------------------------------------------ images

  const images = new Map(); // url -> {img, ok, waiting:Set(pageKey)}
  function image(url, pageKey) {
    let e = images.get(url);
    if (!e) {
      e = { img: new Image(), ok: false, failed: false, waiting: new Set() };
      e.img.crossOrigin = "anonymous";
      e.img.onload = () => { e.ok = true; clearSelCache(); e.waiting.forEach(k => invalidate(k, -1e9, 1e9)); e.waiting.clear(); render(); };
      e.img.onerror = () => { e.failed = true; clearSelCache(); e.waiting.forEach(k => invalidate(k, -1e9, 1e9)); e.waiting.clear(); render(); };
      images.set(url, e);
      if (String(url).startsWith("idb://")) {
        resolveMediaUrl(url).then(objUrl => { e.img.src = objUrl; }).catch(() => {
          e.failed = true;
          e.waiting.forEach(k => invalidate(k, -1e9, 1e9));
          e.waiting.clear();
          render();
        });
      } else {
        e.img.src = rewriteMediaUrl(url);
      }
    }
    if (!e.ok && pageKey) e.waiting.add(pageKey);
    return e.ok ? e.img : null;
  }
  async function imagesReady(urls) {
    await Promise.all([...new Set(urls)].map(u => new Promise(res => {
      const e = images.get(u) || (image(u), images.get(u));
      if (e.ok || e.failed) return res();
      e.img.addEventListener("load", res, { once: true }); e.img.addEventListener("error", res, { once: true });
      setTimeout(res, 15000);
    })));
  }
  /** Downscales a picked/pasted image to ≤ maxDim and returns {blob, w, h}. */
  async function prepareImage(file, maxDim = 2000) {
    const bmp = await createImageBitmap(file);
    const s = Math.min(1, maxDim / Math.max(bmp.width, bmp.height));
    const c = document.createElement("canvas"); c.width = Math.round(bmp.width * s); c.height = Math.round(bmp.height * s);
    c.getContext("2d").drawImage(bmp, 0, 0, c.width, c.height);
    const png = file.type === "image/png" && c.width * c.height < 1.5e6;
    const blob = await new Promise(r => c.toBlob(r, png ? "image/png" : "image/jpeg", 0.88));
    return { blob, w: c.width, h: c.height, ext: png ? "png" : "jpg" };
  }

  // ------------------------------------------------------------------ geometry & drawing of items

  function inkWidth(d, pressure) {
    return (d.k === K.FOUNTAIN || d.k === K.PENCIL) ? d.s * (0.3 + 0.7 * clamp(pressure, 0, 1)) : d.s;
  }
  // f: 1 = Excalifont (Excalidraw's hand-drawn font), 0/absent = clean sans-serif.
  const HAND = `"Excalifont", "Segoe Print", "Comic Sans MS", cursive`, SANS = `system-ui, -apple-system, Roboto, sans-serif`;
  const FONT = (d) => d.f === 1 ? `${d.s}px ${HAND}` : `${d.b ? "bold " : ""}${d.s}px ${SANS}`;
  let fontsReady = false;
  /** Text measured before the hand font arrived wraps wrong: re-measure and repaint once it's there. */
  function loadFonts() {
    if (!document.fonts || !document.fonts.load) { fontsReady = true; return; }
    document.fonts.load(`24px "Excalifont"`).then(() => {
      fontsReady = true;
      for (const m of items.values()) for (const it of m.values()) if (it.data.f === 1) measure(it);
      caches.forEach(pc => pc.tiles.forEach(t => t.valid = false));
      bgGen++;
      render();
    }).catch(() => { fontsReady = true; });
  }
  const measureCtx = document.createElement("canvas").getContext("2d");
  function wrapText(d) {
    measureCtx.font = FONT(d);
    const out = [];
    for (const para of String(d.v).split("\n")) {
      let line = "";
      for (const w of para.split(/(\s+)/)) {
        const test = line + w;
        if (line && measureCtx.measureText(test).width > d.w) { out.push(line.trimEnd()); line = w.trimStart(); } else line = test;
      }
      out.push(line);
    }
    return out;
  }
  function measure(it) {
    const d = it.data;
    it.path = null;
    if (d.t === "ink") {
      if (d.sh && d.a && d.b) {
        const x0 = Math.min(d.a.x, d.b.x), y0 = Math.min(d.a.y, d.b.y);
        const x1 = Math.max(d.a.x, d.b.x), y1 = Math.max(d.a.y, d.b.y);
        const r = (d.s || 4) / 2 + 2;
        it.b = { x0: x0 - r, y0: y0 - r, x1: x1 + r, y1: y1 + r };
      } else {
        const p = Array.isArray(d.p) ? d.p : []; let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
        for (let i = 0; i + 1 < p.length; i += 4) {
          const x = p[i], y = p[i + 1];
          if (!Number.isFinite(x) || !Number.isFinite(y)) continue;
          x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x); y1 = Math.max(y1, y);
        }
        const r = (Number.isFinite(d.s) && d.s > 0 ? d.s : 4) / 2 + 1;
        it.b = x0 <= x1 ? { x0: x0 - r, y0: y0 - r, x1: x1 + r, y1: y1 + r } : { x0: 0, y0: 0, x1: 0, y1: 0 };
      }
    } else if (d.t === "text") {
      it.lines = wrapText(d);
      it.b = { x0: d.x, y0: d.y, x1: d.x + d.w, y1: d.y + Math.max(1, it.lines.length) * d.s * 1.35 };
    } else if (d.t === "img") {
      it.b = { x0: Math.min(d.x0, d.x1), y0: Math.min(d.y0, d.y1), x1: Math.max(d.x0, d.x1), y1: Math.max(d.y0, d.y1) };
    } else if (d.t === "frame") {
      it.b = { x0: d.x, y0: d.y - 44, x1: d.x + d.w, y1: d.y + d.h };
    } else if (d.t === "conn") {
      const e = it.ends = connEnds(it), pad = (d.s || 3) * 5 + 14;
      it.b = { x0: Math.min(e.ax, e.bx) - pad, y0: Math.min(e.ay, e.by) - pad, x1: Math.max(e.ax, e.bx) + pad, y1: Math.max(e.ay, e.by) + pad };
    } else if (d.t === "plink") {
      it.b = { x0: d.x, y0: d.y, x1: d.x + d.w, y1: d.y + d.h };
    } else if (d.t === "cmt") {
      it.b = { x0: d.x, y0: d.y - 44, x1: d.x + 44, y1: d.y };
    } else if (d.t === "emo") {
      const h = (d.s || 64) / 2; it.b = { x0: d.x - h, y0: d.y - h, x1: d.x + h, y1: d.y + h };
    } else if (d.t === "card" || d.t === "timer" || d.t === "vote" || d.t === "votes") {
      it.meta = true; it.b = { x0: -1e7, y0: -1e7, x1: -1e7, y1: -1e7 };
    } else if (d.t === "sticky") {
      it.fit = fitSticky(d);
      it.b = { x0: d.x, y0: d.y, x1: d.x + d.w, y1: d.y + d.h + 6 }; // + shadow
    } else it.b = { x0: 0, y0: 0, x1: 0, y1: 0 };
  }

  /** Largest font (≤ d.s) at which the sticky's text fits its box, and the wrapped lines. */
  function fitSticky(d) {
    const pad = Math.min(d.w, d.h) * 0.09, w = d.w - pad * 2, h = d.h - pad * 2;
    let s = d.s || 20, lines = [];
    for (; s >= 8; s = Math.floor(s * 0.9)) {
      lines = wrapText({ v: d.v || "", w, s, b: false, f: d.f });
      const widest = Math.max(0, ...lines.map(l => (measureCtx.font = FONT({ s, b: false, f: d.f }), measureCtx.measureText(l).width)));
      if (lines.length * s * 1.25 <= h && widest <= w) break;
    }
    return { s, lines, pad };
  }

  function hasPressureVariation(p) {
    const n = Math.floor((p ? p.length : 0) / 4);
    if (n < 4) return false;
    const first = Number.isFinite(p[2]) ? p[2] : 0.5;
    for (let i = 1; i < n; i++) {
      const pr = Number.isFinite(p[i * 4 + 2]) ? p[i * 4 + 2] : 0.5;
      if (Math.abs(pr - first) > 0.08) return true;
    }
    return false;
  }

  /**
   * Smooth, fast stroke generator:
   * - Uniform / special strokes use midpoint quadratic Bezier curves.
   * - Variable-pressure strokes (Fountain / Pencil) emit smooth +1-wound
   *   quadratic outline ribbons split only on sharp turns / tight bends (with
   *   a round corner disc at splits), keeping large notebooks fast and gap-free.
   */
  function inkPath(d) {
    const p = Array.isArray(d.p) ? d.p : [], nRaw = Math.floor(p.length / 4), path = new Path2D();
    const strokeW = Number.isFinite(d.s) && d.s > 0 ? d.s : 4;
    const isSpecial = d.k === K.DASHED || d.k === K.HIGHLIGHTER;
    const hasPressure = (d.k === K.FOUNTAIN || d.k === K.PENCIL) && hasPressureVariation(p);

    if (nRaw < 1) return { path, isStroke: true };
    if (nRaw === 1) {
      if (Number.isFinite(p[0]) && Number.isFinite(p[1])) {
        path.arc(p[0], p[1], Math.max(1.2, strokeW / 2), 0, Math.PI * 2);
      }
      return { path, isStroke: false };
    }

    if (isSpecial || !hasPressure) {
      let started = false;
      const pts = [];
      for (let i = 0; i < nRaw; i++) {
        const x = p[i * 4], y = p[i * 4 + 1];
        if (Number.isFinite(x) && Number.isFinite(y)) pts.push(x, y);
      }
      const m = pts.length / 2;
      if (m < 1) return { path, isStroke: true };
      if (m === 1) {
        path.arc(pts[0], pts[1], Math.max(1.2, strokeW / 2), 0, Math.PI * 2);
        return { path, isStroke: false };
      }
      path.moveTo(pts[0], pts[1]);
      if (m === 2) {
        path.lineTo(pts[2], pts[3]);
      } else {
        for (let i = 1; i < m - 1; i++) {
          const xc = (pts[i * 2] + pts[(i + 1) * 2]) / 2;
          const yc = (pts[i * 2 + 1] + pts[(i + 1) * 2 + 1]) / 2;
          path.quadraticCurveTo(pts[i * 2], pts[i * 2 + 1], xc, yc);
        }
        path.quadraticCurveTo(pts[(m - 2) * 2], pts[(m - 2) * 2 + 1], pts[(m - 1) * 2], pts[(m - 1) * 2 + 1]);
      }
      void started;
      return { path, isStroke: true };
    }

    // Filter non-finite / near-duplicate points and compute smooth radii
    const baseR = strokeW / 2;
    const xs = [], ys = [], rs = [];
    let runningR = baseR * (0.45 + 0.75 * clamp(Number.isFinite(p[2]) ? p[2] : 0.5, 0.15, 1.0));
    for (let i = 0; i < nRaw; i++) {
      const xi = p[i * 4], yi = p[i * 4 + 1];
      if (!Number.isFinite(xi) || !Number.isFinite(yi)) continue;
      const rawPr = clamp(Number.isFinite(p[i * 4 + 2]) ? p[i * 4 + 2] : 0.5, 0.15, 1.0);
      const targetR = baseR * (0.45 + 0.75 * rawPr);
      runningR += (targetR - runningR) * 0.4;
      const ri = Math.max(0.45, runningR);
      const len = xs.length;
      if (len > 0) {
        const dist = Math.hypot(xi - xs[len - 1], yi - ys[len - 1]);
        if (dist < 0.01) { rs[len - 1] = Math.max(rs[len - 1], ri); continue; }
        if (i < nRaw - 1 && dist < Math.max(0.4, baseR * 0.15)) continue;
      }
      xs.push(xi); ys.push(yi); rs.push(ri);
    }

    const n = xs.length;
    if (n < 1) return { path, isStroke: true };
    if (n === 1) {
      path.arc(xs[0], ys[0], Math.max(1.2, rs[0]), 0, Math.PI * 2);
      return { path, isStroke: false };
    }

    // Precompute segment unit tangents & lengths
    const ux = new Float64Array(n - 1), uy = new Float64Array(n - 1), sl = new Float64Array(n - 1);
    for (let i = 0; i < n - 1; i++) {
      const dx = xs[i + 1] - xs[i], dy = ys[i + 1] - ys[i];
      const dist = Math.hypot(dx, dy) || 1;
      ux[i] = dx / dist; uy[i] = dy / dist; sl[i] = dist;
    }

    // Emit one smooth +1-wound (clockwise in screen y-down) contour for vertex range [s, e]
    const emitRun = (s, e) => {
      const m = e - s + 1;
      const topX = new Float64Array(m), topY = new Float64Array(m);
      const botX = new Float64Array(m), botY = new Float64Array(m);
      for (let j = 0; j < m; j++) {
        const idx = s + j;
        let tx, ty, scale = 1;
        if (j === 0) { tx = ux[s]; ty = uy[s]; }
        else if (j === m - 1) { tx = ux[e - 1]; ty = uy[e - 1]; }
        else {
          const sx = ux[idx - 1] + ux[idx], sy = uy[idx - 1] + uy[idx];
          const slen = Math.hypot(sx, sy);
          if (slen > 0.05) { tx = sx / slen; ty = sy / slen; scale = Math.min(1.2, 2 / slen); }
          else { tx = ux[idx]; ty = uy[idx]; }
        }
        // Outward normal: top = +ty, -tx; bot = -ty, +tx -> +1 winding when top forward, bot backward
        const rr = rs[idx] * scale;
        const nx = ty * rr, ny = -tx * rr;
        topX[j] = xs[idx] + nx; topY[j] = ys[idx] + ny;
        botX[j] = xs[idx] - nx; botY[j] = ys[idx] - ny;
      }

      path.moveTo(topX[0], topY[0]);
      if (m === 2) {
        path.lineTo(topX[1], topY[1]);
      } else {
        for (let j = 1; j < m - 1; j++) {
          const xc = (topX[j] + topX[j + 1]) / 2, yc = (topY[j] + topY[j + 1]) / 2;
          path.quadraticCurveTo(topX[j], topY[j], xc, yc);
        }
        path.quadraticCurveTo(topX[m - 2], topY[m - 2], topX[m - 1], topY[m - 1]);
      }
      path.arc(
        xs[e], ys[e], rs[e],
        Math.atan2(topY[m - 1] - ys[e], topX[m - 1] - xs[e]),
        Math.atan2(botY[m - 1] - ys[e], botX[m - 1] - xs[e]),
        false
      );
      if (m === 2) {
        path.lineTo(botX[0], botY[0]);
      } else {
        for (let j = m - 2; j > 0; j--) {
          const xc = (botX[j] + botX[j - 1]) / 2, yc = (botY[j] + botY[j - 1]) / 2;
          path.quadraticCurveTo(botX[j], botY[j], xc, yc);
        }
        path.quadraticCurveTo(botX[1], botY[1], botX[0], botY[0]);
      }
      path.arc(
        xs[s], ys[s], rs[s],
        Math.atan2(botY[0] - ys[s], botX[0] - xs[s]),
        Math.atan2(topY[0] - ys[s], topX[0] - xs[s]),
        false
      );
      path.closePath();
    };

    // Split into clean smooth sub-ribbons only at sharp turns or tight curvature relative to width
    let runStart = 0;
    for (let i = 1; i < n - 1; i++) {
      const dot = ux[i - 1] * ux[i] + uy[i - 1] * uy[i];
      const minSeg = Math.min(sl[i - 1], sl[i]);
      if (dot < 0.55 || (dot < 0.92 && minSeg < rs[i] * 0.9)) {
        emitRun(runStart, i);
        path.moveTo(xs[i] + rs[i], ys[i]);
        path.arc(xs[i], ys[i], rs[i], 0, Math.PI * 2, false);
        runStart = i;
      }
    }
    emitRun(runStart, n - 1);
    return { path, isStroke: false };
  }

  function drawItem(c, it, darkPaper) {
    const d = it.data;
    if (d.t === "ink") {
      if (d.sh && d.a && d.b) {
        c.save();
        const a = d.a, b = d.b;
        const x0 = Math.min(a.x, b.x), y0 = Math.min(a.y, b.y), x1 = Math.max(a.x, b.x), y1 = Math.max(a.y, b.y);
        const w = x1 - x0, h = y1 - y0;
        const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
        const op = d.op !== undefined ? d.op : 1;

        // 1. Draw Background Fill
        if (d.fill && d.fill !== "transparent" && d.sh !== "line" && d.sh !== "arrow") {
          c.fillStyle = d.fill;
          c.globalAlpha = op;
          c.beginPath();
          if (d.sh === "rect") {
            c.roundRect(x0, y0, w, h, Math.min(6, w / 4, h / 4));
          } else if (d.sh === "diamond") {
            c.moveTo(cx, y0); c.lineTo(x1, cy); c.lineTo(cx, y1); c.lineTo(x0, cy); c.closePath();
          } else if (d.sh === "ellipse") {
            c.ellipse(cx, cy, Math.max(0.1, w / 2), Math.max(0.1, h / 2), 0, 0, Math.PI * 2);
          }
          c.fill();
        }

        // 2. Draw Stroke Outline
        c.globalAlpha = op;
        c.strokeStyle = css(d.c, paintAlpha(d.k));
        c.lineWidth = (d.k === K.FOUNTAIN || d.k === K.PENCIL) ? d.s * 0.9 : d.s;
        c.lineCap = "round";
        c.lineJoin = "round";
        if (d.k === K.DASHED) c.setLineDash([d.s * 3, d.s * 2.5]);
        c.beginPath();
        if (d.sh === "rect") {
          c.roundRect(x0, y0, w, h, Math.min(6, w / 4, h / 4));
        } else if (d.sh === "diamond") {
          c.moveTo(cx, y0); c.lineTo(x1, cy); c.lineTo(cx, y1); c.lineTo(x0, cy); c.closePath();
        } else if (d.sh === "ellipse") {
          c.ellipse(cx, cy, Math.max(0.1, w / 2), Math.max(0.1, h / 2), 0, 0, Math.PI * 2);
        } else if (d.sh === "line") {
          c.moveTo(a.x, a.y); c.lineTo(b.x, b.y);
        } else if (d.sh === "arrow") {
          c.moveTo(a.x, a.y); c.lineTo(b.x, b.y);
          const ang = Math.atan2(b.y - a.y, b.x - a.x);
          const len = Math.hypot(b.x - a.x, b.y - a.y);
          const L = clamp(len * 0.25, 14, 50);
          c.moveTo(b.x - L * Math.cos(ang - 0.45), b.y - L * Math.sin(ang - 0.45));
          c.lineTo(b.x, b.y);
          c.lineTo(b.x - L * Math.cos(ang + 0.45), b.y - L * Math.sin(ang + 0.45));
        }
        c.stroke();
        c.restore();
        return;
      }
      if (!it.path) {
        const res = inkPath(d);
        it.path = res.path || res;
        it.isStroke = res.isStroke !== undefined ? res.isStroke : (d.k === K.DASHED || d.k === K.HIGHLIGHTER);
      }
      if (it.isStroke) {
        c.save();
        if (d.op !== undefined) c.globalAlpha = d.op;
        c.strokeStyle = css(d.c, paintAlpha(d.k));
        c.lineWidth = (d.k === K.FOUNTAIN || d.k === K.PENCIL) ? d.s * 0.9 : d.s;
        c.lineCap = "round";
        c.lineJoin = "round";
        if (d.k === K.DASHED) c.setLineDash([d.s * 3, d.s * 2.5]);
        c.stroke(it.path);
        c.restore();
      } else {
        c.save();
        if (d.op !== undefined) c.globalAlpha = d.op;
        c.fillStyle = css(d.c, paintAlpha(d.k));
        c.fill(it.path, "nonzero");
        c.restore();
      }
    } else if (d.t === "text") {
      c.fillStyle = darkPaper && (d.c >>> 0) === 0xFF000000 ? "#fff" : css(d.c);
      c.font = FONT(d); c.textBaseline = "alphabetic";
      it.lines.forEach((ln, i) => c.fillText(ln, d.x, d.y + d.s * (1.0 + i * 1.35)));
    } else if (d.t === "frame") {
      c.save();
      c.fillStyle = css(d.c); c.fillRect(d.x, d.y, d.w, d.h);
      c.strokeStyle = darkPaper ? "rgba(255,255,255,0.25)" : "rgba(0,0,0,0.16)"; c.lineWidth = 2; c.strokeRect(d.x, d.y, d.w, d.h);
      c.fillStyle = darkPaper ? "rgba(255,255,255,0.8)" : "rgba(40,44,52,0.75)"; c.font = "600 26px system-ui, -apple-system, Roboto, sans-serif";
      c.textBaseline = "alphabetic"; c.fillText((d.v || "Frame").slice(0, 80), d.x + 2, d.y - 14);
      c.restore();
    } else if (d.t === "conn") {
      c.save(); drawConnector(c, it.ends || connEnds(it), d.c, d.s, d.ar); c.restore();
    } else if (d.t === "plink") {
      const fs = d.h * 0.46, r = d.h / 2;
      c.save();
      c.beginPath(); c.roundRect(d.x, d.y, d.w, d.h, r); c.fillStyle = darkPaper ? "#2b3a67" : "#e4ebff"; c.fill();
      c.beginPath(); c.rect(d.x, d.y, d.w - r * 0.6, d.h); c.clip();
      c.fillStyle = darkPaper ? "#c5d3ff" : "#2450c8"; c.font = PLINK_FONT(fs); c.textBaseline = "middle";
      c.fillText("→ " + d.v, d.x + d.h * 0.42, d.y + d.h * 0.53);
      c.restore();
    } else if (d.t === "cmt") {
      c.save();
      c.globalAlpha = d.done ? 0.45 : 1;
      c.fillStyle = css(d.c); c.beginPath(); c.moveTo(d.x, d.y); c.lineTo(d.x, d.y - 22); c.arc(d.x + 22, d.y - 22, 22, Math.PI, Math.PI / 2, false); c.closePath(); c.fill();
      c.strokeStyle = "#fff"; c.lineWidth = 3; c.stroke();
      c.fillStyle = "#fff"; c.font = "bold 20px system-ui, sans-serif"; c.textAlign = "center"; c.textBaseline = "middle";
      c.fillText(d.done ? "✓" : (d.by || "?").charAt(0).toUpperCase(), d.x + 22, d.y - 21);
      if ((d.r || []).length) { c.fillStyle = "#d93025"; c.beginPath(); c.arc(d.x + 42, d.y - 42, 11, 0, 7); c.fill(); c.fillStyle = "#fff"; c.font = "bold 13px system-ui"; c.fillText(String(d.r.length), d.x + 42, d.y - 41); }
      c.restore();
    } else if (d.t === "emo") {
      c.save(); c.font = EMOJI_FONT(d.s || 64); c.textAlign = "center"; c.textBaseline = "middle"; c.fillText(d.e || "👍", d.x, d.y + (d.s || 64) * 0.05); c.restore();
    } else if (d.t === "sticky") {
      const f = it.fit || (it.fit = fitSticky(d)), r = Math.min(d.w, d.h) * 0.03;
      c.save();
      c.fillStyle = "rgba(0,0,0,0.10)"; c.beginPath(); c.roundRect(d.x + 2, d.y + 5, d.w, d.h, r); c.fill(); // soft shadow
      c.fillStyle = css(d.c); c.beginPath(); c.roundRect(d.x, d.y, d.w, d.h, r); c.fill();
      c.fillStyle = isDark(d.c) ? "#ffffff" : "#1d1f24";
      c.font = FONT({ s: f.s, b: false, f: d.f }); c.textAlign = "center"; c.textBaseline = "alphabetic";
      const block = f.lines.length * f.s * 1.25, top = d.y + (d.h - block) / 2;
      f.lines.forEach((ln, i) => c.fillText(ln, d.x + d.w / 2, top + f.s * (0.95 + i * 1.25)));
      c.restore();
    } else if (d.t === "img") {
      const img = image(d.u, it.page);
      const b = it.b;
      if (img) c.drawImage(img, b.x0, b.y0, b.x1 - b.x0, b.y1 - b.y0);
      else drawImageSkeleton(c, b, (images.get(d.u) || {}).failed);
    }
  }
  /** Placeholder while a picture loads (or if it can't): soft box, picture glyph, label. */
  function drawImageSkeleton(c, b, failed) {
    const w = b.x1 - b.x0, h = b.y1 - b.y0, cx = b.x0 + w / 2, cy = b.y0 + h / 2, u = Math.max(8, Math.min(w, h) * 0.12);
    c.save();
    c.fillStyle = "rgba(128,134,145,0.14)"; c.beginPath(); c.roundRect(b.x0, b.y0, w, h, Math.min(16, u)); c.fill();
    c.strokeStyle = "rgba(128,134,145,0.35)"; c.lineWidth = Math.max(1.5, u * 0.08); c.setLineDash([u * 0.4, u * 0.3]); c.stroke(); c.setLineDash([]);
    c.strokeStyle = "rgba(110,116,128,0.75)"; c.lineWidth = Math.max(2, u * 0.12); c.lineJoin = "round"; c.lineCap = "round";
    c.beginPath(); c.roundRect(cx - u, cy - u * 0.8, u * 2, u * 1.6, u * 0.2); c.stroke();
    c.beginPath(); c.moveTo(cx - u * 0.8, cy + u * 0.6); c.lineTo(cx - u * 0.2, cy - u * 0.05); c.lineTo(cx + u * 0.2, cy + u * 0.3); c.lineTo(cx + u * 0.5, cy + u * 0.05); c.lineTo(cx + u * 0.85, cy + u * 0.6); c.stroke();
    c.beginPath(); c.arc(cx + u * 0.45, cy - u * 0.35, u * 0.16, 0, 7); c.stroke();
    if (h > u * 3.2) {
      c.fillStyle = "rgba(100,106,118,0.9)"; c.font = `600 ${Math.round(u * 0.42)}px ${SANS}`; c.textAlign = "center"; c.textBaseline = "top";
      c.fillText(failed ? "Image unavailable" : "Loading image…", cx, cy + u * 1.05);
    }
    c.restore();
  }
  // images, then sticky notes, then highlighter, ink and typed text (so you can write on a sticky)
  const Z = { frame: -3, img: -2, sticky: -1, conn: 0.5, text: 2, emo: 3, cmt: 4 };
  const zOrder = it => it.data.t === "ink" ? (it.data.k === K.HIGHLIGHTER ? 0 : 1) : (Z[it.data.t] ?? 2);
  const sorted = list => list.sort((a, b) => zOrder(a) - zOrder(b) || a.n - b.n);

  /** Moves/scales item data: x' = ox + (x - ox) * s + dx. Returns new data (same item id is kept by callers). */
  function transformData(d, s, ox, oy, dx, dy) {
    const X = x => r1(ox + (x - ox) * s + dx), Y = y => r1(oy + (y - oy) * s + dy);
    if (d.t === "ink") {
      const p = d.p.slice();
      for (let i = 0; i < p.length; i += 4) { p[i] = X(p[i]); p[i + 1] = Y(p[i + 1]); }
      const res = Object.assign({}, d, { p, s: clamp(r1(d.s * s), 0.5, 400) });
      if (d.a && d.b) {
        res.a = { x: X(d.a.x), y: Y(d.a.y) };
        res.b = { x: X(d.b.x), y: Y(d.b.y) };
      }
      return res;
    }
    if (d.t === "text") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), w: r1(d.w * s), s: clamp(r1(d.s * s), 6, 400) });
    if (d.t === "img") return Object.assign({}, d, { x0: X(d.x0), y0: Y(d.y0), x1: X(d.x1), y1: Y(d.y1) });
    if (d.t === "sticky") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), w: r1(Math.max(40, d.w * s)), h: r1(Math.max(40, d.h * s)), s: clamp(r1(d.s * s), 8, 400) });
    if (d.t === "frame") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), w: r1(Math.max(60, d.w * s)), h: r1(Math.max(60, d.h * s)) });
    if (d.t === "conn") return Object.assign({}, d, { a: Object.assign({}, d.a, { x: X(d.a.x), y: Y(d.a.y) }), b: Object.assign({}, d.b, { x: X(d.b.x), y: Y(d.b.y) }) });
    if (d.t === "plink") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), w: r1(Math.max(30, d.w * s)), h: r1(Math.max(16, d.h * s)) });
    if (d.t === "cmt") return Object.assign({}, d, { x: X(d.x), y: Y(d.y) });
    if (d.t === "emo") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), s: clamp(r1((d.s || 64) * s), 16, 600) });
    return d;
  }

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
      case "TODO": for (let y = 160; y < h - 60; y += 64) if (inR(y)) { rr(70, y - 32, 98, y - 4, 5); L(120, y, w - 60, y, line, 1.6); } break;
      case "MUSIC":
        for (let top = 140; top + 64 < h - 60; top += 150) if (inR(top) || inR(top + 64)) for (let i = 0; i < 5; i++) L(70, top + i * 16, w - 70, top + i * 16, line, 1.6);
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

  /** Paper, background/template and all items of page rows [top, bottom), in page units. */
  function paintPage(c, page, top, bottom, skip, left = 0, right = page.w) {
    c.fillStyle = css(page.paper); c.fillRect(left, top, right - left, bottom - top);
    // Clip a little past the tile: the canvas edge cuts it cleanly, so tiles meet without hairline gaps.
    c.save(); c.beginPath(); c.rect(left - 6, top - 6, right - left + 12, bottom - top + 12); c.clip();
    const bg = page.bg ? image(page.bg, page.key) : null;
    if (bg) c.drawImage(bg, 0, 0, page.w, page.h);
    else if (!page.bg) drawTemplate(c, page, top, bottom);
    const dark = isDark(page.paper), list = [];
    const editingIds = new Set(); for (const p of peers.values()) if (p.tx && p.tx.id) editingIds.add(p.tx.id);
    for (const it of pageItems(page.key).values()) if (it.b.y1 >= top && it.b.y0 <= bottom && it.b.x1 >= left - 6 && it.b.x0 <= right + 6 && !it.hidden && !it.meta && !editingIds.has(it.id) && !(skip && skip.has(it.id))) list.push(it);
    for (const it of sorted(list)) {
      try { drawItem(c, it, dark); } catch (err) { console.warn("drawItem skipped", it.id, err); }
    }
    c.restore();
  }

  // ------------------------------------------------------------------ camera & layout

  let W = 0, H = 0, dpr = 1;
  let slots = [], docW = 1240, docH = 0;
  let zoom = 1, fitZoom = 1, zoomFactor = 1, camX = 0, camY = 0;
  let gesturing = false, settleTimer = 0;

  const isColorDark = col => {
    if (typeof col === "number") return isDark(col);
    if (typeof col === "string") {
      if (col.startsWith("#")) {
        const hex = col.length === 4 ? "#" + col[1] + col[1] + col[2] + col[2] + col[3] + col[3] : col;
        return isDark(hexToArgb(hex));
      }
      const m = col.match(/\d+/g);
      if (m && m.length >= 3) return 0.299 * Number(m[0]) + 0.587 * Number(m[1]) + 0.114 * Number(m[2]) < 128;
    }
    return false;
  };

  /** Dynamic top inset ensuring pages float neatly below the topbar with comfortable breathing room. */
  function topInset() {
    const t = $("top");
    if (t && t.offsetParent !== null) {
      const b = t.getBoundingClientRect().bottom;
      if (b > 0) return Math.max(76, Math.round(b + 20));
    }
    return window.innerWidth < 680 ? 104 : 76;
  }

  let canvasRect = null;
  function getCanvasRect() { return canvasRect || (canvasRect = canvas.getBoundingClientRect()); }
  function resize() {
    const inset = topInset();
    const anchor = H ? (camY + (H + inset) / 2) / zoom : 0;
    W = window.innerWidth; H = window.innerHeight; dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    canvas.width = Math.round(W * dpr); canvas.height = Math.round(H * dpr);
    if (overlay) { overlay.width = canvas.width; overlay.height = canvas.height; }
    canvasRect = null;
    snapState.gen = -1;
    updateFit();
    camY = anchor * zoom - (H + topInset()) / 2;
    bgGen++;
    clampCam(); if (editing) placeTextInput(false); render(); placeSelbar();
  }
  /** "Fit" is the width of a normal page; an infinite canvas wider than that scrolls sideways. */
  let fitW = 1240, centered = false;
  function updateFit() {
    fitZoom = Math.max(0.05, (W - 2 * (W < 600 ? 6 : 14)) / fitW);
    if (W > 1100) fitZoom = Math.min(fitZoom, (Math.min(W, 1400) - 28) / fitW * 0.8);
    zoom = fitZoom * zoomFactor;
  }
  let pendingRelayout = false;
  function relayout() {
    if (local) { pendingRelayout = true; return; }
    bgGen++;
    const inset = topInset();
    const anchor = (camY + (H + inset) / 2) / zoom;
    const anchorX = (camX + W / 2) / zoom;
    docW = Math.max(1240, ...pages.map(p => p.w));
    fitW = Math.max(1240, ...pages.filter(p => !p.inf).map(p => p.w));
    let y = GAP;
    slots = pages.map(p => { const s = { page: p, left: (docW - p.w) / 2, top: y }; y += p.h + GAP; return s; });
    docH = y;
    updateFit();
    if (Number.isFinite(anchor) && centered) camY = anchor * zoom - (H + inset) / 2;
    if (Number.isFinite(anchorX) && centered) camX = anchorX * zoom - W / 2;
    if (!centered && pages.length && W) {
      camX = (docW * zoom - W) / 2;
      camY = slots[0] ? slots[0].top * zoom - inset : -inset;
      centered = true;
    }
    clampCam(); render(); updatePageLabel(); placeSelbar(); schedulePagesPanel();
  }
  function clampCam() {
    const inset = topInset();
    const cw = docW * zoom;
    camX = cw <= W ? -(W - cw) / 2 : clamp(camX, 0, cw - W);
    const minY = (slots[0] ? slots[0].top * zoom : 0) - inset - 32;
    const maxY = Math.max(minY, docH * zoom - (H - inset) * 0.4);
    camY = clamp(camY, minY, maxY);
  }
  const slotOf = key => slots.find(s => s.page.key === key);
  const isSlotVisible = s => {
    if (!s) return false;
    const top = s.top * zoom - camY, bot = (s.top + s.page.h) * zoom - camY;
    const left = s.left * zoom - camX, right = (s.left + s.page.w) * zoom - camX;
    return bot >= -80 && top <= H + 80 && right >= -80 && left <= W + 80;
  };
  function slotAt(x, y) {
    const dx = (x + camX) / zoom, dy = (y + camY) / zoom;
    const exact = slots.find(s => dy >= s.top - GAP / 2 && dy <= s.top + s.page.h + GAP / 2 && dx >= s.left - 40 && dx <= s.left + s.page.w + 40);
    if (exact) return exact;
    return slots.find((s, i) => s.page.inf && dx >= s.left - 40 && dy >= s.top - GAP / 2 && (i === slots.length - 1 || dy <= slots[i + 1].top - GAP / 2));
  }
  const toPage = (s, x, y) => ({ x: (x + camX) / zoom - s.left, y: (y + camY) / zoom - s.top });
  const toScreen = (s, x, y) => ({ x: (s.left + x) * zoom - camX, y: (s.top + y) * zoom - camY });
  function currentSlot() {
    const mid = (camY + (H + topInset()) / 2) / zoom;
    let best = null, bd = Infinity;
    for (const s of slots) { const d = mid < s.top ? s.top - mid : mid > s.top + s.page.h ? mid - s.top - s.page.h : 0; if (d < bd) { bd = d; best = s; } }
    return best;
  }
  function zoomAround(fx, fy, f) {
    // zoom out far enough to see a whole infinite canvas
    const minZ = Math.min(fitZoom * 0.4, (W - 40) / docW, (H - 140) / Math.max(1, ...pages.map(p => p.h)));
    const nz = clamp(zoom * f, Math.max(0.02, minZ), fitZoom * 8), k = nz / zoom;
    camX = (camX + fx) * k - fx; camY = (camY + fy) * k - fy;
    zoom = nz; zoomFactor = zoom / fitZoom;
  }
  function moved() {
    gesturing = true; clampCam(); if (editing) placeTextInput(false); render(); updatePageLabel(); placeSelbar(); scheduleMinimap();
    clearTimeout(settleTimer); settleTimer = setTimeout(() => { gesturing = false; render(); }, 160);
  }
  function updatePageLabel() {
    const s = currentSlot();
    const idx = s ? slots.indexOf(s) : -1;
    const pl = $("page-label");
    if (pl) pl.textContent = s ? `${idx + 1} / ${slots.length}` : "–";
    const ppPrev = $("page-prev"), ppNext = $("page-next");
    if (ppPrev) ppPrev.disabled = idx <= 0;
    if (ppNext) ppNext.disabled = idx < 0 || idx >= slots.length - 1;
    const zl = $("zoom-label");
    if (zl) zl.textContent = Math.round(zoom / fitZoom * 100) + "%";
    const mpl = $("minimap-page-label");
    if (mpl) mpl.textContent = s ? `Page ${idx + 1}` : "Page 1";
    const mzb = $("minimap-zoom-badge");
    if (mzb) mzb.textContent = Math.round(zoom / fitZoom * 100) + "%";
    markCurrentPage();
  }
  let anim = null;
  function scrollTo(targetY, targetX) {
    const inset = topInset();
    const minY = (slots[0] ? slots[0].top * zoom : 0) - inset - 32;
    const maxY = Math.max(minY, docH * zoom - (H - inset) * 0.4);
    anim = { from: camY, to: clamp(targetY, minY, maxY), t0: performance.now(),
      fromX: camX, toX: targetX == null ? camX : targetX };
    render();
  }

  // ------------------------------------------------------------------ tiles

  const caches = new Map(); // pageKey -> {key, h, tiles: Map(i -> tile)}
  let frame = 0, bgGen = 0;
  let snapState = { w: 0, h: 0, dpr: 0, camX: NaN, camY: NaN, zoom: NaN, gen: -1 };
  const SHADOW_PAD = 32, SHADOW_CORNER = 16, SHADOW_SZ = 96;
  const shadowSprites = { light: null, dark: null };
  function getShadowSprite(isDarkDesk) {
    const key = isDarkDesk ? "dark" : "light";
    if (shadowSprites[key]) return shadowSprites[key];
    const c = document.createElement("canvas");
    c.width = c.height = SHADOW_SZ;
    const g = c.getContext("2d");
    g.shadowColor = isDarkDesk ? "rgba(0, 0, 0, 1)" : "rgba(15, 23, 42, 1)";
    g.shadowBlur = 16;
    g.shadowOffsetX = 0;
    g.shadowOffsetY = 0;
    g.fillStyle = "#000";
    g.beginPath();
    g.roundRect(SHADOW_PAD, SHADOW_PAD, SHADOW_CORNER * 2, SHADOW_CORNER * 2, SHADOW_CORNER);
    g.fill();
    return (shadowSprites[key] = c);
  }
  function drawSmoothPageShadow(c, sx, sy, pw, ph, pr, spread, dy, alpha, isDarkDesk) {
    if (alpha <= 0 || pw <= 2 || ph <= 2) return;
    const bmp = getShadowSprite(isDarkDesk);
    const p = SHADOW_PAD, cn = SHADOW_CORNER, sz = SHADOW_SZ, pc = p + cn;
    const r = Math.min(pr, pw / 2, ph / 2);
    const oy = Math.min(r * 0.8, dy);
    c.save();
    c.globalAlpha = alpha;
    c.drawImage(bmp, 0, 0, pc, pc, sx - spread, sy - spread + oy, r + spread, r + spread);
    if (pw > 2 * r) c.drawImage(bmp, pc, 0, sz - 2 * pc, pc, sx + r, sy - spread + oy, pw - 2 * r, r + spread);
    c.drawImage(bmp, sz - pc, 0, pc, pc, sx + pw - r, sy - spread + oy, r + spread, r + spread);
    if (ph > 2 * r) {
      c.drawImage(bmp, 0, pc, pc, sz - 2 * pc, sx - spread, sy + r + oy, r + spread, ph - 2 * r);
      c.drawImage(bmp, sz - pc, pc, pc, sz - 2 * pc, sx + pw - r, sy + r + oy, r + spread, ph - 2 * r);
    }
    c.drawImage(bmp, 0, sz - pc, pc, pc, sx - spread, sy + ph - r + oy, r + spread, r + spread);
    if (pw > 2 * r) c.drawImage(bmp, pc, sz - pc, sz - 2 * pc, pc, sx + r, sy + ph - r + oy, pw - 2 * r, r + spread);
    c.drawImage(bmp, sz - pc, sz - pc, pc, pc, sx + pw - r, sy + ph - r + oy, r + spread, r + spread);
    c.restore();
  }
  function pageCache(page) {
    const k = `${page.tpl}|${page.paper}|${page.w}|${page.bg || ""}`;
    let pc = caches.get(page.key);
    if (!pc) caches.set(page.key, pc = { key: k, tiles: new Map(), h: page.h });
    if (pc.key !== k) { pc.key = k; pc.tiles.clear(); bgGen++; }
    if (pc.h !== page.h) { invalidate(page.key, Math.min(pc.h, page.h) - TILE, Math.max(pc.h, page.h)); pc.h = page.h; }
    return pc;
  }
  // Tiles are TILE units tall and TILE_W wide (key = row * 4096 + column), so a canvas that grows
  // sideways never needs a giant bitmap.
  const tileKey = (i, j) => i * 4096 + j, tileRow = k => Math.floor(k / 4096), tileCol = k => k % 4096;
  function invalidate(key, y0, y1) {
    bgGen++;
    const pc = caches.get(key); if (!pc) return;
    for (const [k, t] of pc.tiles) { const i = tileRow(k); if ((i + 1) * TILE >= y0 - 8 && i * TILE <= y1 + 8) t.valid = false; }
  }
  function renderTile(t, page, i, j, scale) {
    const top = i * TILE, bottom = Math.min(top + TILE, page.h), left = j * TILE_W, right = Math.min(left + TILE_W, page.w);
    const w = Math.max(1, Math.ceil((right - left) * scale)), h = Math.max(1, Math.ceil((bottom - top) * scale));
    if (!t.canvas) { t.canvas = document.createElement("canvas"); t.ctx = t.canvas.getContext("2d"); }
    if (t.canvas.width !== w || t.canvas.height !== h) { t.canvas.width = w; t.canvas.height = h; }
    const c = t.ctx;
    c.setTransform(1, 0, 0, 1, 0, 0); c.fillStyle = css(page.paper); c.fillRect(0, 0, w, h);
    c.setTransform(scale, 0, 0, scale, -left * scale, -top * scale);
    paintPage(c, page, top, bottom, hiddenIds(page.key), left, right);
    t.scale = scale; t.valid = true;
  }
  /** Items drawn by the overlay instead of the tiles while someone (me or a peer) drags them. */
  function hiddenIds(key) {
    let set = sel && sel.dragging && sel.key === key ? sel.ids : null;
    for (const p of peers.values()) {
      if (!p.mv || p.mv.pg !== key) continue;
      if (!set) set = p.mv.ids; else { set = new Set(set); p.mv.ids.forEach(i => set.add(i)); }
    }
    if (set) { const all = new Set(set); attachedConns(key, set).forEach(c => all.add(c.id)); return all; }
    return set;
  }
  function addToTiles(it) {
    bgGen++;
    const pc = caches.get(it.page); if (!pc) return;
    const page = pageByKey(it.page); if (!page) return;
    for (const [k, t] of pc.tiles) {
      const i = tileRow(k), j = tileCol(k), left = j * TILE_W, right = Math.min(left + TILE_W, page.w);
      if (!t.valid || (i + 1) * TILE < it.b.y0 || i * TILE > it.b.y1 || right < it.b.x0 || left > it.b.x1) continue;
      if (it.data.t !== "ink" || it.data.k === K.HIGHLIGHTER) { t.valid = false; continue; }
      const c = t.ctx, top = i * TILE, bottom = Math.min(top + TILE, page.h);
      c.setTransform(t.scale, 0, 0, t.scale, -left * t.scale, -top * t.scale);
      c.save(); c.beginPath(); c.rect(left - 6, top - 6, right - left + 12, bottom - top + 12); c.clip();
      drawItem(c, it, isDark(page.paper)); c.restore();
    }
  }

  // ------------------------------------------------------------------ frame

  const isEditing = () => { const ed = $("editor"); return !!(ed && !ed.classList.contains("hidden")); };
  let boardDirty = true, overlayDirty = true, pending = false;
  function scheduleFrame() { if (!pending && (code || isEditing())) { pending = true; requestAnimationFrame(draw); } }
  function render() { boardDirty = true; overlayDirty = true; scheduleFrame(); }
  function renderOverlay() { overlayDirty = true; scheduleFrame(); }
  let minimapRaf = 0, minimapTimer = 0;
  function scheduleMinimap(debounce = false) {
    const mmBox = $("minimap");
    if (!mmBox || mmBox.classList.contains("hidden")) return;
    if (debounce) {
      clearTimeout(minimapTimer);
      minimapTimer = setTimeout(() => { minimapTimer = 0; scheduleMinimap(false); }, 180);
      return;
    }
    if (minimapRaf) return;
    minimapRaf = requestAnimationFrame(() => { minimapRaf = 0; renderMinimap(); });
  }
  const deskColor = () => getComputedStyle(document.documentElement).getPropertyValue("--desk").trim() || "#e9eaed";
  let desk = "#e9eaed";

  function draw(now) {
    const tDraw = performance.now();
    try { drawFrame(now); } finally { if (window.__nt) (window.__drawMs || (window.__drawMs = [])).push(performance.now() - tDraw); }
  }
  if (typeof CanvasRenderingContext2D !== "undefined" && !CanvasRenderingContext2D.prototype.roundRect) {
    CanvasRenderingContext2D.prototype.roundRect = function(x, y, w, h, radii) {
      const r = typeof radii === "number" ? radii : (Array.isArray(radii) ? radii[0] : 0);
      const rad = Math.min(r, w / 2, h / 2);
      this.moveTo(x + rad, y);
      this.arcTo(x + w, y, x + w, y + h, rad);
      this.arcTo(x + w, y + h, x, y + h, rad);
      this.arcTo(x, y + h, x, y, rad);
      this.arcTo(x, y, x + w, y, rad);
      this.closePath();
      return this;
    };
  }
  function drawFrame(now) {
    pending = false; frame++;
    if (anim) {
      const k = Math.min(1, (now - anim.t0) / 380), e = 1 - Math.pow(1 - k, 3);
      camY = anim.from + (anim.to - anim.from) * e;
      camX = anim.fromX + (anim.toX - anim.fromX) * e; clampCam();
      if (k >= 1) anim = null; else { boardDirty = true; overlayDirty = true; scheduleFrame(); }
      updatePageLabel(); placeSelbar();
    }
    const staticOk = !anim && snapState.w === canvas.width && snapState.h === canvas.height && snapState.dpr === dpr
      && snapState.camX === camX && snapState.camY === camY && snapState.zoom === zoom && snapState.gen === bgGen;
    if (!staticOk) {
      const bc = ctx;
      bc.setTransform(dpr, 0, 0, dpr, 0, 0);
      bc.fillStyle = canvasBg || desk; bc.fillRect(0, 0, W, H);
      const target = Math.min(zoom * dpr, MAX_SCALE);
      const t0 = performance.now();
      let budgetLeft = true, needsMoreTiles = false;
      const vTop = camY / zoom, vBot = (camY + H) / zoom, vLeft = camX / zoom, vRight = (camX + W) / zoom;
      for (const s of slots) {
        const p = s.page;
        if (s.top + p.h < vTop - 60 / zoom || s.top > vBot + 60 / zoom) continue;
        const pc = pageCache(p);
        const sx = s.left * zoom - camX, sy = s.top * zoom - camY;
        const pw = p.w * zoom, ph = p.h * zoom;
        const pr = Math.min(16 * zoom, 20);

        const paperCol = css(p.paper);
        const deskCol = canvasBg || desk;
        const isDarkDesk = isColorDark(deskCol);
        const isDarkPaper = isDark(p.paper);

        // Fast 9-slice physical drop shadow (ambient halo + directional elevation)
        drawSmoothPageShadow(bc, sx, sy, pw, ph, pr, Math.max(6, Math.min(14 * zoom, 24)), Math.max(1, 1.5 * zoom), isDarkDesk ? 0.42 : 0.08, isDarkDesk);
        drawSmoothPageShadow(bc, sx, sy, pw, ph, pr, Math.max(10, Math.min(28 * zoom, 44)), Math.max(3, 4.5 * zoom), isDarkDesk ? 0.34 : 0.12, isDarkDesk);

        // Paper base fill
        bc.fillStyle = paperCol;
        bc.beginPath();
        bc.roundRect(sx, sy, pw, ph, pr);
        bc.fill();

        // Rounded clipping boundary so paper, template grids, and tiles respect the rounded corners
        bc.save();
        bc.beginPath();
        bc.roundRect(sx, sy, pw, ph, pr);
        bc.clip();

        const first = Math.max(0, Math.floor((vTop - s.top) / TILE)), last = Math.min(Math.floor((p.h - 1) / TILE), Math.floor((vBot - s.top) / TILE));
        const c0 = Math.max(0, Math.floor((vLeft - s.left) / TILE_W)), c1 = Math.min(Math.floor((p.w - 1) / TILE_W), Math.floor((vRight - s.left) / TILE_W));
        for (let i = first; i <= last; i++) for (let j = c0; j <= c1; j++) {
          const key = tileKey(i, j);
          let t = pc.tiles.get(key);
          if (!t) pc.tiles.set(key, t = { valid: false, scale: 0 });
          else if (t.ctx && t.ctx.isContextLost && t.ctx.isContextLost()) { t.canvas = null; t.ctx = null; t.valid = false; }
          const off = Math.abs(t.scale / target - 1) > 0.02;
          if ((!t.canvas || !t.valid || (off && !gesturing)) && budgetLeft) {
            renderTile(t, p, i, j, target);
            if (performance.now() - t0 > 12) budgetLeft = false;
          } else if (!t.canvas || !t.valid || off) { needsMoreTiles = true; }
          t.used = frame;
          if (t.canvas) {
            const bh = Math.min(TILE, p.h - i * TILE), bw = Math.min(TILE_W, p.w - j * TILE_W);
            const y0 = Math.round((sy + i * TILE * zoom) * dpr) / dpr, y1 = Math.round((sy + (i * TILE + bh) * zoom) * dpr) / dpr;
            const x0 = Math.round((sx + j * TILE_W * zoom) * dpr) / dpr, x1 = Math.round((sx + (j * TILE_W + bw) * zoom) * dpr) / dpr;
            bc.drawImage(t.canvas, x0, y0, x1 - x0, y1 - y0);
          }
        }
        bc.restore();

        // Crisp subtle boundary line framing the paper sheet
        bc.save();
        const borderCol = isDarkDesk
          ? (isDarkPaper ? "rgba(255, 255, 255, 0.12)" : "rgba(255, 255, 255, 0.18)")
          : (isDarkPaper ? "rgba(0, 0, 0, 0.16)" : "rgba(0, 0, 0, 0.07)");
        bc.strokeStyle = borderCol;
        bc.lineWidth = Math.max(1 / dpr, 0.75);
        bc.beginPath();
        bc.roundRect(sx, sy, pw, ph, pr);
        bc.stroke();
        bc.restore();
      }
      if (!anim && !needsMoreTiles) {
        snapState = { w: canvas.width, h: canvas.height, dpr, camX, camY, zoom, gen: bgGen };
        boardDirty = false;
      } else {
        snapState.gen = -1;
        if (needsMoreTiles) { boardDirty = true; scheduleFrame(); }
      }
    } else {
      boardDirty = false;
    }
    if (overlayDirty || !staticOk || !overlay) {
      overlayDirty = false;
      if (overlay) {
        octx.setTransform(1, 0, 0, 1, 0, 0);
        octx.clearRect(0, 0, overlay.width, overlay.height);
      }
      drawOverlay(now);
    }
    if (frame % 30 === 0) evictTiles();
  }
  /** Drops off-screen tiles, oldest first, once their pixels pass the budget (or after a while unused). */
  function evictTiles() {
    const all = [];
    let px = 0;
    caches.forEach(pc => { for (const [i, t] of pc.tiles) { const n = t.canvas ? t.canvas.width * t.canvas.height : 0; px += n; all.push({ pc, i, t, n }); } });
    all.sort((a, b) => a.t.used - b.t.used);
    for (const e of all) {
      if (e.t.used >= frame - 2) break; // on screen
      if (px <= TILE_BUDGET_PX && frame - e.t.used < 600) break;
      if (e.t.canvas) { e.t.canvas.width = e.t.canvas.height = 0; } // free the bitmap now, not at GC
      e.pc.tiles.delete(e.i); px -= e.n;
    }
  }
  function withPage(key, fn, c = octx) {
    const s = slotOf(key); if (!s) return;
    c.save();
    c.setTransform(dpr * zoom, 0, 0, dpr * zoom, dpr * (s.left * zoom - camX), dpr * (s.top * zoom - camY));
    fn(s); c.restore();
  }
  function drawPolyline(key, k, color, size, pts, c = octx) {
    if (pts.length < 2) return;
    withPage(key, () => {
      c.strokeStyle = css(color, paintAlpha(k));
      c.lineWidth = (k === K.FOUNTAIN || k === K.PENCIL) ? size * 0.8 : size;
      c.lineCap = "round"; c.lineJoin = "round";
      if (k === K.DASHED) c.setLineDash([size * 3, size * 2.5]);
      c.beginPath();
      if (pts.length === 2) {
        c.moveTo(pts[0], pts[1]);
        c.lineTo(pts[0] + 0.1, pts[1]);
      } else if (pts.length === 4) {
        c.moveTo(pts[0], pts[1]);
        c.lineTo(pts[2], pts[3]);
      } else {
        c.moveTo(pts[0], pts[1]);
        let i = 2;
        for (; i < pts.length - 2; i += 2) {
          const xc = (pts[i] + pts[i + 2]) / 2;
          const yc = (pts[i + 1] + pts[i + 3]) / 2;
          c.quadraticCurveTo(pts[i], pts[i + 1], xc, yc);
        }
        c.lineTo(pts[i], pts[i + 1]);
      }
      c.stroke();
    }, c);
  }

  function drawLiveStroke(c, local) {
    const p = local.p, n = p.length / 4;
    if (n < 1) return;
    const k = local.k, color = local.c, size = local.s;
    const alpha = paintAlpha(k);
    const op = local.op !== undefined ? local.op : 1;

    if (n === 1) {
      const r = Math.max(1.2, (size || 4) / 2);
      c.save();
      c.globalAlpha = op;
      c.fillStyle = css(color, alpha);
      c.beginPath();
      c.arc(p[0], p[1], r, 0, Math.PI * 2);
      c.fill();
      c.restore();
      return;
    }

    if (local._n !== p.length || !local._res) {
      local._res = inkPath({ k, c: color, s: size, p });
      local._n = p.length;
    }
    const res = local._res;
    if (res.isStroke) {
      c.save();
      c.globalAlpha = op;
      c.strokeStyle = css(color, alpha);
      c.lineWidth = (k === K.FOUNTAIN || k === K.PENCIL) ? size * 0.9 : size;
      c.lineCap = "round";
      c.lineJoin = "round";
      if (k === K.DASHED) c.setLineDash([size * 3, size * 2.5]);
      c.stroke(res.path);
      c.restore();
    } else {
      c.save();
      c.globalAlpha = op;
      c.fillStyle = css(color, alpha);
      c.fill(res.path, "nonzero");
      c.restore();
    }
  }

  function drawShapeDraft(c, d) {
    if (!d || !d.a || !d.b) return;
    withPage(d.key, () => {
      const a = d.a, b = d.b;
      const x0 = Math.min(a.x, b.x), y0 = Math.min(a.y, b.y), x1 = Math.max(a.x, b.x), y1 = Math.max(a.y, b.y);
      const w = x1 - x0, h = y1 - y0;
      const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
      const op = d.op !== undefined ? d.op : 1;

      // 1. Draw Background Fill preview
      if (d.fill && d.fill !== "transparent" && d.kind !== "line" && d.kind !== "arrow") {
        c.save();
        c.fillStyle = d.fill;
        c.globalAlpha = op;
        c.beginPath();
        if (d.kind === "rect") {
          c.roundRect(x0, y0, w, h, Math.min(6, w / 4, h / 4));
        } else if (d.kind === "diamond") {
          c.moveTo(cx, y0); c.lineTo(x1, cy); c.lineTo(cx, y1); c.lineTo(x0, cy); c.closePath();
        } else if (d.kind === "ellipse") {
          c.ellipse(cx, cy, Math.max(0.1, w / 2), Math.max(0.1, h / 2), 0, 0, Math.PI * 2);
        }
        c.fill();
        c.restore();
      }

      // 2. Draw Vector Stroke preview
      c.save();
      c.globalAlpha = op;
      c.strokeStyle = css(d.c, paintAlpha(d.k));
      c.lineWidth = d.s;
      c.lineCap = "round";
      c.lineJoin = "round";
      if (d.k === K.DASHED) c.setLineDash([d.s * 3, d.s * 2.5]);
      c.beginPath();
      if (d.kind === "rect") {
        c.roundRect(x0, y0, w, h, Math.min(6, w / 4, h / 4));
      } else if (d.kind === "diamond") {
        c.moveTo(cx, y0); c.lineTo(x1, cy); c.lineTo(cx, y1); c.lineTo(x0, cy); c.closePath();
      } else if (d.kind === "ellipse") {
        c.ellipse(cx, cy, Math.max(0.1, w / 2), Math.max(0.1, h / 2), 0, 0, Math.PI * 2);
      } else if (d.kind === "line") {
        c.moveTo(a.x, a.y); c.lineTo(b.x, b.y);
      } else if (d.kind === "arrow") {
        c.moveTo(a.x, a.y); c.lineTo(b.x, b.y);
        const ang = Math.atan2(b.y - a.y, b.x - a.x);
        const len = Math.hypot(b.x - a.x, b.y - a.y);
        const L = clamp(len * 0.25, 14, 50);
        c.moveTo(b.x - L * Math.cos(ang - 0.45), b.y - L * Math.sin(ang - 0.45));
        c.lineTo(b.x, b.y);
        c.lineTo(b.x - L * Math.cos(ang + 0.45), b.y - L * Math.sin(ang + 0.45));
      }
      c.stroke();
      c.restore();
    }, c);
  }

  function drawOverlay(now) {
    // my stroke / shape in progress
    if (local) {
      withPage(local.page, () => {
        drawLiveStroke(octx, local);
      }, octx);
    }
    if (shapeDraft) drawShapeDraft(octx, shapeDraft);
    if (connDraft) withPage(connDraft.key, () => {
      if (connDraft.target) { const b = connDraft.target.b; octx.strokeStyle = "#2f6bff"; octx.lineWidth = 2 / zoom; octx.setLineDash([5 / zoom, 4 / zoom]); octx.strokeRect(b.x0 - 8, b.y0 - 8, b.x1 - b.x0 + 16, b.y1 - b.y0 + 16); octx.setLineDash([]); }
      drawConnector(octx, draftConnEnds(connDraft), hexToArgb(penColor), Math.max(2, Math.min(penSize, 8)), 1);
    }, octx);
    if (frameDraft) withPage(frameDraft.key, () => {
      const a = frameDraft.a, b = frameDraft.b;
      octx.fillStyle = "rgba(255,255,255,0.6)"; octx.fillRect(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.abs(b.x - a.x), Math.abs(b.y - a.y));
      octx.strokeStyle = "#2f6bff"; octx.lineWidth = 2 / zoom; octx.strokeRect(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.abs(b.x - a.x), Math.abs(b.y - a.y));
    }, octx);
    drawVoteBadges(octx);
    drawUploads(octx);
    // floating reactions (everyone's), rising and fading out
    for (let i = floats.length - 1; i >= 0; i--) {
      const f = floats[i], k = (now - f.t0) / 1800, s = slotOf(f.pg);
      if (k >= 1 || !s) { floats.splice(i, 1); continue; }
      const p = toScreen(s, f.x, f.y);
      octx.setTransform(dpr, 0, 0, dpr, 0, 0); octx.globalAlpha = Math.min(1, (1 - k) * 2);
      octx.font = EMOJI_FONT(46); octx.textAlign = "center"; octx.fillText(f.e, p.x + Math.sin(k * 9) * 12, p.y - k * 170);
      octx.font = "bold 12px system-ui"; octx.fillStyle = "#666"; if (f.n && f.u !== me.id) octx.fillText(f.n.split(" ")[0], p.x, p.y - k * 170 + 28);
      octx.globalAlpha = 1; octx.textAlign = "start";
    }
    if (floats.length) renderOverlay();
    // marquee selection box over empty paper
    if (marquee && marquee.active) {
      const sx0 = marquee.startDocX * zoom - camX, sy0 = marquee.startDocY * zoom - camY;
      const x0 = Math.min(sx0, marquee.curScreen.x), y0 = Math.min(sy0, marquee.curScreen.y);
      const w = Math.abs(marquee.curScreen.x - sx0), h = Math.abs(marquee.curScreen.y - sy0);
      octx.setTransform(dpr, 0, 0, dpr, 0, 0);
      octx.fillStyle = "rgba(47,107,255,0.08)";
      octx.fillRect(x0, y0, w, h);
      octx.strokeStyle = "#2f6bff";
      octx.lineWidth = 1.25;
      octx.strokeRect(x0, y0, w, h);
    }
    // selection
    if (sel) {
      const page = pageByKey(sel.key);
      if (sel.dragging && page) withPage(sel.key, () => {
        const m = sel.m, dark = isDark(page.paper);
        octx.translate(m.ox + m.dx, m.oy + m.dy); octx.scale(m.s, m.s); octx.translate(-m.ox, -m.oy);
        if (sel.mode === "text-width") {
          drawItem(octx, sel.items[0], dark);
        } else {
          const sc = getSelCache(page, sel.mode);
          if (sc) octx.drawImage(sc.canvas, sc.x0, sc.y0, sc.w, sc.h);
          else for (const it of getSelSorted()) drawItem(octx, it, dark);
        }
      }, octx);
      if (sel.dragging && sel.m) drawMovingConns(sel.key, sel.ids, sel.m, octx);
      const r = selScreenRect();
      if (r) {
        octx.setTransform(dpr, 0, 0, dpr, 0, 0);
        octx.fillStyle = "rgba(47,107,255,0.07)"; octx.fillRect(r.x, r.y, r.w, r.h);
        octx.setLineDash([8, 5]); octx.strokeStyle = "#2f6bff"; octx.lineWidth = 1.5; octx.strokeRect(r.x, r.y, r.w, r.h); octx.setLineDash([]);
        const isSingleText = sel.items.length === 1 && sel.items[0].data.t === "text";
        if (isSingleText) {
          // Pill handle on the middle-right for horizontal width / reflow
          const cy = r.y + r.h / 2;
          const pw = 6, ph = 22;
          octx.beginPath();
          if (octx.roundRect) octx.roundRect(r.x + r.w - pw / 2, cy - ph / 2, pw, ph, 3);
          else octx.rect(r.x + r.w - pw / 2, cy - ph / 2, pw, ph);
          octx.fillStyle = "#2f6bff"; octx.fill();
          octx.beginPath();
          if (octx.roundRect) octx.roundRect(r.x + r.w - pw / 2 + 1, cy - ph / 2 + 1, pw - 2, ph - 2, 2);
          else octx.rect(r.x + r.w - pw / 2 + 1, cy - ph / 2 + 1, pw - 2, ph - 2);
          octx.fillStyle = "#fff"; octx.fill();
        }
        // Corner circular handle for uniform scaling
        octx.beginPath(); octx.arc(r.x + r.w, r.y + r.h, 9, 0, 7); octx.fillStyle = "#2f6bff"; octx.fill();
        octx.beginPath(); octx.arc(r.x + r.w, r.y + r.h, 5, 0, 7); octx.fillStyle = "#fff"; octx.fill();
      }
    }
    // eraser ring
    if (tool === "eraser" && pointer.x != null && !panning) {
      octx.setTransform(dpr, 0, 0, dpr, 0, 0);
      octx.beginPath(); octx.arc(pointer.x, pointer.y, eraserSize, 0, Math.PI * 2);
      octx.fillStyle = "rgba(105, 101, 219, 0.12)"; octx.fill();
      octx.strokeStyle = "rgba(105, 101, 219, 0.75)"; octx.lineWidth = 1.5; octx.stroke();
    }
    // search highlight
    if (flash && now - flash.t < 1600) {
      withPage(flash.key, () => { const b = flash.b; octx.fillStyle = `rgba(255,214,0,${0.35 * (1 - (now - flash.t) / 1600)})`; octx.fillRect(b.x0 - 8, b.y0 - 8, b.x1 - b.x0 + 16, b.y1 - b.y0 + 16); }, octx);
      renderOverlay();
    }
    // collaborators
    let animating = false;
    const peersToDraw = peers.size > 20
      ? [...peers.values()].sort((a, b) => Math.max(b.curAt || 0, b.seen || 0) - Math.max(a.curAt || 0, a.seen || 0)).slice(0, 20)
      : [...peers.values()];

    for (const peer of peersToDraw) {
      if (peer.mv) {
        const page = pageByKey(peer.mv.pg), m = peer.mv.m, sh = peer.mv.shown;
        // ease toward the latest transform so 25 updates/s look like 60 fps
        for (const k of ["s", "ox", "oy", "dx", "dy"]) { sh[k] += (m[k] - sh[k]) * 0.4; if (Math.abs(m[k] - sh[k]) > 0.05) animating = true; }
        if (page && isSlotVisible(slotOf(peer.mv.pg))) withPage(peer.mv.pg, () => {
          octx.translate(sh.ox + sh.dx, sh.oy + sh.dy); octx.scale(sh.s, sh.s); octx.translate(-sh.ox, -sh.oy);
          const list = [...peer.mv.ids].map(id => pageItems(peer.mv.pg).get(id)).filter(Boolean);
          for (const it of sorted(list)) drawItem(octx, it, isDark(page.paper));
          if (list.length) {
            let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
            for (const it of list) { x0 = Math.min(x0, it.b.x0); y0 = Math.min(y0, it.b.y0); x1 = Math.max(x1, it.b.x1); y1 = Math.max(y1, it.b.y1); }
            octx.setLineDash([6 / zoom / sh.s, 4 / zoom / sh.s]); octx.lineWidth = 1.5 / zoom / sh.s; octx.strokeStyle = css(peer.c);
            octx.strokeRect(x0 - 6, y0 - 6, x1 - x0 + 12, y1 - y0 + 12);
          }
        }, octx);
      }
      if (peer.sh && isSlotVisible(slotOf(peer.sh.pg))) for (const st of peer.sh.st || []) drawPolyline(peer.sh.pg, peer.sh.kd, peer.sh.c, peer.sh.sz, st, octx);
      if (peer.mv && isSlotVisible(slotOf(peer.mv.pg))) drawMovingConns(peer.mv.pg, peer.mv.ids, peer.mv.shown, octx);
      if (peer.cn && isSlotVisible(slotOf(peer.cn.pg))) withPage(peer.cn.pg, () => drawConnector(octx, { ax: peer.cn.ax, ay: peer.cn.ay, bx: peer.cn.bx, by: peer.cn.by }, peer.cn.c, peer.cn.s, 1), octx);
      if (peer.fr && isSlotVisible(slotOf(peer.fr.pg))) withPage(peer.fr.pg, () => { octx.strokeStyle = css(peer.c); octx.lineWidth = 2 / zoom; octx.setLineDash([6 / zoom, 4 / zoom]); octx.strokeRect(peer.fr.x, peer.fr.y, peer.fr.w, peer.fr.h); }, octx);
      if (peer.tx && isSlotVisible(slotOf(peer.tx.pg))) {
        const t = peer.tx, page = pageByKey(t.pg);
        if (page && t.st) withPage(t.pg, () => { // a sticky being typed on
          const ghost = { id: "", page: t.pg, data: { t: "sticky", x: t.x, y: t.y, w: t.w, h: t.h, c: t.c, s: t.ss || 20, f: t.f, v: t.v || "" } };
          measure(ghost); drawItem(octx, ghost, false);
          octx.setLineDash([6 / zoom, 4 / zoom]); octx.lineWidth = 2 / zoom; octx.strokeStyle = css(peer.c); octx.strokeRect(t.x - 3, t.y - 3, t.w + 6, t.h + 6);
        }, octx);
        else if (page) withPage(t.pg, () => {
          const d = { t: "text", x: t.x, y: t.y, w: t.w, s: t.s, c: t.c, b: t.b, f: t.f, v: t.v || "" };
          const lines = wrapText(d), h = Math.max(1, lines.length) * d.s * 1.35;
          octx.fillStyle = "rgba(255,255,255,0.75)"; octx.fillRect(d.x - 4, d.y - 2, d.w + 8, h + 4);
          octx.setLineDash([6 / zoom, 4 / zoom]); octx.lineWidth = 1.5 / zoom; octx.strokeStyle = css(peer.c); octx.strokeRect(d.x - 4, d.y - 2, d.w + 8, h + 4);
          octx.fillStyle = css(d.c); octx.font = FONT(d); octx.textBaseline = "alphabetic";
          lines.forEach((ln, i) => octx.fillText(ln, d.x, d.y + d.s * (1.0 + i * 1.35)));
          if (Math.floor(now / 500) % 2) { // blinking caret after the last character
            const last = lines[lines.length - 1] || "", cx = d.x + octx.measureText(last).width + 2, cy = d.y + d.s * (0.15 + (lines.length - 1) * 1.35);
            octx.fillStyle = css(peer.c); octx.fillRect(cx, cy, 2 / zoom, d.s * 1.05);
          }
        }, octx);
        animating = true;
      }
      for (const st of peer.strokes.values()) {
        const total = st.pts.length / 2;
        st.shown = total;
        if (isSlotVisible(slotOf(st.pg))) {
          drawPolyline(st.pg, st.k, st.c, st.sz, st.pts, octx);
        }
      }
      if (!peer.cur || Date.now() - peer.curAt > 6000) continue;
      const s = slotOf(peer.cur.pg); if (!s || !isSlotVisible(s)) continue;
      const pt = toScreen(s, peer.cur.x, peer.cur.y);
      if (peer.sx == null || Math.hypot(pt.x - peer.sx, pt.y - peer.sy) > 600) { peer.sx = pt.x; peer.sy = pt.y; }
      peer.sx += (pt.x - peer.sx) * 0.8; peer.sy += (pt.y - peer.sy) * 0.8;
      if (Math.hypot(pt.x - peer.sx, pt.y - peer.sy) > 0.5) animating = true;
      if (peer.sx >= -60 && peer.sx <= W + 60 && peer.sy >= -60 && peer.sy <= H + 60) {
        drawCursor(peer.sx, peer.sy, peer.c, peer.n, octx);
      }
    }
    if (animating) renderOverlay();
  }
  function drawCursor(x, y, color, name, c = octx) {
    c.setTransform(dpr, 0, 0, dpr, 0, 0);
    c.beginPath(); c.moveTo(x, y); c.lineTo(x + 4, y + 15); c.lineTo(x + 7.5, y + 9.5); c.lineTo(x + 14, y + 8); c.closePath();
    c.fillStyle = css(color); c.fill(); c.strokeStyle = "#fff"; c.lineWidth = 1.5; c.stroke();
    c.font = "bold 12px system-ui, sans-serif";
    const label = name.split(" ")[0], tw = c.measureText(label).width;
    c.beginPath(); c.roundRect(x + 12, y + 14, tw + 14, 20, 10); c.fill();
    c.fillStyle = "#fff"; c.fillText(label, x + 19, y + 28);
  }

  function renderMinimap() {
    const mm = $("minimap-canvas");
    const mmBox = $("minimap");
    if (!mm || !mmBox || mmBox.classList.contains("hidden")) return;

    const rect = mm.getBoundingClientRect();
    const cssW = rect.width || 208;
    const cssH = rect.height || 116;
    const dpr = Math.min(window.devicePixelRatio || 1, 3);
    const reqW = Math.round(cssW * dpr);
    const reqH = Math.round(cssH * dpr);

    if (mm.width !== reqW || mm.height !== reqH) {
      mm.width = reqW;
      mm.height = reqH;
    }

    const mctx = mm.getContext("2d");
    mctx.save();
    mctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    mctx.clearRect(0, 0, cssW, cssH);

    const s = currentSlot() || slots[0];
    if (!s) { mctx.restore(); return; }

    const isDark = deskColor() === "#141519";
    const pw = s.page.w, ph = s.page.h;
    const scale = Math.min((cssW - 16) / pw, (cssH - 16) / ph);
    const ox = (cssW - pw * scale) / 2, oy = (cssH - ph * scale) / 2;

    // 1. Draw Page Paper Base with smooth corners & drop shadow
    mctx.save();
    mctx.shadowColor = isDark ? "rgba(0, 0, 0, 0.45)" : "rgba(15, 23, 42, 0.10)";
    mctx.shadowBlur = 6;
    mctx.shadowOffsetY = 2;
    mctx.fillStyle = isDark ? "#1e2026" : (s.page.bg || "#ffffff");
    mctx.beginPath();
    if (mctx.roundRect) mctx.roundRect(ox, oy, pw * scale, ph * scale, 3);
    else mctx.rect(ox, oy, pw * scale, ph * scale);
    mctx.fill();
    mctx.restore();

    mctx.strokeStyle = isDark ? "rgba(255, 255, 255, 0.08)" : "rgba(0, 0, 0, 0.06)";
    mctx.lineWidth = 1;
    mctx.stroke();

    // 2. Render Page Items with high fidelity
    const pitems = pageItems(s.page.key);
    if (pitems) {
      for (const it of pitems.values()) {
        const d = it.data;
        if (!d) continue;

        if (d.t === "ink") {
          // Vector shapes (rect, diamond, ellipse, arrow, line)
          if (d.sh && d.a && d.b) {
            const a = d.a, b = d.b;
            const sx0 = ox + Math.min(a.x, b.x) * scale;
            const sy0 = oy + Math.min(a.y, b.y) * scale;
            const sx1 = ox + Math.max(a.x, b.x) * scale;
            const sy1 = oy + Math.max(a.y, b.y) * scale;
            const sw = Math.max(1.5, sx1 - sx0);
            const sh = Math.max(1.5, sy1 - sy0);
            const scx = (sx0 + sx1) / 2, scy = (sy0 + sy1) / 2;
            const op = d.op !== undefined ? d.op : 1;

            if (d.fill && d.fill !== "transparent" && d.sh !== "line" && d.sh !== "arrow") {
              mctx.save();
              mctx.fillStyle = d.fill;
              mctx.globalAlpha = op * 0.85;
              mctx.beginPath();
              if (d.sh === "rect") {
                if (mctx.roundRect) mctx.roundRect(sx0, sy0, sw, sh, Math.min(2, sw / 4, sh / 4));
                else mctx.rect(sx0, sy0, sw, sh);
              } else if (d.sh === "diamond") {
                mctx.moveTo(scx, sy0); mctx.lineTo(sx1, scy); mctx.lineTo(scx, sy1); mctx.lineTo(sx0, scy); mctx.closePath();
              } else if (d.sh === "ellipse") {
                mctx.ellipse(scx, scy, Math.max(0.5, sw / 2), Math.max(0.5, sh / 2), 0, 0, Math.PI * 2);
              }
              mctx.fill();
              mctx.restore();
            }

            mctx.save();
            mctx.strokeStyle = css(d.c, paintAlpha(d.k));
            mctx.lineWidth = Math.max(1, (d.s || 2) * scale * 0.85);
            mctx.globalAlpha = op;
            mctx.lineCap = "round";
            mctx.lineJoin = "round";
            mctx.beginPath();
            if (d.sh === "rect") {
              if (mctx.roundRect) mctx.roundRect(sx0, sy0, sw, sh, Math.min(2, sw / 4, sh / 4));
              else mctx.rect(sx0, sy0, sw, sh);
            } else if (d.sh === "diamond") {
              mctx.moveTo(scx, sy0); mctx.lineTo(sx1, scy); mctx.lineTo(scx, sy1); mctx.lineTo(sx0, scy); mctx.closePath();
            } else if (d.sh === "ellipse") {
              mctx.ellipse(scx, scy, Math.max(0.5, sw / 2), Math.max(0.5, sh / 2), 0, 0, Math.PI * 2);
            } else if (d.sh === "line" || d.sh === "arrow") {
              const sax = ox + a.x * scale, say = oy + a.y * scale;
              const sbx = ox + b.x * scale, sby = oy + b.y * scale;
              mctx.moveTo(sax, say); mctx.lineTo(sbx, sby);
              if (d.sh === "arrow") {
                const ang = Math.atan2(sby - say, sbx - sax);
                const aL = Math.max(3, Math.min(8, Math.hypot(sbx - sax, sby - say) * 0.25));
                mctx.lineTo(sbx - aL * Math.cos(ang - 0.45), sby - aL * Math.sin(ang - 0.45));
                mctx.moveTo(sbx, sby);
                mctx.lineTo(sbx - aL * Math.cos(ang + 0.45), sby - aL * Math.sin(ang + 0.45));
              }
            }
            mctx.stroke();
            mctx.restore();
          } else if (d.p && d.p.length >= 4) {
            // Freehand strokes
            const isHighlighter = d.k === K.HIGHLIGHTER;
            mctx.save();
            mctx.strokeStyle = css(d.c, isHighlighter ? 0.35 : paintAlpha(d.k));
            mctx.lineWidth = Math.max(1, (d.s || 2) * scale * (isHighlighter ? 2 : 0.9));
            mctx.lineCap = "round";
            mctx.lineJoin = "round";
            mctx.beginPath();
            const p = d.p;
            for (let i = 0; i < p.length; i += 4) {
              const mx = ox + p[i] * scale, my = oy + p[i + 1] * scale;
              if (i === 0) mctx.moveTo(mx, my); else mctx.lineTo(mx, my);
            }
            mctx.stroke();
            mctx.restore();
          }
        } else if (d.t === "sticky") {
          const sx = ox + d.x * scale, sy = oy + d.y * scale;
          const sw = Math.max(5, (d.w || 120) * scale), sh = Math.max(5, (d.h || 120) * scale);
          mctx.save();
          mctx.fillStyle = css(d.c || "#FFF176");
          mctx.beginPath();
          if (mctx.roundRect) mctx.roundRect(sx, sy, sw, sh, 2); else mctx.rect(sx, sy, sw, sh);
          mctx.fill();
          mctx.strokeStyle = "rgba(0, 0, 0, 0.15)";
          mctx.lineWidth = 0.5;
          mctx.stroke();
          mctx.restore();
        } else if (d.t === "text") {
          const tx = ox + d.x * scale, ty = oy + d.y * scale;
          const tw = Math.max(6, (d.w || 60) * scale), th = Math.max(2, (d.s || 16) * scale * 0.7);
          mctx.save();
          mctx.fillStyle = css(d.c || "#1d1f24");
          mctx.globalAlpha = 0.65;
          mctx.beginPath();
          if (mctx.roundRect) mctx.roundRect(tx, ty, tw, th, 1); else mctx.rect(tx, ty, tw, th);
          mctx.fill();
          mctx.restore();
        } else if (d.t === "frame") {
          const fx = ox + d.x * scale, fy = oy + d.y * scale;
          const fw = Math.max(6, (d.w || 200) * scale), fh = Math.max(6, (d.h || 150) * scale);
          mctx.save();
          mctx.fillStyle = css(d.c || "rgba(0,0,0,0.03)");
          mctx.fillRect(fx, fy, fw, fh);
          mctx.strokeStyle = "rgba(105, 101, 219, 0.5)";
          mctx.lineWidth = 1;
          mctx.strokeRect(fx, fy, fw, fh);
          mctx.restore();
        } else if (d.t === "conn") {
          const e = it.ends || connEnds(it);
          mctx.save();
          mctx.strokeStyle = css(d.c || "#6965db");
          mctx.lineWidth = Math.max(1, (d.s || 2) * scale);
          mctx.beginPath();
          mctx.moveTo(ox + e.ax * scale, oy + e.ay * scale);
          mctx.lineTo(ox + e.bx * scale, oy + e.by * scale);
          mctx.stroke();
          mctx.restore();
        } else if (d.t === "img") {
          const b = it.b;
          if (b) {
            const ix = ox + b.x0 * scale, iy = oy + b.y0 * scale;
            const iw = Math.max(4, (b.x1 - b.x0) * scale), ih = Math.max(4, (b.y1 - b.y0) * scale);
            mctx.save();
            mctx.fillStyle = "rgba(128, 134, 145, 0.2)";
            mctx.strokeStyle = "rgba(128, 134, 145, 0.4)";
            mctx.lineWidth = 0.5;
            mctx.fillRect(ix, iy, iw, ih);
            mctx.strokeRect(ix, iy, iw, ih);
            mctx.restore();
          }
        }
      }
    }

    // 3. Render Active Viewport Highlight Box
    const relLeft = (camX / zoom) - s.left;
    const relTop = (camY / zoom) - s.top;
    const vx = ox + relLeft * scale;
    const vy = oy + relTop * scale;
    const vw = (W / zoom) * scale;
    const vh = (H / zoom) * scale;

    mctx.save();
    mctx.beginPath();
    mctx.rect(0, 0, cssW, cssH);
    mctx.clip(); // clip within minimap bounds

    // Translucent glass highlight
    mctx.fillStyle = isDark ? "rgba(99, 102, 241, 0.22)" : "rgba(79, 70, 229, 0.16)";
    mctx.beginPath();
    if (mctx.roundRect) mctx.roundRect(vx, vy, vw, vh, 4); else mctx.rect(vx, vy, vw, vh);
    mctx.fill();

    // Vibrant border
    mctx.strokeStyle = isDark ? "#818cf8" : "#4f46e5";
    mctx.lineWidth = 1.6;
    mctx.stroke();

    // Subtle center crosshair for navigation precision
    if (vw > 18 && vh > 18) {
      const cx = vx + vw / 2, cy = vy + vh / 2;
      mctx.strokeStyle = isDark ? "rgba(129, 140, 248, 0.5)" : "rgba(79, 70, 229, 0.5)";
      mctx.lineWidth = 1;
      mctx.beginPath();
      mctx.moveTo(cx - 3, cy); mctx.lineTo(cx + 3, cy);
      mctx.moveTo(cx, cy - 3); mctx.lineTo(cx, cy + 3);
      mctx.stroke();
    }
    mctx.restore();

    mctx.restore();

    // Cache current viewport info on mm for cursor & hit testing
    mm._vp = { ox, oy, scale, pw, ph, vx, vy, vw, vh, s, cssW, cssH };

    // Update foot badge
    const mpl = $("minimap-page-label");
    if (mpl) mpl.textContent = `Page ${slots.indexOf(s) + 1}`;
    const mzb = $("minimap-zoom-badge");
    if (mzb) mzb.textContent = Math.round(zoom / fitZoom * 100) + "%";
  }

  // ------------------------------------------------------------------ applying changes

  function applyChange(key, removeIds, put) {
    const m = pageItems(key);
    let dirty = null;
    const grow = b => { dirty = dirty ? { y0: Math.min(dirty.y0, b.y0), y1: Math.max(dirty.y1, b.y1) } : { y0: b.y0, y1: b.y1 }; };
    let onlyAdds = true;
    for (const id of removeIds) { const old = m.get(id); if (old) { m.delete(id); grow(old.b); onlyAdds = false; } }
    for (const it of put) { const old = m.get(it.id); if (old) { grow(old.b); onlyAdds = false; } m.set(it.id, it); grow(it.b); }
    if (!dirty) return;
    if (onlyAdds) put.forEach(addToTiles); else invalidate(key, dirty.y0, dirty.y1);
    refreshConnectors(key, new Set([...removeIds, ...put.map(i => i.id)]));
    if (put.some(i => i.meta) || removeIds.some(id => !/^[0-9]+$/.test(id))) setTimeout(refreshMeta, 0);
    if (sel && sel.key === key && !sel.dragging) {
      const still = sel.items.map(i => m.get(i.id)).filter(Boolean);
      if (still.length) setSelection(key, still); else clearSelection();
    }
    maybeGrow(key, put);
    schedulePagesPanel();
    scheduleMinimap(true);
    render();
  }
  /** Infinite canvas: keep GROW_MARGIN of empty paper below and to the right of everything. */
  function maybeGrow(key, put) {
    const page = pageByKey(key);
    if (!page || !page.inf || !put.length) return;
    let bottom = -Infinity, right = -Infinity;
    for (const it of put) {
      if (Number.isFinite(it.b.y1) && it.b.y1 > bottom) bottom = it.b.y1;
      if (Number.isFinite(it.b.x1) && it.b.x1 > right) right = it.b.x1;
    }
    let grew = false;
    if (bottom + GROW_MARGIN > page.h) { page.h = Math.ceil((bottom + GROW_MARGIN) / GROW_STEP) * GROW_STEP; grew = true; }
    if (right + GROW_MARGIN > page.w) { page.w = Math.ceil((right + GROW_MARGIN) / GROW_STEP) * GROW_STEP; grew = true; }
    if (!grew) return;
    relayout(); pushPages([page]);
  }
  /** Same JSON value, whatever the key order (the database returns keys in its own order). */
  function sameData(a, b) {
    if (a === b) return true;
    if (!a || !b || typeof a !== "object" || typeof b !== "object" || Array.isArray(a) !== Array.isArray(b)) return false;
    if (Array.isArray(a)) return a.length === b.length && a.every((v, i) => sameData(v, b[i]));
    const ka = Object.keys(a);
    return ka.length === Object.keys(b).length && ka.every(k => sameData(a[k], b[k]));
  }
  /** Items changed by a live edit: id → when. */
  const liveEdits = new Map();
  let recheckTimer = 0;
  function noteLiveEdits(ids) {
    const now = Date.now();
    for (const id of ids) { liveEdits.delete(id); liveEdits.set(id, now); }
    for (const [id, t] of liveEdits) { if (now - t <= OPS_GUARD_MS) break; liveEdits.delete(id); }
  }
  const isLiveEdit = id => Date.now() - (liveEdits.get(id) || 0) < OPS_GUARD_MS;
  /** [live]: rows from a collaborator's broadcast; otherwise from the database, which can be a moment behind. */
  function applyRows(rows, live = false) {
    const byPage = new Map();
    for (const r of rows) { if (!byPage.has(r.page)) byPage.set(r.page, []); byPage.get(r.page).push(r); }
    for (const [key, list] of byPage) {
      if (!pageByKey(key)) { if (!waiting.has(key)) waiting.set(key, []); waiting.get(key).push(...list); continue; }
      const m = pageItems(key), rem = [], put = [];
      for (const r of list) {
        const id = String(r.id);
        if (outbox.has(id)) { recheck = true; continue; } // ours is newer here; confirm with the server after saving
        const have = m.get(id);
        if (r.del ? !have : have && sameData(have.data, r.data)) { if (live) noteLiveEdits([id]); dropLive(id); continue; } // nothing new
        if (live) noteLiveEdits([id]);
        else if (isLiveEdit(id)) { // not saved yet when this was read: look again once it must be
          if (!recheckTimer) recheckTimer = setTimeout(() => { recheckTimer = 0; if (code) sync(); }, OPS_GUARD_MS + 500);
          continue;
        }
        if (r.del) { rem.push(id); continue; }
        if (!r.data) continue;
        try {
          put.push(makeItem(id, key, r.data));
        } catch (err) {
          console.warn("Skipped malformed item", id, err);
          continue;
        }
        dropLive(id);
      }
      applyChange(key, rem, put);
    }
  }
  /** The real item is here: stop drawing its live preview. */
  function dropLive(id) {
    for (const p of peers.values()) {
      if (p.strokes.delete(id)) renderOverlay();
      if (p.mv && p.mv.ids.has(id)) { const k = p.mv.pg; p.mv = null; invalidate(k, -1e9, 1e9); render(); }
    }
  }
  function applyPageRows(rows) {
    if (!rows.length) return;
    const growBack = [];
    for (const r of rows) {
      const i = pages.findIndex(p => p.key === r.key);
      if (r.del) { if (i >= 0) { pages.splice(i, 1); items.delete(r.key); caches.delete(r.key); if (sel && sel.key === r.key) clearSelection(); } continue; }
      const row = { key: r.key, pos: r.pos, w: r.w, h: r.h, tpl: r.tpl, paper: r.paper, inf: r.inf, bg: r.bg || null };
      if (i >= 0) {
        row.h = Math.max(row.h, pages[i].h);
        if (row.inf && pages[i].inf && pages[i].w > row.w) { row.w = pages[i].w; growBack.push(pages[i]); } // we grew wider meanwhile
        Object.assign(pages[i], row);
      } else pages.push(row);
    }
    pages.sort((a, b) => a.pos - b.pos);
    relayout();
    if (growBack.length) pushPages(growBack);
    for (const k of [...waiting.keys()]) if (pageByKey(k)) { const rs = waiting.get(k); waiting.delete(k); applyRows(rs); }
  }

  // ------------------------------------------------------------------ local edits, outbox, undo

  let saveLocalTimer = 0, saveLocalDirty = false;
  function scheduleSaveLocal() {
    saveLocalDirty = true;
    clearTimeout(saveLocalTimer);
    saveLocalTimer = setTimeout(() => {
      saveLocalTimer = 0;
      if (local) { scheduleSaveLocal(); return; }
      if (saveLocalDirty) saveLocal();
    }, 900);
  }
  function flushSaveLocal() {
    if (saveLocalTimer) { clearTimeout(saveLocalTimer); saveLocalTimer = 0; }
    if (saveLocalDirty) saveLocal();
  }
  function saveLocal() {
    saveLocalDirty = false;
    if (readOnly) return;
    if (code) {
      const allItems = [];
      for (const [pk, pm] of items) {
        for (const it of pm.values()) allItems.push({ id: it.id, page: pk, data: it.data });
      }
      boardCopies.set(code, { code, title, pages, items: allItems, updated: Date.now() });
      const recent = store.get("nt.recent", []) || [];
      const idx = recent.findIndex(r => r.code === code);
      if (idx >= 0) {
        recent[idx].updated = Date.now();
        recent[idx].pages = pages.length;
        recent[idx].title = title;
        store.set("nt.recent", recent);
      }
      return;
    }
    store.set("nt.local_pages", pages);
    const pm = items.get(pages[0]?.key || "page-1");
    const allLocal = [];
    for (const [pk, pmap] of items) for (const it of pmap.values()) allLocal.push({ id: it.id, page: pk, data: it.data });
    store.set("nt.local_items_v2", allLocal);
    if (pm) store.set("nt.local_items", [...pm.values()].map(it => ({ id: it.id, data: it.data })));
  }

  function commit(key, removed, added, record = true) {
    if (readOnly) return;
    const addedIds = new Set(added.map(i => i.id));
    applyChange(key, removed.map(i => i.id), added);
    scheduleSaveLocal();
    if (record) { undoStack.push({ key, removed, added }); if (undoStack.length > 200) undoStack.shift(); redoStack.length = 0; }
    const del = removed.filter(i => !addedIds.has(i.id) && !isLocalImg(i));
    const sendable = added.filter(i => !isLocalImg(i));
    if (code && API && KEY) {
      for (const it of sendable) outbox.set(it.id, { page: key, del: false });
      for (const it of del) outbox.set(it.id, { page: key, del: true });
      const msg = { u: me.id, pg: key, put: sendable.map(i => ({ id: i.id, data: i.data })), del: del.map(i => i.id) };
      const big = JSON.stringify(msg).length > 200000;
      const sentOps = !big && channel && channel.send("ops", msg);
      if (!sentOps && channel) channel.check();
      scheduleFlush(big || !sentOps);
    }
    updateUndo();
  }
  const isLocalImg = it => it.data.t === "img" && (String(it.data.u).startsWith("blob:") || String(it.data.u).startsWith("idb://"));
  function undo() { const a = undoStack.pop(); if (!a) return; redoStack.push(a); commit(a.key, a.added, a.removed, false); }
  function redo() { const a = redoStack.pop(); if (!a) return; undoStack.push(a); commit(a.key, a.removed, a.added, false); }
  function updateUndo() { $("undo").disabled = !undoStack.length; $("redo").disabled = !redoStack.length; }

  let flushTimer = 0, boardSyncTimer = 0, flushing = false, hintAfter = false, recheck = false;
  function scheduleBoardSync() {
    if (!code) return;
    clearTimeout(boardSyncTimer);
    if (!channel || !channel.joined) {
      broadcastUserLive("board_sync", { code, title, updated: Date.now() });
      return;
    }
    boardSyncTimer = setTimeout(() => {
      if (code) broadcastUserLive("board_sync", { code, title, updated: Date.now() });
    }, 1500);
  }
  // With the items themselves (up to a limit), so unsent edits don't depend on the copy of the whole notebook.
  function saveOutbox() {
    if (!code) return;
    let room = 300000;
    store.set("nt.outbox." + code, [...outbox].map(([id, v]) => {
      const it = !v.del && room > 0 && pageItems(v.page).get(id);
      if (!it) return [id, v];
      room -= it.data.p ? it.data.p.length * 6 : 500;
      return [id, { page: v.page, del: false, data: it.data }];
    }));
  }
  function loadOutbox() {
    outbox = new Map();
    for (const [id, v] of store.get("nt.outbox." + code, [])) {
      const m = pageItems(v.page);
      if (v.data) try { m.set(id, makeItem(id, v.page, v.data)); } catch { continue; }
      // Without the item we don't know what the edit was. Sending it would delete the item for everyone.
      if (v.del) m.delete(id); else if (!m.has(id)) continue;
      outbox.set(id, { page: v.page, del: !!v.del });
    }
  }
  function scheduleFlush(hint, delay = 250) {
    if (hint) hintAfter = true;
    saveOutbox(); clearTimeout(flushTimer); flushTimer = setTimeout(flush, delay);
  }
  async function flush() {
    if (flushing) { scheduleFlush(false, 300); return; }
    if (!code || !API || !KEY) {
      saveLocal();
      outbox.clear();
      saveOutbox();
      return;
    }
    if (!outbox.size) return;
    flushing = true;
    const snap = new Map(outbox);
    try {
      let put = [], del = [];
      const send = async () => { if (!put.length && !del.length) return; await rpc("nt_apply", { p_code: code, p_put: put, p_del: del }); put = []; del = []; };
      for (const [id, v] of snap) {
        const it = !v.del && pageItems(v.page).get(id);
        if (it && isLocalImg(it)) continue; // goes out once uploaded
        if (it) { put.push({ id, page: v.page, data: it.data }); } else del.push(id);
        if (put.length + del.length >= 150) await send();
      }
      await send();
      for (const [id, v] of snap) if (outbox.get(id) === v) outbox.delete(id);
      saveOutbox();
      if (hintAfter) { hintAfter = false; channel && channel.send("sync", { u: me.id }); }
      if (code) scheduleBoardSync();
      // Someone changed the same item while ours was unsaved: take whatever the server kept (last write wins).
      if (recheck && !outbox.size) { recheck = false; setTimeout(sync, 300); }
    } catch (e) {
      console.warn("flush failed", e);
      flushing = false; scheduleFlush(false, 2500); return;
    }
    flushing = false;
  }
  // ------------------------------------------------------------------ version history

  let preview = null; // the older version on screen, as listed by nt_versions
  async function openHistory() {
    if (!code || !channel) { toast("Version history works in shared notebooks. Use Share first.", 3000); return; }
    togglePages(false);
    $("history-panel").classList.remove("hidden");
    const list = $("hist-list");
    list.innerHTML = `<p class="muted">Loading…</p>`;
    let versions;
    try {
      if (outbox.size) await flush();
      versions = await rpc("nt_versions", { p_code: code }) || [];
    } catch (e) {
      console.warn("history", e);
      list.innerHTML = `<p class="error">Couldn't load the history. Check your connection and try again.</p>`;
      return;
    }
    list.innerHTML = versions.length ? "" : `<p class="muted">Nothing here yet.</p>`;
    let day = "";
    versions.forEach((v, i) => {
      const d = new Date(v.at), g = d.toDateString() === new Date().toDateString() ? "Today" : d.toLocaleDateString([], { weekday: "long", day: "numeric", month: "long" });
      if (g !== day) { day = g; const h = document.createElement("div"); h.className = "group-title"; h.textContent = g; list.appendChild(h); }
      const b = document.createElement("button"); b.className = "hist-item" + (i ? "" : " cur");
      const what = [v.changes ? `${v.changes} change${v.changes > 1 ? "s" : ""}` : "", v.removed > 9 ? `${v.removed} removed` : ""].filter(Boolean).join(" · ");
      b.innerHTML = `<b>${esc(d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }))}${i ? "" : " · Now"}</b><small>${esc(what || "Before the first change")}</small>`;
      b.onclick = async () => {
        if (!(i ? await showVersion(v) : await leaveVersion())) return;
        list.querySelectorAll(".hist-item").forEach(x => x.classList.toggle("cur", x === b));
      };
      list.appendChild(b);
    });
  }
  function closeHistory() {
    if ($("history-panel").classList.contains("hidden") && !preview) return;
    $("history-panel").classList.add("hidden");
    leaveVersion();
  }
  function replaceContent(st) {
    clearSelection(); closeThread();
    pages = []; items.clear(); caches.clear(); waiting.clear(); liveEdits.clear();
    applyPageRows(st.pages); applyRows(st.items);
    relayout(); render();
  }
  let versionWanted = 0; // only the last click counts
  async function showVersion(v) {
    const n = ++versionWanted;
    if (editing) closeText(true);
    try {
      if (!preview && outbox.size) await flush();
      if (!preview && outbox.size) { toast("Some changes aren't saved yet. Try again in a moment.", 3000); return false; }
      const st = await rpc("nt_version", { p_code: code, p_at: v.at });
      if (n !== versionWanted) return false;
      if (!st) throw new Error("no longer kept");
      if (!preview && outbox.size) { toast("Some changes aren't saved yet. Try again in a moment.", 3000); return false; }
      if (!preview) { flushSaveLocal(); toolBefore = tool === "shape" ? shapeKind : tool; }
      preview = v;
      setReadOnly(true); setTool("hand");
      replaceContent(st);
      document.body.classList.add("preview");
      $("preview-when").textContent = new Date(v.at).toLocaleString([], { day: "numeric", month: "short", hour: "numeric", minute: "2-digit" });
      return true;
    } catch (e) { console.warn("version", e); toast("Couldn't open this version: " + e.message, 3000); return false; }
  }
  let toolBefore = "pen";
  /** Back to the notebook as it is now. */
  async function leaveVersion() {
    const n = ++versionWanted;
    if (!preview) return true;
    try {
      const st = await rpc("nt_state", { p_code: code, p_since: null });
      if (n !== versionWanted) return false;
      if (!st) throw new Error("this notebook no longer exists");
      preview = null;
      replaceContent(st); since = st.now;
      setReadOnly(false); setTool(toolBefore);
      document.body.classList.remove("preview");
      sync(); scheduleSaveLocal();
      return true;
    } catch (e) { console.warn("version", e); toast("Couldn't load the current notebook: " + e.message, 4000); return false; }
  }
  function restoreVersion() {
    const v = preview; if (!v) return;
    modal(`<h3>Restore this version?</h3><p>The notebook goes back to ${esc($("preview-when").textContent)} for everyone in it. What is there now stays in the history, so you can return to it.</p>
      <div class="row end"><button class="link" data-a="no">Cancel</button><button class="primary" data-a="ok">Restore</button></div>`, async (a, close) => {
      if (!a) return;
      close();
      if (a !== "ok") return;
      try { await rpc("nt_restore", { p_code: code, p_at: v.at }); }
      catch (e) { toast("Couldn't restore: " + e.message, 4000); return; }
      undoStack.length = 0; redoStack.length = 0; updateUndo();
      closeHistory();
      toast("Version restored", 2000);
    });
  }

  const pageRow = p => ({ key: p.key, pos: p.pos, w: p.w, h: p.h, tpl: p.tpl, paper: p.paper, inf: p.inf, bg: p.bg || null });
  async function pushPages(list, del) {
    if (readOnly) return;
    saveLocal();
    if (!code || !API || !KEY) return;
    try {
      await rpc("nt_pages", { p_code: code, p_put: list.map(pageRow), p_del: del || [] });
      channel && channel.send("sync", { u: me.id });
      broadcastUserLive("board_sync", { code, title, updated: Date.now() });
    } catch (e) { console.warn(e); }
  }
  function newPageLike(last, extra) {
    return Object.assign({
      key: randomKey(10), pos: last ? last.pos + 1 : 0, w: last ? last.w : 1240, h: last && !last.inf ? last.h : 1754,
      tpl: last && !last.bg ? last.tpl : "LINED", paper: last ? last.paper : PAPERS[0], inf: last ? last.inf && !last.bg : false, bg: null,
    }, extra || {});
  }
  async function addPage() {
    const p = newPageLike(pages[pages.length - 1]);
    pages.push(p); relayout(); renderPagesPanel();
    await pushPages([p]);
    const s = slotOf(p.key); if (s) scrollTo(s.top * zoom - topInset());
    toast(`Page ${pages.length} added`, 1400);
  }
  async function deletePage(s = currentSlot()) {
    if (!s) return;
    if (pages.length === 1) { toast("A notebook needs at least one page"); return; }
    const ok = await confirm2(`Delete page ${slots.indexOf(s) + 1}?`, "Everything on it is removed for everyone in this notebook. This can't be undone.");
    if (!ok) return;
    const key = s.page.key;
    pages = pages.filter(p => p.key !== key); items.delete(key); caches.delete(key);
    if (sel && sel.key === key) clearSelection();
    relayout(); renderPagesPanel();
    await pushPages([], [key]);
    toast("Page deleted", 1500);
  }
  function confirm2(t, msg) {
    return new Promise(res => modal(`<h3>${esc(t)}</h3><p>${esc(msg)}</p><div class="row end"><button class="link" data-a="no">Cancel</button><button class="primary" data-a="ok">Delete</button></div>`,
      (a, close) => { if (a) { close(); res(a === "ok"); } }));
  }

  // ------------------------------------------------------------------ sync

  let syncing = false, syncAgain = false;
  async function sync() {
    if (preview) return; // the newest state is loaded when the old version is closed
    if (syncing) { syncAgain = true; return; }
    syncing = true;
    try {
      const p_since = since ? new Date(new Date(since.replace(/(\.\d{3})\d+/, "$1")).getTime() - 10000).toISOString() : null;
      const st = await rpc("nt_state", { p_code: code, p_since });
      if (preview) return;
      if (!st && readOnly) { viewEnded(); return; }
      if (!st) { toast("This shared notebook no longer exists", 0); return; }
      if (st.title && st.title !== title) setTitle(st.title);
      const serverPages = st.pages || [];
      const serverItems = st.items || [];
      if (!p_since && pages.length) {
        const livePageKeys = new Set(serverPages.map(p => p.key));
        const stalePages = pages.filter(p => !livePageKeys.has(p.key)).map(p => ({ key: p.key, del: true }));
        if (stalePages.length) applyPageRows(stalePages);
      }
      applyPageRows(serverPages);
      if (!p_since && items.size) {
        const liveIds = new Set(serverItems.map(r => String(r.id)));
        for (const [pk, pm] of items) {
          const remIds = [];
          for (const id of pm.keys()) if (!liveIds.has(id) && !outbox.has(id) && !isLiveEdit(id)) remIds.push(id);
          if (remIds.length) applyChange(pk, remIds, []);
        }
      }
      applyRows(serverItems);
      since = st.now;
      if (!p_since && code && pages.length) { const sc = code; setTimeout(() => { if (code === sc && pages.length) saveLocal(); }, 400); }
      if (outbox.size) flush();
    } catch (e) {
      console.warn("sync failed", e);
      if (!pages.length) toast("Still loading notebook — retrying…", 4000);
      setTimeout(sync, 3000);
    } finally {
      syncing = false;
      if (syncAgain) { syncAgain = false; sync(); }
    }
  }
  function setTitle(t) {
    title = t; $("title").textContent = t; document.title = t + " · NoteTaker Live";
    if (code && (readOnly || !auth.user)) {
      const rec = (store.get("nt.recent", []) || []).filter(r => r.code !== code);
      rec.unshift({ code, title: t, opened: new Date().toISOString(), ...(readOnly ? { view: true } : {}) });
      store.set("nt.recent", rec.slice(0, 50));
    }
  }

  // ------------------------------------------------------------------ realtime: peers & live

  const peers = new Map();
  let following = null;

  function onBroadcast(event, p) {
    if (!p || p.u === me.id || preview) return;
    if (event === "ops") {
      applyRows((p.put || []).map(o => ({ id: o.id, page: p.pg, data: o.data })).concat((p.del || []).map(id => ({ id, page: p.pg, del: true }))), true);
    } else if (event === "restored") { liveEdits.clear(); sync(); } // an older version is back: it replaces recent live edits too
    else if (event === "sync") sync();
    else if (event === "bye") { peers.delete(p.u); renderPeople(); render(); }
    else if (event === "react" && p.e) { floats.push(Object.assign({ t0: performance.now() }, p)); render(); }
    else if (event === "live") onLive(p);
  }
  function onLive(p) {
    let peer = peers.get(p.u);
    const fresh = !peer;
    if (!peer) peers.set(p.u, peer = { strokes: new Map(), sx: null, sy: null });
    const changedLook = peer.n !== (p.n || "Guest") || peer.c !== p.c || (p.a && peer.a !== p.a);
    peer.n = p.n || "Guest"; peer.c = p.c | 0; if (p.a) peer.a = p.a; peer.seen = Date.now();
    if (p.vp) {
      const changed = !peer.vp || peer.vp.pg !== p.vp.pg || Math.abs(peer.vp.y - p.vp.y) > 1 || Math.abs((peer.vp.x || 0) - (p.vp.x || 0)) > 1;
      peer.vp = p.vp;
      if (changed && following === p.u) followTo(peer);
      if (changed) renderPeople();
    }
    if (p.cur) { peer.cur = p.cur; peer.curAt = Date.now(); }
    if (p.act !== undefined) onActivity(peer, p.act);
    if (p.s) {
      let st = peer.strokes.get(p.s.id);
      if (!st) peer.strokes.set(p.s.id, st = { pg: p.s.pg, k: p.s.k, c: p.s.c, sz: p.s.sz, pts: [], shown: 0, ended: 0 });
      const a = p.s.p || [];
      for (let i = 0; i + 1 < a.length; i += 3) st.pts.push(a[i], a[i + 1]);
      if (st.pts.length >= 2) { peer.cur = { pg: st.pg, x: st.pts[st.pts.length - 2], y: st.pts[st.pts.length - 1] }; peer.curAt = Date.now(); }
      if (p.s.e) st.ended = Date.now();
    }
    if (fresh || changedLook) renderPeople();
    renderOverlay();
  }
  /** A peer's in-progress action: moving/resizing a selection, drawing a shape, typing. */
  function onActivity(peer, a) {
    peer.actAt = Date.now();
    if (!a || a.k !== "mv") {
      if (peer.mv) { const k = peer.mv.pg; peer.mv = null; invalidate(k, -1e9, 1e9); }
    }
    peer.sh = a && a.k === "sh" ? a : null;
    peer.cn = a && a.k === "cn" ? a : null;
    peer.fr = a && a.k === "fr" ? a : null;
    const tx = a && a.k === "tx" ? a : null;
    const was = peer.tx && peer.tx.id ? peer.tx : null;
    if (was && (!tx || tx.id !== was.id)) invalidate(was.pg, -1e9, 1e9);   // their edited text box shows again
    if (tx && tx.id && (!was || was.id !== tx.id)) invalidate(tx.pg, -1e9, 1e9); // …and hides while they type
    peer.tx = tx;
    if (a && a.k === "mv") {
      if (!peer.mv || peer.mv.pg !== a.pg || (a.ids && a.ids.join() !== [...peer.mv.ids].join())) {
        if (!a.ids) return; // wait for the message that names the items
        if (peer.mv) invalidate(peer.mv.pg, -1e9, 1e9);
        peer.mv = { pg: a.pg, ids: new Set(a.ids), m: a.m, shown: Object.assign({}, a.m) };
        invalidate(a.pg, -1e9, 1e9);
      } else peer.mv.m = a.m;
    }
  }
  function followTo(peer) {
    if (!peer.vp) return;
    const s = slotOf(peer.vp.pg); if (!s) return;
    scrollTo((s.top + peer.vp.y) * zoom - (H + topInset()) / 2, peer.vp.x != null ? (s.left + peer.vp.x) * zoom - W / 2 : null);
  }
  function setFollow(u) { following = u; renderPeople(); if (u && peers.get(u)) followTo(peers.get(u)); }
  function stopFollow() { if (following) setFollow(null); }

  function avatarEl(name, color, url, cls, tip) {
    const a = document.createElement("div");
    a.className = "avatar " + cls; a.title = tip;
    if (url) { a.style.backgroundImage = `url("${url.replace(/"/g, "")}")`; a.style.backgroundColor = css(color); }
    else { a.style.background = css(color); a.textContent = (name || "?").trim().charAt(0).toUpperCase() || "?"; }
    return a;
  }
  function renderPeople() {
    const box = $("people"); box.innerHTML = "";
    for (const [u, p] of peers) {
      const idx = p.vp ? slots.findIndex(s => s.page.key === p.vp.pg) : -1;
      const a = avatarEl(p.n, p.c, p.a, following === u ? "following" : "", `${p.n}${idx >= 0 ? " · page " + (idx + 1) : ""} — click to ${following === u ? "stop following" : "follow"}`);
      a.onclick = () => setFollow(following === u ? null : u);
      box.appendChild(a);
    }
    if (peers.size) box.appendChild(avatarEl(me.name, me.color, me.avatar, "me", `${me.name} (you)`));
    if (following && peers.get(following)) {
      const l = document.createElement("span"); l.className = "follow-label";
      l.textContent = "Following " + peers.get(following).n.split(" ")[0]; l.onclick = () => setFollow(null); box.appendChild(l);
    }
  }

  let out = null, cur = null, curDirty = false, lastVp = "", lastSent = 0, lastWebActivity = Date.now();
  function tick(force = false) {
    const now = Date.now();
    if (!force) {
      let changed = false;
      for (const [u, p] of peers) {
        if (now - p.seen > 10000) { peers.delete(u); changed = true; if (following === u) following = null; continue; }
        for (const [id, st] of p.strokes) if (st.ended && now - st.ended > 3000) { p.strokes.delete(id); render(); }
        if ((p.mv || p.sh || p.tx || p.cn || p.fr) && now - (p.actAt || 0) > 4000) { onActivity(p, null); render(); }
      }
      if (changed) { renderPeople(); render(); }
    }
    if (readOnly || !channel || !channel.joined) return;
    const s = currentSlot();
    const vp = s ? { pg: s.page.key, y: Math.round((camY + (H + topInset()) / 2) / zoom - s.top), x: Math.round((camX + W / 2) / zoom - s.left) } : null;
    const vpStr = JSON.stringify(vp);
    if (vpStr !== lastVp) lastWebActivity = now;
    const strokeNews = out && (out.p.length > out.sent || out.ended);
    if (strokeNews) lastWebActivity = now;
    const act = myActivity(), actStr = JSON.stringify(act);
    const actNews = actStr !== lastAct || (act && now - lastActAt > 1000);
    if (actNews && act) lastWebActivity = now;
    const isIdle = now - lastWebActivity > 120000;
    if (!force && !strokeNews && !curDirty && !actNews && vpStr === lastVp && now - lastSent < (isIdle ? 8000 : 3000)) return;
    const gap = now - lastSent, ending = out && out.ended;
    if (!force && !ending && (gap < (strokeNews || actNews ? LIVE_MS : 40) || channel.busy)) return;
    const msg = { u: me.id, n: me.name, c: me.color };
    if ((force || now - lastSent > 3000) && me.avatar) msg.a = me.avatar;
    if (vp && (vpStr !== lastVp || force || now - lastSent > 3000)) msg.vp = vp;
    if (curDirty && cur) msg.cur = cur;
    if (strokeNews) {
      msg.s = { id: out.id, pg: out.pg, k: out.k, c: out.c, sz: out.sz, p: out.p.slice(out.sent), e: out.ended };
      out.sent = out.p.length;
      if (out.ended) out = null;
    }
    if (actNews) {
      // The ids of moved items go out with the first message and then once a second (they can be many).
      if (act && act.k === "mv" && (act.key !== lastMvKey || now - lastIdsAt > 1000)) { act.ids = [...sel.ids]; lastIdsAt = now; lastMvKey = act.key; }
      msg.act = act ? Object.assign({}, act, { key: undefined }) : null;
      lastAct = actStr; lastActAt = now;
    }
    curDirty = false; lastVp = vpStr; lastSent = now;
    channel.send("live", msg);
  }
  let lastAct = "null", lastActAt = 0, lastIdsAt = 0, lastMvKey = "";
  const rm = m => ({ s: Math.round(m.s * 1000) / 1000, ox: r1(m.ox), oy: r1(m.oy), dx: r1(m.dx), dy: r1(m.dy) });
  function myActivity() {
    if (sel && sel.dragging && sel.m) return { k: "mv", pg: sel.key, key: sel.dragKey, m: rm(sel.m) };
    if (connDraft) { const e = draftConnEnds(connDraft); return { k: "cn", pg: connDraft.key, ax: r1(e.ax), ay: r1(e.ay), bx: r1(e.bx), by: r1(e.by), c: hexToArgb(penColor), s: Math.max(2, Math.min(penSize, 8)) }; }
    if (frameDraft) { const a = frameDraft.a, b = frameDraft.b; return { k: "fr", pg: frameDraft.key, x: r1(Math.min(a.x, b.x)), y: r1(Math.min(a.y, b.y)), w: r1(Math.abs(b.x - a.x)), h: r1(Math.abs(b.y - a.y)) }; }
    if (shapeDraft && shapeDraft.polys && shapeDraft.polys.length) return { k: "sh", pg: shapeDraft.key, kd: shapeDraft.kind, c: shapeDraft.c, sz: shapeDraft.s, fill: shapeDraft.fill, st: (shapeDraft.strokes || []).map(a => a.map(r1)) };
    if (editing) return { k: "tx", pg: editing.key, x: r1(editing.x), y: r1(editing.y), w: r1(editing.w), s: editing.size, c: editing.color, b: editing.bold, f: editing.font, v: ta.value.slice(0, 2000), id: editing.existing ? editing.existing.id : null,
      ...(editing.sticky ? { st: 1, h: r1(editing.h), ss: editing.existing.data.s } : {}) };
    return null;
  }

  // ================================================================== TOOLS & INPUT

  let tool = "pen", penKind = store.get("nt.penKind", K.BALLPOINT), shapeKind = store.get("nt.shape", "rect");
  let toolLock = store.get("nt.toolLock", false);
  let fillColor = store.get("nt.fillColor", "transparent");
  let strokeOpacity = store.get("nt.opacity", 100);
  const EXCAL_STROKES = ["#1e1e1e", "#e03131", "#2f9e44", "#1971c2", "#f08c00", "#ced4da"];
  const EXCAL_FILLS = ["transparent", "#ffc9c9", "#b2f2bb", "#a5d8ff", "#ffec99", "#e9ecef"];
  let penColor = store.get("nt.penColor", EXCAL_STROKES[0]), hlColor = store.get("nt.hlColor", HL_COLORS[0]);
  let stickyColor = store.get("nt.stickyColor", STICKY_COLORS[0]), stickySize = store.get("nt.stickySize", 150);
  if (!STICKY_SIZES.includes(stickySize)) stickySize = 150;
  let penSize = store.get("nt.penSize", 4), hlSize = store.get("nt.hlSize", 28);
  const textSize = 18;
  store.del("nt.textSize");
  let customColors = store.get("nt.customColors", []);
  let textFont = store.get("nt.textFont", 1); // new text & sticky notes: 1 = hand-drawn (Excalifont), 0 = clean
  let eraserSize = store.get("nt.eraserSize", 20);
  let local = null, shapeDraft = null, marquee = null, sel = null, selPending = null, selCache = null, flash = null;
  let panning = null, spaceDown = false, sawPen = false;
  const pointer = { x: null, y: null };
  const touches = new Map();
  let pinch = null, erasing = null;

  function penCursor(color) {
    const raw = color || (tool === "highlighter" ? hlColor : penColor);
    const c = String(raw || "#1e1e1e").replace(/[^#a-zA-Z0-9(),.% -]/g, "") || "#1e1e1e";
    const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32" viewBox="0 0 32 32">` +
      `<defs>` +
      `<linearGradient id="ng" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="#3c4654"/><stop offset="48%" stop-color="#1e252e"/><stop offset="100%" stop-color="#0f141a"/></linearGradient>` +
      `<linearGradient id="bg" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="#dd5341"/><stop offset="100%" stop-color="#b43124"/></linearGradient>` +
      `<linearGradient id="bf" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="#ffffff"/><stop offset="55%" stop-color="#fff9f8"/><stop offset="100%" stop-color="#fae2de"/></linearGradient>` +
      `</defs>` +
      `<g transform="translate(2, 30) rotate(-45)">` +
      `<path d="M 0,0.85 L 8.3,-2.95 L 31.6,-2.95 Q 33.6,-2.95 33.6,-0.95 L 33.6,2.55 Q 33.6,4.55 31.6,4.55 L 8.3,4.55 Z" fill="rgba(15,23,42,0.16)" stroke="rgba(15,23,42,0.10)" stroke-width="0.9" stroke-linejoin="round"/>` +
      `<path d="M 0,0 L 8.3,-3.65 L 31.6,-3.65 Q 33.7,-3.65 33.7,-1.55 L 33.7,1.55 Q 33.7,3.65 31.6,3.65 L 8.3,3.65 Z" fill="#ffffff" stroke="#ffffff" stroke-width="2.0" stroke-linejoin="round"/>` +
      `<path d="M 8.2,-3.05 L 31.5,-3.05 Q 33.05,-3.05 33.05,-1.5 L 33.05,1.5 Q 33.05,3.05 31.5,3.05 L 8.2,3.05 Z" fill="url(#bf)"/>` +
      `<rect x="8.2" y="-0.38" width="17.5" height="0.76" rx="0.38" fill="#d34f40" opacity="0.68"/>` +
      `<path d="M 8.2,-3.05 L 31.5,-3.05 Q 33.05,-3.05 33.05,-1.5 L 33.05,1.5 Q 33.05,3.05 31.5,3.05 L 8.2,3.05" fill="none" stroke="url(#bg)" stroke-width="1.25" stroke-linejoin="round"/>` +
      `<rect x="25.55" y="-3.05" width="1.15" height="6.1" fill="#c73f30"/>` +
      `<circle cx="29.8" cy="0" r="1.55" fill="${c}" stroke="#c73f30" stroke-width="0.7"/>` +
      `<circle cx="29.55" cy="-0.35" r="0.38" fill="#ffffff" opacity="0.7"/>` +
      `<path d="M 0,0 L 8.4,-3.68 L 8.4,3.68 Z" fill="url(#ng)" stroke="#141920" stroke-width="0.35" stroke-linejoin="round"/>` +
      `<line x1="1.4" y1="-0.42" x2="7.7" y2="-2.75" stroke="#9aa7b8" stroke-width="0.58" stroke-linecap="round" opacity="0.82"/>` +
      `</g></svg>`;
    return `url("data:image/svg+xml;base64,${btoa(svg)}") 2 30, url("pen-cursor-32.png") 2 30, crosshair`;
  }

  function updateCursor() {
    if (spaceDown || tool === "hand") { canvas.style.cursor = "grab"; return; }
    canvas.style.cursor = {
      pen: penCursor(penColor),
      highlighter: penCursor(hlColor),
      shape: "crosshair",
      rect: "crosshair",
      diamond: "crosshair",
      ellipse: "crosshair",
      arrow: "crosshair",
      line: "crosshair",
      connector: penCursor(),
      frame: penCursor(),
      hand: "grab",
      text: "text",
      eraser: "none",
      lasso: "default",
      sticky: "copy",
      comment: "copy",
      emoji: "copy"
    }[tool] || penCursor();
  }

  function updatePropsPanel() {
    const isEraser = tool === "eraser", isHl = tool === "highlighter";
    const hasFillable = ["shape", "sticky"].includes(tool) || (sel && sel.items.some(it => it.data.t === "sticky" || (it.data.t === "ink" && (it.data.sh || it.data.fill))));
    const showProps = ["pen", "highlighter", "shape", "text", "sticky", "lasso", "eraser"].includes(tool) || !!sel;
    const propsCard = $("props");
    if (propsCard) {
      propsCard.classList.toggle("hidden", !showProps);
      const sEraser = $("sec-eraser"); if (sEraser) sEraser.classList.toggle("hidden", !isEraser);
      const sStroke = $("sec-stroke"); if (sStroke) sStroke.classList.toggle("hidden", isEraser || (tool === "lasso" && !sel));
      const sFill = $("sec-fill"); if (sFill) sFill.classList.toggle("hidden", isEraser || isHl || !hasFillable);
      const sWidth = $("sec-width"); if (sWidth) sWidth.classList.toggle("hidden", isEraser);
      const sPressure = $("sec-pressure"); if (sPressure) sPressure.classList.toggle("hidden", isEraser || tool !== "pen");
      const sFont = $("sec-font"); if (sFont) sFont.classList.toggle("hidden", isEraser || (tool !== "text" && (!sel || !sel.items.some(it => it.data.t === "text" || it.data.t === "sticky"))));
      const sOpacity = $("sec-opacity"); if (sOpacity) sOpacity.classList.toggle("hidden", isEraser);
    }
  }

  function setTool(t) {
    if (readOnly) t = "hand";
    if (t !== "lasso" && sel) clearSelection();
    if (["rect", "diamond", "ellipse", "arrow", "line"].includes(t)) {
      shapeKind = t;
      store.set("nt.shape", t);
      tool = "shape";
    } else {
      tool = t;
    }

    document.querySelectorAll("#toolbar [data-tool]").forEach(b => {
      let act = false;
      if (tool === "shape") {
        act = b.dataset.tool === shapeKind;
      } else {
        act = b.dataset.tool === tool;
      }
      b.classList.toggle("active", act);
    });

    updatePropsPanel();
    updateCursor();
    $("more").classList.add("hidden");
    buildPalette(); render();
  }

  function buildPalette() {
    const sBox = $("stroke-swatches");
    const isHl = tool === "highlighter";
    const activeStroke = isHl ? hlColor : penColor;
    const swatches = isHl ? HL_COLORS : EXCAL_STROKES;
    if (sBox) {
      sBox.innerHTML = "";
      for (const c of swatches) {
        const b = document.createElement("button");
        const isActive = c.toLowerCase() === activeStroke.toLowerCase();
        b.className = "excal-swatch" + (isActive ? " active" : "");
        b.style.background = c;
        b.title = c;
        b.onclick = () => {
          if (isHl) { hlColor = c; store.set("nt.hlColor", c); }
          else { penColor = c; store.set("nt.penColor", c); }
          if (editing) { editing.color = hexToArgb(c); ta.style.color = c; }
          if (sel) recolorSelection(hexToArgb(c));
          buildPalette();
          updateCursor();
          render();
        };
        sBox.appendChild(b);
      }
      const customLabel = document.createElement("label");
      customLabel.className = "excal-swatch custom-picker";
      customLabel.title = "Custom color";
      const inp = document.createElement("input");
      inp.type = "color";
      inp.value = activeStroke;
      inp.onchange = () => {
        const c = inp.value;
        if (isHl) { hlColor = c; store.set("nt.hlColor", c); }
        else { penColor = c; store.set("nt.penColor", c); }
        if (editing) { editing.color = hexToArgb(c); ta.style.color = c; }
        if (sel) recolorSelection(hexToArgb(c));
        buildPalette();
        updateCursor();
        render();
      };
      customLabel.appendChild(inp);
      sBox.appendChild(customLabel);
    }

    const fBox = $("fill-swatches");
    if (fBox) {
      fBox.innerHTML = "";
      const selFill = sel && sel.items.find(it => it.data.fill && it.data.fill !== "transparent")?.data.fill;
      const curFill = selFill || fillColor;
      for (const c of EXCAL_FILLS) {
        const b = document.createElement("button");
        const isTrans = c === "transparent";
        const isActive = c.toLowerCase() === curFill.toLowerCase();
        b.className = "excal-swatch" + (isTrans ? " transparent" : "") + (isActive ? " active" : "");
        if (!isTrans) b.style.background = c;
        b.title = isTrans ? "Transparent" : c;
        b.onclick = () => {
          fillColor = c;
          store.set("nt.fillColor", c);
          if (sel) refillSelection(c);
          buildPalette();
          render();
        };
        fBox.appendChild(b);
      }
      const customFillLabel = document.createElement("label");
      customFillLabel.className = "excal-swatch custom-picker";
      customFillLabel.title = "Custom background";
      const inp = document.createElement("input");
      inp.type = "color";
      inp.value = (curFill && curFill !== "transparent") ? curFill : "#ffffff";
      inp.onchange = () => {
        const c = inp.value;
        fillColor = c;
        store.set("nt.fillColor", c);
        if (sel) refillSelection(c);
        buildPalette();
        render();
      };
      customFillLabel.appendChild(inp);
      fBox.appendChild(customFillLabel);
    }

    document.querySelectorAll("#stroke-widths button").forEach(b => {
      const w = b.dataset.w;
      const targetSize = isHl ? (w === "thin" ? 16 : w === "thick" ? 44 : 28) : (w === "thin" ? 2 : w === "thick" ? 8 : 4);
      const curSz = isHl ? hlSize : penSize;
      b.classList.toggle("active", isHl ? Math.abs(curSz - targetSize) < 6 : Math.abs(curSz - targetSize) < 1.5);
    });

    document.querySelectorAll("#pressure-row button").forEach(b => {
      const mode = b.dataset.pressure;
      const isDynamic = penKind === K.FOUNTAIN;
      b.classList.toggle("active", (mode === "dynamic" && isDynamic) || (mode === "uniform" && !isDynamic));
    });

    document.querySelectorAll("#font-kinds button").forEach(b => {
      b.classList.toggle("active", Number(b.dataset.font) === textFont);
    });

    const rStroke = $("rail-stroke-dot");
    if (rStroke) rStroke.style.background = penColor;
    const rFill = $("rail-fill-dot");
    if (rFill) rFill.style.background = fillColor === "transparent" ? "transparent" : fillColor;

    const opSlider = $("opacity-slider");
    const opVal = $("opacity-val");
    if (opSlider && opVal) {
      opSlider.value = strokeOpacity;
      opVal.textContent = strokeOpacity + "%";
    }

    const eSlider = $("eraser-slider");
    const eVal = $("eraser-val");
    if (eSlider && eVal) {
      eSlider.value = eraserSize;
      eVal.textContent = eraserSize + " px";
    }
    document.querySelectorAll("#eraser-sizes .opt-btn").forEach(b => {
      b.classList.toggle("active", Number(b.dataset.esize) === eraserSize);
    });
  }

  // ---------------------------------------------------------------- ink

  function canvasXY(e, rect) {
    if (e.clientX !== undefined && e.clientY !== undefined) {
      const r = rect || getCanvasRect();
      return { x: e.clientX - r.left, y: e.clientY - r.top };
    }
    return { x: e.offsetX, y: e.offsetY };
  }

  function startStroke(e) {
    const xy = canvasXY(e);
    const s = slotAt(xy.x, xy.y); if (!s) return false;
    if (channel && !channel.joined) channel.check();
    const hl = tool === "highlighter", k = hl ? K.HIGHLIGHTER : penKind;
    local = { page: s.page.key, slot: s, id: newId(), k, c: hexToArgb(hl ? hlColor : penColor), s: hl ? hlSize : penSize, op: strokeOpacity / 100, p: [], t0: e.timeStamp || performance.now() };
    out = { id: local.id, pg: local.page, k, c: local.c, sz: local.s, p: [], sent: 0, ended: false };
    addPoint({ offsetX: xy.x, offsetY: xy.y, pressure: e.pressure, pointerType: e.pointerType, timeStamp: e.timeStamp }, true);
    if (channel && channel.joined && out.p.length) tick(true);
    return true;
  }
  function addPoint(e, exact = false, deferSend = false) {
    if (!local) return;
    const pt = toPage(local.slot, e.offsetX, e.offsetY), n = local.p.length;
    const isMouse = e.pointerType === "mouse";
    const x = pt.x, y = pt.y;

    if (n >= 4) {
      const prevX = local.p[n - 4], prevY = local.p[n - 3];
      const dist = Math.hypot(x - prevX, y - prevY);
      const minDist = (isMouse ? (exact ? 0.5 : 1.0) : 0.5) / zoom;
      if (dist < minDist) return;
      // Keep the active cursor point exact (zero tip lag) while gently relaxing
      // only the previous interior vertex along smooth gentle mouse segments.
      if (isMouse && !exact && n >= 8) {
        const vx0 = prevX - local.p[n - 8], vy0 = prevY - local.p[n - 7];
        const len0 = Math.hypot(vx0, vy0);
        const maxStep = 8 / zoom;
        if (len0 > 0.01 && dist > 0.01 && len0 < maxStep && dist < maxStep) {
          const dot = (vx0 * (x - prevX) + vy0 * (y - prevY)) / (len0 * dist);
          if (dot > 0.72) {
            const mx = (local.p[n - 8] + x) * 0.5, my = (local.p[n - 7] + y) * 0.5;
            const sx = r1(prevX + (mx - prevX) * 0.22);
            const sy = r1(prevY + (my - prevY) * 0.22);
            local.p[n - 4] = sx; local.p[n - 3] = sy;
            if (out && out.p.length >= 6 && out.p.length - 6 >= out.sent) {
              out.p[out.p.length - 3] = sx; out.p[out.p.length - 2] = sy;
            }
          }
        }
      }
    }

    let pr = 0.5;
    if (e.pointerType === "pen") {
      pr = e.pressure || 0.5;
    } else {
      const now = e.timeStamp || performance.now();
      const dt = Math.max(4, now - (local.lastT || local.t0 || now));
      const segDist = n >= 4 ? Math.hypot(x - local.p[n - 4], y - local.p[n - 3]) : 0;
      const speed = (segDist * zoom) / dt;
      // Smooth dynamic pressure from screen-space speed
      const rawPr = clamp(0.68 - speed * 0.12, 0.40, 0.74);
      pr = local.lastPr ? (local.lastPr * 0.75 + rawPr * 0.25) : rawPr;
      local.lastPr = pr;
      local.lastT = now;
    }

    local.p.push(r1(x), r1(y), Math.round(pr * 100) / 100, Math.max(0, Math.round((e.timeStamp || performance.now()) - local.t0)));
    out.p.push(r1(x), r1(y), Math.round(pr * 100) / 100);
    cur = { pg: local.page, x: r1(x), y: r1(y) };
    curDirty = true;
    if (!deferSend) {
      renderOverlay();
      if (channel && channel.joined && Date.now() - lastSent >= LIVE_MS) tick(false);
    }
  }
  function endStroke(cancel) {
    const st = local; local = null;
    if (pendingRelayout) { pendingRelayout = false; relayout(); }
    if (out) {
      if (cancel && out.sent === 0) { out = null; }
      else {
        out.ended = true;
        if (channel && channel.joined) tick(true);
      }
    }
    if (!st || cancel || !st.p.length) { renderOverlay(); return; }
    for (let i = 7; i < st.p.length; i += 4) st.p[i] = Math.max(st.p[i - 4] + 1, st.p[i]);
    const itemData = { t: "ink", k: st.k, c: st.c, s: st.s, p: st.p };
    if (st.op !== undefined && st.op < 0.999) itemData.op = Math.round(st.op * 100) / 100;
    commit(st.page, [], [makeItem(st.id, st.page, itemData)]);
  }

  // ---------------------------------------------------------------- shapes

  function densify(poly) { // [[x,y]...] → flat ink points with pressure/time
    const p = []; let t = 0;
    poly.forEach((a, i) => {
      if (i === 0) { p.push(r1(a[0]), r1(a[1]), 0.6, 0); return; }
      const b = poly[i - 1], steps = Math.max(1, Math.round(Math.hypot(a[0] - b[0], a[1] - b[1]) / 4));
      for (let s = 1; s <= steps; s++) { t += 2; p.push(r1(b[0] + (a[0] - b[0]) * s / steps), r1(b[1] + (a[1] - b[1]) * s / steps), 0.6, t); }
    });
    return p;
  }
  function shapePolys(kind, a, b, square) {
    let x1 = b.x, y1 = b.y;
    if (square && kind !== "line" && kind !== "arrow") {
      const d = Math.max(Math.abs(x1 - a.x), Math.abs(y1 - a.y));
      x1 = a.x + Math.sign(x1 - a.x || 1) * d;
      y1 = a.y + Math.sign(y1 - a.y || 1) * d;
    }
    if (square && (kind === "line" || kind === "arrow")) { // snap to 45°
      const ang = Math.round(Math.atan2(y1 - a.y, x1 - a.x) / (Math.PI / 4)) * Math.PI / 4;
      const len = Math.hypot(x1 - a.x, y1 - a.y);
      x1 = a.x + Math.cos(ang) * len;
      y1 = a.y + Math.sin(ang) * len;
    }
    const x0 = a.x, y0 = a.y;
    switch (kind) {
      case "line": return [[[x0, y0], [x1, y1]]];
      case "arrow": {
        const ang = Math.atan2(y1 - y0, x1 - x0);
        const len = Math.hypot(x1 - x0, y1 - y0);
        const L = clamp(len * 0.25, 14, 50);
        const h1 = [x1 - L * Math.cos(ang - 0.45), y1 - L * Math.sin(ang - 0.45)];
        const h2 = [x1 - L * Math.cos(ang + 0.45), y1 - L * Math.sin(ang + 0.45)];
        return [[[x0, y0], [x1, y1]], [h1, [x1, y1], h2]];
      }
      case "rect": {
        const minX = Math.min(x0, x1), maxX = Math.max(x0, x1);
        const minY = Math.min(y0, y1), maxY = Math.max(y0, y1);
        return [[[minX, minY], [maxX, minY], [maxX, maxY], [minX, maxY], [minX, minY]]];
      }
      case "diamond": {
        const minX = Math.min(x0, x1), maxX = Math.max(x0, x1);
        const minY = Math.min(y0, y1), maxY = Math.max(y0, y1);
        const cx = (minX + maxX) / 2, cy = (minY + maxY) / 2;
        return [[[cx, minY], [maxX, cy], [cx, maxY], [minX, cy], [cx, minY]]];
      }
      case "triangle": return [[[(x0 + x1) / 2, y0], [x1, y1], [x0, y1], [(x0 + x1) / 2, y0]]];
      case "ellipse": {
        const minX = Math.min(x0, x1), maxX = Math.max(x0, x1);
        const minY = Math.min(y0, y1), maxY = Math.max(y0, y1);
        const cx = (minX + maxX) / 2, cy = (minY + maxY) / 2;
        const rx = (maxX - minX) / 2, ry = (maxY - minY) / 2;
        const pts = [];
        for (let i = 0; i <= 64; i++) {
          const t = i / 64 * Math.PI * 2;
          pts.push([cx + rx * Math.cos(t), cy + ry * Math.sin(t)]);
        }
        return [pts];
      }
    }
    return [];
  }
  function updateShape(e) {
    if (!shapeDraft) return;
    const s = shapeDraft.slot;
    const xy = canvasXY(e);
    const b = toPage(s, xy.x, xy.y);
    shapeDraft.b = b;
    if (s.page && s.page.inf && (b.y + GROW_MARGIN > s.page.h || b.x + GROW_MARGIN > s.page.w)) {
      if (b.y + GROW_MARGIN > s.page.h) s.page.h = Math.ceil((b.y + GROW_MARGIN) / GROW_STEP) * GROW_STEP;
      if (b.x + GROW_MARGIN > s.page.w) s.page.w = Math.ceil((b.x + GROW_MARGIN) / GROW_STEP) * GROW_STEP;
      relayout();
    }
    shapeDraft.polys = shapePolys(shapeDraft.kind, shapeDraft.a, b, e.shiftKey);
    shapeDraft.strokes = shapeDraft.polys.map(poly => poly.flat());
    cur = { pg: shapeDraft.key, x: r1(b.x), y: r1(b.y) };
    curDirty = true;
    renderOverlay();
  }
  function endShape() {
    const d = shapeDraft;
    shapeDraft = null;
    if (!d || !d.polys || !d.polys.length || !d.b) { renderOverlay(); return; }
    const dist = Math.hypot(d.b.x - d.a.x, d.b.y - d.a.y);
    if (dist < 4) { renderOverlay(); return; }

    const a = d.a, b = d.b;
    let inkPoints;
    if (d.kind === "arrow") {
      const ang = Math.atan2(b.y - a.y, b.x - a.x);
      const len = Math.hypot(b.x - a.x, b.y - a.y);
      const L = clamp(len * 0.25, 14, 50);
      const h1 = [b.x - L * Math.cos(ang - 0.45), b.y - L * Math.sin(ang - 0.45)];
      const h2 = [b.x - L * Math.cos(ang + 0.45), b.y - L * Math.sin(ang + 0.45)];
      inkPoints = densify([[a.x, a.y], [b.x, b.y], h1, [b.x, b.y], h2]);
    } else {
      inkPoints = densify(d.polys[0]);
    }

    const itemData = {
      t: "ink",
      sh: d.kind,
      k: d.k,
      c: d.c,
      s: d.s,
      fill: d.fill || "transparent",
      op: d.op !== undefined ? d.op : 1,
      p: inkPoints,
      a: { x: r1(a.x), y: r1(a.y) },
      b: { x: r1(b.x), y: r1(b.y) }
    };

    const it = makeItem(newId(), d.key, itemData);
    commit(d.key, [], [it]);
    render();
  }

  // ---------------------------------------------------------------- eraser

  let lastErase = null;

  function eraseAt(x, y) {
    const s = slotAt(x, y); if (!s) { lastErase = null; return; }
    const pt = toPage(s, x, y), r = eraserSize / zoom;
    if (!erasing || erasing.key !== s.page.key) { finishErase(); erasing = { key: s.page.key, removed: [] }; lastErase = null; }
    const fromPt = lastErase || pt;
    lastErase = pt;

    const hits = [];
    const minX = Math.min(fromPt.x, pt.x) - r;
    const maxX = Math.max(fromPt.x, pt.x) + r;
    const minY = Math.min(fromPt.y, pt.y) - r;
    const maxY = Math.max(fromPt.y, pt.y) + r;

    for (const it of pageItems(s.page.key).values()) {
      const b = it.b;
      if (maxX < b.x0 || minX > b.x1 || maxY < b.y0 || minY > b.y1) continue;
      if (it.meta) continue;
      if (it.data.t === "conn") {
        const e = it.ends || connEnds(it), dx = e.bx - e.ax, dy = e.by - e.ay, L2 = dx * dx + dy * dy || 1;
        const t = clamp(((pt.x - e.ax) * dx + (pt.y - e.ay) * dy) / L2, 0, 1);
        if (Math.hypot(pt.x - (e.ax + t * dx), pt.y - (e.ay + t * dy)) <= r + (it.data.s || 3)) hits.push(it);
        continue;
      }
      if (it.data.t !== "ink") {
        if (["text", "sticky", "emo", "rect", "diamond", "ellipse", "arrow", "line"].includes(it.data.t)) hits.push(it);
        continue;
      }
      const p = it.data.p, rr = r + it.data.s / 2;
      let hit = false;
      const dx = pt.x - fromPt.x, dy = pt.y - fromPt.y, len2 = dx * dx + dy * dy;
      for (let i = 0; i < p.length; i += 4) {
        const px = p[i], py = p[i + 1];
        if (len2 > 0) {
          const t = Math.max(0, Math.min(1, ((px - fromPt.x) * dx + (py - fromPt.y) * dy) / len2));
          const nx = fromPt.x + t * dx, ny = fromPt.y + t * dy;
          if (Math.hypot(px - nx, py - ny) <= rr) { hit = true; break; }
        } else {
          if (Math.hypot(px - pt.x, py - pt.y) <= rr) { hit = true; break; }
        }
      }
      if (hit) hits.push(it);
    }
    if (!hits.length) return;
    erasing.removed.push(...hits);
    commit(s.page.key, hits, [], false);
  }
  function finishErase() {
    lastErase = null;
    if (erasing && erasing.removed.length) { undoStack.push({ key: erasing.key, removed: erasing.removed, added: [] }); redoStack.length = 0; updateUndo(); }
    erasing = null;
  }

  // ---------------------------------------------------------------- marquee & selection

  function segDistSq(px, py, ax, ay, bx, by) {
    const dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
    if (l2 < 1e-6) return (px - ax) * (px - ax) + (py - ay) * (py - ay);
    const t = clamp(((px - ax) * dx + (py - ay) * dy) / l2, 0, 1);
    const nx = ax + t * dx - px, ny = ay + t * dy - py;
    return nx * nx + ny * ny;
  }
  function clipEdge(p, q, t) {
    if (Math.abs(p) < 1e-8) return q >= 0;
    const r = q / p;
    if (p < 0) { if (r > t[1]) return false; if (r > t[0]) t[0] = r; }
    else { if (r < t[0]) return false; if (r < t[1]) t[1] = r; }
    return true;
  }
  function segIntersectsBox(ax, ay, bx, by, x0, y0, x1, y1) {
    if ((ax >= x0 && ax <= x1 && ay >= y0 && ay <= y1) || (bx >= x0 && bx <= x1 && by >= y0 && by <= y1)) return true;
    if ((ax < x0 && bx < x0) || (ax > x1 && bx > x1) || (ay < y0 && by < y0) || (ay > y1 && by > y1)) return false;
    const dx = bx - ax, dy = by - ay, t = [0, 1];
    return clipEdge(-dx, ax - x0, t) && clipEdge(dx, x1 - ax, t) && clipEdge(-dy, ay - y0, t) && clipEdge(dy, y1 - ay, t);
  }
  function shapeEdges(d) {
    const a = d.a, b = d.b;
    const x0 = Math.min(a.x, b.x), y0 = Math.min(a.y, b.y), x1 = Math.max(a.x, b.x), y1 = Math.max(a.y, b.y);
    const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
    if (d.sh === "rect") return [[x0, y0, x1, y0], [x1, y0, x1, y1], [x1, y1, x0, y1], [x0, y1, x0, y0]];
    if (d.sh === "diamond") return [[cx, y0, x1, cy], [x1, cy, cx, y1], [cx, y1, x0, cy], [x0, cy, cx, y0]];
    if (d.sh === "line") return [[a.x, a.y, b.x, b.y]];
    if (d.sh === "arrow") {
      const ang = Math.atan2(b.y - a.y, b.x - a.x), len = Math.hypot(b.x - a.x, b.y - a.y);
      const L = clamp(len * 0.25, 14, 50);
      return [
        [a.x, a.y, b.x, b.y],
        [b.x, b.y, b.x - L * Math.cos(ang - 0.45), b.y - L * Math.sin(ang - 0.45)],
        [b.x, b.y, b.x - L * Math.cos(ang + 0.45), b.y - L * Math.sin(ang + 0.45)]
      ];
    }
    return null;
  }
  function boxIntersectsItem(box, it) {
    const b = it.b;
    if (b.x1 < box.x0 || b.x0 > box.x1 || b.y1 < box.y0 || b.y0 > box.y1) return false;
    if (b.x0 >= box.x0 && b.x1 <= box.x1 && b.y0 >= box.y0 && b.y1 <= box.y1) return true;
    const d = it.data;
    if (d.t === "frame") {
      return box.x1 >= d.x && box.x0 <= d.x + d.w && box.y1 >= d.y - 44 && box.y0 <= d.y;
    }
    if (d.t === "conn") {
      const e = it.ends || connEnds(it), r = (d.s || 3) / 2 + 4;
      return segIntersectsBox(e.ax, e.ay, e.bx, e.by, box.x0 - r, box.y0 - r, box.x1 + r, box.y1 + r);
    }
    if (d.t === "ink") {
      const r = (d.s || 4) / 2;
      const ex0 = box.x0 - r, ey0 = box.y0 - r, ex1 = box.x1 + r, ey1 = box.y1 + r;
      if (d.sh && d.a && d.b) {
        const x0 = Math.min(d.a.x, d.b.x), y0 = Math.min(d.a.y, d.b.y), x1 = Math.max(d.a.x, d.b.x), y1 = Math.max(d.a.y, d.b.y);
        const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
        const filled = d.fill && d.fill !== "transparent" && d.sh !== "line" && d.sh !== "arrow";
        if (filled) {
          if (d.sh === "rect") return true;
          if (d.sh === "ellipse") {
            const rx = Math.max(0.5, (x1 - x0) / 2 + r), ry = Math.max(0.5, (y1 - y0) / 2 + r);
            const nx = clamp(cx, box.x0, box.x1) - cx, ny = clamp(cy, box.y0, box.y1) - cy;
            return (nx * nx) / (rx * rx) + (ny * ny) / (ry * ry) <= 1;
          }
          if (d.sh === "diamond") {
            const hw = Math.max(0.5, (x1 - x0) / 2 + r), hh = Math.max(0.5, (y1 - y0) / 2 + r);
            const px = clamp(cx, box.x0, box.x1), py = clamp(cy, box.y0, box.y1);
            if (Math.abs(px - cx) / hw + Math.abs(py - cy) / hh <= 1) return true;
            for (const s of shapeEdges(d)) if (segIntersectsBox(s[0], s[1], s[2], s[3], ex0, ey0, ex1, ey1)) return true;
            return false;
          }
        }
        const edges = shapeEdges(d);
        if (edges) {
          for (const s of edges) if (segIntersectsBox(s[0], s[1], s[2], s[3], ex0, ey0, ex1, ey1)) return true;
          return false;
        }
      }
      const p = d.p;
      if (!p || p.length < 4) return false;
      if (p.length < 8) return p[0] >= ex0 && p[0] <= ex1 && p[1] >= ey0 && p[1] <= ey1;
      for (let i = 0; i + 5 < p.length; i += 4) {
        if (segIntersectsBox(p[i], p[i + 1], p[i + 4], p[i + 5], ex0, ey0, ex1, ey1)) return true;
      }
      return false;
    }
    return true;
  }
  function finishMarquee(cancelled) {
    const mq = marquee; marquee = null;
    if (!mq || cancelled) { renderOverlay(); return; }
    if (!mq.active) {
      if (!mq.clearedSel) {
        const pt = toPage(mq.slot, mq.curScreen.x, mq.curScreen.y);
        const hit = pickAt(mq.slot, pt);
        if (hit) { setSelection(mq.key, [hit]); return; }
      }
      renderOverlay();
      return;
    }
    const ax = mq.startDocX - mq.slot.left, ay = mq.startDocY - mq.slot.top;
    const b = toPage(mq.slot, mq.curScreen.x, mq.curScreen.y);
    const box = { x0: Math.min(ax, b.x), y0: Math.min(ay, b.y), x1: Math.max(ax, b.x), y1: Math.max(ay, b.y) };
    if (box.x1 - box.x0 < 1 && box.y1 - box.y0 < 1) { renderOverlay(); return; }
    const hits = [];
    for (const it of pageItems(mq.key).values()) {
      if (it.meta) continue;
      if (boxIntersectsItem(box, it)) hits.push(it);
    }
    if (hits.length) setSelection(mq.key, hits); else renderOverlay();
  }
  function tapInsideSelection(sx, sy) {
    if (!sel) return;
    const ss = slotOf(sel.key); if (!ss) return;
    const pt = toPage(ss, sx, sy);
    const hit = pickAt(ss, pt);
    if (!hit) return;
    if (sel.items.length === 1 && sel.items[0].id === hit.id) return;
    setSelection(sel.key, [hit]);
  }
  function clearSelCache() {
    if (selCache && selCache.canvas) { selCache.canvas.width = 0; selCache.canvas.height = 0; }
    selCache = null;
  }
  function getSelSorted() {
    if (!sel) return [];
    if (!sel.sorted) sel.sorted = sorted(sel.items.slice());
    return sel.sorted;
  }
  function getSelCache(page, mode) {
    if (!sel || !page || !sel.items.length) return null;
    const dark = isDark(page.paper);
    if (selCache && selCache.key === sel.dragKey && selCache.dark === dark) return selCache;
    clearSelCache();
    let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
    for (const it of sel.items) { x0 = Math.min(x0, it.b.x0); y0 = Math.min(y0, it.b.y0); x1 = Math.max(x1, it.b.x1); y1 = Math.max(y1, it.b.y1); }
    if (!Number.isFinite(x0)) return null;
    const pad = 56;
    x0 -= pad; y0 -= pad; x1 += pad; y1 += pad;
    const bw = Math.max(1, x1 - x0), bh = Math.max(1, y1 - y0);
    const oversample = mode === "scale" ? 2.5 : 1.0;
    const MAX_DIM = 2048;
    const scale = Math.max(0.25, Math.min(zoom * dpr * oversample, MAX_DIM / bw, MAX_DIM / bh));
    const cw = Math.max(1, Math.ceil(bw * scale)), ch = Math.max(1, Math.ceil(bh * scale));
    const c = document.createElement("canvas");
    c.width = cw; c.height = ch;
    const g = c.getContext("2d");
    g.setTransform(scale, 0, 0, scale, -x0 * scale, -y0 * scale);
    for (const it of getSelSorted()) {
      try { drawItem(g, it, dark); } catch (_) {}
    }
    selCache = { key: sel.dragKey, canvas: c, x0, y0, w: bw, h: bh, scale, dark };
    return selCache;
  }
  function setSelection(key, list) {
    clearSelCache();
    selPending = null;
    let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
    for (const it of list) { x0 = Math.min(x0, it.b.x0); y0 = Math.min(y0, it.b.y0); x1 = Math.max(x1, it.b.x1); y1 = Math.max(y1, it.b.y1); }
    sel = { key, items: list, ids: new Set(list.map(i => i.id)), box: { x0, y0, x1, y1 }, dragging: false, m: null, sorted: null };
    updatePropsPanel(); buildSelColors(); placeSelbar(); renderOverlay();
  }
  function clearSelection() {
    clearSelCache();
    selPending = null;
    sel = null;
    $("selbar").classList.add("hidden");
    updatePropsPanel();
    renderOverlay();
  }
  function selScreenRect() {
    if (!sel) return null;
    const s = slotOf(sel.key); if (!s) return null;
    const m = sel.m || { s: 1, ox: 0, oy: 0, dx: 0, dy: 0 }, b = sel.box;
    const X = x => m.ox + (x - m.ox) * m.s + m.dx, Y = y => m.oy + (y - m.oy) * m.s + m.dy;
    const a = toScreen(s, X(b.x0), Y(b.y0)), c = toScreen(s, X(b.x1), Y(b.y1));
    return { x: a.x - 6, y: a.y - 6, w: (c.x - a.x) + 12, h: (c.y - a.y) + 12 };
  }
  function placeSelbar() {
    const bar = $("selbar");
    const r = selScreenRect();
    if (!r || (sel && sel.dragging)) { bar.classList.add("hidden"); return; }
    bar.classList.remove("hidden");
    const bw = bar.offsetWidth, bh = bar.offsetHeight;
    const inset = topInset();
    let y = r.y - bh - 10; if (y < inset) y = r.y + r.h + 10;
    const px = Math.round(clamp(r.x + r.w / 2 - bw / 2, 8, W - bw - 8));
    const py = Math.round(clamp(y, inset, H - bh - 70));
    bar.style.transform = `translate3d(${px}px, ${py}px, 0)`;
  }
  function buildSelColors() {
    const hasSticky = sel && sel.items.some(it => it.data.t === "sticky");
    const hasInk = sel && sel.items.some(it => it.data.t === "ink" && it.data.k !== K.HIGHLIGHTER);
    const hasText = sel && sel.items.some(it => it.data.t === "text" || it.data.t === "sticky");
    document.querySelectorAll("#selbar .ink-only").forEach(e => e.classList.toggle("hidden", !hasInk));
    document.querySelectorAll("#selbar .text-only").forEach(e => e.classList.toggle("hidden", !hasText));
    document.querySelectorAll("#selbar .sticky-only").forEach(e => e.classList.toggle("hidden", !hasSticky));
    const szVal = $("sel-size-val");
    if (szVal) {
      const anyT = sel && sel.items.find(it => it.data.t === "text" || it.data.t === "sticky");
      szVal.textContent = anyT ? Math.round(anyT.data.s || 18) : "18";
    }
    const boldBtn = document.querySelector('[data-sel="bold"]');
    if (boldBtn) {
      const isBold = sel && sel.items.some(it => it.data.t === "text" && it.data.b);
      boldBtn.classList.toggle("active", !!isBold);
    }
    const sb = $("sel-sticky"); sb.innerHTML = "";
    if (hasSticky) for (const c of STICKY_COLORS) {
      const b = document.createElement("button"); b.className = "swatch sq"; b.style.background = css(c); b.title = "Sticky colour";
      b.onclick = () => recolorSelection(c, true); sb.appendChild(b);
    }
    const box = $("sel-colors"); box.innerHTML = "";
    for (const c of PEN_COLORS.concat(customColors)) {
      const b = document.createElement("button"); b.className = "swatch"; b.style.background = c; b.title = "Recolour";
      b.onclick = () => recolorSelection(hexToArgb(c)); box.appendChild(b);
    }
  }
  /** Topmost item under page point pt (frames by header/border unless body fallback allowed). */
  function pickAt(s, pt, opts) {
    let best = null, frame = null;
    const headerOnly = !!(opts && opts.headerOnly);
    const m = 8 / zoom;
    for (const it of pageItems(s.page.key).values()) {
      if (it.meta) continue;
      const b = it.b;
      if (pt.x < b.x0 - m || pt.x > b.x1 + m || pt.y < b.y0 - m || pt.y > b.y1 + m) continue;
      if (it.data.t === "frame") {
        const d = it.data;
        if (pt.y < d.y) return it;
        const nearEdge = Math.abs(pt.x - d.x) <= m || Math.abs(pt.x - (d.x + d.w)) <= m || Math.abs(pt.y - (d.y + d.h)) <= m;
        if (nearEdge || !headerOnly) { if (!frame) frame = it; }
        continue;
      }
      if (it.data.t === "ink") {
        const d = it.data, rr = (d.s || 4) / 2 + 10 / zoom, rr2 = rr * rr;
        if (d.sh && d.a && d.b) {
          const x0 = Math.min(d.a.x, d.b.x), y0 = Math.min(d.a.y, d.b.y), x1 = Math.max(d.a.x, d.b.x), y1 = Math.max(d.a.y, d.b.y);
          const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
          const filled = d.fill && d.fill !== "transparent" && d.sh !== "line" && d.sh !== "arrow";
          let hit = false;
          if (filled) {
            if (d.sh === "rect") hit = pt.x >= x0 - rr && pt.x <= x1 + rr && pt.y >= y0 - rr && pt.y <= y1 + rr;
            else if (d.sh === "diamond") hit = Math.abs(pt.x - cx) / (Math.max(0.5, (x1 - x0) / 2) + rr) + Math.abs(pt.y - cy) / (Math.max(0.5, (y1 - y0) / 2) + rr) <= 1;
            else if (d.sh === "ellipse") { const nx = (pt.x - cx) / (Math.max(0.5, (x1 - x0) / 2) + rr), ny = (pt.y - cy) / (Math.max(0.5, (y1 - y0) / 2) + rr); hit = nx * nx + ny * ny <= 1; }
          } else {
            const edges = shapeEdges(d);
            if (edges) { for (const s0 of edges) if (segDistSq(pt.x, pt.y, s0[0], s0[1], s0[2], s0[3]) <= rr2) { hit = true; break; } }
            else if (d.p) { for (let i = 0; i + 5 < d.p.length; i += 4) if (segDistSq(pt.x, pt.y, d.p[i], d.p[i + 1], d.p[i + 4], d.p[i + 5]) <= rr2) { hit = true; break; } }
          }
          if (!hit) continue;
        } else {
          const p = d.p;
          if (!p || p.length < 4) continue;
          let near = false;
          if (p.length < 8) near = Math.hypot(p[0] - pt.x, p[1] - pt.y) <= rr;
          else for (let i = 0; i + 5 < p.length; i += 4) if (segDistSq(pt.x, pt.y, p[i], p[i + 1], p[i + 4], p[i + 5]) <= rr2) { near = true; break; }
          if (!near) continue;
        }
      }
      if (it.data.t === "conn") {
        const e = it.ends || connEnds(it), rr = 12 / zoom + (it.data.s || 3);
        if (segDistSq(pt.x, pt.y, e.ax, e.ay, e.bx, e.by) > rr * rr) continue;
      }
      if (!best || zOrder(it) > zOrder(best) || (zOrder(it) === zOrder(best) && it.n > best.n)) best = it;
    }
    return best || frame;
  }
  function beginSelDrag(mode, pt, opts) {
    selPending = null;
    // Moving a frame takes everything inside it along.
    if (mode === "move" && sel.items.some(it => it.data.t === "frame")) {
      for (const f of sel.items.filter(it => it.data.t === "frame")) {
        const d = f.data;
        for (const it of pageItems(sel.key).values()) {
          if (it.meta || sel.ids.has(it.id) || it.data.t === "conn") continue;
          if (it.b.x0 >= d.x - 2 && it.b.x1 <= d.x + d.w + 2 && it.b.y0 >= d.y - 2 && it.b.y1 <= d.y + d.h + 8) { sel.items.push(it); sel.ids.add(it.id); }
        }
      }
      let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
      for (const it of sel.items) { x0 = Math.min(x0, it.b.x0); y0 = Math.min(y0, it.b.y0); x1 = Math.max(x1, it.b.x1); y1 = Math.max(y1, it.b.y1); }
      sel.box = { x0, y0, x1, y1 };
      sel.sorted = null;
    }
    clearSelCache();
    sel.dragging = true; sel.start = pt; sel.dragKey = randomKey(6);
    sel.curScreen = null;
    if (mode === "text-width" && sel.items.length === 1 && sel.items[0].data.t === "text") {
      const it = sel.items[0];
      sel.mode = "text-width";
      sel.textOrig = Object.assign({}, it.data);
      sel.widthGrabDx = (it.data.x + it.data.w) - pt.x;
    } else {
      sel.mode = mode;
      sel.textOrig = null;
    }
    const ox = sel.box.x0, oy = sel.box.y0;
    if (sel.mode === "scale") {
      const r = (opts && opts.r) || selScreenRect();
      const ss = slotOf(sel.key);
      const hx0 = (r && ss) ? toPage(ss, r.x + r.w, r.y + r.h) : { x: sel.box.x1, y: sel.box.y1 };
      sel.scaleGrabDx = hx0.x - pt.x;
      sel.scaleGrabDy = hx0.y - pt.y;
      sel.scaleStartDist = Math.max(1e-3, Math.hypot(hx0.x - ox, hx0.y - oy));
    }
    sel.m = { s: 1, ox, oy, dx: 0, dy: 0 };
    if (sel.mode !== "text-width") getSelCache(pageByKey(sel.key), sel.mode);
    invalidate(sel.key, sel.box.y0, sel.box.y1);
    $("selbar").classList.add("hidden"); render();
  }
  function moveSelDrag(pt) {
    if (sel.mode === "text-width") {
      const it = sel.items[0];
      const newW = clamp(r1(pt.x + (sel.widthGrabDx || 0) - it.data.x), 60, 2400);
      if (newW !== it.data.w) {
        it.data.w = newW;
        measure(it);
        sel.box = Object.assign({}, it.b);
      }
      renderOverlay();
      return;
    }
    const m = sel.m;
    if (sel.mode === "move") { m.dx = pt.x - sel.start.x; m.dy = pt.y - sel.start.y; }
    else {
      const curX = Math.max(0, pt.x + sel.scaleGrabDx - m.ox);
      const curY = Math.max(0, pt.y + sel.scaleGrabDy - m.oy);
      m.s = clamp(Math.hypot(curX, curY) / sel.scaleStartDist, 0.1, 20);
    }
    renderOverlay();
  }
  function endSelDrag(cancelled) {
    stopAutoScroll();
    clearSelCache();
    if (sel.mode === "text-width") {
      const orig = sel.textOrig, it = sel.items[0];
      sel.dragging = false; sel.mode = null; sel.textOrig = null;
      if (cancelled && orig) {
        Object.assign(it.data, orig); measure(it); sel.box = Object.assign({}, it.b);
        invalidate(sel.key, it.b.y0, it.b.y1); placeSelbar(); render(); return;
      }
      if (!orig || Math.abs(it.data.w - orig.w) < 1) {
        invalidate(sel.key, it.b.y0, it.b.y1); placeSelbar(); render(); return;
      }
      const oldItem = makeItem(it.id, it.page, orig);
      const nextItem = makeItem(it.id, it.page, Object.assign({}, it.data));
      commit(sel.key, [oldItem], [nextItem]);
      return;
    }
    const m = sel.m; sel.dragging = false; sel.m = null;
    const oldKey = sel.key, origSlot = slotOf(oldKey);
    if (cancelled || !m || (Math.abs(m.dx) < 0.5 && Math.abs(m.dy) < 0.5 && Math.abs(m.s - 1) < 0.002)) {
      invalidate(oldKey, sel.box.y0, sel.box.y1); placeSelbar(); render(); return;
    }
    const old = sel.items;
    if (sel.mode === "move" && origSlot) {
      const cx = (sel.box.x0 + sel.box.x1) / 2 + m.dx, cy = (sel.box.y0 + sel.box.y1) / 2 + m.dy;
      const docCy = origSlot.top + cy, sp = toScreen(origSlot, cx, cy);
      const targetSlot = slotAt(sp.x, sp.y) || slots.find(s => docCy >= s.top - GAP / 2 && docCy <= s.top + s.page.h + GAP / 2);
      if (targetSlot && targetSlot.page.key !== oldKey) {
        const dx = m.dx + origSlot.left - targetSlot.left, dy = m.dy + origSlot.top - targetSlot.top;
        const moved = old.map(it => makeItem(it.id, targetSlot.page.key, transformData(it.data, 1, m.ox, m.oy, dx, dy)));
        clearSelection();
        commit(oldKey, old, []);
        commit(targetSlot.page.key, [], moved);
        setSelection(targetSlot.page.key, moved);
        return;
      }
    }
    const moved = old.map(it => makeItem(it.id, oldKey, transformData(it.data, m.s, m.ox, m.oy, m.dx, m.dy)));
    commit(oldKey, old, moved);
  }
  function deleteSelection() { if (!sel) return; const s = sel; clearSelection(); commit(s.key, s.items, []); }
  function duplicateSelection() {
    if (!sel) return;
    const copies = sel.items.map(it => makeItem(newId(), sel.key, transformData(it.data, 1, 0, 0, 30, 30)));
    commit(sel.key, [], copies); setSelection(sel.key, copies);
  }
  // ---------------------------------------------------------------- clipboard
  // Copied items go to the system clipboard as HTML carrying the items (so they paste into another
  // tab, window or notebook) plus plain text (so typed text pastes into other apps), and to
  // localStorage as a fallback. Paste accepts our items, images and plain text from anywhere.

  const CLIP_ATTR = "data-notetaker-clip";
  const b64e = s => btoa(unescape(encodeURIComponent(s)));
  const b64d = s => decodeURIComponent(escape(atob(s)));
  function clipPayload() {
    if (!sel) return null;
    const b = sel.box, cx = (b.x0 + b.x1) / 2, cy = (b.y0 + b.y1) / 2;
    return { v: 1, items: sel.items.filter(it => !it.meta).map(it => Object.assign(transformData(it.data, 1, 0, 0, -cx, -cy), { _id: it.id })) };
  }
  function clipText(payload) {
    const t = payload.items.filter(d => (d.t === "text" || d.t === "sticky") && d.v).map(d => d.v).join("\n\n");
    return t || `${payload.items.length} item${payload.items.length > 1 ? "s" : ""} from NoteTaker`;
  }
  const clipHtml = (payload, text) => `<span ${CLIP_ATTR}="${b64e(JSON.stringify(payload))}">${esc(text)}</span>`;
  function remember(payload) { store.set("nt.clip", payload); store.set("nt.clipText", clipText(payload)); }
  function copiedToast(n, cut) { toast(`${cut ? "Cut" : "Copied"} ${n} item${n > 1 ? "s" : ""} — paste with Ctrl+V, right-click or the paste button`, 2200); }

  /** Copy/Cut buttons (no keyboard event): async clipboard API, localStorage as fallback. */
  async function copySelection(cut) {
    const payload = clipPayload(); if (!payload) return;
    remember(payload);
    const text = clipText(payload);
    try {
      await navigator.clipboard.write([new ClipboardItem({
        "text/html": new Blob([clipHtml(payload, text)], { type: "text/html" }),
        "text/plain": new Blob([text], { type: "text/plain" }),
      })]);
    } catch { try { await navigator.clipboard.writeText(text); } catch { /* localStorage still has it */ } }
    copiedToast(payload.items.length, cut);
    if (cut) deleteSelection();
  }
  const cutSelection = () => copySelection(true);

  async function copySelectionImage() {
    if (!sel) return;
    const page = pageByKey(sel.key), b = sel.box, pad = 12, scale = 2;
    const c = document.createElement("canvas");
    c.width = Math.max(1, Math.round((b.x1 - b.x0 + pad * 2) * scale)); c.height = Math.max(1, Math.round((b.y1 - b.y0 + pad * 2) * scale));
    const g = c.getContext("2d");
    g.fillStyle = css(page.paper); g.fillRect(0, 0, c.width, c.height);
    g.setTransform(scale, 0, 0, scale, -(b.x0 - pad) * scale, -(b.y0 - pad) * scale);
    const list = sorted(sel.items.slice()), dark = isDark(page.paper);
    // Start the write right away (still inside the click) and hand it the picture as a promise.
    const blob = (async () => {
      await imagesReady(list.filter(it => it.data.t === "img").map(it => it.data.u));
      for (const it of list) drawItem(g, it, dark);
      return new Promise(r => c.toBlob(r, "image/png"));
    })();
    try {
      await navigator.clipboard.write([new ClipboardItem({ "image/png": blob })]);
      toast("Copied as a picture — paste it into chat, docs or another app", 2500);
    } catch (e) { toast("This browser didn't allow copying a picture: " + e.message, 4000); }
  }

  /** Where pasted things go: [at] (screen point), else the mouse, else the middle of the view. */
  function pasteTarget(at) {
    const p = at || (pointer.x != null ? pointer : null);
    const s = (p && slotAt(p.x, p.y)) || currentSlot();
    if (!s) return null;
    const c = p && slotAt(p.x, p.y) === s ? toPage(s, p.x, p.y) : toPage(s, W / 2, (H + topInset()) / 2);
    return { s, x: clamp(c.x, 0, s.page.w), y: clamp(c.y, 0, s.page.h) };
  }
  /** Adds copies of item data (offset by dx, dy) with fresh ids; connectors keep pointing at the copied items. */
  function pasteItemsAt(s, items, dx, dy) {
    const ids = new Map();
    for (const d of items) if (d._id) ids.set(d._id, newId());
    const list = items.map(d => {
      const nd = transformData(d, 1, 0, 0, dx, dy);
      const id = (d._id && ids.get(d._id)) || newId();
      delete nd._id;
      if (nd.t === "conn") for (const end of ["a", "b"]) { const e = Object.assign({}, nd[end]); if (e.id) { if (ids.has(e.id)) e.id = ids.get(e.id); else delete e.id; } nd[end] = e; }
      return makeItem(id, s.page.key, nd);
    });
    commit(s.page.key, [], list);
    list.filter(it => it.data.t === "conn").forEach(measure);
    refreshConnectors(s.page.key, new Set(list.map(i => i.id)));
    if (tool === "lasso") setSelection(s.page.key, list);
    return list;
  }
  function pasteItems(items, at) {
    const t = pasteTarget(at); if (!t || !items || !items.length) return false;
    const list = pasteItemsAt(t.s, items, t.x, t.y);
    toast(`Pasted ${list.length} item${list.length > 1 ? "s" : ""}`, 1500);
    return true;
  }
  function pasteText(text, at) {
    const t = pasteTarget(at); if (!t) return false;
    const page = t.s.page, size = textSize;
    measureCtx.font = FONT({ s: size, b: false, f: textFont ? 1 : 0 });
    const longest = Math.max(...text.split("\n").map(l => measureCtx.measureText(l).width));
    const w = clamp(longest + 16, 120, Math.min(page.w - 80, 680));
    const x = clamp(t.x - w / 2, 40, Math.max(40, page.w - w - 40));
    const it = makeItem(newId(), page.key, Object.assign({ t: "text", x: r1(x), y: r1(clamp(t.y - size, 0, page.h - size)), w: r1(w), s: size, c: hexToArgb(penColor), b: false, v: text.slice(0, 20000) }, textFont ? { f: 1 } : {}));
    commit(page.key, [], [it]);
    if (tool === "lasso") setSelection(page.key, [it]);
    toast("Pasted text — double-click it to edit", 1800);
    return true;
  }
  /** Decides what a clipboard holds: our items, an image, or plain text. */
  function pasteData({ html, text, image }, at) {
    const m = html && html.match(new RegExp(CLIP_ATTR + '="([^"]+)"'));
    if (m) { try { const p = JSON.parse(b64d(m[1])); if (p && p.items) return pasteItems(p.items, at); } catch { } }
    if (image) { insertImageFile(image, at); return true; }
    const local = store.get("nt.clip", null);
    if (text && text.trim()) {
      // Some apps keep only the text; if it's what we copied, paste the real items.
      if (local && text === store.get("nt.clipText", null)) return pasteItems(local.items, at);
      return pasteText(text.replace(/\s+$/, ""), at);
    }
    if (local) return pasteItems(local.items, at);
    toast("Nothing to paste — copy something first", 2000);
    return false;
  }
  /** Paste button / menu: reads the system clipboard (asks permission once), else our own copy. */
  async function paste(at) {
    try {
      const items = await navigator.clipboard.read();
      const data = {};
      for (const ci of items) {
        if (ci.types.includes("text/html") && !data.html) data.html = await (await ci.getType("text/html")).text();
        if (ci.types.includes("text/plain") && !data.text) data.text = await (await ci.getType("text/plain")).text();
        const imgType = ci.types.find(t => t.startsWith("image/"));
        if (imgType && !data.image) { const b = await ci.getType(imgType); data.image = new File([b], "pasted." + imgType.split("/")[1], { type: imgType }); }
      }
      return pasteData(data, at);
    } catch {
      const local = store.get("nt.clip", null);
      if (local) return pasteItems(local.items, at);
      toast("Allow clipboard access, or press Ctrl+V to paste", 3000);
      return false;
    }
  }
  function selectAllOnPage() {
    const s = currentSlot(); if (!s) return;
    const list = [...pageItems(s.page.key).values()];
    if (!list.length) { toast("This page is empty", 1500); return; }
    setTool("lasso"); setSelection(s.page.key, list);
  }

  // right-click / long-press menu
  function openContext(x, y) {
    if (readOnly) return;
    const box = $("ctx");
    const has = !!sel, local = !!store.get("nt.clip", null);
    const row = (act, label, key, cls) => `<button data-ctx="${act}" class="${cls || ""}">${label}${key ? `<span class="key">${key}</span>` : ""}</button>`;
    box.innerHTML = row("paste", "Paste here", "Ctrl+V") +
      (has ? row("copy", "Copy", "Ctrl+C") + row("cut", "Cut", "Ctrl+X") + row("duplicate", "Duplicate", "Ctrl+D") +
        row("image", "Copy as picture") + row("delete", "Delete", "Del", "danger") : "") +
      `<hr>` + row("select-all", "Select everything on this page", "Ctrl+A") + (local && !has ? "" : "");
    box.classList.remove("hidden");
    const bw = box.offsetWidth, bh = box.offsetHeight;
    box.style.left = clamp(x, 8, W - bw - 8) + "px"; box.style.top = clamp(y, 8, H - bh - 8) + "px";
    box.dataset.x = x; box.dataset.y = y;
  }
  const closeContext = () => $("ctx").classList.add("hidden");
  $("ctx").addEventListener("click", e => {
    const b = e.target.closest("button"); if (!b) return;
    const box = $("ctx"), at = { x: Number(box.dataset.x), y: Number(box.dataset.y) };
    closeContext();
    ({ paste: () => paste(at), copy: () => copySelection(false), cut: cutSelection, duplicate: duplicateSelection,
      image: copySelectionImage, delete: deleteSelection, "select-all": selectAllOnPage })[b.dataset.ctx]();
  });
  canvas.addEventListener("contextmenu", e => {
    e.preventDefault();
    // Right-click inside a selection keeps it; elsewhere it just offers paste.
    const r = selScreenRect();
    if (sel && r && !(e.offsetX >= r.x && e.offsetX <= r.x + r.w && e.offsetY >= r.y && e.offsetY <= r.y + r.h)) clearSelection();
    openContext(e.offsetX, e.offsetY);
  });
  // long press (finger) opens the same menu
  let pressTimer = 0, pressAt = null;
  canvas.addEventListener("pointerdown", e => {
    clearTimeout(pressTimer); closeContext();
    if (e.pointerType !== "touch" || !(tool === "lasso" || tool === "hand" || sawPen)) return;
    pressAt = { x: e.offsetX, y: e.offsetY };
    pressTimer = setTimeout(() => { if (pressAt && touches.size <= 1) { panning = null; marquee = null; selPending = null; if (sel && sel.dragging) endSelDrag(true); openContext(pressAt.x, pressAt.y); render(); } }, 550);
  }, true);
  canvas.addEventListener("pointermove", e => { if (pressAt && Math.hypot(e.offsetX - pressAt.x, e.offsetY - pressAt.y) > 10) { clearTimeout(pressTimer); pressAt = null; } }, true);
  canvas.addEventListener("pointerup", () => { clearTimeout(pressTimer); pressAt = null; }, true);
  /** Pen colours recolour ink and text; sticky colours ([sticky]) recolour sticky notes. */
  function recolorSelection(c, sticky) {
    if (!sel) return;
    const ok = it => sticky ? it.data.t === "sticky" : (it.data.t === "ink" || it.data.t === "text" || it.data.t === "conn");
    const changed = sel.items.filter(ok).map(it => makeItem(it.id, it.page, Object.assign({}, it.data, { c })));
    if (!changed.length) return;
    const old = sel.items.filter(ok);
    commit(sel.key, old, changed);
  }

  function refillSelection(fill) {
    if (!sel) return;
    const ok = it => it.data.t === "sticky" || (it.data.t === "ink" && (it.data.sh || it.data.fill));
    const changed = sel.items.filter(ok).map(it => {
      if (it.data.t === "sticky") return makeItem(it.id, it.page, Object.assign({}, it.data, { c: hexToArgb(fill) }));
      return makeItem(it.id, it.page, Object.assign({}, it.data, { fill }));
    });
    if (!changed.length) return;
    const old = sel.items.filter(ok);
    commit(sel.key, old, changed);
  }

  // ---------------------------------------------------------------- text boxes

  let editing = null;
  const ta = $("text-input");
  /** Edits a sticky note's text in place (textarea styled like the note). */
  function openSticky(it) {
    const s = slotOf(it.page); if (!s) return;
    const d = it.data, f = it.fit || fitSticky(d);
    editing = { key: it.page, existing: it, sticky: true, x: d.x, y: d.y, w: d.w, h: d.h, size: f.s, color: d.c, bold: false, font: d.f === 1 ? 1 : 0 };
    const sp = toScreen(s, d.x, d.y);
    ta.classList.add("sticky");
    ta.style.setProperty("--sticky-bg", css(d.c));
    Object.assign(ta.style, { left: sp.x + "px", top: sp.y + "px", width: d.w * zoom + "px", height: d.h * zoom + "px",
      fontSize: Math.max(f.s, 14) * zoom + "px", color: isDark(d.c) ? "#fff" : "#1d1f24", fontWeight: "400",
      padding: f.pad * zoom + "px", fontFamily: d.f === 1 ? HAND : "" });
    ta.value = d.v || "";
    ta.classList.remove("hidden");
    invalidate(it.page, it.b.y0, it.b.y1); it.hidden = true;
    ta.focus({ preventScroll: true }); ta.setSelectionRange(ta.value.length, ta.value.length);
    setTimeout(() => { if (editing && document.activeElement !== ta) ta.focus({ preventScroll: true }); }, 0);
  }
  function addSticky(x, y) {
    const s = slotAt(x, y); if (!s) return;
    const pt = toPage(s, x, y), w = stickySize, h = stickySize;
    const it = makeItem(newId(), s.page.key, { t: "sticky", x: r1(clamp(pt.x - w / 2, 0, Math.max(0, s.page.w - w))), y: r1(clamp(pt.y - h / 2, 0, Math.max(0, s.page.h - h))),
      w, h, c: stickyColor, s: Math.round(w / 7.5), v: "", ...(textFont ? { f: 1 } : {}) });
    commit(s.page.key, [], [it]);
    openSticky(it);
  }
  const stickyAt = (s, pt) => [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "sticky" && pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1);

  function placeTextInput(scrollIntoView = false) {
    if (!editing) return;
    const s = slotOf(editing.key); if (!s) return;
    let sp = toScreen(s, editing.x, editing.y);
    if (editing.sticky) {
      ta.style.left = sp.x + "px";
      ta.style.top = sp.y + "px";
      ta.style.width = editing.w * zoom + "px";
      ta.style.height = editing.h * zoom + "px";
      return;
    }
    const vh = window.visualViewport ? Math.min(H, window.visualViewport.height) : H;
    const inset = topInset() + 8;
    const prefRoom = Math.min(260, Math.round(vh * 0.4));
    if (scrollIntoView) {
      let scrolled = false;
      if (sp.y < inset) { camY -= (inset + 8 - sp.y); scrolled = true; }
      else if (sp.y > vh - 180) { camY += (sp.y - Math.max(inset + 8, vh - prefRoom)); scrolled = true; }
      if (sp.x < 8) { camX -= (8 - sp.x); scrolled = true; }
      if (scrolled) { clampCam(); render(); updatePageLabel(); sp = toScreen(s, editing.x, editing.y); }
    }
    const leftPx = clamp(sp.x, 8, Math.max(8, W - 180));
    const topPx = scrollIntoView ? clamp(sp.y, inset, Math.max(inset, vh - 180)) : sp.y;
    const availH = Math.max(88, vh - Math.max(topPx, inset) - 18);
    ta.style.left = leftPx + "px";
    ta.style.top = topPx + "px";
    ta.style.fontSize = editing.size * zoom + "px";
    ta.style.maxWidth = Math.max(160, W - leftPx - 8) + "px";
    const userResized = editing.initW && ta.offsetWidth && Math.abs(ta.offsetWidth - editing.initW) > 4;
    if (!userResized || editing.zoom !== zoom) {
      ta.style.width = Math.min(Math.max(160, editing.w * zoom), Math.max(160, W - leftPx - 8)) + "px";
      editing.initW = ta.offsetWidth;
      editing.zoom = zoom;
    }
    const prevTop = ta.scrollTop;
    ta.style.maxHeight = availH + "px";
    ta.style.height = "auto";
    ta.style.height = Math.min(ta.scrollHeight, availH) + "px";
    if (!scrollIntoView && prevTop > 0) ta.scrollTop = prevTop;
  }

  function openText(x, y, hitItem) {
    const s = slotAt(x, y); if (!s) return;
    const pt = toPage(s, x, y);
    const hit = hitItem || [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "text" && pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1);
    const d = hit ? hit.data : null;
    editing = { key: s.page.key, x: d ? d.x : clamp(pt.x, 0, s.page.w - 40), y: d ? d.y : clamp(pt.y - textSize * 0.7, 0, s.page.h - 20), existing: hit };
    editing.size = d ? d.s : textSize; editing.w = d ? d.w : Math.min(Math.max(200, s.page.w - editing.x - 40), 680);
    editing.color = d ? d.c : hexToArgb(penColor); editing.bold = d ? d.b : false; editing.font = d ? (d.f === 1 ? 1 : 0) : textFont;
    const darkPaper = isDark(s.page.paper);
    const textCol = (darkPaper && editing.color === -16777216) ? "#ffffff" : css(editing.color);
    Object.assign(ta.style, {
      fontSize: editing.size * zoom + "px",
      color: textCol,
      background: darkPaper ? "rgba(28, 30, 36, 0.92)" : "rgba(255, 255, 255, 0.92)",
      fontWeight: editing.bold && !editing.font ? "700" : "400",
      padding: "6px 8px",
      fontFamily: editing.font ? HAND : ""
    });
    ta.value = d ? d.v : "";
    ta.classList.remove("hidden");
    placeTextInput(true);
    ta.scrollTop = 0;
    editing.initW = ta.offsetWidth;
    if (hit) { invalidate(s.page.key, hit.b.y0, hit.b.y1); hit.hidden = true; }
    ta.focus({ preventScroll: true });
    setTimeout(() => { if (editing && document.activeElement !== ta) ta.focus({ preventScroll: true }); }, 0);
  }
  function closeText(save) {
    if (!editing) return;
    const e = editing;
    const resizedW = (e.initW && ta.offsetWidth && Math.abs(ta.offsetWidth - e.initW) > 4) ? Math.max(60, r1(ta.offsetWidth / zoom)) : null;
    editing = null;
    ta.blur(); // give the keyboard back to the board (shortcuts)
    ta.classList.add("hidden"); ta.classList.remove("sticky");
    ta.style.padding = ""; ta.style.fontFamily = ""; ta.style.maxHeight = ""; ta.style.maxWidth = ""; ta.style.background = "";
    if (e.existing) { e.existing.hidden = false; invalidate(e.key, e.existing.b.y0, e.existing.b.y1); render(); }
    if (!save) { render(); return; }
    const text = ta.value.replace(/\s+$/, "");
    if (e.sticky) { // an empty sticky stays (delete it with the lasso or eraser)
      if (text !== (e.existing.data.v || "")) commit(e.key, [e.existing], [makeItem(e.existing.id, e.key, Object.assign({}, e.existing.data, { v: text }))]);
      return;
    }
    if (e.existing) {
      if (!text) { commit(e.key, [e.existing], []); return; }
      const nextW = resizedW || clamp(Math.max(...text.split("\n").map(l => (measureCtx.font = FONT({ s: e.size, b: e.bold, f: e.font ? 1 : 0 }), measureCtx.measureText(l).width))) + 16, 60, Math.max(e.existing.data.w, 60));
      if (text === e.existing.data.v && e.color === e.existing.data.c && e.font === (e.existing.data.f === 1 ? 1 : 0) && e.bold === !!e.existing.data.b && !resizedW) return;
      const nd = Object.assign({}, e.existing.data, { v: text, w: r1(nextW), c: e.color, b: e.bold });
      if (e.font) nd.f = 1; else delete nd.f;
      commit(e.key, [e.existing], [makeItem(e.existing.id, e.key, nd)]);
    } else if (text) {
      measureCtx.font = FONT({ s: e.size, b: e.bold, f: e.font ? 1 : 0 });
      const longest = Math.max(...text.split("\n").map(l => measureCtx.measureText(l).width));
      const w = resizedW || clamp(longest + 16, 60, e.w);
      commit(e.key, [], [makeItem(newId(), e.key, Object.assign({ t: "text", x: r1(e.x), y: r1(e.y), w: r1(w), s: e.size, c: e.color, b: e.bold, v: text }, e.font ? { f: 1 } : {}))]);
    }
  }
  ta.addEventListener("wheel", e => e.stopPropagation(), { passive: true });
  ta.addEventListener("pointerdown", e => e.stopPropagation());
  ta.addEventListener("keydown", e => {
    if (e.key === "Escape" || (e.key === "Enter" && (e.ctrlKey || e.metaKey))) { e.preventDefault(); closeText(true); }
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "b" && editing) { e.preventDefault(); editing.bold = !editing.bold; ta.style.fontWeight = editing.bold ? "700" : "400"; }
    if (editing) e.stopPropagation(); else ta.blur();
  });
  ta.addEventListener("input", () => {
    if (editing && !editing.sticky) placeTextInput(false);
    if (channel && channel.joined && Date.now() - lastSent >= 40) tick(false);
  });
  ta.addEventListener("blur", () => closeText(true));

  // ---------------------------------------------------------------- images

  const uploading = new Map(); // item id -> {key, p}
  /** Puts the picture on the page at once (local copy) and uploads it in the background. */
  async function insertImageFile(file, at) {
    if (!file || !file.type.startsWith("image/")) return;
    const s = at ? slotAt(at.x, at.y) || currentSlot() : currentSlot(); if (!s) return;
    const tk = task("Adding image…");
    let img;
    try { img = await prepareImage(file); } catch (e) { tk.fail("Couldn't read that image"); return; }
    const local = URL.createObjectURL(img.blob);
    const page = s.page, maxW = page.w * 0.38, maxH = page.h * 0.32;
    const k = Math.min(maxW / img.w, maxH / img.h, 1.0), w = img.w * k, h = img.h * k;
    const c = at ? toPage(s, at.x, at.y) : toPage(s, W / 2, (H + topInset()) / 2);
    const cx = clamp(c.x, w / 2, page.w - w / 2), cy = clamp(c.y, h / 2, Math.max(h / 2, page.h - h / 2));
    const id = newId(), key = page.key;
    const it = makeItem(id, key, { t: "img", u: local, x0: r1(cx - w / 2), y0: r1(cy - h / 2), x1: r1(cx + w / 2), y1: r1(cy + h / 2) });
    image(local, key);
    uploading.set(id, { key, p: 0 });
    commit(key, [], [it]);
    if (tool === "lasso") setSelection(key, [it]);
    tk.set("Saving image…", 0, "Keep working");
    try {
      const url = await saveMediaBlob(img.blob, img.ext, p => { const u = uploading.get(id); if (u) u.p = p; tk.set("Saving image…", p); render(); });
      const e = images.get(local); if (e) images.set(url, e); // same picture, no reload/flicker
      uploading.delete(id);
      const now = pageItems(key).get(id);
      if (!now) { tk.done("Image removed"); render(); return; }
      const done = makeItem(id, key, Object.assign({}, now.data, { u: url }));
      applyChange(key, [], [done]);
      commit(key, [], [done], false);
      // undo/redo must now add/remove the persisted picture, not the transient blob URL
      for (const st of [undoStack, redoStack]) for (const act of st) for (const list of [act.added, act.removed])
        for (let i = 0; i < list.length; i++) if (list[i].id === id && isLocalImg(list[i])) list[i] = done;
      if (sel && sel.ids.has(id)) setSelection(key, sel.items.map(x => x.id === id ? done : x));
      tk.done("Image added");
    } catch (e) {
      uploading.delete(id);
      const now = pageItems(key).get(id);
      if (now) applyChange(key, [id], []);
      if (sel && sel.ids.has(id)) clearSelection();
      tk.fail(e.message);
    }
    render();
  }
  /** Upload progress over pictures that are still uploading. */
  function drawUploads(c = octx) {
    for (const [id, u] of uploading) {
      const it = pageItems(u.key).get(id), s = slotOf(u.key); if (!it || !s) continue;
      const a = toScreen(s, it.b.x0, it.b.y0), b = toScreen(s, it.b.x1, it.b.y1);
      if (b.y < 0 || a.y > H || b.x < 0 || a.x > W) continue;
      const w = b.x - a.x, bw = Math.min(180, w - 24), x = a.x + (w - bw) / 2, y = Math.min(b.y - 22, a.y + (b.y - a.y) / 2 + 10);
      c.setTransform(dpr, 0, 0, dpr, 0, 0);
      c.fillStyle = "rgba(15,17,22,0.28)"; c.fillRect(a.x, a.y, w, b.y - a.y);
      c.fillStyle = "rgba(255,255,255,0.35)"; c.beginPath(); c.roundRect(x, y, bw, 6, 3); c.fill();
      c.fillStyle = "#fff"; c.beginPath(); c.roundRect(x, y, Math.max(6, bw * u.p), 6, 3); c.fill();
      c.font = `600 12px ${SANS}`; c.textAlign = "center"; c.fillText(`Uploading ${Math.round(u.p * 100)}%`, x + bw / 2, y - 8); c.textAlign = "start";
    }
  }

  // ---------------------------------------------------------------- pointer input

  let autoScrollRaf = 0, autoScrollPrev = 0;
  function autoScrollVelocity(sx, sy) {
    const topZone = 56, topTrigger = Math.min(topInset() + topZone, H * 0.4);
    const botZone = 76, botTrigger = Math.max(topTrigger + 20, H - botZone);
    const sideZone = 48;
    const vy = sy < topTrigger ? -clamp((topTrigger - sy) / topZone, 0, 1)
      : sy > botTrigger ? clamp((sy - botTrigger) / botZone, 0, 1) : 0;
    const vx = docW * zoom > W + 2
      ? (sx < sideZone ? -clamp((sideZone - sx) / sideZone, 0, 1)
        : sx > W - sideZone ? clamp((sx - (W - sideZone)) / sideZone, 0, 1) : 0)
      : 0;
    return { vx, vy };
  }
  function stopAutoScroll() {
    if (autoScrollRaf) { cancelAnimationFrame(autoScrollRaf); autoScrollRaf = 0; }
    autoScrollPrev = 0;
  }
  function stepAutoScroll(now) {
    autoScrollRaf = 0;
    const isMove = !!(sel && sel.dragging && sel.mode === "move" && sel.curScreen);
    const isMarquee = !!(marquee && marquee.active && marquee.curScreen);
    if (!isMove && !isMarquee) return;
    const ptScr = isMove ? sel.curScreen : marquee.curScreen;
    const { vx, vy } = autoScrollVelocity(ptScr.x, ptScr.y);
    if (!vx && !vy) return;
    const dt = autoScrollPrev ? Math.min(0.05, Math.max(0.001, (now - autoScrollPrev) / 1000)) : 0.016;
    autoScrollPrev = now;
    const maxSpeed = 880;
    const ramp = v => Math.sign(v) * Math.abs(v) * (0.25 + 0.75 * Math.abs(v)) * maxSpeed * dt;
    const oldX = camX, oldY = camY;
    camX += ramp(vx); camY += ramp(vy);
    clampCam();
    if (camX !== oldX || camY !== oldY) {
      if (isMove) moveSelDrag(toPage(slotOf(sel.key), ptScr.x, ptScr.y));
      render();
      updatePageLabel();
      autoScrollRaf = requestAnimationFrame(stepAutoScroll);
    }
  }
  function maybeAutoScroll() {
    const isMove = !!(sel && sel.dragging && sel.mode === "move" && sel.curScreen);
    const isMarquee = !!(marquee && marquee.active && marquee.curScreen);
    if (!isMove && !isMarquee) return;
    const ptScr = isMove ? sel.curScreen : marquee.curScreen;
    const { vx, vy } = autoScrollVelocity(ptScr.x, ptScr.y);
    if ((vx || vy) && !autoScrollRaf) {
      autoScrollPrev = performance.now();
      autoScrollRaf = requestAnimationFrame(stepAutoScroll);
    }
  }

  function panBy(dx, dy) { camX -= dx; camY -= dy; stopFollow(); anim = null; moved(); }

  canvas.addEventListener("pointerdown", e => {
    try { canvas.setPointerCapture(e.pointerId); } catch (_) {}
    $("menu").classList.add("hidden");
    if (editing) { closeText(true); return; }
    const xy = canvasXY(e);
    if (e.pointerType === "pen") sawPen = true;
    if (e.pointerType === "touch") {
      touches.set(e.pointerId, { x: xy.x, y: xy.y });
      if (touches.size === 2) {
        stopAutoScroll();
        if (local) endStroke(local.p.length < 12);
        shapeDraft = null; marquee = null; selPending = null; finishErase(); panning = null;
        if (sel && sel.dragging) endSelDrag(true);
        const [a, b] = [...touches.values()];
        pinch = { d: Math.hypot(a.x - b.x, a.y - b.y), cx: (a.x + b.x) / 2, cy: (a.y + b.y) / 2 };
        stopFollow(); return;
      }
      if (touches.size > 2) return;
    }
    const panTool = tool === "hand" || spaceDown || e.button === 1 || (e.pointerType === "touch" && sawPen);
    linkTap = panTool && e.button === 0 ? { x: xy.x, y: xy.y } : null;
    if (panTool) { panning = { x: xy.x, y: xy.y }; canvas.style.cursor = "grabbing"; return; }
    if (e.button !== 0 && e.pointerType === "mouse") return;
    const s = slotAt(xy.x, xy.y);
    closeThread();
    if (s && tool !== "eraser") {
      const pt0 = toPage(s, xy.x, xy.y), pin = commentAt(s, pt0);
      if (pin) { openThread(pin); return; }
      const v = voteState();
      if (v && v.on) { const stk = stickyAt(s, pt0); if (stk) { toggleVote(stk); return; } }
    }
    if (tool === "connector" && s) { startConn(s, e); return; }
    if (tool === "frame" && s) { const p0 = toPage(s, xy.x, xy.y); frameDraft = { key: s.page.key, slot: s, a: p0, b: p0 }; return; }
    if (tool === "comment" && s) { addComment(s, toPage(s, xy.x, xy.y)); return; }
    if (tool === "emoji" && s) { stampAt(s, toPage(s, xy.x, xy.y)); return; }
    if (tool === "text" || tool === "sticky") {
      e.preventDefault(); // keep keyboard focus in the editor that opens now
      const hit = s && stickyAt(s, toPage(s, xy.x, xy.y));
      if (hit) { openSticky(hit); return; }
      if (tool === "sticky") { addSticky(xy.x, xy.y); return; }
      openText(xy.x, xy.y); return;
    }
    if (tool === "eraser") { eraseAt(xy.x, xy.y); return; }
    if (tool === "pen" || tool === "highlighter") { startStroke(e); return; }
    if (tool === "shape") {
      const targetSlot = s || currentSlot() || slots[0];
      if (targetSlot) {
        const pt = toPage(targetSlot, xy.x, xy.y);
        shapeDraft = {
          key: targetSlot.page.key,
          slot: targetSlot,
          kind: shapeKind,
          a: pt,
          b: pt,
          k: penKind === K.DASHED ? K.DASHED : penKind,
          c: hexToArgb(penColor),
          s: penSize,
          fill: fillColor,
          op: strokeOpacity / 100,
          strokes: [],
          polys: []
        };
        return;
      }
    }
    if (tool === "lasso") {
      const r = selScreenRect();
      let clearedSel = false;
      if (sel && r) {
        const ss = slotOf(sel.key), pt = toPage(ss, xy.x, xy.y);
        const isSingleText = sel.items.length === 1 && sel.items[0].data.t === "text";
        const dCorner = Math.hypot(xy.x - (r.x + r.w), xy.y - (r.y + r.h));
        const dSide = isSingleText ? Math.hypot(xy.x - (r.x + r.w), xy.y - (r.y + r.h / 2)) : Infinity;
        const hitCorner = dCorner < 18;
        const hitSide = isSingleText && dSide < 18;
        const hitRightEdge = isSingleText && !hitCorner && Math.abs(xy.x - (r.x + r.w)) < 14 && xy.y >= r.y - 10 && xy.y <= r.y + r.h + 10;
        if (hitCorner && (!hitSide || dCorner <= dSide)) { beginSelDrag("scale", pt, { r, xy }); return; }
        if (hitSide || hitRightEdge) { beginSelDrag("text-width", pt, { r, xy }); return; }
        if (xy.x >= r.x - 6 && xy.x <= r.x + r.w + 6 && xy.y >= r.y - 6 && xy.y <= r.y + r.h + 6) {
          selPending = { mode: "move", startScr: { x: xy.x, y: xy.y }, startPage: pt, wasSelected: true };
          return;
        }
        clearSelection();
        clearedSel = true;
      }
      if (s) {
        const pt = toPage(s, xy.x, xy.y);
        const hit = pickAt(s, pt, { headerOnly: true });
        if (hit) {
          setSelection(s.page.key, [hit]);
          selPending = { mode: "move", startScr: { x: xy.x, y: xy.y }, startPage: pt, wasSelected: false };
          return;
        }
        marquee = {
          key: s.page.key,
          slot: s,
          startDocX: (xy.x + camX) / zoom,
          startDocY: (xy.y + camY) / zoom,
          curScreen: { x: xy.x, y: xy.y },
          active: false,
          clearedSel
        };
      }
    }
  });

  let linkTap = null; // where a press that may be a tap on a page link began
  canvas.addEventListener("pointerup", e => {
    const t = linkTap, xy = canvasXY(e); linkTap = null;
    if (!t || touches.size > 1 || Math.hypot(xy.x - t.x, xy.y - t.y) > 8) return;
    const link = pageLinkAt(t.x, t.y); if (link) openPageLink(link);
  });
  canvas.addEventListener("dblclick", e => {
    if (tool === "lasso" && !readOnly) {
      const at = canvasXY(e), link = pageLinkAt(at.x, at.y);
      if (link) { clearSelection(); openPageLink(link); return; }
    }
    if (readOnly || (tool !== "lasso" && tool !== "hand" && tool !== "text")) return;
    const xy = canvasXY(e);
    const s = slotAt(xy.x, xy.y); if (!s) return;
    const pt = toPage(s, xy.x, xy.y);
    const st = stickyAt(s, pt);
    if (st) { clearSelection(); if (local) endStroke(true); openSticky(st); return; }
    const fr0 = [...pageItems(s.page.key).values()].find(it => it.data.t === "frame" && pt.x >= it.data.x && pt.x <= it.data.x + it.data.w && pt.y >= it.data.y - 44 && pt.y < it.data.y);
    if (fr0) { prompt2("Rename frame", fr0.data.v).then(t => { if (t) renameFrame(fr0, t); }); return; }
    const hit = [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "text" && pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1);
    if (hit) { clearSelection(); openText(xy.x, xy.y, hit); }
  });

  canvas.addEventListener("pointermove", e => {
    const xy = canvasXY(e);
    pointer.x = xy.x; pointer.y = xy.y;
    if (e.pointerType === "touch" && touches.has(e.pointerId)) {
      touches.set(e.pointerId, { x: xy.x, y: xy.y });
      if (pinch && touches.size >= 2) {
        const [a, b] = [...touches.values()];
        const d = Math.hypot(a.x - b.x, a.y - b.y), cx = (a.x + b.x) / 2, cy = (a.y + b.y) / 2;
        camX -= cx - pinch.cx; camY -= cy - pinch.cy;
        if (pinch.d > 0) zoomAround(cx, cy, d / pinch.d);
        pinch = { d, cx, cy }; moved(); return;
      }
    }
    if (panning) { panBy(xy.x - panning.x, xy.y - panning.y); panning = { x: xy.x, y: xy.y }; return; }
    if (local) {
      const rect = getCanvasRect();
      const evs = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
      const list = evs.length ? evs : [e];
      for (let i = 0; i < list.length; i++) {
        const ce = list[i];
        const cxy = canvasXY(ce, rect);
        addPoint({ offsetX: cxy.x, offsetY: cxy.y, pressure: ce.pressure, pointerType: ce.pointerType || e.pointerType, timeStamp: ce.timeStamp || e.timeStamp }, false, true);
      }
      renderOverlay();
      if (channel && channel.joined && out && out.p.length > out.sent && Date.now() - lastSent >= LIVE_MS) tick(false);
      return;
    }
    if (shapeDraft) { updateShape(e); return; }
    if (connDraft) { moveConn(e); return; }
    if (frameDraft) { const p = toPage(frameDraft.slot, xy.x, xy.y); frameDraft.b = { x: r1(p.x), y: r1(p.y) }; cur = { pg: frameDraft.key, x: r1(p.x), y: r1(p.y) }; curDirty = true; renderOverlay(); return; }
    if (selPending) {
      if (Math.hypot(xy.x - selPending.startScr.x, xy.y - selPending.startScr.y) > 4) {
        const sp = selPending; selPending = null;
        if (sel) {
          beginSelDrag(sp.mode, sp.startPage);
          sel.curScreen = { x: xy.x, y: xy.y };
          moveSelDrag(toPage(slotOf(sel.key), xy.x, xy.y));
          maybeAutoScroll();
        }
      }
      return;
    }
    if (marquee) {
      const sx0 = marquee.startDocX * zoom - camX, sy0 = marquee.startDocY * zoom - camY;
      if (!marquee.active && Math.hypot(xy.x - sx0, xy.y - sy0) > 4) marquee.active = true;
      marquee.curScreen = { x: xy.x, y: xy.y };
      if (marquee.active) { renderOverlay(); maybeAutoScroll(); }
      return;
    }
    if (sel && sel.dragging) { sel.curScreen = { x: xy.x, y: xy.y }; moveSelDrag(toPage(slotOf(sel.key), xy.x, xy.y)); if (sel.mode === "move") maybeAutoScroll(); return; }
    if (tool === "eraser" && (e.buttons & 1)) eraseAt(xy.x, xy.y);
    if (tool === "lasso" && sel) {
      const r = selScreenRect();
      const isSingleText = sel.items.length === 1 && sel.items[0].data.t === "text";
      const dCorner = r ? Math.hypot(xy.x - (r.x + r.w), xy.y - (r.y + r.h)) : Infinity;
      const dSide = (isSingleText && r) ? Math.hypot(xy.x - (r.x + r.w), xy.y - (r.y + r.h / 2)) : Infinity;
      const hitCorner = dCorner < 18;
      const hitSide = isSingleText && (dSide < 18 || (!hitCorner && r && Math.abs(xy.x - (r.x + r.w)) < 14 && xy.y >= r.y - 10 && xy.y <= r.y + r.h + 10));
      canvas.style.cursor = (hitCorner && (!hitSide || dCorner <= dSide)) ? "nwse-resize"
        : hitSide ? "ew-resize"
        : r && xy.x >= r.x - 6 && xy.x <= r.x + r.w + 6 && xy.y >= r.y - 6 && xy.y <= r.y + r.h + 6 ? "move" : "default";
    }
    const s = slotAt(xy.x, xy.y);
    if (s) { const p = toPage(s, xy.x, xy.y); cur = { pg: s.page.key, x: r1(p.x), y: r1(p.y) }; curDirty = true; }
    if (tool === "eraser") renderOverlay();
  });

  const up = e => {
    stopAutoScroll();
    touches.delete(e.pointerId);
    if (touches.size < 2) pinch = null;
    if (panning) { panning = null; canvas.style.cursor = tool === "hand" || spaceDown ? "grab" : canvas.style.cursor; setTool(tool); return; }
    if (local) {
      if (e.type !== "pointercancel") {
        const xy = canvasXY(e);
        addPoint({ offsetX: xy.x, offsetY: xy.y, pressure: e.pressure, pointerType: e.pointerType, timeStamp: e.timeStamp }, true);
      }
      endStroke(e.type === "pointercancel");
    }
    if (shapeDraft) endShape();
    if (connDraft) endConn();
    if (frameDraft) endFrame();
    if (selPending) {
      const sp = selPending; selPending = null;
      if (e.type !== "pointercancel" && sp.wasSelected) tapInsideSelection(sp.startScr.x, sp.startScr.y);
    }
    if (marquee) finishMarquee(e.type === "pointercancel");
    if (sel && sel.dragging) endSelDrag(e.type === "pointercancel");
    finishErase();
  };
  canvas.addEventListener("pointerup", up);
  canvas.addEventListener("pointercancel", up);
  canvas.addEventListener("pointerleave", () => { pointer.x = null; renderOverlay(); });
  canvas.addEventListener("wheel", e => {
    e.preventDefault(); stopFollow(); anim = null;
    if (e.ctrlKey || e.metaKey) zoomAround(e.offsetX, e.offsetY, Math.exp(-e.deltaY * 0.0022));
    else if (e.shiftKey && !e.deltaX) camX += e.deltaY * (e.deltaMode === 1 ? 32 : 1); // Shift+wheel: sideways
    else { camX += e.deltaX; camY += e.deltaY * (e.deltaMode === 1 ? 32 : 1); }
    moved();
  }, { passive: false });
  canvas.addEventListener("dragover", e => e.preventDefault());
  canvas.addEventListener("drop", e => {
    e.preventDefault();
    if (readOnly) return;
    const f = [...(e.dataTransfer.files || [])];
    const pdf = f.find(x => x.type === "application/pdf");
    if (pdf) importPdf(pdf); else f.filter(x => x.type.startsWith("image/")).forEach(x => insertImageFile(x, { x: e.offsetX, y: e.offsetY }));
  });
  // What still works in a notebook opened with a view-only link: moving around, search, export.
  const VIEW_CTRL_KEYS = new Set(["h", "s", "e", "f", "=", "+", "-", "0"]);
  const VIEW_KEYS = new Set(["escape", "?", "g", " ", "pagedown", "pageup", "arrowleft", "arrowright", "arrowup", "arrowdown"]);
  // Keyboard copy/cut/paste go through the browser's clipboard events (works in every browser).
  const typing = e => !code || editing || e.target.tagName === "INPUT" || (e.target.tagName === "TEXTAREA" && e.target !== ta) || !$("modal").classList.contains("hidden");
  function onCopy(e, cut) {
    if (typing(e) || !sel) return;
    const payload = clipPayload(), text = clipText(payload);
    e.preventDefault();
    e.clipboardData.setData("text/html", clipHtml(payload, text));
    e.clipboardData.setData("text/plain", text);
    remember(payload);
    copiedToast(payload.items.length, cut);
    if (cut) deleteSelection();
  }
  window.addEventListener("copy", e => onCopy(e, false));
  window.addEventListener("cut", e => onCopy(e, true));
  window.addEventListener("paste", e => {
    if (readOnly || typing(e)) return;
    e.preventDefault();
    const cd = e.clipboardData;
    const image = cd ? [...cd.files].find(f => f.type.startsWith("image/")) : null;
    pasteData({ html: cd ? cd.getData("text/html") : "", text: cd ? cd.getData("text/plain") : "", image });
  });

  window.addEventListener("keydown", e => {
    if (editing && e.key === "Escape") { e.preventDefault(); closeText(true); return; }
    const field = e.target.tagName === "INPUT" || (e.target.tagName === "TEXTAREA" && e.target !== ta);
    if ((!code && !isEditing()) || editing || field || !$("modal").classList.contains("hidden")) return;
    const mod = e.ctrlKey || e.metaKey, k = e.key.toLowerCase();
    if (readOnly && !(mod ? VIEW_CTRL_KEYS : VIEW_KEYS).has(k)) return;
    if (mod && k === "z") { e.preventDefault(); e.shiftKey ? redo() : undo(); return; }
    if (mod && k === "y") { e.preventDefault(); redo(); return; }
    if (mod && k === "h") { e.preventDefault(); goHome(); return; }
    if (mod && k === "o") { e.preventDefault(); const fo = $("file-open"); if (fo) fo.click(); else goHome(); return; }
    if (mod && k === "s") { e.preventDefault(); saveLocal(); exportJson(); toast("Saved to " + (title || "drawing") + ".json", 1200); return; }
    if (mod && e.shiftKey && k === "e") { e.preventDefault(); exportPng(); return; }
    if (mod && k === "d" && sel) { e.preventDefault(); duplicateSelection(); return; }
    if (mod && k === "b" && sel && sel.items.some(it => it.data.t === "text")) { e.preventDefault(); toggleSelTextBold(); return; }
    if (mod && k === "a") { e.preventDefault(); selectAllOnPage(); return; }
    if (mod && k === "f") { e.preventDefault(); searchDialog(); return; }
    if (mod && (e.key === "=" || e.key === "+")) { e.preventDefault(); zoomAround(W / 2, (H + topInset()) / 2, 1.2); moved(); return; }
    if (mod && e.key === "-") { e.preventDefault(); zoomAround(W / 2, (H + topInset()) / 2, 1 / 1.2); moved(); return; }
    if (mod && e.key === "0") { e.preventDefault(); zoomFactor = 1; updateFit(); moved(); return; }
    if (mod) return;
    if ((e.key === "Delete" || e.key === "Backspace") && sel) { e.preventDefault(); deleteSelection(); return; }
    if (e.key === "Enter" && sel && sel.items.some(it => it.data.t === "text" || it.data.t === "sticky")) { e.preventDefault(); editSelectionText(); return; }
    if (e.key === "Escape") { closeHistory(); stopPresent(); closeThread(); clearSelection(); closeContext(); togglePages(false); $("more").classList.add("hidden"); $("menu").classList.add("hidden"); document.body.classList.remove("menu-open"); $("menu-btn").setAttribute("data-tip", "Menu"); return; }
    if (e.key === "?") { shortcutsDialog(); return; }
    if (k === "g") { togglePages(); return; }
    if (e.key === " ") { spaceDown = true; canvas.style.cursor = "grab"; e.preventDefault(); return; }
    const map = {
      p: "pen", "7": "pen",
      h: e.shiftKey ? "highlighter" : "hand",
      e: "eraser", "0": "eraser",
      t: "text", "8": "text",
      l: "lasso", v: "lasso", "1": "lasso",
      r: "rect", "2": "rect",
      d: "diamond", "3": "diamond",
      o: "ellipse", "4": "ellipse",
      a: "arrow", "5": "arrow",
      s: "shape", "6": "line",
      n: "sticky", c: "connector", f: "frame", m: "comment"
    };
    if (k === "9") { $("file-image").click(); return; }
    if (presenting && (e.key === "ArrowRight" || e.key === "ArrowDown" || e.key === " ")) { e.preventDefault(); present(presenting.i + 1); return; }
    if (presenting && (e.key === "ArrowLeft" || e.key === "ArrowUp")) { e.preventDefault(); present(presenting.i - 1); return; }
    if (map[k]) setTool(map[k]);
    if (e.key === "PageDown") { scrollTo(camY + H * 0.85); stopFollow(); }
    if (e.key === "PageUp") { scrollTo(camY - H * 0.85); stopFollow(); }
  });
  window.addEventListener("keyup", e => { if (e.key === " ") { spaceDown = false; setTool(tool); } });

  // ================================================================== BOARD OBJECTS
  // Connectors, frames, comments, emoji, shared timer, voting, templates (Miro-style).

  // ---------------------------------------------------------------- connectors
  function anchorBox(pageKey, end, xf) {
    if (!end || !end.id) return null;
    const t = pageItems(pageKey).get(end.id);
    if (!t || t.data.t === "conn" || t.meta) return null;
    let b = t.data.t === "frame" ? { x0: t.data.x, y0: t.data.y, x1: t.data.x + t.data.w, y1: t.data.y + t.data.h } : t.b;
    if (t.data.t === "sticky") b = { x0: t.data.x, y0: t.data.y, x1: t.data.x + t.data.w, y1: t.data.y + t.data.h };
    return xf ? xf(end.id, b) : b;
  }
  function clipToBox(b, cx, cy, tx, ty) {
    const dx = tx - cx, dy = ty - cy;
    if (Math.abs(dx) < 1e-6 && Math.abs(dy) < 1e-6) return [cx, cy];
    const hw = (b.x1 - b.x0) / 2 + 8, hh = (b.y1 - b.y0) / 2 + 8;
    const k = Math.min(Math.abs(dx) > 1e-6 ? hw / Math.abs(dx) : Infinity, Math.abs(dy) > 1e-6 ? hh / Math.abs(dy) : Infinity, 1);
    return [cx + dx * k, cy + dy * k];
  }
  /** Where a connector's two ends are now (following the items they're attached to). */
  function connEnds(it, xf) {
    const d = it.data, A = anchorBox(it.page, d.a, xf), B = anchorBox(it.page, d.b, xf);
    const acx = A ? (A.x0 + A.x1) / 2 : d.a.x, acy = A ? (A.y0 + A.y1) / 2 : d.a.y;
    const bcx = B ? (B.x0 + B.x1) / 2 : d.b.x, bcy = B ? (B.y0 + B.y1) / 2 : d.b.y;
    const [ax, ay] = A ? clipToBox(A, acx, acy, bcx, bcy) : [acx, acy];
    const [bx, by] = B ? clipToBox(B, bcx, bcy, acx, acy) : [bcx, bcy];
    return { ax, ay, bx, by };
  }
  function drawConnector(c, e, color, size, arrows) {
    const s = size || 3, L = Math.max(14, s * 5), ang = Math.atan2(e.by - e.ay, e.bx - e.ax);
    c.strokeStyle = css(color); c.fillStyle = css(color); c.lineWidth = s; c.lineCap = "round"; c.lineJoin = "round";
    c.beginPath(); c.moveTo(e.ax, e.ay); c.lineTo(e.bx, e.by); c.stroke();
    const head = (x, y, a) => { c.beginPath(); c.moveTo(x, y); c.lineTo(x - L * Math.cos(a - 0.4), y - L * Math.sin(a - 0.4)); c.lineTo(x - L * Math.cos(a + 0.4), y - L * Math.sin(a + 0.4)); c.closePath(); c.fill(); };
    if (arrows !== 0) head(e.bx, e.by, ang);
    if (arrows === 2) head(e.ax, e.ay, ang + Math.PI);
  }
  /** Re-measures connectors attached to [ids] on a page (their ends moved) and repaints them. */
  function refreshConnectors(key, ids) {
    if (!ids.size) return;
    for (const c of pageItems(key).values()) {
      if (c.data.t !== "conn") continue;
      if (!ids.has(c.data.a.id) && !ids.has(c.data.b.id) && !ids.has(c.id)) continue;
      const old = c.b; measure(c);
      invalidate(key, Math.min(old.y0, c.b.y0), Math.max(old.y1, c.b.y1));
    }
  }
  function attachedConns(key, ids) {
    const out = [];
    for (const c of pageItems(key).values()) if (c.data.t === "conn" && (ids.has(c.data.a.id) || ids.has(c.data.b.id)) && !ids.has(c.id)) out.push(c);
    return out;
  }
  /** While items move, connectors attached to them are drawn live here (hidden in the tiles). */
  function drawMovingConns(key, ids, m, c = octx) {
    const page = pageByKey(key); if (!page) return;
    const X = x => m.ox + (x - m.ox) * m.s + m.dx, Y = y => m.oy + (y - m.oy) * m.s + m.dy;
    const xf = (id, b) => ids.has(id) ? { x0: X(b.x0), y0: Y(b.y0), x1: X(b.x1), y1: Y(b.y1) } : b;
    withPage(key, () => { for (const cn of attachedConns(key, ids)) drawConnector(c, connEnds(cn, xf), cn.data.c, cn.data.s, cn.data.ar); }, c);
  }
  /** The item a connector end snaps to under page point pt (not ink scribbles inside frames). */
  function connectTarget(s, pt, except) {
    let best = null;
    for (const it of pageItems(s.page.key).values()) {
      if (it.meta || it.id === except || it.data.t === "conn" || it.data.t === "cmt") continue;
      const b = it.data.t === "frame" ? { x0: it.data.x, y0: it.data.y - 44, x1: it.data.x + it.data.w, y1: it.data.y + it.data.h } : it.b;
      if (pt.x < b.x0 - 10 || pt.x > b.x1 + 10 || pt.y < b.y0 - 10 || pt.y > b.y1 + 10) continue;
      if (!best || zOrder(it) > zOrder(best) || (zOrder(it) === zOrder(best) && it.n > best.n)) best = it;
    }
    return best;
  }
  let connDraft = null;
  function startConn(s, e) {
    const xy = canvasXY(e), pt = toPage(s, xy.x, xy.y), hit = connectTarget(s, pt);
    connDraft = { key: s.page.key, slot: s, a: hit ? { id: hit.id, x: r1(pt.x), y: r1(pt.y) } : { x: r1(pt.x), y: r1(pt.y) }, b: { x: r1(pt.x), y: r1(pt.y) }, target: null };
  }
  function moveConn(e) {
    const xy = canvasXY(e), pt = toPage(connDraft.slot, xy.x, xy.y);
    connDraft.b = { x: r1(pt.x), y: r1(pt.y) };
    connDraft.target = connectTarget(connDraft.slot, pt, connDraft.a.id) || null;
    cur = { pg: connDraft.key, x: r1(pt.x), y: r1(pt.y) }; curDirty = true;
    renderOverlay();
  }
  function endConn() {
    const d = connDraft; connDraft = null;
    if (!d) return;
    const len = Math.hypot(d.b.x - d.a.x, d.b.y - d.a.y);
    if (len < 20 && !(d.a.id && d.target)) { renderOverlay(); return; }
    const b = d.target ? { id: d.target.id, x: d.b.x, y: d.b.y } : d.b;
    commit(d.key, [], [makeItem(newId(), d.key, { t: "conn", a: d.a, b, c: hexToArgb(penColor), s: Math.max(2, Math.min(penSize, 8)), ar: 1 })]);
  }
  function draftConnEnds(d) {
    const fake = { page: d.key, data: { a: d.a, b: d.target ? { id: d.target.id, x: d.b.x, y: d.b.y } : d.b } };
    return connEnds(fake);
  }

  // ---------------------------------------------------------------- frames & present mode
  let frameDraft = null;
  function endFrame() {
    const d = frameDraft; frameDraft = null;
    if (!d) return;
    const x = Math.min(d.a.x, d.b.x), y = Math.min(d.a.y, d.b.y), w = Math.abs(d.b.x - d.a.x), h = Math.abs(d.b.y - d.a.y);
    if (w < 60 || h < 60) { renderOverlay(); return; }
    const n = allFrames().length + 1;
    const it = makeItem(newId(), d.key, { t: "frame", x: r1(x), y: r1(y), w: r1(w), h: r1(h), v: "Frame " + n, c: 0xFFFFFFFF | 0 });
    commit(d.key, [], [it]);
    prompt2("Name this frame", it.data.v).then(t => { if (t && t !== it.data.v) renameFrame(it, t); });
  }
  function renameFrame(it, t) {
    const now = pageItems(it.page).get(it.id); if (!now) return;
    commit(it.page, [now], [makeItem(now.id, now.page, Object.assign({}, now.data, { v: t.slice(0, 80) }))]);
  }
  function allFrames() {
    const out = [];
    slots.forEach((s, pi) => { for (const it of pageItems(s.page.key).values()) if (it.data.t === "frame") out.push({ it, pi }); });
    return out.sort((a, b) => a.pi - b.pi || a.it.data.y - b.it.data.y || a.it.data.x - b.it.data.x);
  }
  function zoomToBox(key, x, y, w, h, title) {
    const s = slotOf(key); if (!s) return;
    const z = clamp(Math.min((W - 60) / w, (H - (title ? 190 : 140)) / h), 0.02, fitZoom * 8);
    zoomFactor = z / fitZoom; zoom = z;
    camX = (s.left + x + w / 2) * zoom - W / 2; camY = (s.top + y + h / 2) * zoom - (H + topInset()) / 2 + (title ? 10 : 0);
    stopFollow(); anim = null; moved();
  }
  const zoomToFrame = it => zoomToBox(it.page, it.data.x, it.data.y - 44, it.data.w, it.data.h + 44, true);
  function framesDialog() {
    const list = allFrames();
    modal(`<h3>Frames</h3>${list.length ? "" : `<p>No frames yet. Pick the frame tool (F) and drag a rectangle around part of the board.</p>`}
      <div class="results">${list.map((f, i) => `<button data-f="${i}"><small>Page ${f.pi + 1}</small>${esc(f.it.data.v || "Frame")}</button>`).join("")}</div>
      <div class="row end"><button class="link" data-a="close">Close</button>${list.length ? `<button class="primary" data-a="present">▶ Present</button>` : ""}</div>`,
      (a, close, card, t) => {
        if (a === "close") return close();
        if (a === "present") { close(); present(0); return; }
        if (t.dataset.f) { close(); zoomToFrame(list[Number(t.dataset.f)].it); }
      });
  }
  let presenting = null;
  function present(i) {
    const list = allFrames(); if (!list.length) return;
    i = clamp(i, 0, list.length - 1);
    presenting = { i, n: list.length };
    zoomToFrame(list[i].it);
    $("present-bar").classList.remove("hidden");
    $("present-label").textContent = `${i + 1} / ${list.length} · ${list[i].it.data.v || "Frame"}`;
    document.body.classList.add("presenting");
  }
  function stopPresent() { presenting = null; $("present-bar").classList.add("hidden"); document.body.classList.remove("presenting"); }

  // ---------------------------------------------------------------- comments
  function openThread(it, isNew) {
    const box = $("thread"), s = slotOf(it.page); if (!s) return;
    const d = it.data, ago2 = t => t ? ago(t) : "";
    const face = (n, c) => `<span class="avatar mini" style="background:${css(c)}">${esc((n || "?").charAt(0).toUpperCase())}</span>`;
    box.innerHTML = isNew
      ? `<div class="th-head">${face(me.name, me.color)}<b>${esc(me.name)}</b></div>
         <textarea id="th-text" placeholder="Add a comment…"></textarea>
         <div class="row end"><button class="link" data-th="cancel">Cancel</button><button class="primary" data-th="post">Comment</button></div>`
      : `<div class="th-head">${face(d.by, d.c)}<b>${esc(d.by || "Someone")}</b><small>${esc(ago2(d.at))}</small>
           <span class="grow"></span><button class="link" data-th="resolve">${d.done ? "Reopen" : "✓ Resolve"}</button><button class="link danger" data-th="delete">Delete</button></div>
         <div class="th-body">${esc(d.v || "")}</div>
         ${(d.r || []).map(r => `<div class="th-reply">${face(r.by, r.c)}<div><b>${esc(r.by)}</b> <small>${esc(ago2(r.at))}</small><div>${esc(r.v)}</div></div></div>`).join("")}
         <textarea id="th-text" placeholder="Reply…"></textarea>
         <div class="row end"><button class="link" data-th="cancel">Close</button><button class="primary" data-th="reply">Reply</button></div>`;
    box.classList.remove("hidden");
    const p = toScreen(s, d.x + 44, d.y - 44);
    box.style.left = clamp(p.x + 8, 8, W - box.offsetWidth - 8) + "px";
    box.style.top = clamp(p.y, 60, H - box.offsetHeight - 70) + "px";
    const text = $("th-text"); setTimeout(() => text.focus(), 0);
    text.onkeydown = e => { if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) box.querySelector('[data-th="post"],[data-th="reply"]').click(); if (e.key === "Escape") closeThread(); e.stopPropagation(); };
    box.onclick = e => {
      const b = e.target.closest("[data-th]"); if (!b) return;
      const v = text.value.trim(), now = pageItems(it.page).get(it.id);
      const save = data => commit(it.page, now ? [now] : [], [makeItem(it.id, it.page, data)]);
      switch (b.dataset.th) {
        case "cancel": closeThread(); break;
        case "post": if (v) save(Object.assign({}, d, { v })); closeThread(); break;
        case "reply": if (v && now) { save(Object.assign({}, now.data, { r: [...(now.data.r || []), { by: me.name, c: me.color, v, at: Date.now() }] })); openThread(pageItems(it.page).get(it.id)); } break;
        case "resolve": if (now) save(Object.assign({}, now.data, { done: !now.data.done })); closeThread(); break;
        case "delete": if (now) commit(it.page, [now], []); closeThread(); break;
      }
    };
  }
  const closeThread = () => $("thread").classList.add("hidden");
  function commentAt(s, pt) {
    return [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "cmt" && pt.x >= it.b.x0 - 4 && pt.x <= it.b.x1 + 4 && pt.y >= it.b.y0 - 4 && pt.y <= it.b.y1 + 4);
  }
  function addComment(s, pt) {
    const it = makeItem(newId(), s.page.key, { t: "cmt", x: r1(clamp(pt.x, 0, s.page.w - 44)), y: r1(clamp(pt.y, 44, s.page.h)), by: me.name, c: me.color, v: "", r: [], done: false, at: Date.now() });
    openThread(it, true);
  }

  // ---------------------------------------------------------------- emoji stamps & floating reactions
  const REACTIONS = ["👍", "❤️", "😂", "🎉", "🔥", "👏", "😮", "🤔"];
  const STAMPS = ["👍", "❤️", "⭐", "✅", "❌", "❓", "💡", "🔥", "🎯", "⚠️", "👀", "🙏"];
  let stampEmoji = store.get("nt.stamp", "👍");
  const floats = [];
  function sendReaction(e) {
    const s = currentSlot(); if (!s) return;
    const p = pointer.x != null && slotAt(pointer.x, pointer.y) === s ? toPage(s, pointer.x, pointer.y) : toPage(s, W / 2, H * 0.6);
    const r = { u: me.id, e, pg: s.page.key, x: r1(p.x), y: r1(p.y), n: me.name };
    floats.push(Object.assign({ t0: performance.now() }, r)); render();
    channel && channel.send("react", r);
  }
  function stampAt(s, pt) {
    commit(s.page.key, [], [makeItem(newId(), s.page.key, { t: "emo", x: r1(pt.x), y: r1(pt.y), e: stampEmoji, s: 40 })]);
  }
  const EMOJI_FONT = s => `${s}px "Apple Color Emoji","Segoe UI Emoji","Noto Color Emoji",sans-serif`;

  // ---------------------------------------------------------------- shared timer & voting (board-wide "meta" items)
  function metaItem(id) { for (const m of items.values()) { const it = m.get(id); if (it) return it; } return null; }
  function setMeta(id, data) {
    const old = metaItem(id), key = old ? old.page : (pages[0] && pages[0].key);
    if (!key) return;
    commit(key, old ? [old] : [], [makeItem(id, key, data)], false);
    refreshMeta();
  }
  function timerLeft(d) { return !d ? 0 : d.run ? Math.max(0, d.end - Date.now()) : Math.max(0, d.left || 0); }
  let beepedFor = 0;
  function beep() {
    try {
      const ac = new (window.AudioContext || window.webkitAudioContext)();
      [0, 0.25, 0.5].forEach(t => { const o = ac.createOscillator(), g = ac.createGain(); o.frequency.value = 880; o.connect(g); g.connect(ac.destination);
        g.gain.setValueAtTime(0.18, ac.currentTime + t); g.gain.exponentialRampToValueAtTime(0.001, ac.currentTime + t + 0.2); o.start(ac.currentTime + t); o.stop(ac.currentTime + t + 0.22); });
    } catch { }
  }
  function updateTimerPill() {
    const it = metaItem("timer"), d = it && it.data, pill = $("timer-pill");
    if (!d || (!d.run && !d.left)) { pill.classList.add("hidden"); return; }
    const ms = timerLeft(d), sec = Math.ceil(ms / 1000);
    pill.classList.remove("hidden");
    pill.classList.toggle("done", ms <= 0); pill.classList.toggle("paused", !d.run);
    pill.textContent = `⏱ ${Math.floor(sec / 60)}:${String(sec % 60).padStart(2, "0")}${d.run ? "" : " ⏸"}`;
    if (d.run && ms <= 0 && beepedFor !== d.end) { beepedFor = d.end; beep(); toast("⏰ Time's up!", 4000); }
  }
  function timerDialog() {
    const it = metaItem("timer"), d = it && it.data, active = d && (d.run || d.left);
    modal(`<h3>Timer</h3><p>Everyone in the notebook sees the same countdown.</p>
      <div class="row">${[1, 3, 5, 10, 15, 30].map(m => `<button class="choice" data-min="${m}">${m} min</button>`).join("")}</div>
      ${active ? `<div class="row"><button class="secondary" data-a="plus">+1 min</button><button class="secondary" data-a="pause">${d.run ? "Pause" : "Resume"}</button><button class="secondary" data-a="stop">Stop</button></div>` : ""}
      <div class="row end"><button class="link" data-a="close">Close</button></div>`, (a, close, card, t) => {
      const cur2 = metaItem("timer"), cd = cur2 && cur2.data;
      if (t.dataset.min) { setMeta("timer", { t: "timer", run: true, end: Date.now() + Number(t.dataset.min) * 60000, left: 0, by: me.name }); close(); }
      if (a === "plus" && cd) setMeta("timer", cd.run ? Object.assign({}, cd, { end: cd.end + 60000 }) : Object.assign({}, cd, { left: (cd.left || 0) + 60000 }));
      if (a === "pause" && cd) setMeta("timer", cd.run ? Object.assign({}, cd, { run: false, left: timerLeft(cd) }) : Object.assign({}, cd, { run: true, end: Date.now() + (cd.left || 0), left: 0 }));
      if (a === "stop") setMeta("timer", { t: "timer", run: false, end: 0, left: 0 });
      if (a) close();
    });
  }
  setInterval(() => { if (code) updateTimerPill(); }, 250);

  function voteState() { const v = metaItem("vote"); return v ? v.data : null; }
  function votesOf() { // sticky id -> count (current session only), plus my own list
    const v = voteState(), counts = new Map(); let mine = [];
    if (!v) return { counts, mine };
    for (const m of items.values()) for (const it of m.values()) {
      if (it.data.t !== "votes" || it.data.sid !== v.sid) continue;
      if (it.id === "votes-" + me.id) mine = it.data.ids || [];
      for (const id of it.data.ids || []) counts.set(id, (counts.get(id) || 0) + 1);
    }
    return { counts, mine };
  }
  function toggleVote(st) {
    const v = voteState(); if (!v || !v.on) return;
    const { mine } = votesOf();
    let ids = mine.slice();
    if (ids.includes(st.id)) ids.splice(ids.indexOf(st.id), 1);
    else if (ids.length >= v.per) { toast(`You've used all ${v.per} votes — click a voted note to take one back`, 2500); return; }
    else ids.push(st.id);
    setMeta("votes-" + me.id, { t: "votes", sid: v.sid, n: me.name, ids });
  }
  function voteDialog() {
    const v = voteState();
    if (v && v.on) { endVote(); return; }
    let per = 3;
    modal(`<h3>Start voting</h3><p>Everyone votes on sticky notes by clicking them. Results show when you end the vote.</p>
      <label>Topic</label><input id="vt" placeholder="e.g. Which idea should we do first?">
      <label>Votes per person</label><div class="row">${[1, 3, 5, 10].map(n => `<button class="choice ${n === per ? "on" : ""}" data-per="${n}">${n}</button>`).join("")}</div>
      <div class="row end"><button class="link" data-a="close">Cancel</button><button class="primary" data-a="go">Start</button></div>`, (a, close, card, t) => {
      if (t.dataset.per) { per = Number(t.dataset.per); card.querySelectorAll("[data-per]").forEach(b => b.classList.toggle("on", b === t)); return; }
      if (a === "go") { setMeta("vote", { t: "vote", on: true, per, sid: randomKey(6), title: $("vt").value.trim().slice(0, 100), by: me.name, res: false }); close(); }
      if (a === "close") close();
    });
  }
  function endVote() {
    const v = voteState(); if (!v) return;
    setMeta("vote", Object.assign({}, v, { on: false, res: true }));
    showResults();
  }
  function showResults() {
    const v = voteState(), { counts } = votesOf();
    const rows = [];
    for (const m of items.values()) for (const it of m.values()) if (it.data.t === "sticky" && counts.get(it.id)) rows.push({ it, n: counts.get(it.id) });
    rows.sort((a, b) => b.n - a.n);
    modal(`<h3>Results${v && v.title ? ": " + esc(v.title) : ""}</h3>
      <div class="results">${rows.length ? rows.map(r => `<button data-key="${r.it.page}" data-id="${r.it.id}"><small>${r.n} vote${r.n > 1 ? "s" : ""}</small>${esc((r.it.data.v || "(empty note)").slice(0, 120))}</button>`).join("") : `<p class="muted">No votes yet.</p>`}</div>
      <div class="row end"><button class="link" data-a="clear">Hide results</button><button class="primary" data-a="close">Done</button></div>`, (a, close, card, t) => {
      if (a === "clear") { const cv = voteState(); if (cv) setMeta("vote", Object.assign({}, cv, { res: false })); close(); }
      if (a === "close") close();
      if (t.dataset.id) { close(); const it = pageItems(t.dataset.key).get(t.dataset.id); if (it) zoomToBox(it.page, it.b.x0 - 200, it.b.y0 - 200, it.b.x1 - it.b.x0 + 400, it.b.y1 - it.b.y0 + 400); }
    });
  }
  function refreshMeta() {
    const v = voteState(), banner = $("vote-banner");
    if (v && v.on) {
      const { mine } = votesOf();
      banner.classList.remove("hidden");
      banner.querySelector("span").textContent = `🗳 ${v.title ? v.title + " — " : ""}click sticky notes to vote · ${v.per - mine.length} of ${v.per} left`;
    } else banner.classList.add("hidden");
    updateTimerPill(); render();
  }
  function drawVoteBadges(c = octx) {
    const v = voteState(); if (!v || (!v.on && !v.res)) return;
    const { counts, mine } = votesOf();
    for (const s of slots) for (const it of pageItems(s.page.key).values()) {
      if (it.data.t !== "sticky") continue;
      const n = v.on ? mine.filter(id => id === it.id).length : counts.get(it.id) || 0;
      if (!n && !v.on) continue;
      const p = toScreen(s, it.data.x + it.data.w, it.data.y);
      c.setTransform(dpr, 0, 0, dpr, 0, 0);
      if (v.on && !n) { c.globalAlpha = 0.35; }
      c.beginPath(); c.arc(p.x - 4, p.y + 4, 14, 0, 7); c.fillStyle = v.on ? css(me.color) : "#2f6bff"; c.fill();
      c.fillStyle = "#fff"; c.font = "bold 13px system-ui, sans-serif"; c.textAlign = "center"; c.textBaseline = "middle";
      c.fillText(v.on ? (n ? "✓" : "+") : String(n), p.x - 4, p.y + 5); c.globalAlpha = 1; c.textAlign = "start"; c.textBaseline = "alphabetic";
    }
  }

  // ---------------------------------------------------------------- templates
  const SY = STICKY_COLORS;
  const st = (_id, x, y, v, c = SY[0], w = 220, h = 220) => ({ _id, t: "sticky", x, y, w, h, c, s: Math.round(w / 6), v });
  const fr = (_id, x, y, w, h, v) => ({ _id, t: "frame", x, y, w, h, v, c: 0xFFFFFFFF | 0 });
  const cn = (a, b, ar = 1) => ({ t: "conn", a: { id: a, x: 0, y: 0 }, b: { id: b, x: 0, y: 0 }, c: 0xFF5F6368 | 0, s: 3, ar });
  const TEMPLATES_BOARD = {
    "Kanban board": () => [fr("f1", 0, 0, 560, 1000, "To do"), fr("f2", 620, 0, 560, 1000, "Doing"), fr("f3", 1240, 0, 560, 1000, "Done"),
      st("a", 40, 40, "Task 1", SY[0], 230, 160), st("b", 290, 40, "Task 2", SY[0], 230, 160), st("c", 660, 40, "In progress", SY[4], 230, 160), st("d", 1280, 40, "Finished", SY[3], 230, 160)],
    "Mind map": () => {
      const out = [st("c", -150, -150, "Main idea", SY[4], 300, 300)];
      const ideas = ["Idea", "Question", "Example", "Fact", "Link", "Next step"];
      ideas.forEach((v, i) => { const a = i / ideas.length * Math.PI * 2, x = Math.cos(a) * 620 - 110, y = Math.sin(a) * 460 - 110; out.push(st("n" + i, x, y, v, SY[i % 6])); out.push(cn("c", "n" + i, 0)); });
      return out;
    },
    "Brainstorm": () => {
      const out = [fr("f", 0, 0, 1460, 1000, "Brainstorm")];
      for (let i = 0; i < 8; i++) out.push(st("s" + i, 50 + (i % 4) * 350, 60 + Math.floor(i / 4) * 460, "", SY[i % 5], 300, 300));
      return out;
    },
    "Retrospective": () => [fr("f1", 0, 0, 560, 900, "😊 Went well"), fr("f2", 620, 0, 560, 900, "🤔 To improve"), fr("f3", 1240, 0, 560, 900, "🚀 Actions"),
      st("a", 40, 40, "", SY[3]), st("b", 660, 40, "", SY[2]), st("c", 1280, 40, "", SY[4])],
    "SWOT analysis": () => [fr("s", 0, 0, 760, 600, "💪 Strengths"), fr("w", 820, 0, 760, 600, "⚠️ Weaknesses"), fr("o", 0, 680, 760, 600, "🌱 Opportunities"), fr("t", 820, 680, 760, 600, "⛈ Threats"),
      st("a", 40, 40, "", SY[3]), st("b", 860, 40, "", SY[2]), st("c", 40, 720, "", SY[4]), st("d", 860, 720, "", SY[1])],
    "Flowchart": () => {
      const sh = (_id, kind, x, y, w, h, label, fill) => [
        { _id, t: "ink", sh: kind, k: K.BALLPOINT, c: 0xFF1E1E1E | 0, s: 3, fill, op: 1,
          p: densify(shapePolys(kind, { x, y }, { x: x + w, y: y + h }, false)[0]),
          a: { x, y }, b: { x: x + w, y: y + h } },
        { t: "text", x: x + w * 0.14, y: y + h * 0.34, w: w * 0.72, s: 24, c: 0xFF1E1E1E | 0, b: false, f: 1, v: label },
      ];
      return [
        ...sh("s", "ellipse", 0, 0, 240, 120, "Start", "#C5E1A5"),
        ...sh("p", "rect", -10, 220, 260, 130, "Process step", "#B3E5FC"),
        ...sh("q", "diamond", -20, 450, 280, 190, "Decision?", "#FFF176"),
        ...sh("y", -360, 740, 240, 130, "Yes → …", "#C5E1A5"),
        ...sh("n", 360, 740, 240, 130, "No → …", "#F8BBD0"),
        ...sh("e", 0, 990, 240, 120, "Done", "#D1C4E9"),
        cn("s", "p"), cn("p", "q"), cn("q", "y"), cn("q", "n"), cn("y", "e"), cn("n", "e"),
      ];
    },
    "Weekly planner": () => ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"].flatMap((d, i) => [fr("d" + i, (i % 4) * 420, Math.floor(i / 4) * 640, 380, 580, d), st("t" + i, (i % 4) * 420 + 40, Math.floor(i / 4) * 640 + 40, "", SY[i % 6], 300, 200)]),
  };
  function templatesDialog() {
    modal(`<h3>Templates</h3><p>Adds a ready-made layout in the middle of your view. Everything is editable.</p>
      <div class="row">${Object.keys(TEMPLATES_BOARD).map(k => `<button class="choice" data-tplb="${esc(k)}">${esc(k)}</button>`).join("")}</div>
      <div class="row end"><button class="link" data-a="close">Close</button></div>`, (a, close, card, t) => {
      if (a === "close") return close();
      if (t.dataset.tplb) { close(); insertTemplate(TEMPLATES_BOARD[t.dataset.tplb]()); }
    });
  }
  /** Places a template: scaled to fit a normal page, centred on the view (infinite canvases keep full size). */
  function insertTemplate(list) {
    const s = currentSlot(); if (!s) return;
    let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
    for (const d of list) {
      if (d.t === "conn") continue;
      if (d.t === "ink" && d.a && d.b) {
        x0 = Math.min(x0, d.a.x, d.b.x); y0 = Math.min(y0, d.a.y, d.b.y);
        x1 = Math.max(x1, d.a.x, d.b.x); y1 = Math.max(y1, d.a.y, d.b.y);
      } else {
        const h = d.t === "frame" ? 44 : 0;
        const dh = d.h != null ? d.h : (d.s || 20) * 1.5;
        x0 = Math.min(x0, d.x); y0 = Math.min(y0, d.y - h);
        x1 = Math.max(x1, d.x + (d.w || 100)); y1 = Math.max(y1, d.y + dh);
      }
    }
    const page = s.page, k = page.inf ? 1 : Math.min(1, (page.w - 80) / Math.max(1, x1 - x0), (page.h - 80) / Math.max(1, y1 - y0));
    const c = toPage(s, W / 2, (H + topInset()) / 2);
    const w = (x1 - x0) * k, h = (y1 - y0) * k;
    const left = clamp(c.x - w / 2, 40, Math.max(40, page.w - w - 40)), top = clamp(c.y - h / 2, 40 + 44 * k, Math.max(40, page.h - h - 40));
    const scaled = list.map(d => { const nd = transformData(d, k, x0, y0, left - x0, top - y0); return nd.t === "sticky" ? Object.assign(nd, { s: Math.round(nd.w / 7.5) }) : nd; });
    pasteItemsAt(s, scaled, 0, 0);
    zoomToBox(page.key, left - 40, top - 80, w + 80, h + 120);
  }

  // ================================================================== MENU ACTIONS

  function pageStyleDialog(s = currentSlot()) {
    if (!s) return;
    const page = s.page;
    let tpl = page.tpl, paper = page.paper, inf = page.inf, all = false;
    const html = () => `<h3>Page ${slots.indexOf(s) + 1}: template &amp; paper</h3>
      ${page.bg ? `<p>This page has a PDF/scan background; the template is hidden behind it.</p>` : ""}
      <label>Template</label><div class="row">${TEMPLATES.map(([k, l]) => `<button class="choice ${k === tpl ? "on" : ""}" data-tpl="${k}">${l}</button>`).join("")}</div>
      <label>Paper colour</label><div class="row">${PAPERS.map(c => `<button class="paper ${c === paper ? "on" : ""}" data-paper="${c}" style="background:${css(c)}"></button>`).join("")}</div>
      <div class="row"><button class="choice ${inf ? "on" : ""}" data-inf="1">Infinite page (grows as you write)</button>
      <button class="choice ${all ? "on" : ""}" data-all="1">Apply to all pages</button></div>
      <div class="row end"><button class="link" data-a="close">Cancel</button><button class="primary" data-a="ok">Apply</button></div>`;
    modal(html(), async (a, close, card, t) => {
      if (a === "close") return close();
      if (t.dataset.tpl) tpl = t.dataset.tpl;
      if (t.dataset.paper) paper = Number(t.dataset.paper);
      if (t.dataset.inf) inf = !inf;
      if (t.dataset.all) all = !all;
      if (a === "ok") {
        close();
        const targets = all ? pages : [page];
        for (const p of targets) {
          if (!p.bg) {
            p.tpl = tpl;
            p.inf = inf;
          }
          p.paper = paper;
        }
        caches.clear();
        relayout();
        render();
        renderPagesPanel();
        await pushPages(targets);
        return;
      }
      card.innerHTML = html();
    });
  }

  function searchDialog() {
    const close = modal(`<h3>Search typed text</h3><input id="q" placeholder="Search text boxes…"><div class="results" id="res"></div>
      <p class="muted" style="font-size:12px">Handwriting search is available on the pad (it uses on-device recognition).</p>
      <div class="row end"><button class="link" data-a="close">Close</button></div>`, (a, c, card, t) => {
      if (a === "close") return c();
      if (t.dataset.key) {
        c();
        const s = slotOf(t.dataset.key), it = pageItems(t.dataset.key).get(t.dataset.id);
        if (s && it) { stopFollow(); scrollTo((s.top + it.b.y0) * zoom - (H + topInset()) / 3); flash = { key: t.dataset.key, b: it.b, t: performance.now() + 380 }; }
      }
    });
    void close;
    const q = $("q"), res = $("res");
    q.focus();
    q.oninput = () => {
      const v = q.value.trim().toLowerCase(); res.innerHTML = "";
      if (!v) return;
      let n = 0;
      slots.forEach((s, i) => {
        for (const it of pageItems(s.page.key).values()) {
          const hay = it.data.t === "cmt" ? [it.data.v, ...(it.data.r || []).map(r => r.v)].join(" ") : it.data.v;
          if (!["text", "sticky", "frame", "cmt"].includes(it.data.t) || !String(hay || "").toLowerCase().includes(v) || n > 60) continue;
          n++;
          const text = String(hay || ""), at = text.toLowerCase().indexOf(v);
          const snippet = (at > 30 ? "…" : "") + text.slice(Math.max(0, at - 30), at + v.length + 50);
          res.insertAdjacentHTML("beforeend", `<button data-key="${s.page.key}" data-id="${it.id}"><small>Page ${i + 1}</small>${esc(snippet)}</button>`);
        }
      });
      if (!n) res.innerHTML = `<p class="muted">No matches</p>`;
    };
  }

  async function renameBoard() {
    if (readOnly) return;
    const t = await prompt2("Rename notebook", title); if (!t || t === title) return;
    setTitle(t);
    if (code) {
      await boardCopies.rename(code, t);
      const recent = store.get("nt.recent", []) || [];
      const idx = recent.findIndex(r => r.code === code);
      if (idx >= 0) { recent[idx].title = t; store.set("nt.recent", recent); }
      if (API && KEY) {
        try {
          await rpc("nt_rename_board", { p_code: code, p_title: t });
          channel && channel.send("sync", { u: me.id });
          broadcastUserLive("board_renamed", { code, title: t });
        } catch (e) { console.warn("Remote rename skipped:", e); }
      }
    }
    toast("Notebook renamed", 1200);
  }

  // ---------------------------------------------------------------- export

  function renderPageCanvas(page, scale, top = 0, bottom = page.h) {
    const c = document.createElement("canvas");
    c.width = Math.max(1, Math.round(page.w * scale)); c.height = Math.max(1, Math.round((bottom - top) * scale));
    const g = c.getContext("2d");
    g.setTransform(scale, 0, 0, scale, 0, -top * scale);
    paintPage(g, page, top, bottom);
    return c;
  }
  function pageUrls(list) {
    const u = [];
    for (const p of list) { if (p.bg) u.push(p.bg); for (const it of pageItems(p.key).values()) if (it.data.t === "img") u.push(it.data.u); }
    return u;
  }
  function download(blob, name) {
    const a = document.createElement("a"); a.href = URL.createObjectURL(blob); a.download = name;
    document.body.appendChild(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(a.href), 4000);
  }
  const safeName = () => (title || "notes").replace(/[\\/:*?"<>|]+/g, "_").slice(0, 80);
  async function exportPng() {
    const s = currentSlot(); if (!s) return;
    const tk = task("Preparing image…");
    try {
      tk.set("Loading pictures…"); await imagesReady(pageUrls([s.page]));
      await sleep(0);
      const scale = Math.min(2, 16000 / s.page.h, 16000 / s.page.w);
      const c = renderPageCanvas(s.page, scale);
      const blob = await new Promise(r => c.toBlob(r, "image/png"));
      c.width = c.height = 0;
      download(blob, `${safeName()} - page ${slots.indexOf(s) + 1}.png`); tk.done("Page downloaded");
    } catch (e) { tk.fail("Couldn't export: " + e.message); }
  }
  let exportingPdf = false;
  /** PDF in the background: one page per step with a progress chip, so the board stays usable. */
  async function exportPdf() {
    if (exportingPdf) { toast("A PDF is already being made", 1800); return; }
    exportingPdf = true;
    const tk = task("Preparing PDF…", { cancel: () => { } });
    try {
      if (!window.jspdf) { tk.set("Loading PDF tools…"); await loadScript("https://cdnjs.cloudflare.com/ajax/libs/jspdf/2.5.1/jspdf.umd.min.js"); }
      tk.set("Loading pictures…"); await imagesReady(pageUrls(pages));
      const { jsPDF } = window.jspdf;
      const PT = 595.28 / 1240; // A4 width in points per page unit
      // infinite (tall) pages are split into A4-shaped sheets, empty paper at the bottom is left out
      const sheets = [];
      for (const p of pages.slice()) {
        const sheetH = p.inf ? p.w * 1754 / 1240 : p.h;
        let lastInk = 0;
        if (p.inf) for (const it of pageItems(p.key).values()) if (!it.meta) lastInk = Math.max(lastInk, it.b.y1);
        const usedH = p.inf ? Math.max(sheetH, Math.ceil((lastInk + 40) / sheetH) * sheetH) : p.h;
        for (let top = 0; top < usedH - 1; top += sheetH) sheets.push({ p, top, bottom: Math.min(top + sheetH, usedH) });
      }
      let doc = null;
      for (let i = 0; i < sheets.length; i++) {
        if (tk.cancelled) return;
        tk.set(`Making PDF — page ${i + 1} of ${sheets.length}`, i / sheets.length, "You can keep working");
        await sleep(16); // let a frame through between pages
        const { p, top, bottom } = sheets[i];
        const baseScale = p.bg ? 1.85 : 1.65;
        const maxScale = Math.sqrt(12e6 / Math.max(1, p.w * (bottom - top)));
        const c = renderPageCanvas(p, Math.min(baseScale, maxScale), top, bottom);
        const blob = await new Promise(r => c.toBlob(r, "image/jpeg", 0.91));
        c.width = c.height = 0;
        if (!blob) throw new Error("Failed rendering PDF page " + (i + 1));
        const bytes = new Uint8Array(await blob.arrayBuffer());
        const w = p.w * PT, h = (bottom - top) * PT, orient = w > h ? "l" : "p";
        if (!doc) doc = new jsPDF({ unit: "pt", format: [w, h], orientation: orient, compress: true });
        else doc.addPage([w, h], orient);
        doc.addImage(bytes, "JPEG", 0, 0, w, h, undefined, "FAST");
      }
      if (tk.cancelled || !doc) return;
      tk.set("Saving PDF…", 1);
      await sleep(0);
      download(doc.output("blob"), safeName() + ".pdf");
      tk.done("PDF downloaded");
    } catch (e) { tk.fail("PDF export failed: " + e.message); }
    finally { exportingPdf = false; }
  }

  // ---------------------------------------------------------------- PDF import

  async function loadPdfJs() {
    if (window.pdfjsLib) return;
    await loadScript("https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.min.js");
    window.pdfjsLib.GlobalWorkerOptions.workerSrc = "https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.worker.min.js";
  }
  /** Adds pages after the last one, each with [url] as its background picture. */
  async function addBackgroundPages(list) {
    let last = pages[pages.length - 1]; const out = [];
    for (const { url, w, h } of list) {
      const p = newPageLike(last, { w: 1240, h: Math.round(1240 * h / w), tpl: "BLANK", paper: PAPERS[0], inf: false, bg: url });
      pages.push(p); out.push(p); last = p;
    }
    relayout(); await pushPages(out);
    return out;
  }
  async function renderPdfPageBlob(pdf, pageNum) {
    const pg = await pdf.getPage(pageNum), vp1 = pg.getViewport({ scale: 1 });
    const scale = clamp(2100 / Math.max(1, vp1.width), 1.5, 2.5), vp = pg.getViewport({ scale });
    const c = document.createElement("canvas"); c.width = Math.round(vp.width); c.height = Math.round(vp.height);
    const g = c.getContext("2d"); g.fillStyle = "#fff"; g.fillRect(0, 0, c.width, c.height);
    await pg.render({ canvasContext: g, viewport: vp }).promise;
    const blob = await new Promise(r => c.toBlob(r, "image/jpeg", 0.88));
    c.width = c.height = 0;
    return { blob, vp1 };
  }
  async function importPdf(file) {
    if (!file) return;
    const tk = task("Reading PDF…", { cancel: () => { } });
    try {
      await loadPdfJs();
      const pdf = await window.pdfjsLib.getDocument({ data: await file.arrayBuffer() }).promise;
      let replaceBlankFirst = pages.length === 1 && !pages[0].bg && pageItems(pages[0].key).size === 0;
      const blankKey = replaceBlankFirst ? pages[0].key : null;
      let firstKey = null;
      for (let i = 1; i <= pdf.numPages; i++) {
        if (tk.cancelled) break;
        tk.set(`Importing PDF — page ${i} of ${pdf.numPages}`, (i - 1) / pdf.numPages, "Pages appear as they're ready");
        const { blob, vp1 } = await renderPdfPageBlob(pdf, i);
        const url = await saveMediaBlob(blob, "jpg", p => tk.set(null, (i - 1 + p) / pdf.numPages, "Pages appear as they're ready"));
        if (replaceBlankFirst && blankKey) {
          replaceBlankFirst = false;
          const nextW = 1240, nextH = Math.round(1240 * vp1.height / vp1.width);
          pages[0] = Object.assign({}, pages[0], { w: nextW, h: nextH, tpl: "BLANK", paper: PAPERS[0], inf: false, bg: url });
          caches.delete(blankKey);
          relayout(); updateFit();
          await pushPages([pages[0]]);
          firstKey = blankKey;
          const s = slotOf(firstKey); if (s) scrollTo(s.top * zoom - topInset());
          render(); renderPagesPanel();
        } else {
          const [p] = await addBackgroundPages([{ url, w: vp1.width, h: vp1.height }]);
          if (!firstKey) {
            firstKey = p.key; updateFit();
            const s = slotOf(firstKey); if (s) scrollTo(s.top * zoom - topInset());
          }
          renderPagesPanel();
        }
      }
      if (!tk.cancelled) tk.done(`Imported ${pdf.numPages} page${pdf.numPages > 1 ? "s" : ""}`, 2500);
    } catch (e) { tk.fail("PDF import failed: " + e.message); }
  }

  // ---------------------------------------------------------------- pages panel: see, reorder, duplicate, delete

  let ppOpen = false, ppTimer = 0;
  const ICO = {
    up: '<svg viewBox="0 0 24 24"><path d="M12 19V5M6 11l6-6 6 6"/></svg>',
    down: '<svg viewBox="0 0 24 24"><path d="M12 5v14M6 13l6 6 6-6"/></svg>',
    dup: '<svg viewBox="0 0 24 24"><rect x="8" y="8" width="12" height="13" rx="2"/><path d="M16 8V5a2 2 0 00-2-2H6a2 2 0 00-2 2v11a2 2 0 002 2h2"/></svg>',
    style: '<svg viewBox="0 0 24 24"><rect x="4" y="3" width="16" height="18" rx="2"/><path d="M8 8h8M8 12h8M8 16h5"/></svg>',
    del: '<svg viewBox="0 0 24 24"><path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13"/></svg>',
  };
  function togglePages(open = !ppOpen) {
    ppOpen = open; $("pages-panel").classList.toggle("hidden", !open);
    if (open) { $("menu").classList.add("hidden"); closeHistory(); renderPagesPanel(); }
  }
  const schedulePagesPanel = () => { if (!ppOpen) return; clearTimeout(ppTimer); ppTimer = setTimeout(renderPagesPanel, 500); };
  function markCurrentPage() {
    if (!ppOpen) return;
    const s = currentSlot(), i = s ? slots.indexOf(s) : -1;
    $("pp-list").querySelectorAll(".pp-item").forEach((el, k) => el.classList.toggle("cur", k === i));
  }
  function pageLabel(p) {
    if (p.bg) return "Scan / PDF page";
    if (p.inf) return "Infinite canvas";
    const t = (TEMPLATES.find(x => x[0] === p.tpl) || [0, "Blank"])[1];
    return t + (p.w > p.h ? " · landscape" : "");
  }
  function renderPagesPanel() {
    if (!ppOpen) return;
    const list = $("pp-list"), keep = list.scrollTop; list.innerHTML = "";
    $("pp-count").textContent = `· ${pages.length}`;
    const cur = currentSlot();
    pages.forEach((p, i) => {
      const el = document.createElement("div"); el.className = "pp-item" + (cur && cur.page === p ? " cur" : "");
      const tw = 172, shownH = Math.min(p.h, p.w * 1.42), thH = Math.round(tw * shownH / p.w);
      const th = document.createElement("canvas"); th.width = tw; th.height = thH; th.style.height = (86 * thH / tw) + "px";
      el.appendChild(th);
      const n = [...pageItems(p.key).values()].filter(it => !it.meta).length;
      const meta = document.createElement("div"); meta.className = "pp-meta";
      meta.innerHTML = `<b>Page ${i + 1}</b><small>${esc(pageLabel(p))}${n ? ` · ${n} item${n > 1 ? "s" : ""}` : " · empty"}</small>
        <div class="pp-acts"><button data-pp="up" title="Move up" ${i === 0 ? "disabled" : ""}>${ICO.up}</button><button data-pp="down" title="Move down" ${i === pages.length - 1 ? "disabled" : ""}>${ICO.down}</button>
        <button data-pp="dup" title="Duplicate">${ICO.dup}</button><button data-pp="style" title="Template & paper">${ICO.style}</button><button data-pp="del" class="del" title="Delete page">${ICO.del}</button></div>`;
      el.appendChild(meta);
      el.onclick = e => {
        const b = e.target.closest("[data-pp]");
        if (!b) { const s = slotOf(p.key); if (s) { stopFollow(); scrollTo(s.top * zoom - topInset()); } return; }
        e.stopPropagation();
        ({ up: () => movePage(p.key, -1), down: () => movePage(p.key, 1), dup: () => duplicatePage(p.key),
          style: () => pageStyleDialog(slotOf(p.key)), del: () => deletePage(slotOf(p.key)) })[b.dataset.pp]();
      };
      list.appendChild(el);
      // thumbnails paint when the browser is idle
      (window.requestIdleCallback || (f => setTimeout(f, 30)))(() => {
        const g = th.getContext("2d"), k = tw / p.w;
        g.setTransform(k, 0, 0, k, 0, 0);
        try { paintPage(g, p, 0, shownH); } catch { }
      });
    });
    list.scrollTop = keep;
  }
  /** Renumbers page positions after a reorder/insert and saves the ones that changed. */
  async function savePageOrder(extra) {
    const changed = new Set(extra || []);
    pages.forEach((p, i) => { if (p.pos !== i) { p.pos = i; changed.add(p); } });
    relayout(); renderPagesPanel();
    await pushPages([...changed]);
  }
  async function movePage(key, dir) {
    const i = pages.findIndex(p => p.key === key), j = i + dir;
    if (i < 0 || j < 0 || j >= pages.length) return;
    [pages[i], pages[j]] = [pages[j], pages[i]];
    await savePageOrder();
    const s = slotOf(key); if (s) scrollTo(s.top * zoom - topInset());
  }
  // ---------------------------------------------------------------- flashcards
  // A card is an item of the page it was made on: {t:"card", q, a, qd, ad, bg}. Each side is text (q, a)
  // and/or a copy of selected handwriting (qd, ad: item data). Reviews are personal: {iv, e, n, due, t}.

  const DAY = 86400000, GRADES = ["Again", "Hard", "Good", "Easy"];
  const allCards = () => { const o = []; for (const p of pages) for (const it of pageItems(p.key).values()) if (it.data.t === "card") o.push(it); return o.sort((a, b) => a.n - b.n); };
  /** SM-2, as in Anki: [g] 0 again … 3 easy. Intervals are in days, due at the start of that day. */
  function nextReview(s, g, now = Date.now()) {
    const n = s ? s.n : 0, iv = s ? s.iv : 0, e = s ? s.e : 2.5;
    const r = { n: n + 1, e, iv: 0, t: now };
    if (g === 0) return Object.assign(r, { n: 0, e: Math.max(1.3, e - 0.2), due: now });
    if (g === 1) { r.iv = Math.max(1, Math.round(iv * 1.2)); r.e = Math.max(1.3, e - 0.15); }
    const good = n === 0 ? 1 : n === 1 ? 3 : Math.max(iv + 1, Math.round(iv * e));
    if (g === 2) r.iv = good;
    if (g === 3) { r.iv = n === 0 ? 4 : Math.max(good + 1, Math.round(good * 1.3)); r.e = e + 0.15; }
    r.iv = Math.min(r.iv, 3650);
    const d = new Date(now); d.setHours(0, 0, 0, 0); d.setDate(d.getDate() + r.iv);
    return Object.assign(r, { due: d.getTime() });
  }
  const spanText = iv => iv < 1 ? "now" : iv < 31 ? `${iv} day${iv > 1 ? "s" : ""}` : iv < 365 ? `${Math.round(iv / 30)} mo` : `${r1(iv / 365)} y`;

  let reviews = null; // card id -> review
  const reviewsKey = () => "nt.cards." + (code || "local");
  const syncsReviews = () => !!(code && channel && auth.user && !isViewCode(code));
  async function loadReviews() {
    reviews = store.get(reviewsKey(), {}) || {};
    if (!syncsReviews()) return;
    try {
      const theirs = await rpc("nt_reviews", { p_code: code }) || {}, mine = {};
      for (const [id, r] of Object.entries(theirs)) if (!reviews[id] || reviews[id].t < r.t) reviews[id] = r;
      for (const [id, r] of Object.entries(reviews)) if (!theirs[id] || theirs[id].t < r.t) mine[id] = r; // made offline
      store.set(reviewsKey(), reviews);
      if (Object.keys(mine).length) await rpc("nt_review", { p_code: code, p_reviews: mine });
    } catch (e) { console.warn("reviews", e); }
  }
  function saveReview(id, r) {
    reviews[id] = r; store.set(reviewsKey(), reviews);
    if (syncsReviews()) rpc("nt_review", { p_code: code, p_reviews: { [id]: r } }).catch(e => console.warn("review", e)); // sent again by loadReviews
  }
  const isDue = (it, now = Date.now()) => !reviews[it.id] || reviews[it.id].due <= now;

  /** Draws copied handwriting on a canvas of its own. */
  function drawingCanvas(data, paper) {
    const list = sorted(data.map((d, i) => { const it = makeItem(i, "", d); return it; }));
    let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
    for (const { b } of list) { x0 = Math.min(x0, b.x0); y0 = Math.min(y0, b.y0); x1 = Math.max(x1, b.x1); y1 = Math.max(y1, b.y1); }
    const pad = 14, w = x1 - x0 + pad * 2, h = y1 - y0 + pad * 2, scale = Math.min(2, 1600 / Math.max(w, h));
    const c = document.createElement("canvas"); c.width = Math.max(1, Math.round(w * scale)); c.height = Math.max(1, Math.round(h * scale));
    c.style.width = Math.round(w * 0.6) + "px";
    const paint = () => {
      const g = c.getContext("2d");
      g.setTransform(1, 0, 0, 1, 0, 0); g.fillStyle = css(paper); g.fillRect(0, 0, c.width, c.height);
      g.setTransform(scale, 0, 0, scale, -(x0 - pad) * scale, -(y0 - pad) * scale);
      for (const it of list) drawItem(g, it, isDark(paper));
    };
    paint();
    const urls = data.filter(d => d.t === "img").map(d => d.u);
    if (urls.length) imagesReady(urls).then(paint);
    return c;
  }
  function cardFace(d, side) {
    const el = document.createElement("div"); el.className = "fc-face";
    const drawn = d[side + "d"], text = d[side];
    if (drawn && drawn.length) el.appendChild(drawingCanvas(drawn, d.bg ?? -1));
    if (text) { const t = document.createElement("div"); t.textContent = text; el.appendChild(t); }
    return el;
  }

  /** Makes a card (from the selection, if there is one) or edits [it]. */
  function cardDialog(it) {
    const d = it ? it.data : null;
    let drawn = null, paper = -1, pageKey = null, drawnSide = "a";
    if (d) { drawnSide = d.qd ? "q" : "a"; drawn = d.qd || d.ad || null; paper = d.bg ?? -1; pageKey = it.page; }
    else if (sel) {
      drawn = clipPayload().items.map(x => { const c = Object.assign({}, x); delete c._id; return c; }).filter(x => x.t !== "cmt" && x.t !== "plink");
      pageKey = sel.key; paper = pageByKey(sel.key).paper;
      if (!drawn.length) drawn = null;
      else if (JSON.stringify(drawn).length > 300000) { toast("That's too much for one card. Select less.", 3000); return; }
    } else { const cs = currentSlot(); if (!cs) return; pageKey = cs.page.key; }
    modal(`<h3>${d ? "Edit flashcard" : "New flashcard"}</h3>
      ${drawn ? `<div id="fc-pic" class="fc-face"></div><label>The handwriting is the</label>
      <div class="seg" id="fc-side"><button data-a="side-q">Question</button><button data-a="side-a">Answer</button></div>` : ""}
      <label>Question</label><textarea id="fc-q" rows="2" maxlength="2000"></textarea>
      <label>Answer</label><textarea id="fc-a" rows="2" maxlength="2000"></textarea>
      <p id="fc-err" class="error"></p>
      <div class="row end"><button class="link" data-a="no">Cancel</button><button class="primary" data-a="ok">${d ? "Save" : "Add card"}</button></div>`, (a, close) => {
      if (a === "no") return close();
      if (a === "side-q" || a === "side-a") { drawnSide = a.slice(-1); update(); return; }
      if (a !== "ok") return;
      const nd = { t: "card", q: $("fc-q").value.trim(), a: $("fc-a").value.trim(), at: d ? d.at : Date.now() };
      if (drawn) { nd[drawnSide + "d"] = drawn; nd.bg = paper; }
      if (!nd.q && !nd.qd) { $("fc-err").textContent = "Write a question."; $("fc-q").focus(); return; }
      if (!nd.a && !nd.ad) { $("fc-err").textContent = "Write an answer."; $("fc-a").focus(); return; }
      if (!pageByKey(pageKey)) { $("fc-err").textContent = "The page of this card was deleted."; return; }
      close();
      const now = it && pageItems(pageKey).get(it.id);
      commit(pageKey, now ? [now] : [], [makeItem(it ? it.id : newId(), pageKey, nd)]);
      if (d) cardsDialog(); else { clearSelection(); render(); toast("Flashcard added. Study from the menu.", 2200); }
    });
    const update = () => {
      if (!drawn) return;
      document.querySelectorAll("#fc-side button").forEach(b => b.classList.toggle("on", b.dataset.a === "side-" + drawnSide));
      $("fc-q").placeholder = drawnSide === "q" ? "Optional: text with the handwriting" : "Type the question";
      $("fc-a").placeholder = drawnSide === "a" ? "Optional: text with the handwriting" : "Type the answer";
    };
    if (drawn) $("fc-pic").appendChild(drawingCanvas(drawn, paper));
    if (d) { $("fc-q").value = d.q || ""; $("fc-a").value = d.a || ""; }
    update(); (drawnSide === "q" && drawn ? $("fc-a") : $("fc-q")).focus();
  }

  async function cardsDialog() {
    await loadReviews();
    const cards = allCards(), due = cards.filter(c => isDue(c));
    modal(`<h3>Flashcards</h3>
      <p>${cards.length ? `${cards.length} card${cards.length > 1 ? "s" : ""} in this notebook, ${due.length ? `<b>${due.length} to review now</b>` : "nothing to review right now"}.`
        : readOnly ? "This notebook has no flashcards yet." : "No cards yet. Select some handwriting and choose the flashcard button, or type one here."}</p>
      <div class="fc-list" id="fc-list"></div>
      <div class="row end">${readOnly ? "" : `<button class="link" data-a="new">New card</button>`}<span class="spacer" style="flex:1"></span>
        ${cards.length > due.length && cards.length ? `<button class="secondary" data-a="all">Practise all</button>` : ""}
        ${due.length ? `<button class="primary" data-a="due">Review ${due.length}</button>` : `<button class="link" data-a="close">Close</button>`}</div>`, (a, close, card, t) => {
      const it = t.dataset.id && allCards().find(c => c.id === t.dataset.id);
      if (a === "close") close();
      if (a === "new") { close(); clearSelection(); cardDialog(); }
      if (a === "due") { close(); study(due); }
      if (a === "all") { close(); study(cards); }
      if (a === "edit" && it) { close(); cardDialog(it); }
      if (a === "del" && it) { commit(it.page, [it], []); t.closest(".fc-row").remove(); toast("Card deleted. Undo with Ctrl+Z.", 2500); }
    });
    const list = $("fc-list");
    for (const it of cards) {
      const r = reviews[it.id], row = document.createElement("div"); row.className = "fc-row";
      const q = document.createElement("div"); q.className = "fc-q";
      if (it.data.qd) q.appendChild(drawingCanvas(it.data.qd, it.data.bg ?? -1)); else q.textContent = it.data.q;
      const when = document.createElement("small"); when.textContent = !r ? "New" : r.due <= Date.now() ? "Due" : "in " + spanText(Math.max(1, Math.round((r.due - Date.now()) / DAY)));
      row.append(q, when);
      if (!readOnly) row.insertAdjacentHTML("beforeend", `<button class="link" data-a="edit" data-id="${it.id}">Edit</button><button class="link" data-a="del" data-id="${it.id}" aria-label="Delete card">✕</button>`);
      list.appendChild(row);
    }
  }

  function study(cards) {
    const queue = cards.map(c => c.id), total = queue.length;
    let done = 0, shown = false, card = null;
    const onKey = e => {
      if ($("modal").classList.contains("hidden") || !$("fc-stage")) { document.removeEventListener("keydown", onKey, true); return; }
      if (e.ctrlKey || e.metaKey || e.altKey) return;
      if (!shown && (e.key === " " || e.key === "Enter")) { e.preventDefault(); e.stopPropagation(); reveal(); }
      else if (shown && "1234".includes(e.key)) { e.preventDefault(); e.stopPropagation(); grade(Number(e.key) - 1); }
    };
    const close = modal(`<div class="row"><b>Review</b><span class="spacer" style="flex:1"></span><span class="muted" id="fc-left"></span></div>
      <div class="fc-study" id="fc-stage"></div><div id="fc-actions"></div>`, a => {
      if (a === "show") reveal();
      if (a === "end") close();
      if (/^g[0-3]$/.test(a || "")) grade(Number(a[1]));
    });
    document.addEventListener("keydown", onKey, true);
    function show() {
      do { card = allCards().find(c => c.id === queue[0]); if (!card && queue.length) { queue.shift(); done++; } } while (!card && queue.length); // deleted meanwhile
      const stage = $("fc-stage"); if (!stage) return;
      stage.innerHTML = ""; shown = false;
      if (!card) {
        $("fc-left").textContent = "";
        stage.innerHTML = `<div class="fc-face"><div>All done for now 🎉</div></div>`;
        $("fc-actions").innerHTML = `<div class="row end"><button class="primary" data-a="end">Close</button></div>`;
        return;
      }
      $("fc-left").textContent = `${done + 1} of ${total}`;
      stage.appendChild(cardFace(card.data, "q"));
      $("fc-actions").innerHTML = `<div class="row end"><button class="primary" data-a="show">Show answer</button></div>`;
    }
    function reveal() {
      if (!card || shown) return;
      shown = true;
      const a = cardFace(card.data, "a"); a.classList.add("fc-answer"); $("fc-stage").appendChild(a);
      a.scrollIntoView({ block: "nearest" });
      $("fc-actions").innerHTML = `<div class="fc-grades">${GRADES.map((g, i) => `<button class="secondary" data-a="g${i}">${g}<small>${spanText(nextReview(reviews[card.id], i).iv)}</small></button>`).join("")}</div>`;
    }
    function grade(g) {
      if (!card || !shown) return;
      saveReview(card.id, nextReview(reviews[card.id], g));
      const id = queue.shift();
      if (g === 0) queue.push(id); else done++;
      show();
    }
    show();
  }

  // ---------------------------------------------------------------- links to pages

  const PLINK_FONT = s => `600 ${s}px system-ui, -apple-system, Roboto, sans-serif`;
  function pageLinkDialog() {
    const cs = currentSlot(); if (!cs) return;
    if (pages.length < 2) { toast("Add a second page first, then link to it.", 2500); return; }
    const here = pages.indexOf(cs.page), first = here ? 0 : 1;
    modal(`<h3>Link to a page</h3><p>Puts a button on this page. Tapping it goes to the page you choose.</p>
      <label>Page</label><select id="pl-page">${pages.map((p, i) => i === here ? "" : `<option value="${p.key}">Page ${i + 1} · ${esc(pageLabel(p))}</option>`).join("")}</select>
      <label>Text</label><input id="pl-text" maxlength="60" placeholder="Page ${first + 1}">
      <div class="row end"><button class="link" data-a="no">Cancel</button><button class="primary" data-a="ok">Add link</button></div>`, (a, close) => {
      if (!a) return;
      const key = $("pl-page").value, v = $("pl-text").value.trim() || $("pl-text").placeholder;
      close();
      if (a === "ok") addPageLink(key, v);
    });
    $("pl-page").onchange = e => { $("pl-text").placeholder = `Page ${pages.findIndex(p => p.key === e.target.value) + 1}`; };
  }
  function addPageLink(pg, v) {
    const s = currentSlot(); if (!s) return;
    const h = 48, c = document.createElement("canvas").getContext("2d"); c.font = PLINK_FONT(h * 0.46);
    const w = Math.min(s.page.w, Math.ceil(c.measureText("→ " + v).width + h * 0.95));
    const pt = toPage(s, W / 2, H / 2);
    const it = makeItem(newId(), s.page.key, { t: "plink", x: r1(clamp(pt.x - w / 2, 0, s.page.w - w)), y: r1(clamp(pt.y - h / 2, 0, s.page.h - h)), w, h, v, pg });
    commit(s.page.key, [], [it]);
    setTool("lasso"); setSelection(s.page.key, [it]);
  }
  function pageLinkAt(x, y) {
    const s = slotAt(x, y); if (!s) return null;
    const pt = toPage(s, x, y);
    return [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "plink" && pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1) || null;
  }
  function openPageLink(it) {
    const s = slotOf(it.data.pg);
    if (!s) { toast("That page was deleted", 2000); return; }
    stopFollow(); scrollTo(s.top * zoom - topInset());
  }

  async function duplicatePage(key) {
    const i = pages.findIndex(p => p.key === key); if (i < 0) return;
    const src = pages[i], copy = Object.assign({}, src, { key: randomKey(10) });
    pages.splice(i + 1, 0, copy);
    await savePageOrder([copy]);
    const ids = new Map(), list = [...pageItems(src.key).values()].filter(it => !it.meta);
    for (const it of list) ids.set(it.id, newId());
    const copies = list.map(it => {
      const d = JSON.parse(JSON.stringify(it.data));
      if (d.t === "conn") for (const e of ["a", "b"]) if (d[e] && d[e].id) { if (ids.has(d[e].id)) d[e].id = ids.get(d[e].id); else delete d[e].id; }
      return makeItem(ids.get(it.id), copy.key, d);
    });
    if (copies.length) { commit(copy.key, [], copies); copies.filter(c => c.data.t === "conn").forEach(measure); }
    const s = slotOf(copy.key); if (s) scrollTo(s.top * zoom - topInset());
    toast(`Page ${i + 1} duplicated`, 1600);
  }

  // ---------------------------------------------------------------- scanner (CamScanner-style)
  // Photo → find the paper's corners → drag to adjust → straighten (perspective) → clean filter.

  const SCAN_FILTERS = [["magic", "✨ Magic"], ["orig", "Original"], ["gray", "Grayscale"], ["bw", "B&W document"]];
  let scanFilter = store.get("nt.scanFilter", "magic");
  async function loadBitmap(file, max = 2400) {
    const b0 = await createImageBitmap(file, { imageOrientation: "from-image" });
    const k = Math.min(1, max / Math.max(b0.width, b0.height));
    if (k >= 1) return b0;
    const b = await createImageBitmap(b0, { resizeWidth: Math.round(b0.width * k), resizeHeight: Math.round(b0.height * k), resizeQuality: "high" });
    b0.close(); return b;
  }
  /** Corners of the paper (bright, biggest blob) on a small copy: [tl, tr, br, bl] in image pixels. */
  function detectQuad(bmp) {
    const k = Math.min(1, 320 / Math.max(bmp.width, bmp.height)), w = Math.max(8, Math.round(bmp.width * k)), h = Math.max(8, Math.round(bmp.height * k));
    const c = document.createElement("canvas"); c.width = w; c.height = h;
    const g = c.getContext("2d", { willReadFrequently: true }); g.filter = "blur(1.5px)"; g.drawImage(bmp, 0, 0, w, h);
    const d = g.getImageData(0, 0, w, h).data, n = w * h, lum = new Uint8Array(n), hist = new Uint32Array(256);
    for (let i = 0; i < n; i++) { const v = (d[i * 4] * 77 + d[i * 4 + 1] * 150 + d[i * 4 + 2] * 29) >> 8; lum[i] = v; hist[v]++; }
    let sum = 0; for (let i = 0; i < 256; i++) sum += i * hist[i];
    let sB = 0, wB = 0, best = 0, th = 128; // Otsu
    for (let t = 0; t < 256; t++) { wB += hist[t]; if (!wB) continue; const wF = n - wB; if (!wF) break; sB += t * hist[t]; const mB = sB / wB, mF = (sum - sB) / wF, v = wB * wF * (mB - mF) ** 2; if (v > best) { best = v; th = t; } }
    const seen = new Uint8Array(n), stack = new Int32Array(n);
    let bestPx = null, bestN = 0;
    for (let s0 = 0; s0 < n; s0++) {
      if (seen[s0] || lum[s0] <= th) continue;
      let top = 0, cnt = 0; stack[top++] = s0; seen[s0] = 1; const px = [];
      while (top) { const i = stack[--top]; cnt++; px.push(i); const x = i % w, y = (i / w) | 0;
        if (x > 0 && !seen[i - 1] && lum[i - 1] > th) { seen[i - 1] = 1; stack[top++] = i - 1; }
        if (x < w - 1 && !seen[i + 1] && lum[i + 1] > th) { seen[i + 1] = 1; stack[top++] = i + 1; }
        if (y > 0 && !seen[i - w] && lum[i - w] > th) { seen[i - w] = 1; stack[top++] = i - w; }
        if (y < h - 1 && !seen[i + w] && lum[i + w] > th) { seen[i + w] = 1; stack[top++] = i + w; } }
      if (cnt > bestN) { bestN = cnt; bestPx = px; }
    }
    const inset = () => { const m = 0.04; return [[bmp.width * m, bmp.height * m], [bmp.width * (1 - m), bmp.height * m], [bmp.width * (1 - m), bmp.height * (1 - m)], [bmp.width * m, bmp.height * (1 - m)]]; };
    if (!bestPx || bestN < n * 0.12 || bestN > n * 0.97) return inset();
    let tl = [0, 0, Infinity], tr = [0, 0, -Infinity], br = [0, 0, -Infinity], bl = [0, 0, Infinity];
    for (const i of bestPx) { const x = i % w, y = (i / w) | 0;
      if (x + y < tl[2]) tl = [x, y, x + y]; if (x + y > br[2]) br = [x, y, x + y];
      if (x - y > tr[2]) tr = [x, y, x - y]; if (x - y < bl[2]) bl = [x, y, x - y]; }
    const q = [tl, tr, br, bl].map(p => [p[0] / k, p[1] / k]);
    const area = Math.abs((q[0][0] * q[1][1] - q[1][0] * q[0][1]) + (q[1][0] * q[2][1] - q[2][0] * q[1][1]) + (q[2][0] * q[3][1] - q[3][0] * q[2][1]) + (q[3][0] * q[0][1] - q[0][0] * q[3][1])) / 2;
    return area < bmp.width * bmp.height * 0.1 ? inset() : q;
  }
  /** Straightens the quad [tl,tr,br,bl] of [bmp] into a flat rectangle (bilinear, perspective-correct). */
  function warpQuad(bmp, q, maxDim = 2200) {
    const dist = (a, b) => Math.hypot(a[0] - b[0], a[1] - b[1]);
    let W2 = Math.max(dist(q[0], q[1]), dist(q[3], q[2])), H2 = Math.max(dist(q[0], q[3]), dist(q[1], q[2]));
    const k = Math.min(1, maxDim / Math.max(W2, H2)); W2 = Math.max(8, Math.round(W2 * k)); H2 = Math.max(8, Math.round(H2 * k));
    const sc = document.createElement("canvas"); sc.width = bmp.width; sc.height = bmp.height;
    const sg = sc.getContext("2d", { willReadFrequently: true }); sg.drawImage(bmp, 0, 0);
    const src = sg.getImageData(0, 0, sc.width, sc.height).data, sw = sc.width, sh = sc.height; sc.width = sc.height = 0;
    const [[x0, y0], [x1, y1], [x2, y2], [x3, y3]] = q;
    const dx1 = x1 - x2, dx2 = x3 - x2, dx3 = x0 - x1 + x2 - x3, dy1 = y1 - y2, dy2 = y3 - y2, dy3 = y0 - y1 + y2 - y3;
    let a, b, c, d, e, f, g = 0, h = 0;
    if (Math.abs(dx3) < 1e-6 && Math.abs(dy3) < 1e-6) { a = x1 - x0; b = x2 - x1; c = x0; d = y1 - y0; e = y2 - y1; f = y0; }
    else { const det = dx1 * dy2 - dx2 * dy1; g = (dx3 * dy2 - dx2 * dy3) / det; h = (dx1 * dy3 - dx3 * dy1) / det;
      a = x1 - x0 + g * x1; b = x3 - x0 + h * x3; c = x0; d = y1 - y0 + g * y1; e = y3 - y0 + h * y3; f = y0; }
    const out = new ImageData(W2, H2), o = out.data;
    for (let j = 0; j < H2; j++) { const v = (j + 0.5) / H2;
      for (let i = 0; i < W2; i++) { const u = (i + 0.5) / W2, z = g * u + h * v + 1;
        let sx = (a * u + b * v + c) / z - 0.5, sy = (d * u + e * v + f) / z - 0.5;
        sx = Math.max(0, Math.min(sw - 1.001, sx)); sy = Math.max(0, Math.min(sh - 1.001, sy));
        const ix = sx | 0, iy = sy | 0, fx = sx - ix, fy = sy - iy, p00 = (iy * sw + ix) * 4, p10 = p00 + 4, p01 = p00 + sw * 4, p11 = p01 + 4, t = (j * W2 + i) * 4;
        for (let ch = 0; ch < 3; ch++) o[t + ch] = (src[p00 + ch] * (1 - fx) + src[p10 + ch] * fx) * (1 - fy) + (src[p01 + ch] * (1 - fx) + src[p11 + ch] * fx) * fy;
        o[t + 3] = 255; } }
    const oc = document.createElement("canvas"); oc.width = W2; oc.height = H2; oc.getContext("2d").putImageData(out, 0, 0);
    return oc;
  }
  /** Scanner looks: "magic" (white paper, crisp ink, colours kept), grayscale, black & white. */
  function scanFilterApply(cv, kind) {
    if (kind === "orig") return cv;
    const g = cv.getContext("2d", { willReadFrequently: true }), W2 = cv.width, H2 = cv.height, img = g.getImageData(0, 0, W2, H2), p = img.data, n = W2 * H2;
    const L = new Float32Array(n);
    for (let i = 0; i < n; i++) L[i] = p[i * 4] * 0.299 + p[i * 4 + 1] * 0.587 + p[i * 4 + 2] * 0.114;
    if (kind === "gray") {
      const hist = new Uint32Array(256); for (let i = 0; i < n; i++) hist[L[i] | 0]++;
      let lo = 0, hi = 255, acc = 0; for (let v = 0; v < 256; v++) { acc += hist[v]; if (acc > n * 0.01) { lo = v; break; } }
      acc = 0; for (let v = 255; v >= 0; v--) { acc += hist[v]; if (acc > n * 0.03) { hi = v; break; } }
      const k = 255 / Math.max(1, hi - lo);
      for (let i = 0; i < n; i++) { const v = clamp((L[i] - lo) * k, 0, 255); p[i * 4] = p[i * 4 + 1] = p[i * 4 + 2] = v; }
      g.putImageData(img, 0, 0); return cv;
    }
    // local background (paper) brightness: box blur via an integral image, ~1/24 of the page
    const r = Math.max(8, Math.round(Math.max(W2, H2) / 24)), I = new Float64Array((W2 + 1) * (H2 + 1));
    for (let y = 0; y < H2; y++) { let row = 0; for (let x = 0; x < W2; x++) { row += L[y * W2 + x]; I[(y + 1) * (W2 + 1) + x + 1] = I[y * (W2 + 1) + x + 1] + row; } }
    for (let y = 0; y < H2; y++) { const ya = Math.max(0, y - r), yb = Math.min(H2, y + r + 1);
      for (let x = 0; x < W2; x++) { const xa = Math.max(0, x - r), xb = Math.min(W2, x + r + 1);
        const mean = (I[yb * (W2 + 1) + xb] - I[ya * (W2 + 1) + xb] - I[yb * (W2 + 1) + xa] + I[ya * (W2 + 1) + xa]) / ((yb - ya) * (xb - xa));
        const i = y * W2 + x, bgv = Math.max(mean, 40);
        if (kind === "bw") { const t = L[i] / bgv; const v = t > 0.86 ? 255 : t < 0.7 ? 0 : (t - 0.7) / 0.16 * 255; p[i * 4] = p[i * 4 + 1] = p[i * 4 + 2] = v; }
        else { // magic: divide out the paper's shading, then deepen ink a little
          for (let ch = 0; ch < 3; ch++) { let v = p[i * 4 + ch] / bgv * 255 * 1.04; v = v > 245 ? 255 : v < 128 ? v * v / 128 * 0.92 : v; p[i * 4 + ch] = clamp(v, 0, 255); }
        } } }
    g.putImageData(img, 0, 0); return cv;
  }
  function rotateCanvas(cv, quarter) {
    quarter = ((quarter % 4) + 4) % 4; if (!quarter) return cv;
    const o = document.createElement("canvas"); o.width = quarter % 2 ? cv.height : cv.width; o.height = quarter % 2 ? cv.width : cv.height;
    const g = o.getContext("2d"); g.translate(o.width / 2, o.height / 2); g.rotate(quarter * Math.PI / 2); g.drawImage(cv, -cv.width / 2, -cv.height / 2);
    return o;
  }
  /** The scan editor. Resolves to [{blob, w, h}] (cleaned pages), or null if cancelled. */
  function scanEditor(files) {
    return new Promise(async resolve => {
      const shots = []; let cur = 0;
      const tk = task("Opening photos…");
      for (const f of files) { try { const bmp = await loadBitmap(f); shots.push({ bmp, q: detectQuad(bmp), rot: 0 }); } catch { } }
      tk.done("", 1);
      if (!shots.length) { toast("Couldn't open those photos", 2500); resolve(null); return; }
      const close = modal(`<h3>Scan</h3>
        <div class="scan-wrap"><div class="scan-stage" id="sc-stage"><canvas id="sc-img"></canvas><svg class="quad"><polygon id="sc-poly" fill="rgba(59,108,255,.14)" stroke="#3b6cff" stroke-width="2"/></svg></div>
        <div class="scan-side"><p style="font-size:13px">Drag the blue corners onto the paper's corners. The page is straightened and cleaned like a scanner.</p>
          <label>Result</label><canvas id="sc-prev" class="scan-prev"></canvas>
          <label>Look</label><div class="filters">${SCAN_FILTERS.map(([k, l]) => `<button data-a="f-${k}" class="${k === scanFilter ? "on" : ""}">${l}</button>`).join("")}</div>
          <div class="row"><button class="secondary" data-a="rot">⟳ Rotate</button><button class="secondary" data-a="full">Whole photo</button><button class="secondary" data-a="auto">Auto-detect</button></div>
          <label>Pages</label><div class="scan-thumbs" id="sc-thumbs"></div>
          <div class="row"><button class="secondary" data-a="more">+ Add photo</button><button class="link" data-a="drop" style="color:var(--danger)">Remove page</button></div>
          <span class="spacer" style="flex:1"></span>
          <div class="row end"><button class="link" data-a="cancel">Cancel</button><button class="primary" data-a="save" id="sc-save">Save</button></div></div></div>`,
        async (a, c, card, t) => {
          if (!a) return;
          if (a.startsWith("f-")) { scanFilter = a.slice(2); store.set("nt.scanFilter", scanFilter); card.querySelectorAll(".filters button").forEach(b => b.classList.toggle("on", b === t)); preview(); return; }
          const sh = shots[cur];
          if (a === "rot") { sh.rot = (sh.rot + 1) % 4; paint(); }
          if (a === "full") { sh.q = [[0, 0], [sh.bmp.width, 0], [sh.bmp.width, sh.bmp.height], [0, sh.bmp.height]]; paint(); }
          if (a === "auto") { sh.q = detectQuad(sh.bmp); paint(); }
          if (a === "drop") { shots.splice(cur, 1)[0].bmp.close(); if (!shots.length) { c(); resolve(null); return; } cur = Math.min(cur, shots.length - 1); thumbs(); paint(); }
          if (a === "more") { const inp = $("file-scan"); inp.onchange = async e => { const fs = [...e.target.files]; e.target.value = ""; for (const f of fs) { try { const bmp = await loadBitmap(f); shots.push({ bmp, q: detectQuad(bmp), rot: 0 }); } catch { } } cur = shots.length - 1; thumbs(); paint(); }; inp.click(); }
          if (a === "cancel") { c(); shots.forEach(x => x.bmp.close()); resolve(null); }
          if (a === "save") {
            c();
            const tk2 = task("Cleaning up pages…"), out = [];
            for (let i = 0; i < shots.length; i++) {
              tk2.set(`Straightening page ${i + 1} of ${shots.length}`, i / shots.length); await sleep(16);
              let cv = warpQuad(shots[i].bmp, shots[i].q); cv = scanFilterApply(cv, scanFilter); cv = rotateCanvas(cv, shots[i].rot);
              const blob = await new Promise(r => cv.toBlob(r, "image/jpeg", 0.88));
              out.push({ blob, w: cv.width, h: cv.height }); cv.width = cv.height = 0; shots[i].bmp.close();
            }
            tk2.done(`${out.length} page${out.length > 1 ? "s" : ""} ready`, 1200);
            resolve(out);
          }
        });
      $("modal-card").classList.add("scan-card");
      const stage = $("sc-stage"), cvs = $("sc-img"), poly = $("sc-poly");
      $("sc-save").textContent = `Save ${shots.length > 1 ? shots.length + " pages" : "page"}`;
      const handles = [0, 1, 2, 3].map(() => { const hd = document.createElement("div"); hd.className = "scan-handle"; stage.appendChild(hd); return hd; });
      let view = null; // image → stage mapping
      function thumbs() {
        const box = $("sc-thumbs"); box.innerHTML = "";
        shots.forEach((sh, i) => { const t = document.createElement("canvas"), k = 64 / sh.bmp.height; t.width = Math.round(sh.bmp.width * k); t.height = 64;
          t.getContext("2d").drawImage(sh.bmp, 0, 0, t.width, t.height); t.className = i === cur ? "on" : ""; t.onclick = () => { cur = i; thumbs(); paint(); }; box.appendChild(t); });
        $("sc-save").textContent = `Save ${shots.length > 1 ? shots.length + " pages" : "page"}`;
      }
      function paint() {
        const sh = shots[cur]; if (!sh) return;
        const sw = stage.clientWidth, shh = stage.clientHeight, k = Math.min(sw / sh.bmp.width, shh / sh.bmp.height);
        cvs.width = Math.round(sh.bmp.width * k); cvs.height = Math.round(sh.bmp.height * k);
        const g = cvs.getContext("2d"); g.drawImage(sh.bmp, 0, 0, cvs.width, cvs.height);
        preview();
        const ox = (sw - cvs.width) / 2, oy = (shh - cvs.height) / 2; view = { k, ox, oy };
        place();
      }
      let prevTimer = 0;
      /** Small straightened + cleaned copy of the current page, so you see the result before saving. */
      function preview() {
        clearTimeout(prevTimer);
        prevTimer = setTimeout(() => {
          const sh = shots[cur]; if (!sh) return;
          const k = Math.min(1, 700 / Math.max(sh.bmp.width, sh.bmp.height));
          const small = document.createElement("canvas"); small.width = Math.round(sh.bmp.width * k); small.height = Math.round(sh.bmp.height * k);
          small.getContext("2d").drawImage(sh.bmp, 0, 0, small.width, small.height);
          let cv = warpQuad(small, sh.q.map(([x, y]) => [x * k, y * k]), 420);
          cv = rotateCanvas(scanFilterApply(cv, scanFilter), sh.rot);
          const pv = $("sc-prev"); if (!pv) return;
          pv.width = cv.width; pv.height = cv.height; pv.getContext("2d").drawImage(cv, 0, 0);
        }, 60);
      }
      function place() {
        const sh = shots[cur], { k, ox, oy } = view;
        const pts = sh.q.map(([x, y]) => [ox + x * k, oy + y * k]);
        poly.setAttribute("points", pts.map(p => p.join(",")).join(" "));
        handles.forEach((hd, i) => { hd.style.left = pts[i][0] + "px"; hd.style.top = pts[i][1] + "px"; });
      }
      handles.forEach((hd, i) => {
        hd.onpointerdown = e => {
          e.preventDefault(); hd.setPointerCapture(e.pointerId);
          const r = stage.getBoundingClientRect();
          hd.onpointermove = ev => { const sh = shots[cur], { k, ox, oy } = view;
            sh.q[i] = [clamp((ev.clientX - r.left - ox) / k, 0, sh.bmp.width), clamp((ev.clientY - r.top - oy) / k, 0, sh.bmp.height)]; place(); };
          hd.onpointerup = () => { hd.onpointermove = null; preview(); };
        };
      });
      thumbs(); setTimeout(paint, 30);
    });
  }
  /** Scan into this notebook: new pages after the last one, with the cleaned scans as their paper. */
  function scanIntoBoard() {
    const inp = $("file-scan");
    inp.onchange = async e => {
      const files = [...e.target.files]; e.target.value = ""; if (!files.length) return;
      const res = await scanEditor(files); if (!res) return;
      const tk = task("Saving scan…");
      try {
        let firstKey = null;
        for (let i = 0; i < res.length; i++) {
          const url = await saveMediaBlob(res[i].blob, "jpg", p => tk.set(`Preparing page ${i + 1} of ${res.length}`, (i + p) / res.length));
          const [p] = await addBackgroundPages([{ url, w: res[i].w, h: res[i].h }]);
          if (!firstKey) { firstKey = p.key; const s = slotOf(p.key); if (s) scrollTo(s.top * zoom - topInset()); }
        }
        tk.done(`Added ${res.length} scanned page${res.length > 1 ? "s" : ""}`);
      } catch (err) { tk.fail("Scan save failed: " + err.message); }
    };
    inp.click();
  }

  // ---------------------------------------------------------------- handwriting → typed text (Excalidraw font)

  let hwLang = store.get("nt.hwLang", "en");
  /** Groups strokes into lines (top to bottom), each left to right. */
  function inkLines(strokes) {
    // tall strokes first, so letters define the lines and dots/accents join them
    const list = strokes.slice().sort((a, b) => (b.b.y1 - b.b.y0) - (a.b.y1 - a.b.y0)), lines = [];
    const fits = (l, st) => {
      const lh = l.y1 - l.y0, sh = st.b.y1 - st.b.y0, ov = Math.min(l.y1, st.b.y1) - Math.max(l.y0, st.b.y0);
      if (ov >= Math.min(lh, sh) * 0.3) return true;
      const cy = (st.b.y0 + st.b.y1) / 2;
      return sh < lh * 0.6 && cy >= l.y0 - lh * 0.45 && cy <= l.y1 + lh * 0.45;
    };
    for (const st of list) {
      let ln = lines.find(l => fits(l, st));
      if (!ln) lines.push(ln = { y0: st.b.y0, y1: st.b.y1, list: [] });
      ln.list.push(st); ln.y0 = Math.min(ln.y0, st.b.y0); ln.y1 = Math.max(ln.y1, st.b.y1);
    }
    lines.sort((a, b) => a.y0 - b.y0); lines.forEach(l => l.list.sort((a, b) => a.b.x0 - b.b.x0));
    return lines;
  }
  async function recognizeInk(strokes, lang) {
    const lines = inkLines(strokes);
    const reqs = lines.map(l => {
      let x0 = Infinity, x1 = -Infinity; l.list.forEach(st => { x0 = Math.min(x0, st.b.x0); x1 = Math.max(x1, st.b.x1); });
      return { writing_guide: { writing_area_width: Math.max(10, Math.round(x1 - x0)), writing_area_height: Math.max(10, Math.round(l.y1 - l.y0)) }, language: lang,
        ink: l.list.map(st => { const p = st.data.p, xs = [], ys = [], ts = []; for (let i = 0; i < p.length; i += 4) { xs.push(Math.round(p[i] - x0)); ys.push(Math.round(p[i + 1] - l.y0)); ts.push(p[i + 3] | 0); } return [xs, ys, ts]; }) };
    });
    const r = await fetch("https://inputtools.google.com/request?ime=handwriting&app=notetaker&cs=1&oe=UTF-8", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ options: "enable_pre_space", requests: reqs }) });
    const j = await r.json();
    if (!Array.isArray(j) || j[0] !== "SUCCESS") throw new Error("the handwriting service didn't answer");
    return { text: j[1].map(x => (x[1] && x[1][0]) || "").join("\n").trim(), lines };
  }
  async function inkToText() {
    if (!sel) return;
    const key = sel.key, strokes = sel.items.filter(it => it.data.t === "ink" && it.data.k !== K.HIGHLIGHTER);
    if (!strokes.length) { toast("Select some handwriting first", 1800); return; }
    const run = async () => {
      const tk = task("Reading your handwriting…");
      try { const r = await recognizeInk(strokes, hwLang); tk.done("", 1); return r; }
      catch (e) { tk.fail("Couldn't read the handwriting: " + e.message); return null; }
    };
    let res = await run(); if (!res) return;
    const show = () => {
      const close = modal(`<h3>Handwriting → text</h3><p>Check the text, then put it on the page in the Excalidraw font.</p>
        <textarea id="hw-text" class="hw-text" style="font-family:${HAND.replace(/"/g, "&quot;")};font-size:22px;min-height:120px;border:1px solid var(--line-strong);border-radius:10px;padding:10px;background:var(--surface);color:var(--ink);user-select:text;-webkit-user-select:text">${esc(res.text)}</textarea>
        <div class="row"><span class="muted">Language</span>${[["en", "English"], ["bn", "বাংলা"], ["hi", "हिन्दी"], ["ar", "العربية"]].map(([k, l]) => `<button class="choice ${k === hwLang ? "on" : ""}" data-lang="${k}">${l}</button>`).join("")}</div>
        <div class="row end"><button class="link" data-a="close">Cancel</button><button class="secondary" data-a="copy">Copy</button><button class="primary" data-a="replace">Replace handwriting</button></div>`,
        async (a, c, card, t) => {
          if (t.dataset.lang) { hwLang = t.dataset.lang; store.set("nt.hwLang", hwLang); c(); const r2 = await run(); if (r2) { res = r2; show(); } return; }
          const text = ($("hw-text").value || "").replace(/\s+$/, "");
          if (a === "close") c();
          if (a === "copy") { await copyText(text); toast("Copied", 1200); c(); }
          if (a === "replace" && text) {
            c();
            const live = strokes.map(st => pageItems(key).get(st.id)).filter(Boolean);
            let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
            live.forEach(st => { x0 = Math.min(x0, st.b.x0); y0 = Math.min(y0, st.b.y0); x1 = Math.max(x1, st.b.x1); y1 = Math.max(y1, st.b.y1); });
            const nLines = Math.max(1, text.split("\n").length), size = clamp(Math.round((y1 - y0) / nLines * 0.62), 14, 160);
            const colors = new Map(); live.forEach(st => colors.set(st.data.c, (colors.get(st.data.c) || 0) + 1));
            const color = [...colors].sort((a2, b2) => b2[1] - a2[1])[0][0];
            const page = pageByKey(key);
            measureCtx.font = FONT({ s: size, f: 1 });
            const widest = Math.max(...text.split("\n").map(l => measureCtx.measureText(l).width));
            const w = clamp(Math.max(widest + 12, x1 - x0), 80, Math.max(80, page.w - x0 - 10));
            const it = makeItem(newId(), key, { t: "text", x: r1(x0), y: r1(y0), w: r1(w), s: size, c: color, b: false, f: 1, v: text });
            clearSelection(); commit(key, live, [it]);
            if (tool !== "lasso") setTool("lasso"); setSelection(key, [it]);
          }
        });
      void close;
      setTimeout(() => { const el = $("hw-text"); if (el) el.focus(); }, 30);
    };
    show();
  }
  /** Selected text / sticky notes: hand-drawn font ⇄ clean font. */
  function toggleSelectionFont() {
    if (!sel) return;
    const list = sel.items.filter(it => it.data.t === "text" || it.data.t === "sticky"); if (!list.length) return;
    const toHand = !list.every(it => it.data.f === 1);
    const changed = list.map(it => { const d = Object.assign({}, it.data); if (toHand) d.f = 1; else delete d.f; return makeItem(it.id, it.page, d); });
    const key = sel.key, keep = sel.items.map(it => changed.find(c => c.id === it.id) || it);
    commit(key, list, changed); setSelection(key, keep);
    textFont = toHand ? 1 : 0; store.set("nt.textFont", textFont); markKinds();
  }

  const FONT_STEP_SIZES = [10, 12, 14, 16, 18, 20, 24, 28, 32, 36, 42, 48, 56, 64, 72, 84, 96, 120];
  function stepSelTextSize(increase) {
    if (!sel) return;
    const list = sel.items.filter(it => it.data.t === "text" || it.data.t === "sticky");
    if (!list.length) return;
    const changed = list.map(it => {
      const cur = it.data.s || 18;
      let next;
      if (increase) {
        next = FONT_STEP_SIZES.find(s => s > cur + 0.5) || Math.min(200, cur + 4);
      } else {
        next = [...FONT_STEP_SIZES].reverse().find(s => s < cur - 0.5) || Math.max(8, cur - 4);
      }
      const rounded = Math.round(next);
      if (rounded === cur) return it;
      const d = Object.assign({}, it.data, { s: rounded });
      return makeItem(it.id, it.page, d);
    });
    if (changed.every((c, idx) => c === list[idx])) return;
    const key = sel.key, keep = sel.items.map(it => changed.find(c => c.id === it.id) || it);
    commit(key, list, changed);
    setSelection(key, keep);
  }

  function toggleSelTextBold() {
    if (!sel) return;
    const list = sel.items.filter(it => it.data.t === "text");
    if (!list.length) return;
    const anyBold = list.some(it => it.data.b);
    const changed = list.map(it => {
      const d = Object.assign({}, it.data, { b: !anyBold });
      return makeItem(it.id, it.page, d);
    });
    const key = sel.key, keep = sel.items.map(it => changed.find(c => c.id === it.id) || it);
    commit(key, list, changed);
    setSelection(key, keep);
  }

  function editSelectionText() {
    if (!sel) return;
    const it = sel.items.find(x => x.data.t === "text" || x.data.t === "sticky");
    if (!it) return;
    if (it.data.t === "sticky") {
      openSticky(it);
      return;
    }
    const s = slotOf(sel.key);
    if (!s) return;
    const sp = toScreen(s, it.data.x, it.data.y);
    clearSelection();
    openText(sp.x, sp.y, it);
  }

  // ---------------------------------------------------------------- wiring

  document.querySelectorAll("[data-tool]").forEach(b => b.addEventListener("click", () => {
    setTool(b.dataset.tool);
  }));
  const markKinds = () => {
    document.querySelectorAll("#font-kinds button").forEach(x => x.classList.toggle("active", Number(x.dataset.font) === textFont));
    document.querySelectorAll("#pen-kinds button").forEach(x => x.classList.toggle("active", Number(x.dataset.kind) === penKind));
    document.querySelectorAll("#shape-kinds button").forEach(x => x.classList.toggle("active", x.dataset.shape === shapeKind));
  };
  document.querySelectorAll("#pen-kinds button").forEach(b => b.addEventListener("click", () => {
    penKind = Number(b.dataset.kind); store.set("nt.penKind", penKind); markKinds();
  }));
  document.querySelectorAll("#font-kinds button").forEach(b => b.addEventListener("click", () => {
    textFont = Number(b.dataset.font); store.set("nt.textFont", textFont); markKinds();
    if (editing) { editing.font = textFont; ta.style.fontFamily = textFont ? HAND : ""; ta.style.fontWeight = editing.bold && !textFont ? "700" : "400"; }
  }));
  document.querySelectorAll("#shape-kinds button").forEach(b => b.addEventListener("click", () => {
    shapeKind = b.dataset.shape; store.set("nt.shape", shapeKind); markKinds();
  }));
  markKinds();
  document.querySelectorAll("[data-sel]").forEach(b => b.addEventListener("click", () => {
    const act = b.dataset.sel;
    const actions = {
      delete: deleteSelection,
      duplicate: duplicateSelection,
      copy: () => copySelection(false),
      cut: cutSelection,
      image: copySelectionImage, card: () => cardDialog(),
      totext: inkToText,
      font: toggleSelectionFont,
      edit: editSelectionText,
      "size-down": () => stepSelTextSize(false),
      "size-up": () => stepSelTextSize(true),
      bold: toggleSelTextBold
    };
    if (actions[act]) actions[act]();
  }));
  $("undo").onclick = undo; $("redo").onclick = redo;
  if ($("zoom-in")) $("zoom-in").onclick = () => { zoomAround(W / 2, (H + topInset()) / 2, 1.25); moved(); };
  if ($("zoom-out")) $("zoom-out").onclick = () => { zoomAround(W / 2, (H + topInset()) / 2, 0.8); moved(); };
  $("zoom-label").onclick = () => { zoomFactor = 1; updateFit(); moved(); };
  if ($("page-label")) $("page-label").onclick = () => togglePages();
  const jumpPageDelta = delta => {
    if (!slots.length) return;
    const s = currentSlot();
    const curIdx = s ? slots.indexOf(s) : 0;
    const nextIdx = clamp(curIdx + delta, 0, slots.length - 1);
    const target = slots[nextIdx];
    if (target) { stopFollow(); scrollTo(target.top * zoom - topInset()); }
  };
  if ($("page-prev")) $("page-prev").onclick = () => jumpPageDelta(-1);
  if ($("page-next")) $("page-next").onclick = () => jumpPageDelta(1);
  if ($("pp-pdf")) $("pp-pdf").onclick = exportPdf;
  if ($("page-add")) $("page-add").onclick = addPage;
  $("pp-add").onclick = addPage;
  $("pp-close").onclick = () => togglePages(false);
  $("hist-close").onclick = closeHistory;
  $("preview-back").onclick = closeHistory;
  $("preview-restore").onclick = restoreVersion;
  $("img-btn").onclick = () => $("file-image").click();
  $("file-image").onchange = e => { const f = e.target.files[0]; e.target.value = ""; insertImageFile(f); };
  $("file-pdf").onchange = e => { const f = e.target.files[0]; e.target.value = ""; importPdf(f); };
  const goHome = () => {
    flushSaveLocal();
    clearSelection(); marquee = null; selPending = null;
    if (channel) channel.send("bye", { u: me.id });
    location.hash = "";
    showHome();
  };
  if ($("back")) $("back").onclick = goHome;
  const hb = $("home-btn");
  if (hb) hb.onclick = goHome;
  $("title").onclick = renameBoard;

  const lockBtn = $("tool-lock");
  if (lockBtn) {
    lockBtn.onclick = () => {
      toolLock = !toolLock;
      store.set("nt.toolLock", toolLock);
      lockBtn.classList.toggle("locked", toolLock);
      lockBtn.classList.toggle("active", toolLock);
      toast(toolLock ? "Tool lock: active" : "Tool lock: off", 1000);
    };
    lockBtn.classList.toggle("locked", toolLock);
    lockBtn.classList.toggle("active", toolLock);
  }

  const libBtn = $("library-btn");
  if (libBtn) libBtn.onclick = () => togglePages();

  const mmToggle = $("minimap-toggle");
  const mmCloseBtn = $("minimap-close-btn");
  const mmFitBtn = $("minimap-fit-btn");
  const mmCenterBtn = $("minimap-center-btn");
  const mmCanvas = $("minimap-canvas");

  function setMinimapVisible(open) {
    const mm = $("minimap");
    if (!mm) return;
    mm.classList.toggle("hidden", !open);
    if (mmToggle) mmToggle.classList.toggle("active", open);
    store.set("nt.minimap", open);
    if (open) renderMinimap();
  }

  if (mmToggle) {
    mmToggle.onclick = () => {
      const mm = $("minimap");
      setMinimapVisible(mm ? mm.classList.contains("hidden") : true);
    };
  }
  if (mmCloseBtn) mmCloseBtn.onclick = () => setMinimapVisible(false);

  if (mmFitBtn) {
    mmFitBtn.onclick = () => {
      const s = currentSlot() || slots[0];
      if (!s) return;
      const pitems = pageItems(s.page.key);
      let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
      if (pitems && pitems.size > 0) {
        for (const it of pitems.values()) {
          if (it.b) {
            minX = Math.min(minX, it.b.x0);
            minY = Math.min(minY, it.b.y0);
            maxX = Math.max(maxX, it.b.x1);
            maxY = Math.max(maxY, it.b.y1);
          }
        }
      }
      if (Number.isFinite(minX) && maxX > minX && maxY > minY) {
        const pad = 80;
        const bw = Math.max(120, maxX - minX + pad * 2);
        const bh = Math.max(120, maxY - minY + pad * 2);
        const z = clamp(Math.min((W - 60) / bw, (H - topInset() - 80) / bh), 0.1, 4.0);
        zoom = z;
        zoomFactor = z / fitZoom;
        camX = (s.left + (minX + maxX) / 2) * zoom - W / 2;
        camY = (s.top + (minY + maxY) / 2) * zoom - (H + topInset()) / 2;
      } else {
        const z = clamp(Math.min((W - 80) / s.page.w, (H - topInset() - 60) / s.page.h), 0.1, 4.0);
        zoom = z;
        zoomFactor = z / fitZoom;
        camX = (s.left + s.page.w / 2) * zoom - W / 2;
        camY = (s.top + s.page.h / 2) * zoom - (H + topInset()) / 2;
      }
      stopFollow(); anim = null; moved(); renderMinimap();
    };
  }

  if (mmCenterBtn) {
    mmCenterBtn.onclick = () => {
      const s = currentSlot() || slots[0];
      if (!s) return;
      camX = (s.left + s.page.w / 2) * zoom - W / 2;
      camY = (s.top + s.page.h / 2) * zoom - (H + topInset()) / 2;
      stopFollow(); anim = null; moved(); renderMinimap();
    };
  }

  if (mmCanvas) {
    let isDraggingMm = false;
    let mmDragOffset = null;

    const updateMmCursor = (e) => {
      const vp = mmCanvas._vp;
      if (!vp) return;
      const rect = mmCanvas.getBoundingClientRect();
      const mx = e.clientX - rect.left, my = e.clientY - rect.top;
      const insideVp = mx >= vp.vx && mx <= vp.vx + vp.vw && my >= vp.vy && my <= vp.vy + vp.vh;
      mmCanvas.style.cursor = isDraggingMm ? "grabbing" : (insideVp ? "grab" : "crosshair");
    };

    const panFromMinimap = (e) => {
      const vp = mmCanvas._vp;
      const s = (vp && vp.s) || currentSlot() || slots[0];
      if (!s || !vp) return;
      const rect = mmCanvas.getBoundingClientRect();
      const mx = e.clientX - rect.left;
      const my = e.clientY - rect.top;

      let pageX, pageY;
      if (mmDragOffset) {
        pageX = (mx - mmDragOffset.dx - vp.ox) / vp.scale;
        pageY = (my - mmDragOffset.dy - vp.oy) / vp.scale;
      } else {
        pageX = (mx - vp.ox) / vp.scale;
        pageY = (my - vp.oy) / vp.scale;
      }

      const targetX = (s.left + pageX) * zoom - W / 2;
      const targetY = (s.top + pageY) * zoom - (H + topInset()) / 2;
      if (Number.isFinite(targetX) && Number.isFinite(targetY)) {
        camX = targetX;
        camY = targetY;
        clampCam();
        render();
        renderMinimap();
      }
    };

    mmCanvas.addEventListener("pointermove", e => {
      if (!isDraggingMm) updateMmCursor(e);
    });

    mmCanvas.addEventListener("pointerdown", e => {
      e.preventDefault();
      e.stopPropagation();
      isDraggingMm = true;
      const vp = mmCanvas._vp;
      if (vp) {
        const rect = mmCanvas.getBoundingClientRect();
        const mx = e.clientX - rect.left, my = e.clientY - rect.top;
        const insideVp = mx >= vp.vx && mx <= vp.vx + vp.vw && my >= vp.vy && my <= vp.vy + vp.vh;
        if (insideVp) {
          mmDragOffset = { dx: mx - (vp.vx + vp.vw / 2), dy: my - (vp.vy + vp.vh / 2) };
        } else {
          mmDragOffset = null;
        }
      }
      try { mmCanvas.setPointerCapture(e.pointerId); } catch (_) {}
      mmCanvas.style.cursor = "grabbing";
      panFromMinimap(e);

      const onMove = ev => {
        if (isDraggingMm) panFromMinimap(ev);
      };
      const onUp = ev => {
        isDraggingMm = false;
        mmDragOffset = null;
        try { mmCanvas.releasePointerCapture(ev.pointerId); } catch (_) {}
        updateMmCursor(ev);
        window.removeEventListener("pointermove", onMove);
        window.removeEventListener("pointerup", onUp);
      };
      window.addEventListener("pointermove", onMove);
      window.addEventListener("pointerup", onUp);
    });
  }

  // Restore saved minimap state if previously opened
  if (store.get("nt.minimap") === true) {
    setMinimapVisible(true);
  }

  const propsCardEl = $("props");
  if (propsCardEl) propsCardEl.addEventListener("mousedown", e => {
    if (editing && !e.target.closest("input")) e.preventDefault();
  });
  const pCollapse = $("props-collapse-btn");
  if (pCollapse) pCollapse.onclick = () => $("props").classList.toggle("collapsed");
  document.querySelectorAll(".rail-opt").forEach(b => b.addEventListener("click", () => {
    $("props").classList.remove("collapsed");
  }));

  document.querySelectorAll("#stroke-widths button").forEach(b => b.addEventListener("click", () => {
    const isHl = tool === "highlighter";
    const sz = isHl ? ({ thin: 16, medium: 28, thick: 44 }[b.dataset.w] || 28) : ({ thin: 2, medium: 4, thick: 8 }[b.dataset.w] || 4);
    if (isHl) { hlSize = sz; store.set("nt.hlSize", sz); }
    else { penSize = sz; store.set("nt.penSize", sz); }
    if (sel) {
      const ok = it => it.data.t === "ink" || it.data.t === "conn";
      const changed = sel.items.filter(ok).map(it => makeItem(it.id, it.page, Object.assign({}, it.data, { s: sz })));
      if (changed.length) commit(sel.key, sel.items.filter(ok), changed);
    }
    buildPalette(); render();
  }));

  document.querySelectorAll("#pressure-row button").forEach(b => b.addEventListener("click", () => {
    penKind = b.dataset.pressure === "dynamic" ? K.FOUNTAIN : K.BALLPOINT;
    store.set("nt.penKind", penKind);
    buildPalette(); render();
  }));

  const opInp = $("opacity-slider");
  if (opInp) opInp.addEventListener("input", e => {
    strokeOpacity = Number(e.target.value);
    store.set("nt.opacity", strokeOpacity);
    const opV = $("opacity-val");
    if (opV) opV.textContent = strokeOpacity + "%";
    if (sel) {
      const opFrac = strokeOpacity / 100;
      const ok = it => it.data.t === "ink" || it.data.t === "sticky" || it.data.t === "frame";
      const changed = sel.items.filter(ok).map(it => makeItem(it.id, it.page, Object.assign({}, it.data, { op: opFrac })));
      if (changed.length) commit(sel.key, sel.items.filter(ok), changed);
    }
    render();
  });

  const eInp = $("eraser-slider");
  if (eInp) eInp.addEventListener("input", e => {
    eraserSize = Number(e.target.value) || 20;
    store.set("nt.eraserSize", eraserSize);
    const eV = $("eraser-val");
    if (eV) eV.textContent = eraserSize + " px";
    document.querySelectorAll("#eraser-sizes .opt-btn").forEach(b => {
      b.classList.toggle("active", Number(b.dataset.esize) === eraserSize);
    });
    render();
  });
  document.querySelectorAll("#eraser-sizes .opt-btn").forEach(b => {
    b.addEventListener("click", () => {
      eraserSize = Number(b.dataset.esize) || 20;
      store.set("nt.eraserSize", eraserSize);
      if (eInp) eInp.value = eraserSize;
      const eV = $("eraser-val");
      if (eV) eV.textContent = eraserSize + " px";
      document.querySelectorAll("#eraser-sizes .opt-btn").forEach(x => x.classList.remove("active"));
      b.classList.add("active");
      render();
    });
  });

  const helpBtn = $("help-btn");
  if (helpBtn) helpBtn.onclick = shortcutsDialog;

  const mmPageBtn = $("minimap-page-btn");
  if (mmPageBtn) mmPageBtn.onclick = () => togglePages();

  const moreBtn = $("more-btn");
  if (moreBtn) {
    moreBtn.onclick = e => {
      e.stopPropagation();
      const pop = $("more");
      if (!pop) return;
      const willOpen = pop.classList.contains("hidden");
      if (willOpen) {
        pop.innerHTML = `
          <div class="more-sec">Extra tools</div>
          <div class="more-grid">
            <button class="more-tool-btn" data-mtool="sticky" title="Sticky note (N)">
              <svg viewBox="0 0 24 24"><path d="M4 5a1 1 0 011-1h14a1 1 0 011 1v9l-6 6H5a1 1 0 01-1-1z"/><path d="M14 20v-5a1 1 0 011-1h5"/></svg>
              <span>Sticky</span>
              <span class="key">N</span>
            </button>
            <button class="more-tool-btn" data-mtool="connector" title="Connector arrow (C)">
              <svg viewBox="0 0 24 24"><circle cx="5" cy="18" r="2.5"/><path d="M7 16L18 6"/><path d="M13 5.5h5.5V11"/></svg>
              <span>Arrow</span>
              <span class="key">C</span>
            </button>
            <button class="more-tool-btn" data-mtool="frame" title="Frame container (F)">
              <svg viewBox="0 0 24 24"><path d="M7 3v18M17 3v18M3 7h18M3 17h18"/></svg>
              <span>Frame</span>
              <span class="key">F</span>
            </button>
            <button class="more-tool-btn" data-mtool="comment" title="Comment thread (M)">
              <svg viewBox="0 0 24 24"><path d="M4 5h16v11H9l-5 4z"/></svg>
              <span>Comment</span>
              <span class="key">M</span>
            </button>
          </div>
          <div class="more-sec">Live reactions</div>
          <div class="emojis">${REACTIONS.map(x => `<button data-react="${x}">${x}</button>`).join("")}</div>
          <div class="more-sec">Stamps</div>
          <div class="emojis">${STAMPS.map(x => `<button data-stamp="${x}">${x}</button>`).join("")}</div>
          <hr style="border:0;border-top:1px solid var(--line);margin:6px 0">
          <div class="more-acts">
            <button class="more-act-btn" data-mact="templates">
              <svg viewBox="0 0 24 24"><path d="M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z"/></svg>
              <span>Templates &amp; layouts…</span>
            </button>
            <button class="more-act-btn" data-mact="pagelink">
              <svg viewBox="0 0 24 24"><path d="M10 14a4 4 0 005.7 0l3-3a4 4 0 00-5.7-5.7l-1 1"/><path d="M14 10a4 4 0 00-5.7 0l-3 3A4 4 0 0011 18.7l1-1"/></svg>
              <span>Link to a page…</span>
            </button>
            <button class="more-act-btn" data-mact="frames">
              <svg viewBox="0 0 24 24"><polygon points="5 3 19 12 5 21 5 3"/></svg>
              <span>Frames &amp; present mode…</span>
            </button>
            <button class="more-act-btn" data-mact="timer">
              <svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/></svg>
              <span>Countdown timer…</span>
            </button>
            <button class="more-act-btn" data-mact="vote">
              <svg viewBox="0 0 24 24"><path d="M9 11l3 3L22 4"/><path d="M21 12v7a2 2 0 01-2 2H5a2 2 0 01-2-2V5a2 2 0 012-2h11"/></svg>
              <span>Vote on sticky notes…</span>
            </button>
          </div>
        `;
        pop.classList.remove("hidden");
      } else {
        pop.classList.add("hidden");
      }
    };
  }
  const popMore = $("more");
  if (popMore) {
    popMore.addEventListener("click", e => {
      const b = e.target.closest("button"); if (!b) return;
      if (b.dataset.react) { sendReaction(b.dataset.react); return; }
      if (b.dataset.stamp) {
        stampEmoji = b.dataset.stamp;
        store.set("nt.stamp", stampEmoji);
        setTool("emoji");
        toast(`Click to stamp ${stampEmoji} — Esc to stop`, 2000);
        popMore.classList.add("hidden");
        return;
      }
      if (b.dataset.mtool) {
        setTool(b.dataset.mtool);
        popMore.classList.add("hidden");
        return;
      }
      if (b.dataset.mact) {
        popMore.classList.add("hidden");
        ({ templates: templatesDialog, pagelink: pageLinkDialog, frames: framesDialog, timer: timerDialog, vote: voteDialog })[b.dataset.mact]?.();
        return;
      }
    });
  }
  document.addEventListener("click", e => {
    if (!e.target.closest("#more") && !e.target.closest("#more-btn")) {
      $("more")?.classList.add("hidden");
    }
  });

  const pPrev = $("present-prev");
  if (pPrev) pPrev.onclick = () => { if (presenting) present(presenting.i - 1); };
  const pNext = $("present-next");
  if (pNext) pNext.onclick = () => { if (presenting) present(presenting.i + 1); };
  const pStop = $("present-stop");
  if (pStop) pStop.onclick = () => stopPresent();

  const timerPill = $("timer-pill");
  if (timerPill) timerPill.onclick = timerDialog;
  const voteEnd = $("vote-end");
  if (voteEnd) voteEnd.onclick = endVote;

  function setTheme(th) {
    if (th === "light") {
      document.documentElement.setAttribute("data-theme", "light");
      document.documentElement.style.colorScheme = "light";
    } else if (th === "dark") {
      document.documentElement.setAttribute("data-theme", "dark");
      document.documentElement.style.colorScheme = "dark";
    } else {
      document.documentElement.removeAttribute("data-theme");
      document.documentElement.style.colorScheme = "";
    }
    store.set("nt.theme", th);
    document.querySelectorAll("#theme-switch button").forEach(b => b.classList.toggle("active", b.dataset.theme === th));
    desk = deskColor();
    bgGen++;
    render();
  }
  const curTheme = store.get("nt.theme", "system");
  setTheme(curTheme);
  document.querySelectorAll("#theme-switch button").forEach(b => b.addEventListener("click", () => setTheme(b.dataset.theme)));

  function setCanvasBg(bg) {
    canvasBg = bg;
    store.set("nt.canvasBg", bg);
    if (bg) {
      document.documentElement.style.setProperty("--desk", bg);
      desk = bg;
    } else {
      document.documentElement.style.removeProperty("--desk");
      desk = deskColor();
    }
    document.querySelectorAll(".bg-swatch").forEach(b => b.classList.toggle("active", b.dataset.bg === bg));
    caches.forEach(pc => pc.tiles.forEach(tl => tl.valid = false));
    bgGen++;
    render();
  }
  if (canvasBg) setCanvasBg(canvasBg);
  document.querySelectorAll(".bg-swatch").forEach(b => b.addEventListener("click", () => setCanvasBg(b.dataset.bg)));

  function importJsonFile(file) {
    if (!file) return;
    const reader = new FileReader();
    reader.onload = e => {
      try {
        const parsed = JSON.parse(e.target.result);
        const cs = currentSlot();
        if (!cs) return;
        const elements = parsed.elements || (Array.isArray(parsed) ? parsed : null);
        if (elements && Array.isArray(elements) && elements.length > 0) {
          const added = elements.map(el => ({
            id: el.id || newId(),
            data: el
          }));
          commit(cs.page.key, [], added);
          render();
          const fname = file.name.replace(/\.[^/.]+$/, "");
          if (fname && (!title || title === "Whiteboard")) {
            setTitle(fname);
          }
          toast(`Opened ${elements.length} elements from ${file.name}`, 1500);
        } else if (parsed.pages && Array.isArray(parsed.pages)) {
          pages = parsed.pages;
          items.clear();
          if (parsed.items && Array.isArray(parsed.items)) {
            for (const it of parsed.items) {
              let pm = items.get(it.page);
              if (!pm) items.set(it.page, pm = new Map());
              pm.set(it.id, makeItem(it.id, it.page, it.data));
            }
          }
          if (parsed.title) setTitle(parsed.title);
          relayout();
          render();
          toast(`Opened notebook: ${parsed.title || file.name}`, 1500);
        } else {
          toast("No drawings found in file", 2000);
        }
      } catch (err) {
        toast("Could not open file: " + err.message, 2500);
      }
    };
    reader.readAsText(file);
  }

  const fileOpen = $("file-open");
  if (fileOpen) {
    fileOpen.onchange = e => {
      const f = e.target.files[0];
      e.target.value = "";
      if (!f) return;
      if (f.type === "application/pdf" || f.name.endsWith(".pdf")) {
        importPdf(f);
      } else {
        importJsonFile(f);
      }
    };
  }

  function exportJson() {
    const cs = currentSlot(); if (!cs) return;
    const all = [...pageItems(cs.page.key).values()].map(it => it.data);
    const blob = new Blob([JSON.stringify({ type: "excalidraw", version: 2, source: "notetaker", elements: all }, null, 2)], { type: "application/json" });
    const u = URL.createObjectURL(blob), a = document.createElement("a");
    a.href = u; a.download = (title || "drawing") + ".json"; a.click();
    setTimeout(() => URL.revokeObjectURL(u), 1000);
  }

  async function shareLocalBoard() {
    if (!API || !KEY) { toast("Backend not connected in web/config.js", 2500); return; }
    try {
      toast("Starting live collaboration…", 1500);
      const c = randomKey(12);
      await rpc("nt_create_board", { p_code: c, p_title: title || "Whiteboard" });
      const pRows = pages.map(p => ({ key: p.key, pos: p.pos, w: p.w, h: p.h, tpl: p.tpl, paper: p.paper, inf: p.inf, bg: p.bg }));
      await rpc("nt_pages", { p_code: c, p_put: pRows, p_del: [] });
      let put = [];
      for (const [pk, pm] of items) for (const [id, it] of pm) {
        if (isLocalImg(it)) continue;
        put.push({ id, page: pk, data: it.data });
        if (put.length >= 150) { await rpc("nt_apply", { p_code: c, p_put: put, p_del: [] }); put = []; }
      }
      if (put.length) await rpc("nt_apply", { p_code: c, p_put: put, p_del: [] });
      if (auth.user) broadcastUserLive("board_added", { code: c, title: title || "Whiteboard", pages: pages.length });
      code = c;
      location.hash = "#" + c;
      channel = new Channel("nt-" + code, onBroadcast, ok => { setStatus(ok ? "live" : "offline"); if (ok) { sync(); lastSent = 0; } });
      channel.connect();
      await sync();
      showShareModal();
    } catch (err) {
      toast("Could not share: " + err.message, 3000);
    }
  }

  function showShareModal() {
    const link = linkFor(code);
    const people = [...peers.values()].map(p => `<div class="p">${avatarEl(p.n, p.c, p.a, "", "").outerHTML}<span>${esc(p.n)}</span><small>here now</small></div>`).join("");
    const close = modal(`<h3>Share “${esc(title)}”</h3>
      <p>Anyone with this link can open the notebook and edit it with you, live — in a browser or in the pad app.</p>
      <div class="share-link"><input id="share-url" readonly value="${esc(link)}"><button class="primary" data-a="copy">Copy link</button></div>
      <div class="row"><span class="muted">Code</span><b style="font-family:ui-monospace,monospace;letter-spacing:.06em">${esc(code.match(/.{1,4}/g).join(" "))}</b>
        ${navigator.share ? `<span class="spacer" style="flex:1"></span><button class="secondary" data-a="native">Share via…</button>` : ""}</div>
      <label>View-only link</label>
      <div id="view-link"><p class="muted">Loading…</p></div>
      <label>In this notebook</label>
      <div class="people-list"><div class="p">${avatarEl(me.name, me.color, me.avatar, "", "").outerHTML}<span>${esc(me.name)} (you)</span></div>${people}</div>
      <div class="row end"><button class="link" data-a="close">Done</button></div>`, async (a, c) => {
      if (a === "copy") { await copyText(link); toast("Link copied — send it to your friend", 2200); }
      if (a === "native") { try { await navigator.share({ title, text: "Write with me live", url: link }); } catch { } }
      if (a === "view-on") showViewLink(true);
      if (a === "view-off") showViewLink(false);
      if (a === "view-copy") { await copyText($("view-url").value); toast("View-only link copied", 2200); }
      if (a === "close") c();
    });
    void close;
    showViewLink(null);
    const inp = $("share-url"); if (inp) { inp.onfocus = () => inp.select(); inp.select(); }
  }

  /** Fills the view-only part of the share dialog; [on] true makes a link, false turns it off. */
  async function showViewLink(on) {
    let html;
    try {
      const v = await rpc("nt_view_link", { p_code: code, p_on: on });
      html = v
        ? `<div class="share-link"><input id="view-url" readonly value="${esc(linkFor(v))}"><button class="secondary" data-a="view-copy">Copy link</button></div>
           <p class="muted">People with this link see everything live but can't change it. <button class="link danger" data-a="view-off">Turn off</button></p>`
        : `<p class="muted">Let people watch without being able to change anything, like a class. <button class="link" data-a="view-on">Create view-only link</button></p>`;
      if (on === false) toast("View-only link turned off", 2200);
    } catch (e) {
      console.warn("view link", e);
      html = `<p class="error">Couldn't reach the server. Try again in a moment.</p>`;
    }
    const box = $("view-link"); if (box) box.innerHTML = html;
  }

  $("share").onclick = () => {
    if (!code) {
      shareLocalBoard();
    } else {
      showShareModal();
    }
  };
  function shortcutsDialog() {
    const rows = [["Select / move", "V / L"], ["Pan canvas", "Space + drag"], ["Pen", "P"], ["Highlighter", "H"], ["Eraser", "E"], ["Sticky note", "N"], ["Text", "T"], ["Shapes", "S"],
      ["Connector", "C"], ["Frame", "F"], ["Comment", "M"], ["Undo / Redo", "Ctrl Z / Ctrl Y"], ["Copy / Cut / Paste", "Ctrl C / X / V"], ["Duplicate", "Ctrl D"],
      ["Select all on page", "Ctrl A"], ["All pages", "G"], ["Delete selection", "Del"], ["Search", "Ctrl F"], ["Zoom", "Ctrl + scroll"], ["Scroll sideways", "Shift + scroll"], ["Next / previous frame (presenting)", "→ / ←"]];
    modal(`<h3>Keyboard shortcuts</h3><div class="shortcuts">${rows.map(([a, k]) => `<span>${esc(a)}</span><span>${k.split(" / ").map(x => `<kbd>${esc(x)}</kbd>`).join(" ")}</span>`).join("")}</div>
      <div class="row end"><button class="primary" data-a="close">Got it</button></div>`, (a, c) => { if (a === "close") c(); });
  }
  $("menu-btn").onclick = e => {
    e.stopPropagation(); $("menu-btn").blur();
    const willOpen = $("menu").classList.contains("hidden");
    $("menu").classList.toggle("hidden", !willOpen);
    document.body.classList.toggle("menu-open", willOpen);
    if (willOpen) {
      $("menu-btn").removeAttribute("data-tip");
    } else {
      $("menu-btn").setAttribute("data-tip", "Menu");
    }
  };
  document.addEventListener("click", e => {
    if (!e.target.closest("#menu") && !e.target.closest("#menu-btn")) {
      $("menu").classList.add("hidden");
      document.body.classList.remove("menu-open");
      $("menu-btn").setAttribute("data-tip", "Menu");
    }
  });
  $("menu").addEventListener("click", e => {
    const a = e.target.closest("button"); if (!a) return;
    if (a.dataset.theme || a.classList.contains("bg-swatch")) return;
    $("menu").classList.add("hidden");
    document.body.classList.remove("menu-open");
    $("menu-btn").setAttribute("data-tip", "Main menu");
    const act = a.dataset.act;
    if (!act) return;
    ({
      home: goHome,
      open: () => {
        const fo = $("file-open");
        if (fo) fo.click();
        else goHome();
      },
      save: () => {
        saveLocal();
        exportJson();
        toast("Saved to " + (title || "drawing") + ".json", 1200);
      },
      png: exportPng,
      pdf: exportPdf,
      collab: () => $("share").click(),
      account: () => auth.user ? auth.signOut() : auth.signIn(),
      rename: renameBoard,
      pages: () => togglePages(true),
      history: openHistory,
      cards: cardsDialog,
      search: searchDialog,
      shortcuts: shortcutsDialog,
      "clear-page": () => {
        const cs = currentSlot();
        if (!cs) return;
        const list = [...pageItems(cs.page.key).values()].filter(it => it.data.t !== "card");
        if (!list.length) {
          toast("Canvas is already empty", 1200);
          return;
        }
        modal(`<h3>Reset the canvas?</h3>
          <p class="muted" style="margin: 8px 0 16px; font-size: 13.5px; line-height: 1.5;">This will clear all ${list.length} element${list.length > 1 ? "s" : ""} on this canvas. You can undo this action anytime with <kbd>Ctrl+Z</kbd>.</p>
          <div class="row end" style="gap: 8px;">
            <button class="link" data-a="close">Cancel</button>
            <button class="primary danger" data-a="confirm-clear" style="background: var(--danger); border-color: var(--danger); color: #fff;">Clear canvas</button>
          </div>`, (a, c) => {
          if (a === "confirm-clear") {
            c();
            commit(cs.page.key, list, []);
            toast("Canvas reset", 1200);
            render();
          } else if (a === "close") {
            c();
          }
        });
      },
      "add-page": addPage, "page-style": () => pageStyleDialog(), "delete-page": () => deletePage(),
      "dup-page": () => { const cs = currentSlot(); if (cs) duplicatePage(cs.page.key); }, scan: scanIntoBoard,
      image: () => $("file-image").click(), "import-pdf": () => $("file-pdf").click(),
      paste: () => paste(), "select-all": selectAllOnPage,
    })[act]?.();
  });
  window.addEventListener("resize", () => { if (isEditing()) resize(); });
  window.visualViewport?.addEventListener("resize", () => { if (isEditing() && editing) placeTextInput(false); });
  window.addEventListener("blur", () => { if (spaceDown) { spaceDown = false; setTool(tool); } });
  matchMedia("(prefers-color-scheme: dark)").addEventListener("change", () => { desk = deskColor(); bgGen++; render(); });

  // Coming back to the tab / app: browsers may have dropped canvas memory (blank, dark board) and
  // the realtime socket may be dead without telling us. Repaint everything and re-check the connection.
  let hiddenAt = 0;
  function wake() {
    if (!isEditing()) return;
    const away = hiddenAt ? Date.now() - hiddenAt : 0; hiddenAt = 0;
    caches.forEach(pc => pc.tiles.forEach(t => {
      if (t.ctx && t.ctx.isContextLost && t.ctx.isContextLost()) { t.canvas = null; t.ctx = null; }
      t.valid = false;
    }));
    snapState.gen = -1;
    desk = deskColor(); resize(); render();
    if (channel) channel.check();
    if (away > 5000) sync(); // catch up on what others did meanwhile
  }
  document.addEventListener("visibilitychange", () => { if (document.visibilityState === "visible") wake(); else { hiddenAt = Date.now(); flushSaveLocal(); } });
  window.addEventListener("pageshow", e => { if (e.persisted) wake(); });
  window.addEventListener("pagehide", flushSaveLocal);
  window.addEventListener("focus", () => { if (code && channel) channel.check(); });
  canvas.addEventListener("contextrestored", () => { caches.clear(); clearSelCache(); snapState.gen = -1; bgGen++; if (isEditing() || code) { resize(); render(); } });

  function setStatus(s) {
    const d = $("status-dot"); d.className = "dot " + s;
    d.title = s === "live" ? "Live" : s === "connecting" ? "Connecting…" : "Offline — changes are kept and sent when you're back";
  }

  // Test hook for the local QA suite only (never on the real site).
  if (/^(localhost|127\.0\.0\.1)$/.test(location.hostname)) window.__nt = {
    previewing: () => !!preview,
    nextReview, reviews: () => reviews,
    count: t => { let n = 0; for (const m of items.values()) for (const it of m.values()) if (!t || it.data.t === t) n++; return n; },
    texts: () => { const o = []; for (const m of items.values()) for (const it of m.values()) if (it.data.v != null) o.push(it.data.v); return o; },
    state: () => ({ pages: pages.length, outbox: outbox.size, peers: peers.size, live: !!(channel && channel.joined), tool, undo: undoStack.length, selCount: sel ? sel.items.length : 0, selBox: sel ? Object.assign({}, sel.box) : null, selRect: selScreenRect(), selDragging: !!(sel && sel.dragging), selMode: sel ? sel.mode : null, selScale: sel && sel.m ? sel.m.s : 1, marquee: !!(marquee && marquee.active) }),
  };

  // ================================================================== START

  let tickTimer = null;
  function startTicker() {
    if (tickTimer) clearInterval(tickTimer);
    tickTimer = setInterval(tick, TICK_MS);
  }

  /** The link is fine but the server has no such notebook: say so instead of opening a blank page. */
  async function showMissing() {
    await showHome();
    modal(`<h3>Notebook not found</h3>
      <p>This shared notebook isn't on the live server. Ask the person who shared it to open it in the NoteTaker app, then try again.</p>
      <div class="row end"><button class="link" data-a="home">Go to my notebooks</button><button class="primary" data-a="retry">Try again</button></div>`,
    (a, close) => {
      if (a === "retry") location.reload();
      else if (a === "home") { close(); history.replaceState(null, "", location.pathname); }
    });
  }

  /** The view-only link was turned off (or never existed). */
  function viewEnded() {
    if (channel) { channel.closed = true; channel.restart(); channel = null; }
    store.set("nt.recent", (store.get("nt.recent", []) || []).filter(r => r.code !== code));
    setStatus("offline");
    modal(`<h3>This link was turned off</h3><p>Ask the person who shared the notebook for a new link.</p>
      <div class="row end"><button class="primary" data-a="home">Go to my notebooks</button></div>`,
    a => { if (a === "home") { history.replaceState(null, "", location.pathname); location.reload(); } });
  }

  async function openEditor(c) {
    setReadOnly(isViewCode(c));
    let b = null;
    let isLocal = false;
    let joinErr = null;
    if (API && KEY) {
      try {
        b = await rpc("nt_join", { p_code: c });
      } catch (e) {
        joinErr = e;
        console.warn("Could not join remote board:", e);
      }
    }
    if (readOnly && !b && !joinErr) { code = c; await showHome(); viewEnded(); return; }
    const localData = await boardCopies.get(c);
    if (!b) {
      if (joinErr && !(localData && localData.isLocal)) {
        b = { code: c, title: localData ? localData.title : "Notebook " + c.slice(0, 4) };
      } else if (localData) {
        if (!localData.isLocal) toast("This notebook isn't on the live server. Showing the copy saved in this browser.", 6000);
        b = { code: c, title: localData.title, isLocal: true };
        isLocal = true;
      } else {
        const rec = (store.get("nt.recent", []) || []).find(r => r.code === c);
        if (API && KEY && !(rec && rec.isLocal)) { await showMissing(); return; }
        b = { code: c, title: rec ? rec.title : "Notebook " + c.slice(0, 4), isLocal: true };
        isLocal = true;
      }
    }
    code = c;
    centered = false;
    document.body.classList.add("editing");
    $("home").classList.add("hidden"); $("editor").classList.remove("hidden");
    desk = deskColor(); loadFonts();
    setTitle(b.title || "Notebook");
    setStatus(isLocal ? "offline" : "connecting");
    resize(); setTool("pen"); updateUndo();

    if (localData && localData.pages && localData.pages.length) {
      pages = localData.pages;
      items.clear();
      if (localData.items && Array.isArray(localData.items)) {
        for (const it of localData.items) {
          try {
            let pm = items.get(it.page);
            if (!pm) items.set(it.page, pm = new Map());
            pm.set(it.id, makeItem(it.id, it.page, it.data));
          } catch (err) { console.warn("Cached item skipped", it?.id, err); }
        }
      }
      relayout();
      render();
    }
    loadOutbox();
    if (!pages.length && isLocal) {
      pages = [{ key: randomKey(10), pos: 0, w: 2400, h: 1600, tpl: "BLANK", paper: PAPERS[0], inf: true }];
      relayout();
      render();
    }

    if (!isLocal) {
      if (!pages.length) $("loading").classList.remove("hidden");
      channel = new Channel("nt-" + code, onBroadcast, ok => {
        setStatus(ok ? "live" : "offline");
        // Also on the first join: an edit made between our first read and joining would be missed otherwise.
        if (ok) { sync(); lastSent = 0; }
      });
      channel.connect();
      await sync();
      $("loading").classList.add("hidden");
    }

    const pendingTpl = store.get("nt.pendingTpl", null);
    if (!readOnly && pendingTpl && TEMPLATES_BOARD[pendingTpl]) { store.del("nt.pendingTpl"); setTimeout(() => { insertTemplate(TEMPLATES_BOARD[pendingTpl]()); setTool("pen"); }, 350); }
    startTicker();
    setInterval(() => auth.refresh(), 60000);
    window.addEventListener("beforeunload", () => { flushSaveLocal(); if (channel) channel.send("bye", { u: me.id }); });
    window.addEventListener("online", () => { if (channel) channel.check(); });
  }

  function openLocalEditor() {
    code = null;
    centered = false;
    document.body.classList.add("editing");
    $("home").classList.add("hidden"); $("editor").classList.remove("hidden");
    desk = deskColor(); loadFonts();
    setTitle("Whiteboard");
    setStatus("offline");
    if (!pages.length) {
      const savedPages = store.get("nt.local_pages", null);
      pages = (Array.isArray(savedPages) && savedPages.length)
        ? savedPages
        : [{ key: "page-1", pos: 0, w: 2400, h: 1600, tpl: "BLANK", paper: PAPERS[0], inf: true }];
      items.clear();
      const savedV2 = store.get("nt.local_items_v2", null);
      if (Array.isArray(savedV2) && savedV2.length) {
        for (const it of savedV2) {
          let pm = items.get(it.page);
          if (!pm) items.set(it.page, pm = new Map());
          pm.set(it.id, makeItem(it.id, it.page, it.data));
        }
      } else {
        const saved = store.get("nt.local_items", null);
        if (saved && Array.isArray(saved)) {
          const pm = new Map();
          saved.forEach(it => { const item = makeItem(it.id, pages[0].key, it.data); pm.set(it.id, item); });
          items.set(pages[0].key, pm);
        }
      }
    }
    outbox = new Map();
    undoStack.length = 0; redoStack.length = 0;
    resize();
    relayout();
    setTool("pen"); updateUndo();
    startTicker();
    setInterval(() => auth.refresh(), 60000);
    window.addEventListener("online", () => { if (channel) channel.check(); });
  }

  // home wiring
  $("google").onclick = () => auth.signIn();
  $("guest").onclick = async () => {
    const n = await prompt2("Your name", store.get("nt.name", ""), "Shown next to your cursor. Notebooks you open are remembered on this browser only.");
    if (!n) return;
    store.set("nt.name", n.slice(0, 24)); store.set("nt.guest", true); refreshMe();
    const c = parseCode(location.hash.slice(1));
    if (c) start(); else showHome();
  };
  $("new-nb").onclick = newNotebookDialog;
  const openPdfHomeBtn = $("open-pdf-home");
  const filePdfHome = $("file-pdf-home");
  if (openPdfHomeBtn && filePdfHome) {
    openPdfHomeBtn.onclick = () => filePdfHome.click();
    filePdfHome.onchange = e => {
      const f = e.target.files[0];
      e.target.value = "";
      if (f) openPdfFromHome(f);
    };
  }
  const twb = $("try-whiteboard");
  if (twb) twb.onclick = () => openLocalEditor();
  const btc = $("back-to-canvas");
  if (btc) btc.onclick = () => {
    if (code) openEditor(code);
    else openLocalEditor();
  };

  async function start() {
    if (auth.handleAppAuth()) return;
    const authErr = auth.fromRedirect();
    if (auth.session) await auth.refresh();
    refreshMe();
    if (auth.user) initUserChannel();
    if (authErr) {
      toast("Google sign-in failed: " + authErr, 6000);
      showHome("Google sign-in failed: " + authErr);
      return;
    }
    const hash = location.hash.slice(1);
    if (hash === "whiteboard") {
      openLocalEditor();
      return;
    }
    const c = parseCode(hash);
    if (c) {
      try {
        await openEditor(c);
        return;
      } catch (e) {
        console.warn("Could not join shared notebook:", e);
        location.hash = "";
      }
    }
    showHome();
    boardCopies.moveOld();
  }
  start();
})();
