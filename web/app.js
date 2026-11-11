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
  const API = (CFG.SUPABASE_URL || "").replace(/\/$/, "");
  const KEY = CFG.SUPABASE_KEY || "";
  const BUCKET = "nt-files";
  const GAP = 36, TILE = 512, TILE_W = 1240, MAX_SCALE = 3, TICK_MS = 40, GROW_MARGIN = 900, GROW_STEP = 600;
  const K = { FOUNTAIN: 0, BALLPOINT: 1, PENCIL: 2, MARKER: 3, HIGHLIGHTER: 4, DASHED: 5 };
  const PEER_COLORS = [0xFF2F6BFF, 0xFFE0504D, 0xFF2BA36B, 0xFFF29D38, 0xFF7B4DE0, 0xFF18A3B5, 0xFFD9578F].map(c => c | 0);
  const PEN_COLORS = ["#111111", "#1F4FD8", "#D93025", "#188038", "#F29900", "#9334E6"];
  const HL_COLORS = ["#FFE135", "#7CFC9A", "#7CD4FF", "#FF9ED8", "#FFB347"];
  // Sticky notes: pastel fills like Miro's, with dark text.
  const STICKY_COLORS = [0xFFFFF176, 0xFFFFCC80, 0xFFF8BBD0, 0xFFC5E1A5, 0xFFB3E5FC, 0xFFD1C4E9, 0xFFFFFFFF, 0xFF424242].map(c => c | 0);
  const STICKY_SIZES = [160, 220, 320];
  const PEN_SIZES = [2, 4, 7, 12], HL_SIZES = [16, 28, 44], TEXT_SIZES = [20, 26, 36, 52];
  const TEMPLATES = [["BLANK", "Blank"], ["LINED", "Lined"], ["NARROW", "Narrow lined"], ["GRID", "Grid"], ["DOTS", "Dotted"],
    ["CORNELL", "Cornell"], ["TODO", "To-do"], ["MUSIC", "Music"], ["ISOMETRIC", "Isometric"], ["PLANNER", "Planner"]];
  const PAPERS = [0xFFFFFFFF, 0xFFFBF5E6, 0xFFEEEFF1, 0xFFE8F3EA, 0xFFE7F0FA, 0xFF23252B, 0xFF111111].map(c => c | 0);
  const SIZES = [["A4 portrait", 1240, 1754, false], ["Infinite canvas (grows down & sideways)", 1240, 1754, true], ["A4 landscape", 1754, 1240, false], ["Square", 1240, 1240, false]];

  const $ = id => document.getElementById(id);
  const canvas = $("board");
  const ctx = canvas.getContext("2d");

  // ------------------------------------------------------------------ helpers

  const store = {
    get(k, d) { try { const v = localStorage.getItem(k); return v == null ? d : JSON.parse(v); } catch { return d; } },
    set(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch { /* private mode */ } },
    del(k) { try { localStorage.removeItem(k); } catch { } },
  };
  const ALPHA = "abcdefghjkmnpqrstuvwxyz23456789";
  const randomKey = n => { const a = new Uint32Array(n); crypto.getRandomValues(a); return [...a].map(v => ALPHA[v % ALPHA.length]).join(""); };
  let idSeq = 0;
  // time-ordered ids (z-order) with a random part, so two people creating something in the same
  // millisecond (browser or pad) don't get the same id
  const newId = () => String(idSeq = Math.max(idSeq + 1, Date.now() * 1000 + Math.floor(Math.random() * 1000)));
  const hashColor = s => { let h = 0; for (const ch of s) h = (h * 31 + ch.charCodeAt(0)) | 0; return PEER_COLORS[(h & 0x7fffffff) % PEER_COLORS.length]; };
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
    get user() {
      const s = this.session; if (!s) return null;
      try {
        const p = JSON.parse(atob(s.access_token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/")));
        const md = p.user_metadata || {};
        return { id: p.sub, email: p.email, name: md.full_name || md.name || (p.email || "").split("@")[0], avatar: md.avatar_url || md.picture || "" };
      } catch { return null; }
    },
    token() { return this.session ? this.session.access_token : null; },
    save(s) { this.session = s; if (s) store.set("nt.session", s); else store.del("nt.session"); },
    signIn() {
      store.set("nt.afterLogin", location.hash.slice(1));
      const back = location.origin + location.pathname;
      location.href = `${API}/auth/v1/authorize?provider=google&redirect_to=${encodeURIComponent(back)}`;
    },
    signOut() {
      const t = this.token();
      if (t) fetch(`${API}/auth/v1/logout`, { method: "POST", headers: { apikey: KEY, Authorization: "Bearer " + t } }).catch(() => { });
      this.save(null); store.del("nt.guest");
      location.hash = ""; location.reload();
    },
    /** Called on load: picks up the tokens Supabase puts in the URL after the Google redirect. */
    fromRedirect() {
      const h = new URLSearchParams(location.hash.slice(1));
      if (h.get("error_description")) { const e = h.get("error_description"); history.replaceState(null, "", location.pathname); return e; }
      if (!h.get("access_token")) return null;
      this.save({ access_token: h.get("access_token"), refresh_token: h.get("refresh_token"), expires_at: Date.now() / 1000 + Number(h.get("expires_in") || 3600) });
      const code = store.get("nt.afterLogin", ""); store.del("nt.afterLogin");
      history.replaceState(null, "", location.pathname + (code ? "#" + code : ""));
      return null;
    },
    async refresh(force) {
      const s = this.session; if (!s) return;
      if (!force && s.expires_at - Date.now() / 1000 > 120) return;
      try {
        const r = await fetch(`${API}/auth/v1/token?grant_type=refresh_token`, {
          method: "POST", headers: { apikey: KEY, "Content-Type": "application/json" }, body: JSON.stringify({ refresh_token: s.refresh_token }),
        });
        if (r.status === 400 || r.status === 401) { this.save(null); return; }
        if (!r.ok) return;
        const j = await r.json();
        this.save({ access_token: j.access_token, refresh_token: j.refresh_token, expires_at: Date.now() / 1000 + (j.expires_in || 3600) });
        if (channel) channel.updateToken(j.access_token);
      } catch { /* offline: try later */ }
    },
  };

  function headers(extra) {
    const h = Object.assign({ apikey: KEY }, extra || {});
    const t = auth.token();
    if (t) h.Authorization = "Bearer " + t;
    else if (KEY.startsWith("eyJ")) h.Authorization = "Bearer " + KEY;
    return h;
  }

  async function rpc(fn, args) {
    await auth.refresh();
    const r = await fetch(`${API}/rest/v1/rpc/${fn}`, { method: "POST", headers: headers({ "Content-Type": "application/json" }), body: JSON.stringify(args || {}) });
    const text = await r.text();
    if (r.status === 401 && auth.session) { await auth.refresh(true); }
    if (!r.ok) throw new Error(`${fn}: ${r.status} ${text}`);
    return text ? JSON.parse(text) : null;
  }

  async function upload(blob, ext) {
    await auth.refresh();
    const path = `${code}/${randomKey(16)}.${ext}`;
    const r = await fetch(`${API}/storage/v1/object/${BUCKET}/${path}`, { method: "POST", headers: headers({ "Content-Type": blob.type, "x-upsert": "false" }), body: blob });
    if (!r.ok) throw new Error("Upload failed: " + r.status + " " + (await r.text()).slice(0, 200));
    return `${API}/storage/v1/object/public/${BUCKET}/${path}`;
  }

  class Channel {
    constructor(topic, onBroadcast, onStatus) {
      this.topic = "realtime:" + topic; this.onBroadcast = onBroadcast; this.onStatus = onStatus;
      this.ref = 0; this.joined = false; this.attempts = 0; this.ws = null; this.hb = 0; this.lastReply = 0;
    }
    connect() {
      if (this.ws) return;
      const ws = new WebSocket(API.replace(/^http/, "ws") + `/realtime/v1/websocket?apikey=${encodeURIComponent(KEY)}&vsn=1.0.0`);
      this.ws = ws;
      ws.onopen = () => {
        if (ws !== this.ws) return;
        this.joinRef = String(++this.ref);
        const join = { config: { broadcast: { self: false, ack: false }, presence: { key: "" }, postgres_changes: [], private: false } };
        const t = auth.token() || (KEY.startsWith("eyJ") ? KEY : null);
        if (t) join.access_token = t;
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
        } else if ((m.event === "phx_error" || m.event === "phx_close") && m.topic === this.topic) ws.close();
      };
      ws.onclose = () => { if (ws === this.ws) this.dropped(); };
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
    send(event, payload) { return this.joined && this.raw(this.topic, "broadcast", { type: "broadcast", event, payload }, this.joinRef); }
    updateToken(t) { if (this.joined) this.raw(this.topic, "access_token", { access_token: t }, this.joinRef); }
  }

  // ------------------------------------------------------------------ identity

  const me = { id: store.get("nt.id", null) || randomKey(10), name: "", avatar: "" };
  store.set("nt.id", me.id);
  me.color = hashColor(me.id);
  function refreshMe() {
    const u = auth.user;
    me.name = u ? u.name : store.get("nt.name", "Guest");
    me.avatar = u ? u.avatar : "";
  }

  // ================================================================== HOME

  async function showHome(err) {
    document.body.classList.remove("editing");
    $("home").classList.remove("hidden"); $("editor").classList.add("hidden");
    const user = auth.user, guest = store.get("nt.guest", false);
    const invite = parseCode(location.hash.slice(1));
    renderAccount(user, guest);
    if (!user && !guest) {
      $("signin").classList.remove("hidden"); $("library").classList.add("hidden");
      if (invite) { $("signin-title").textContent = "You're invited to a shared notebook"; $("signin-text").textContent = "Sign in with Google to open it and write together, live."; }
      $("signin-error").textContent = err || "";
      return;
    }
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
          : `<button id="signout">${'<svg class="i" viewBox="0 0 24 24"><circle cx="12" cy="8" r="4"/><path d="M4 21a8 8 0 0116 0"/></svg>'}Sign in with Google</button>`}
      </div>`;
    $("acct-btn").onclick = e => { e.stopPropagation(); $("acct-menu").classList.toggle("hidden"); };
    $("signout").onclick = () => user ? auth.signOut() : (store.del("nt.guest"), showHome());
  }
  document.addEventListener("click", e => { const m = $("acct-menu"); if (m && !e.target.closest("#account")) m.classList.add("hidden"); });

  // little previews for the quick-start cards
  const ART = {
    blank: `<svg viewBox="0 0 160 78"><rect x="52" y="8" width="56" height="62" rx="4" fill="#fff" stroke="#d6dae1"/>${[22, 30, 38, 46, 54].map(y => `<line x1="58" x2="102" y1="${y}" y2="${y}" stroke="#c7d2fe"/>`).join("")}</svg>`,
    canvas: `<svg viewBox="0 0 160 78">${Array.from({ length: 50 }, (_, i) => `<circle cx="${10 + (i % 10) * 16}" cy="${10 + Math.floor(i / 10) * 15}" r="1.3" fill="#b8c0cc"/>`).join("")}<path d="M30 52c18-26 34 10 52-12s30 4 46-14" stroke="#3b6cff" stroke-width="3" fill="none" stroke-linecap="round"/></svg>`,
    kanban: `<svg viewBox="0 0 160 78">${[18, 64, 110].map((x, i) => `<rect x="${x}" y="8" width="38" height="62" rx="4" fill="#fff" stroke="#d6dae1"/><rect x="${x + 5}" y="16" width="28" height="14" rx="2" fill="${["#FFF176", "#B3E5FC", "#C5E1A5"][i]}"/>${i < 2 ? `<rect x="${x + 5}" y="34" width="28" height="14" rx="2" fill="${["#FFF176", "#B3E5FC"][i]}"/>` : ""}`).join("")}</svg>`,
    mindmap: `<svg viewBox="0 0 160 78"><g stroke="#8a93a3" stroke-width="1.5">${[[30, 16], [130, 16], [24, 60], [136, 60]].map(([x, y]) => `<line x1="80" y1="39" x2="${x}" y2="${y}"/>`).join("")}</g><rect x="62" y="28" width="36" height="22" rx="3" fill="#B3E5FC"/>${[[30, 16, "#FFF176"], [130, 16, "#F8BBD0"], [24, 60, "#C5E1A5"], [136, 60, "#FFCC80"]].map(([x, y, c]) => `<rect x="${x - 12}" y="${y - 8}" width="24" height="16" rx="2" fill="${c}"/>`).join("")}</svg>`,
    brainstorm: `<svg viewBox="0 0 160 78">${[0, 1, 2, 3, 4, 5, 6, 7].map(i => `<rect x="${22 + (i % 4) * 30}" y="${10 + Math.floor(i / 4) * 32}" width="24" height="24" rx="2" fill="${["#FFF176", "#FFCC80", "#F8BBD0", "#C5E1A5", "#B3E5FC"][i % 5]}" transform="rotate(${(i % 3 - 1) * 4} ${34 + (i % 4) * 30} ${22 + Math.floor(i / 4) * 32})"/>`).join("")}</svg>`,
    retro: `<svg viewBox="0 0 160 78">${[18, 64, 110].map((x, i) => `<rect x="${x}" y="8" width="38" height="62" rx="4" fill="#fff" stroke="#d6dae1"/><text x="${x + 19}" y="22" font-size="11" text-anchor="middle">${["😊", "🤔", "🚀"][i]}</text><rect x="${x + 7}" y="30" width="24" height="18" rx="2" fill="${["#C5E1A5", "#F8BBD0", "#B3E5FC"][i]}"/>`).join("")}</svg>`,
    flow: `<svg viewBox="0 0 160 78"><g stroke="#8a93a3" stroke-width="1.5"><line x1="80" y1="22" x2="80" y2="32"/><line x1="72" y1="50" x2="46" y2="60"/><line x1="88" y1="50" x2="114" y2="60"/></g><rect x="64" y="6" width="32" height="16" rx="8" fill="#C5E1A5"/><rect x="62" y="32" width="36" height="18" rx="2" fill="#FFF176"/><rect x="30" y="58" width="32" height="14" rx="2" fill="#C5E1A5"/><rect x="98" y="58" width="32" height="14" rx="2" fill="#F8BBD0"/></svg>`,
  };
  const QUICK = [
    { art: "blank", name: "Blank notebook", sub: "Lined A4 pages", make: { tpl: "LINED", w: 1240, h: 1754, inf: false } },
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
  /** Creates a shared notebook with one page; returns its code. */
  async function createBoard(title, { tpl, paper = PAPERS[0], w, h, inf }) {
    const c = randomKey(12);
    await rpc("nt_create_board", { p_code: c, p_title: title || "Notes · " + new Date().toLocaleDateString(undefined, { month: "short", day: "numeric" }) });
    await rpc("nt_pages", { p_code: c, p_put: [{ key: randomKey(10), pos: 0, w, h, tpl, paper, inf }], p_del: [] });
    return c;
  }

  let boardsCache = [], nbSort = store.get("nt.sort", "recent");
  async function loadLibrary() {
    const list = $("nb-list");
    list.innerHTML = `<div class="skeleton"></div><div class="skeleton"></div><div class="skeleton"></div>`;
    try {
      boardsCache = auth.user ? (await rpc("nt_my_boards") || []) : store.get("nt.recent", []);
    } catch (e) { list.innerHTML = `<p class="error">${esc(e.message)}</p>`; return; }
    renderBoards();
  }
  function renderBoards() {
    const list = $("nb-list"), q = ($("nb-search").value || "").trim().toLowerCase();
    let boards = boardsCache.filter(b => !q || (b.title || "").toLowerCase().includes(q));
    if (nbSort === "name") boards = boards.slice().sort((a, b) => (a.title || "").localeCompare(b.title || ""));
    document.querySelectorAll("#nb-sort button").forEach(x => x.classList.toggle("on", x.dataset.sort === nbSort));
    list.innerHTML = "";
    $("nb-empty").classList.toggle("hidden", boardsCache.length > 0);
    if (!boards.length && boardsCache.length) list.innerHTML = `<p class="muted">No notebooks match “${esc(q)}”.</p>`;
    for (const b of boards) {
      const el = document.createElement("div"); el.className = "nb"; el.tabIndex = 0;
      const c1 = hashColor(b.code), c2 = hashColor(b.code + "x");
      const people = b.people || [];
      const faces = people.slice(0, 4).map(p => p.avatar
        ? `<img src="${esc(p.avatar)}" alt="" title="${esc(p.name || "")}" referrerpolicy="no-referrer">`
        : `<span style="background:${css(hashColor(p.name || "?"))}" title="${esc(p.name || "")}">${esc((p.name || "?").charAt(0).toUpperCase())}</span>`).join("");
      el.innerHTML = `<div class="cover" style="background:linear-gradient(135deg, ${css(c1)}, ${css(c2)})"><div class="glyph">${esc((b.title || "U").trim().charAt(0).toUpperCase())}</div></div>
        <button class="more" title="Options" aria-label="Options"><svg class="i" viewBox="0 0 24 24"><circle cx="5" cy="12" r="1.3"/><circle cx="12" cy="12" r="1.3"/><circle cx="19" cy="12" r="1.3"/></svg></button>
        <div class="body"><div class="t">${esc(b.title || "Untitled")}</div>
          <div class="meta">${b.pages != null ? b.pages + (b.pages === 1 ? " page · " : " pages · ") : ""}edited ${esc(ago(b.updated || b.opened || Date.now()))}</div>
          <div class="foot"><div class="faces">${faces}</div>${people.length ? `<span class="shared"><svg class="i" viewBox="0 0 24 24" style="width:14px;height:14px"><circle cx="9" cy="8" r="3.5"/><path d="M2 20a7 7 0 0114 0M16 11a3 3 0 100-6M22 20a6 6 0 00-5-5.9"/></svg>Shared with ${people.length}</span>` : ""}</div></div>`;
      el.onclick = e => { if (e.target.closest(".more")) return; openBoard(b.code); };
      el.onkeydown = e => { if (e.key === "Enter") openBoard(b.code); };
      el.querySelector(".more").onclick = e => { e.stopPropagation(); boardMenu(b); };
      list.appendChild(el);
    }
  }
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
        <button data-a="open"><b>Open</b><small>Continue writing</small></button>
        <button data-a="copy"><b>Copy invite link</b><small>Anyone with the link can join and edit</small></button>
        <button data-a="rename"><b>Rename</b></button>
        <button data-a="leave"><b style="color:var(--danger)">Remove from my list</b><small>The notebook stays for everyone else</small></button>
      </div>
      <div class="row end"><button class="link" data-a="close">Close</button></div>`, async (a, close) => {
      if (a === "open") { close(); openBoard(b.code); }
      if (a === "copy") { await copyText(linkFor(b.code)); toast("Invite link copied"); close(); }
      if (a === "rename") { close(); const t = await prompt2("Rename notebook", b.title); if (t) { await rpc("nt_rename_board", { p_code: b.code, p_title: t }); loadLibrary(); } }
      if (a === "leave") {
        close();
        if (auth.user) await rpc("nt_leave_board", { p_code: b.code });
        store.set("nt.recent", store.get("nt.recent", []).filter(r => r.code !== b.code));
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
    return /^[a-z0-9]{10,32}$/.test(t) ? t : null;
  }
  const linkFor = c => location.origin + location.pathname + "#" + c;
  function openBoard(c) { location.hash = c; location.reload(); }

  async function copyText(t) {
    try { await navigator.clipboard.writeText(t); }
    catch { const ta = document.createElement("textarea"); ta.value = t; document.body.appendChild(ta); ta.select(); document.execCommand("copy"); ta.remove(); }
  }

  // ------------------------------------------------------------------ modal helpers

  function modal(html, onAction) {
    const m = $("modal"), card = $("modal-card");
    card.innerHTML = html; m.classList.remove("hidden");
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
  let pages = [];                 // [{key,pos,w,h,tpl,paper,inf,bg}] in order
  const items = new Map();        // pageKey -> Map(id -> item)
  let outbox = new Map();         // id -> {page, del}
  const pushed = new Set();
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
      e.img.onload = () => { e.ok = true; e.waiting.forEach(k => invalidate(k, -1e9, 1e9)); e.waiting.clear(); render(); };
      e.img.onerror = () => { e.failed = true; };
      e.img.src = url;
      images.set(url, e);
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
  const FONT = (d) => `${d.b ? "bold " : ""}${d.s}px system-ui, -apple-system, Roboto, sans-serif`;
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
      const p = d.p; let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
      for (let i = 0; i < p.length; i += 4) { x0 = Math.min(x0, p[i]); y0 = Math.min(y0, p[i + 1]); x1 = Math.max(x1, p[i]); y1 = Math.max(y1, p[i + 1]); }
      const r = d.s / 2 + 1;
      it.b = { x0: x0 - r, y0: y0 - r, x1: x1 + r, y1: y1 + r };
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
    } else if (d.t === "cmt") {
      it.b = { x0: d.x, y0: d.y - 44, x1: d.x + 44, y1: d.y };
    } else if (d.t === "emo") {
      const h = (d.s || 64) / 2; it.b = { x0: d.x - h, y0: d.y - h, x1: d.x + h, y1: d.y + h };
    } else if (d.t === "timer" || d.t === "vote" || d.t === "votes") {
      it.meta = true; it.b = { x0: -1e7, y0: -1e7, x1: -1e7, y1: -1e7 };
    } else if (d.t === "sticky") {
      it.fit = fitSticky(d);
      it.b = { x0: d.x, y0: d.y, x1: d.x + d.w, y1: d.y + d.h + 6 }; // + shadow
    } else it.b = { x0: 0, y0: 0, x1: 0, y1: 0 };
  }

  /** Largest font (≤ d.s) at which the sticky's text fits its box, and the wrapped lines. */
  function fitSticky(d) {
    const pad = Math.min(d.w, d.h) * 0.09, w = d.w - pad * 2, h = d.h - pad * 2;
    let s = d.s || 28, lines = [];
    for (; s >= 8; s = Math.floor(s * 0.9)) {
      lines = wrapText({ v: d.v || "", w, s, b: false });
      const widest = Math.max(0, ...lines.map(l => (measureCtx.font = FONT({ s, b: false }), measureCtx.measureText(l).width)));
      if (lines.length * s * 1.25 <= h && widest <= w) break;
    }
    return { s, lines, pad };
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
    for (let i = 0; i < n; i++) { const x = p[i * 4], y = p[i * 4 + 1], r = rad(i); path.moveTo(x + r, y); path.arc(x, y, r, 0, Math.PI * 2); }
    for (let i = 0; i + 1 < n; i++) {
      const ax = p[i * 4], ay = p[i * 4 + 1], bx = p[i * 4 + 4], by = p[i * 4 + 5];
      const dx = bx - ax, dy = by - ay, len = Math.hypot(dx, dy);
      if (len < 0.01) continue;
      const nx = -dy / len, ny = dx / len, ra = rad(i), rb = rad(i + 1);
      const q = [ax + nx * ra, ay + ny * ra, bx + nx * rb, by + ny * rb, bx - nx * rb, by - ny * rb, ax - nx * ra, ay - ny * ra];
      let area = 0;
      for (let j = 0; j < 8; j += 2) { const k2 = (j + 2) % 8; area += q[j] * q[k2 + 1] - q[k2] * q[j + 1]; }
      if (area < 0) for (let j = 0; j < 4; j += 2) { const a0 = q[j], a1 = q[j + 1]; q[j] = q[6 - j]; q[j + 1] = q[7 - j]; q[6 - j] = a0; q[7 - j] = a1; }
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
        c.stroke(it.path); c.restore();
      } else { c.fillStyle = css(d.c, paintAlpha(d.k)); c.fill(it.path, "nonzero"); }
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
      c.font = FONT({ s: f.s, b: false }); c.textAlign = "center"; c.textBaseline = "alphabetic";
      const block = f.lines.length * f.s * 1.25, top = d.y + (d.h - block) / 2;
      f.lines.forEach((ln, i) => c.fillText(ln, d.x + d.w / 2, top + f.s * (0.95 + i * 1.25)));
      c.restore();
    } else if (d.t === "img") {
      const img = image(d.u, it.page);
      const b = it.b;
      if (img) c.drawImage(img, b.x0, b.y0, b.x1 - b.x0, b.y1 - b.y0);
      else { c.fillStyle = "rgba(127,127,127,0.12)"; c.fillRect(b.x0, b.y0, b.x1 - b.x0, b.y1 - b.y0); }
    }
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
      return Object.assign({}, d, { p, s: clamp(r1(d.s * s), 0.5, 400) });
    }
    if (d.t === "text") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), w: r1(d.w * s), s: clamp(r1(d.s * s), 6, 400) });
    if (d.t === "img") return Object.assign({}, d, { x0: X(d.x0), y0: Y(d.y0), x1: X(d.x1), y1: Y(d.y1) });
    if (d.t === "sticky") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), w: r1(Math.max(40, d.w * s)), h: r1(Math.max(40, d.h * s)), s: clamp(r1(d.s * s), 8, 400) });
    if (d.t === "frame") return Object.assign({}, d, { x: X(d.x), y: Y(d.y), w: r1(Math.max(60, d.w * s)), h: r1(Math.max(60, d.h * s)) });
    if (d.t === "conn") return Object.assign({}, d, { a: Object.assign({}, d.a, { x: X(d.a.x), y: Y(d.a.y) }), b: Object.assign({}, d.b, { x: X(d.b.x), y: Y(d.b.y) }) });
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
    for (const it of sorted(list)) drawItem(c, it, dark);
    c.restore();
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
    clampCam(); render(); placeSelbar();
  }
  /** "Fit" is the width of a normal page; an infinite canvas wider than that scrolls sideways. */
  let fitW = 1240, centered = false;
  function updateFit() {
    fitZoom = Math.max(0.05, (W - 2 * (W < 600 ? 6 : 14)) / fitW);
    if (W > 1100) fitZoom = Math.min(fitZoom, (Math.min(W, 1400) - 28) / fitW * 0.8);
    zoom = fitZoom * zoomFactor;
  }
  function relayout() {
    const anchor = (camY + H / 3) / zoom;
    const anchorX = (camX + W / 2) / zoom;
    docW = Math.max(1240, ...pages.map(p => p.w));
    fitW = Math.max(1240, ...pages.filter(p => !p.inf).map(p => p.w));
    let y = GAP;
    slots = pages.map(p => { const s = { page: p, left: (docW - p.w) / 2, top: y }; y += p.h + GAP; return s; });
    docH = y;
    updateFit();
    if (Number.isFinite(anchor)) camY = anchor * zoom - H / 3;
    if (Number.isFinite(anchorX) && centered) camX = anchorX * zoom - W / 2;
    if (!centered && pages.length && W) { camX = (docW * zoom - W) / 2; centered = true; }
    clampCam(); render(); updatePageLabel(); placeSelbar();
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
    // zoom out far enough to see a whole infinite canvas
    const minZ = Math.min(fitZoom * 0.4, (W - 40) / docW, (H - 140) / Math.max(1, ...pages.map(p => p.h)));
    const nz = clamp(zoom * f, Math.max(0.02, minZ), fitZoom * 8), k = nz / zoom;
    camX = (camX + fx) * k - fx; camY = (camY + fy) * k - fy;
    zoom = nz; zoomFactor = zoom / fitZoom;
  }
  function moved() {
    gesturing = true; clampCam(); render(); updatePageLabel(); placeSelbar();
    clearTimeout(settleTimer); settleTimer = setTimeout(() => { gesturing = false; render(); }, 160);
  }
  function updatePageLabel() {
    const s = currentSlot();
    $("page-label").textContent = s ? `${slots.indexOf(s) + 1} / ${slots.length}` : "–";
    $("zoom-label").textContent = Math.round(zoom / fitZoom * 100) + "%";
  }
  let anim = null;
  function scrollTo(targetY, targetX) {
    anim = { from: camY, to: clamp(targetY, 0, Math.max(0, docH * zoom - H * 0.6)), t0: performance.now(),
      fromX: camX, toX: targetX == null ? camX : targetX };
    render();
  }

  // ------------------------------------------------------------------ tiles

  const caches = new Map(); // pageKey -> {key, h, tiles: Map(i -> tile)}
  let frame = 0;
  function pageCache(page) {
    const k = `${page.tpl}|${page.paper}|${page.w}|${page.bg || ""}`;
    let pc = caches.get(page.key);
    if (!pc) caches.set(page.key, pc = { key: k, tiles: new Map(), h: page.h });
    if (pc.key !== k) { pc.key = k; pc.tiles.clear(); }
    if (pc.h !== page.h) { invalidate(page.key, Math.min(pc.h, page.h) - TILE, Math.max(pc.h, page.h)); pc.h = page.h; }
    return pc;
  }
  // Tiles are TILE units tall and TILE_W wide (key = row * 4096 + column), so a canvas that grows
  // sideways never needs a giant bitmap.
  const tileKey = (i, j) => i * 4096 + j, tileRow = k => Math.floor(k / 4096), tileCol = k => k % 4096;
  function invalidate(key, y0, y1) {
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

  let pending = false;
  function render() { if (!pending && code) { pending = true; requestAnimationFrame(draw); } }
  const deskColor = () => getComputedStyle(document.documentElement).getPropertyValue("--desk").trim() || "#e9eaed";
  let desk = "#e9eaed";

  function draw(now) {
    const tDraw = performance.now();
    try { drawFrame(now); } finally { if (window.__nt) (window.__drawMs || (window.__drawMs = [])).push(performance.now() - tDraw); }
  }
  function drawFrame(now) {
    pending = false; frame++;
    if (anim) {
      const k = Math.min(1, (now - anim.t0) / 380), e = 1 - Math.pow(1 - k, 3);
      camY = anim.from + (anim.to - anim.from) * e;
      camX = anim.fromX + (anim.toX - anim.fromX) * e; clampCam();
      if (k >= 1) anim = null; else render();
      updatePageLabel(); placeSelbar();
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.fillStyle = desk; ctx.fillRect(0, 0, W, H);
    const target = Math.min(zoom * dpr, MAX_SCALE);
    const t0 = performance.now();
    let budgetLeft = true;
    const vTop = camY / zoom, vBot = (camY + H) / zoom, vLeft = camX / zoom, vRight = (camX + W) / zoom;
    for (const s of slots) {
      const p = s.page;
      if (s.top + p.h < vTop || s.top > vBot) continue;
      const pc = pageCache(p);
      const sx = s.left * zoom - camX, sy = s.top * zoom - camY;
      ctx.fillStyle = "rgba(0,0,0,0.07)"; ctx.fillRect(sx - 1, sy, p.w * zoom + 2, p.h * zoom + 3);
      const first = Math.max(0, Math.floor((vTop - s.top) / TILE)), last = Math.min(Math.floor((p.h - 1) / TILE), Math.floor((vBot - s.top) / TILE));
      const c0 = Math.max(0, Math.floor((vLeft - s.left) / TILE_W)), c1 = Math.min(Math.floor((p.w - 1) / TILE_W), Math.floor((vRight - s.left) / TILE_W));
      for (let i = first; i <= last; i++) for (let j = c0; j <= c1; j++) {
        const key = tileKey(i, j);
        let t = pc.tiles.get(key);
        if (!t) pc.tiles.set(key, t = { valid: false, scale: 0 });
        const off = Math.abs(t.scale / target - 1) > 0.02;
        if (!t.canvas || ((!t.valid || (off && !gesturing)) && budgetLeft)) {
          renderTile(t, p, i, j, target);
          if (performance.now() - t0 > 10) budgetLeft = false;
        } else if (!t.valid || off) render();
        t.used = frame;
        const bh = Math.min(TILE, p.h - i * TILE), bw = Math.min(TILE_W, p.w - j * TILE_W);
        const y0 = Math.round((sy + i * TILE * zoom) * dpr) / dpr, y1 = Math.round((sy + (i * TILE + bh) * zoom) * dpr) / dpr;
        const x0 = Math.round((sx + j * TILE_W * zoom) * dpr) / dpr, x1 = Math.round((sx + (j * TILE_W + bw) * zoom) * dpr) / dpr;
        ctx.drawImage(t.canvas, x0, y0, x1 - x0, y1 - y0);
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
  function drawPolyline(key, k, color, size, pts) {
    if (pts.length < 2) return;
    withPage(key, () => {
      ctx.strokeStyle = css(color, paintAlpha(k));
      ctx.lineWidth = (k === K.FOUNTAIN || k === K.PENCIL) ? size * 0.8 : size;
      ctx.lineCap = "round"; ctx.lineJoin = "round";
      if (k === K.DASHED) ctx.setLineDash([size * 3, size * 2.5]);
      ctx.beginPath(); ctx.moveTo(pts[0], pts[1]);
      for (let i = 2; i < pts.length; i += 2) ctx.lineTo(pts[i], pts[i + 1]);
      if (pts.length === 2) ctx.lineTo(pts[0] + 0.1, pts[1]);
      ctx.stroke();
    });
  }

  function drawOverlay(now) {
    // my stroke / shape in progress
    if (local) {
      if (local.k === K.DASHED || local.k === K.HIGHLIGHTER) {
        const xy = []; for (let i = 0; i < local.p.length; i += 4) xy.push(local.p[i], local.p[i + 1]);
        drawPolyline(local.page, local.k, local.c, local.s, xy);
      } else withPage(local.page, () => { ctx.fillStyle = css(local.c, paintAlpha(local.k)); ctx.fill(inkPath({ k: local.k, s: local.s, p: local.p })); });
    }
    if (shapeDraft) for (const st of shapeDraft.strokes) drawPolyline(shapeDraft.key, shapeDraft.k, shapeDraft.c, shapeDraft.s, st);
    if (connDraft) withPage(connDraft.key, () => {
      if (connDraft.target) { const b = connDraft.target.b; ctx.strokeStyle = "#2f6bff"; ctx.lineWidth = 2 / zoom; ctx.setLineDash([5 / zoom, 4 / zoom]); ctx.strokeRect(b.x0 - 8, b.y0 - 8, b.x1 - b.x0 + 16, b.y1 - b.y0 + 16); ctx.setLineDash([]); }
      drawConnector(ctx, draftConnEnds(connDraft), hexToArgb(penColor), Math.max(2, Math.min(penSize, 8)), 1);
    });
    if (frameDraft) withPage(frameDraft.key, () => {
      const a = frameDraft.a, b = frameDraft.b;
      ctx.fillStyle = "rgba(255,255,255,0.6)"; ctx.fillRect(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.abs(b.x - a.x), Math.abs(b.y - a.y));
      ctx.strokeStyle = "#2f6bff"; ctx.lineWidth = 2 / zoom; ctx.strokeRect(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.abs(b.x - a.x), Math.abs(b.y - a.y));
    });
    drawVoteBadges();
    // floating reactions (everyone's), rising and fading out
    for (let i = floats.length - 1; i >= 0; i--) {
      const f = floats[i], k = (now - f.t0) / 1800, s = slotOf(f.pg);
      if (k >= 1 || !s) { floats.splice(i, 1); continue; }
      const p = toScreen(s, f.x, f.y);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0); ctx.globalAlpha = Math.min(1, (1 - k) * 2);
      ctx.font = EMOJI_FONT(46); ctx.textAlign = "center"; ctx.fillText(f.e, p.x + Math.sin(k * 9) * 12, p.y - k * 170);
      ctx.font = "bold 12px system-ui"; ctx.fillStyle = "#666"; if (f.n && f.u !== me.id) ctx.fillText(f.n.split(" ")[0], p.x, p.y - k * 170 + 28);
      ctx.globalAlpha = 1; ctx.textAlign = "start";
    }
    if (floats.length) render();
    // lasso path
    if (lasso && lasso.pts.length > 2) withPage(lasso.key, () => {
      ctx.beginPath(); ctx.moveTo(lasso.pts[0], lasso.pts[1]);
      for (let i = 2; i < lasso.pts.length; i += 2) ctx.lineTo(lasso.pts[i], lasso.pts[i + 1]);
      ctx.lineWidth = 1.6 / zoom; ctx.setLineDash([6 / zoom, 6 / zoom]); ctx.strokeStyle = "#2f6bff"; ctx.stroke();
      ctx.fillStyle = "rgba(47,107,255,0.06)"; ctx.fill();
    });
    // selection
    if (sel) {
      const page = pageByKey(sel.key);
      if (sel.dragging && page) withPage(sel.key, () => {
        const m = sel.m, dark = isDark(page.paper);
        ctx.translate(m.ox + m.dx, m.oy + m.dy); ctx.scale(m.s, m.s); ctx.translate(-m.ox, -m.oy);
        for (const it of sorted(sel.items.slice())) drawItem(ctx, it, dark);
      });
      if (sel.dragging && sel.m) drawMovingConns(sel.key, sel.ids, sel.m);
      const r = selScreenRect();
      if (r) {
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx.fillStyle = "rgba(47,107,255,0.07)"; ctx.fillRect(r.x, r.y, r.w, r.h);
        ctx.setLineDash([8, 5]); ctx.strokeStyle = "#2f6bff"; ctx.lineWidth = 1.5; ctx.strokeRect(r.x, r.y, r.w, r.h); ctx.setLineDash([]);
        ctx.beginPath(); ctx.arc(r.x + r.w, r.y + r.h, 9, 0, 7); ctx.fillStyle = "#2f6bff"; ctx.fill();
        ctx.beginPath(); ctx.arc(r.x + r.w, r.y + r.h, 5, 0, 7); ctx.fillStyle = "#fff"; ctx.fill();
      }
    }
    // eraser ring
    if (tool === "eraser" && pointer.x != null && !panning) {
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.beginPath(); ctx.arc(pointer.x, pointer.y, ERASER_PX, 0, 7);
      ctx.fillStyle = "rgba(0,0,0,0.08)"; ctx.fill(); ctx.strokeStyle = "rgba(0,0,0,0.5)"; ctx.lineWidth = 1.2; ctx.stroke();
    }
    // search highlight
    if (flash && now - flash.t < 1600) {
      withPage(flash.key, () => { const b = flash.b; ctx.fillStyle = `rgba(255,214,0,${0.35 * (1 - (now - flash.t) / 1600)})`; ctx.fillRect(b.x0 - 8, b.y0 - 8, b.x1 - b.x0 + 16, b.y1 - b.y0 + 16); });
      render();
    }
    // collaborators
    let animating = false;
    for (const peer of peers.values()) {
      if (peer.mv) {
        const page = pageByKey(peer.mv.pg), m = peer.mv.m, sh = peer.mv.shown;
        // ease toward the latest transform so 25 updates/s look like 60 fps
        for (const k of ["s", "ox", "oy", "dx", "dy"]) { sh[k] += (m[k] - sh[k]) * 0.4; if (Math.abs(m[k] - sh[k]) > 0.05) animating = true; }
        if (page) withPage(peer.mv.pg, () => {
          ctx.translate(sh.ox + sh.dx, sh.oy + sh.dy); ctx.scale(sh.s, sh.s); ctx.translate(-sh.ox, -sh.oy);
          const list = [...peer.mv.ids].map(id => pageItems(peer.mv.pg).get(id)).filter(Boolean);
          for (const it of sorted(list)) drawItem(ctx, it, isDark(page.paper));
          if (list.length) {
            let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
            for (const it of list) { x0 = Math.min(x0, it.b.x0); y0 = Math.min(y0, it.b.y0); x1 = Math.max(x1, it.b.x1); y1 = Math.max(y1, it.b.y1); }
            ctx.setLineDash([6 / zoom / sh.s, 4 / zoom / sh.s]); ctx.lineWidth = 1.5 / zoom / sh.s; ctx.strokeStyle = css(peer.c);
            ctx.strokeRect(x0 - 6, y0 - 6, x1 - x0 + 12, y1 - y0 + 12);
          }
        });
      }
      if (peer.sh) for (const st of peer.sh.st || []) drawPolyline(peer.sh.pg, peer.sh.kd, peer.sh.c, peer.sh.sz, st);
      if (peer.mv) drawMovingConns(peer.mv.pg, peer.mv.ids, peer.mv.shown);
      if (peer.cn) withPage(peer.cn.pg, () => drawConnector(ctx, { ax: peer.cn.ax, ay: peer.cn.ay, bx: peer.cn.bx, by: peer.cn.by }, peer.cn.c, peer.cn.s, 1));
      if (peer.fr) withPage(peer.fr.pg, () => { ctx.strokeStyle = css(peer.c); ctx.lineWidth = 2 / zoom; ctx.setLineDash([6 / zoom, 4 / zoom]); ctx.strokeRect(peer.fr.x, peer.fr.y, peer.fr.w, peer.fr.h); });
      if (peer.tx) {
        const t = peer.tx, page = pageByKey(t.pg);
        if (page && t.st) withPage(t.pg, () => { // a sticky being typed on
          const ghost = { id: "", page: t.pg, data: { t: "sticky", x: t.x, y: t.y, w: t.w, h: t.h, c: t.c, s: t.ss || 28, v: t.v || "" } };
          measure(ghost); drawItem(ctx, ghost, false);
          ctx.setLineDash([6 / zoom, 4 / zoom]); ctx.lineWidth = 2 / zoom; ctx.strokeStyle = css(peer.c); ctx.strokeRect(t.x - 3, t.y - 3, t.w + 6, t.h + 6);
        });
        else if (page) withPage(t.pg, () => {
          const d = { t: "text", x: t.x, y: t.y, w: t.w, s: t.s, c: t.c, b: t.b, v: t.v || "" };
          const lines = wrapText(d), h = Math.max(1, lines.length) * d.s * 1.35;
          ctx.fillStyle = "rgba(255,255,255,0.75)"; ctx.fillRect(d.x - 4, d.y - 2, d.w + 8, h + 4);
          ctx.setLineDash([6 / zoom, 4 / zoom]); ctx.lineWidth = 1.5 / zoom; ctx.strokeStyle = css(peer.c); ctx.strokeRect(d.x - 4, d.y - 2, d.w + 8, h + 4);
          ctx.fillStyle = css(d.c); ctx.font = FONT(d); ctx.textBaseline = "alphabetic";
          lines.forEach((ln, i) => ctx.fillText(ln, d.x, d.y + d.s * (1.0 + i * 1.35)));
          if (Math.floor(now / 500) % 2) { // blinking caret after the last character
            const last = lines[lines.length - 1] || "", cx = d.x + ctx.measureText(last).width + 2, cy = d.y + d.s * (0.15 + (lines.length - 1) * 1.35);
            ctx.fillStyle = css(peer.c); ctx.fillRect(cx, cy, 2 / zoom, d.s * 1.05);
          }
        });
        animating = true;
      }
      for (const st of peer.strokes.values()) {
        const total = st.pts.length / 2;
        st.shown = st.ended ? total : Math.min(total, st.shown + Math.max(1, (total - st.shown) * 0.35));
        if (st.shown < total) animating = true;
        drawPolyline(st.pg, st.k, st.c, st.sz, st.pts.slice(0, Math.max(1, Math.floor(st.shown)) * 2));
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
    const label = name.split(" ")[0], tw = ctx.measureText(label).width;
    ctx.beginPath(); ctx.roundRect(x + 12, y + 14, tw + 14, 20, 10); ctx.fill();
    ctx.fillStyle = "#fff"; ctx.fillText(label, x + 19, y + 28);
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
    render();
  }
  /** Infinite canvas: keep GROW_MARGIN of empty paper below and to the right of everything. */
  function maybeGrow(key, put) {
    const page = pageByKey(key);
    if (!page || !page.inf || !put.length) return;
    const bottom = Math.max(...put.map(it => it.b.y1)), right = Math.max(...put.map(it => it.b.x1));
    let grew = false;
    if (bottom + GROW_MARGIN > page.h) { page.h = Math.ceil((bottom + GROW_MARGIN) / GROW_STEP) * GROW_STEP; grew = true; }
    if (right + GROW_MARGIN > page.w) { page.w = Math.ceil((right + GROW_MARGIN) / GROW_STEP) * GROW_STEP; grew = true; }
    if (!grew) return;
    relayout(); pushPages([page]);
  }
  function applyRows(rows) {
    const byPage = new Map();
    for (const r of rows) { if (!byPage.has(r.page)) byPage.set(r.page, []); byPage.get(r.page).push(r); }
    for (const [key, list] of byPage) {
      if (!pageByKey(key)) { if (!waiting.has(key)) waiting.set(key, []); waiting.get(key).push(...list); continue; }
      const m = pageItems(key), rem = [], put = [];
      for (const r of list) {
        const id = String(r.id);
        if (outbox.has(id)) { recheck = true; continue; } // ours is newer here; confirm with the server after saving
        if (r.del) { rem.push(id); continue; }
        if (pushed.has(id) && m.has(id) && JSON.stringify(m.get(id).data) === JSON.stringify(r.data)) continue; // our own echo
        if (!r.data) continue;
        put.push(makeItem(id, key, r.data));
        for (const p of peers.values()) {
          p.strokes.delete(id);
          if (p.mv && p.mv.ids.has(id)) { const k = p.mv.pg; p.mv = null; invalidate(k, -1e9, 1e9); }
        }
      }
      applyChange(key, rem, put);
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
  function undo() { const a = undoStack.pop(); if (!a) return; redoStack.push(a); commit(a.key, a.added, a.removed, false); }
  function redo() { const a = redoStack.pop(); if (!a) return; undoStack.push(a); commit(a.key, a.removed, a.added, false); }
  function updateUndo() { $("undo").disabled = !undoStack.length; $("redo").disabled = !redoStack.length; }

  let flushTimer = 0, flushing = false, hintAfter = false, recheck = false;
  const saveOutbox = () => { if (code) store.set("nt.outbox." + code, [...outbox]); };
  function scheduleFlush(hint, delay = 250) {
    if (hint) hintAfter = true;
    saveOutbox(); clearTimeout(flushTimer); flushTimer = setTimeout(flush, delay);
  }
  async function flush() {
    if (flushing) { scheduleFlush(false, 300); return; }
    if (!outbox.size) return;
    flushing = true;
    const snap = new Map(outbox);
    try {
      let put = [], del = [];
      const send = async () => { if (!put.length && !del.length) return; await rpc("nt_apply", { p_code: code, p_put: put, p_del: del }); put = []; del = []; };
      for (const [id, v] of snap) {
        const it = !v.del && pageItems(v.page).get(id);
        if (it) { put.push({ id, page: v.page, data: it.data }); pushed.add(id); } else del.push(id);
        if (put.length + del.length >= 150) await send();
      }
      await send();
      for (const [id, v] of snap) if (outbox.get(id) === v) outbox.delete(id);
      saveOutbox();
      if (hintAfter) { hintAfter = false; channel && channel.send("sync", { u: me.id }); }
      // Someone changed the same item while ours was unsaved: take whatever the server kept (last write wins).
      if (recheck && !outbox.size) { recheck = false; setTimeout(sync, 300); }
    } catch (e) {
      console.warn("flush failed", e);
      flushing = false; scheduleFlush(false, 2500); return;
    }
    flushing = false;
  }
  const pageRow = p => ({ key: p.key, pos: p.pos, w: p.w, h: p.h, tpl: p.tpl, paper: p.paper, inf: p.inf, bg: p.bg || null });
  async function pushPages(list, del) {
    try {
      await rpc("nt_pages", { p_code: code, p_put: list.map(pageRow), p_del: del || [] });
      channel && channel.send("sync", { u: me.id });
    } catch (e) { console.warn(e); toast("Couldn't save the page change — check your connection"); }
  }
  function newPageLike(last, extra) {
    return Object.assign({
      key: randomKey(10), pos: last ? last.pos + 1 : 0, w: last ? last.w : 1240, h: last && !last.inf ? last.h : 1754,
      tpl: last && !last.bg ? last.tpl : "LINED", paper: last ? last.paper : PAPERS[0], inf: last ? last.inf && !last.bg : false, bg: null,
    }, extra || {});
  }
  async function addPage() {
    const p = newPageLike(pages[pages.length - 1]);
    pages.push(p); relayout();
    await pushPages([p]);
    const s = slotOf(p.key); if (s) scrollTo(s.top * zoom - 12);
  }
  async function deletePage() {
    const s = currentSlot(); if (!s) return;
    if (pages.length === 1) { toast("A notebook needs at least one page"); return; }
    const ok = await confirm2(`Delete page ${slots.indexOf(s) + 1}?`, "It's removed for everyone. This can't be undone.");
    if (!ok) return;
    const key = s.page.key;
    pages = pages.filter(p => p.key !== key); items.delete(key); caches.delete(key);
    if (sel && sel.key === key) clearSelection();
    relayout();
    await pushPages([], [key]);
  }
  function confirm2(t, msg) {
    return new Promise(res => modal(`<h3>${esc(t)}</h3><p>${esc(msg)}</p><div class="row end"><button class="link" data-a="no">Cancel</button><button class="primary" data-a="ok">Delete</button></div>`,
      (a, close) => { if (a) { close(); res(a === "ok"); } }));
  }

  // ------------------------------------------------------------------ sync

  let syncing = false, syncAgain = false;
  async function sync() {
    if (syncing) { syncAgain = true; return; }
    syncing = true;
    try {
      const p_since = since ? new Date(new Date(since.replace(/(\.\d{3})\d+/, "$1")).getTime() - 10000).toISOString() : null;
      const st = await rpc("nt_state", { p_code: code, p_since });
      if (!st) { toast("This shared notebook no longer exists", 0); return; }
      if (st.title && st.title !== title) setTitle(st.title);
      applyPageRows(st.pages || []);
      applyRows(st.items || []);
      since = st.now;
      if (outbox.size) flush();
    } catch (e) {
      console.warn("sync failed", e); setTimeout(sync, 5000);
    } finally {
      syncing = false;
      if (syncAgain) { syncAgain = false; sync(); }
    }
  }
  function setTitle(t) {
    title = t; $("title").textContent = t; document.title = t + " · NoteTaker Live";
    if (!auth.user) {
      const rec = store.get("nt.recent", []).filter(r => r.code !== code);
      rec.unshift({ code, title: t, opened: new Date().toISOString() });
      store.set("nt.recent", rec.slice(0, 50));
    }
  }

  // ------------------------------------------------------------------ realtime: peers & live

  const peers = new Map();
  let following = null;

  function onBroadcast(event, p) {
    if (!p || p.u === me.id) return;
    if (event === "ops") {
      applyRows((p.put || []).map(o => ({ id: o.id, page: p.pg, data: o.data })).concat((p.del || []).map(id => ({ id, page: p.pg, del: true }))));
    } else if (event === "sync") sync();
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
    render();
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
    scrollTo((s.top + peer.vp.y) * zoom - H / 2, peer.vp.x != null ? (s.left + peer.vp.x) * zoom - W / 2 : null);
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

  let out = null, cur = null, curDirty = false, lastVp = "", lastSent = 0;
  function tick() {
    const now = Date.now();
    let changed = false;
    for (const [u, p] of peers) {
      if (now - p.seen > 10000) { peers.delete(u); changed = true; if (following === u) following = null; continue; }
      for (const [id, st] of p.strokes) if (st.ended && now - st.ended > 3000) { p.strokes.delete(id); render(); }
      if ((p.mv || p.sh || p.tx || p.cn || p.fr) && now - (p.actAt || 0) > 4000) { onActivity(p, null); render(); }
    }
    if (changed) { renderPeople(); render(); }
    if (!channel || !channel.joined) return;
    const s = currentSlot();
    const vp = s ? { pg: s.page.key, y: Math.round((camY + H / 2) / zoom - s.top), x: Math.round((camX + W / 2) / zoom - s.left) } : null;
    const vpStr = JSON.stringify(vp);
    const strokeNews = out && (out.p.length > out.sent || out.ended);
    const act = myActivity(), actStr = JSON.stringify(act);
    const actNews = actStr !== lastAct || (act && now - lastActAt > 1000);
    if (!strokeNews && !curDirty && !actNews && vpStr === lastVp && now - lastSent < 3000) return;
    const msg = { u: me.id, n: me.name, c: me.color };
    if (me.avatar) msg.a = me.avatar;
    if (vp) msg.vp = vp;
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
    if (shapeDraft && shapeDraft.strokes.length) return { k: "sh", pg: shapeDraft.key, kd: shapeDraft.k, c: shapeDraft.c, sz: shapeDraft.s, st: shapeDraft.strokes.map(a => a.map(r1)) };
    if (editing) return { k: "tx", pg: editing.key, x: r1(editing.x), y: r1(editing.y), w: r1(editing.w), s: editing.size, c: editing.color, b: editing.bold, v: ta.value.slice(0, 2000), id: editing.existing ? editing.existing.id : null,
      ...(editing.sticky ? { st: 1, h: r1(editing.h), ss: editing.existing.data.s } : {}) };
    return null;
  }

  // ================================================================== TOOLS & INPUT

  let tool = "pen", penKind = store.get("nt.penKind", K.FOUNTAIN), shapeKind = store.get("nt.shape", "rect");
  let penColor = store.get("nt.penColor", PEN_COLORS[0]), hlColor = store.get("nt.hlColor", HL_COLORS[0]);
  let stickyColor = store.get("nt.stickyColor", STICKY_COLORS[0]), stickySize = store.get("nt.stickySize", 220);
  let penSize = store.get("nt.penSize", 4), hlSize = store.get("nt.hlSize", 28), textSize = store.get("nt.textSize", 26);
  let customColors = store.get("nt.customColors", []);
  const ERASER_PX = 14;
  let local = null, shapeDraft = null, lasso = null, sel = null, flash = null;
  let panning = null, spaceDown = false, sawPen = false;
  const pointer = { x: null, y: null };
  const touches = new Map();
  let pinch = null, erasing = null;

  function setTool(t) {
    if (t !== "lasso" && sel) clearSelection();
    tool = t;
    document.querySelectorAll("[data-tool]").forEach(b => b.classList.toggle("active", b.dataset.tool === t));
    // the settings bar shows only what this tool uses
    const props = { pen: "pk", highlighter: "", shape: "sk", text: "", sticky: "", connector: "" }[t];
    $("props").classList.toggle("hidden", props === undefined);
    $("pen-kinds").classList.toggle("hidden", props !== "pk");
    $("shape-kinds").classList.toggle("hidden", props !== "sk");
    document.querySelector("#props .k-sep").classList.toggle("hidden", !props);
    canvas.style.cursor = { hand: "grab", text: "text", eraser: "none", lasso: "default", sticky: "copy", comment: "copy", emoji: "copy" }[t] || "crosshair";
    $("more").classList.add("hidden");
    buildPalette(); render();
  }
  function buildPalette() {
    if (tool === "sticky") {
      const box = $("colors"); box.innerHTML = "";
      for (const c of STICKY_COLORS) {
        const b = document.createElement("button"); b.className = "swatch sq" + (c === stickyColor ? " active" : "");
        b.style.background = css(c); b.title = "Sticky colour";
        b.onclick = () => { stickyColor = c; store.set("nt.stickyColor", c); buildPalette(); };
        box.appendChild(b);
      }
      const sb = $("sizes"); sb.innerHTML = "";
      STICKY_SIZES.forEach((v, i) => {
        const b = document.createElement("button"); b.className = "size" + (v === stickySize ? " active" : "");
        b.innerHTML = `<b>${"SML"[i]}</b>`; b.title = ["Small", "Medium", "Large"][i] + " sticky";
        b.onclick = () => { stickySize = v; store.set("nt.stickySize", v); buildPalette(); };
        sb.appendChild(b);
      });
      return;
    }
    const hl = tool === "highlighter";
    const colors = (hl ? HL_COLORS : PEN_COLORS).concat(hl ? [] : customColors), active = hl ? hlColor : penColor;
    const box = $("colors"); box.innerHTML = "";
    const pick = c => { if (hl) { hlColor = c; store.set("nt.hlColor", c); } else { penColor = c; store.set("nt.penColor", c); if (!["text", "shape", "pen"].includes(tool)) setTool("pen"); } buildPalette(); };
    for (const c of colors) {
      const b = document.createElement("button"); b.className = "swatch" + (c.toLowerCase() === active.toLowerCase() ? " active" : "");
      b.style.background = c; b.title = c; b.onclick = () => pick(c); box.appendChild(b);
    }
    if (!hl) {
      const b = document.createElement("label"); b.className = "swatch custom"; b.title = "Custom colour";
      const inp = document.createElement("input"); inp.type = "color"; inp.value = penColor;
      inp.onchange = () => { const c = inp.value.toUpperCase(); if (!PEN_COLORS.includes(c)) { customColors = [c, ...customColors.filter(x => x !== c)].slice(0, 4); store.set("nt.customColors", customColors); } pick(c); };
      b.appendChild(inp); box.appendChild(b);
    }
    const sb = $("sizes"); sb.innerHTML = "";
    if (tool === "text") {
      TEXT_SIZES.forEach(v => {
        const b = document.createElement("button"); b.className = "size" + (v === textSize ? " active" : "");
        b.innerHTML = `<b style="font-size:${9 + TEXT_SIZES.indexOf(v) * 3}px">A</b>`; b.title = `Text size ${v}`;
        b.onclick = () => { textSize = v; store.set("nt.textSize", v); buildPalette(); };
        sb.appendChild(b);
      });
      return;
    }
    const sizes = hl ? HL_SIZES : PEN_SIZES, sz = hl ? hlSize : penSize;
    sizes.forEach((v, i) => {
      const b = document.createElement("button"); b.className = "size" + (v === sz ? " active" : "");
      const d = Math.round(4 + (i / (sizes.length - 1)) * 12);
      b.innerHTML = `<i style="width:${d}px;height:${d}px"></i>`; b.title = `Size ${v}`;
      b.onclick = () => { if (hl) { hlSize = v; store.set("nt.hlSize", v); } else { penSize = v; store.set("nt.penSize", v); } buildPalette(); };
      sb.appendChild(b);
    });
  }

  // ---------------------------------------------------------------- ink

  function startStroke(e) {
    const s = slotAt(e.offsetX, e.offsetY); if (!s) return false;
    const hl = tool === "highlighter", k = hl ? K.HIGHLIGHTER : penKind;
    local = { page: s.page.key, slot: s, id: newId(), k, c: hexToArgb(hl ? hlColor : penColor), s: hl ? hlSize : penSize, p: [], t0: e.timeStamp };
    out = { id: local.id, pg: local.page, k, c: local.c, sz: local.s, p: [], sent: 0, ended: false };
    addPoint(e);
    return true;
  }
  function addPoint(e) {
    const pt = toPage(local.slot, e.offsetX, e.offsetY), n = local.p.length;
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
    for (let i = 7; i < st.p.length; i += 4) st.p[i] = Math.max(st.p[i], st.p[i - 4]);
    commit(st.page, [], [makeItem(st.id, st.page, { t: "ink", k: st.k, c: st.c, s: st.s, p: st.p })]);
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
    if (square && kind !== "line" && kind !== "arrow") { const d = Math.max(Math.abs(x1 - a.x), Math.abs(y1 - a.y)); x1 = a.x + Math.sign(x1 - a.x || 1) * d; y1 = a.y + Math.sign(y1 - a.y || 1) * d; }
    if (square && (kind === "line" || kind === "arrow")) { // snap to 45°
      const ang = Math.round(Math.atan2(y1 - a.y, x1 - a.x) / (Math.PI / 4)) * Math.PI / 4, len = Math.hypot(x1 - a.x, y1 - a.y);
      x1 = a.x + Math.cos(ang) * len; y1 = a.y + Math.sin(ang) * len;
    }
    const x0 = a.x, y0 = a.y;
    switch (kind) {
      case "line": return [[[x0, y0], [x1, y1]]];
      case "arrow": {
        const ang = Math.atan2(y1 - y0, x1 - x0), L = clamp(Math.hypot(x1 - x0, y1 - y0) * 0.25, 14, 60);
        return [[[x0, y0], [x1, y1]], [[x1 - L * Math.cos(ang - 0.45), y1 - L * Math.sin(ang - 0.45)], [x1, y1], [x1 - L * Math.cos(ang + 0.45), y1 - L * Math.sin(ang + 0.45)]]];
      }
      case "rect": return [[[x0, y0], [x1, y0], [x1, y1], [x0, y1], [x0, y0]]];
      case "triangle": return [[[(x0 + x1) / 2, y0], [x1, y1], [x0, y1], [(x0 + x1) / 2, y0]]];
      case "ellipse": {
        const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2, rx = Math.abs(x1 - x0) / 2, ry = Math.abs(y1 - y0) / 2, pts = [];
        for (let i = 0; i <= 72; i++) { const t = i / 72 * Math.PI * 2; pts.push([cx + rx * Math.cos(t), cy + ry * Math.sin(t)]); }
        return [pts];
      }
    }
    return [];
  }
  function updateShape(e) {
    const s = shapeDraft.slot, b = toPage(s, e.offsetX, e.offsetY);
    shapeDraft.polys = shapePolys(shapeKind, shapeDraft.a, b, e.shiftKey);
    shapeDraft.strokes = shapeDraft.polys.map(poly => poly.flat());
    cur = { pg: shapeDraft.key, x: r1(b.x), y: r1(b.y) }; curDirty = true;
    render();
  }
  function endShape() {
    const d = shapeDraft; shapeDraft = null;
    if (!d || !d.polys) { render(); return; }
    const big = d.polys.flat().reduce((m, p) => Math.max(m, Math.hypot(p[0] - d.a.x, p[1] - d.a.y)), 0);
    if (big < 4) { render(); return; }
    commit(d.key, [], d.polys.map(poly => makeItem(newId(), d.key, { t: "ink", k: d.k, c: d.c, s: d.s, p: densify(poly) })));
  }

  // ---------------------------------------------------------------- eraser

  function eraseAt(x, y) {
    const s = slotAt(x, y); if (!s) return;
    const pt = toPage(s, x, y), r = ERASER_PX / zoom;
    if (!erasing || erasing.key !== s.page.key) { finishErase(); erasing = { key: s.page.key, removed: [] }; }
    const hits = [];
    for (const it of pageItems(s.page.key).values()) {
      const b = it.b;
      if (pt.x < b.x0 - r || pt.x > b.x1 + r || pt.y < b.y0 - r || pt.y > b.y1 + r) continue;
      if (it.meta) continue;
      if (it.data.t === "conn") {
        const e = it.ends || connEnds(it), dx = e.bx - e.ax, dy = e.by - e.ay, L2 = dx * dx + dy * dy || 1;
        const t = clamp(((pt.x - e.ax) * dx + (pt.y - e.ay) * dy) / L2, 0, 1);
        if (Math.hypot(pt.x - (e.ax + t * dx), pt.y - (e.ay + t * dy)) <= r + (it.data.s || 3)) hits.push(it);
        continue;
      }
      if (it.data.t !== "ink") { if (it.data.t === "text" || it.data.t === "sticky" || it.data.t === "emo") hits.push(it); continue; } // images, frames, comments: delete with the lasso
      const p = it.data.p, rr = r + it.data.s / 2;
      for (let i = 0; i < p.length; i += 4) if (Math.hypot(p[i] - pt.x, p[i + 1] - pt.y) <= rr) { hits.push(it); break; }
    }
    if (!hits.length) return;
    erasing.removed.push(...hits);
    commit(s.page.key, hits, [], false);
  }
  function finishErase() {
    if (erasing && erasing.removed.length) { undoStack.push({ key: erasing.key, removed: erasing.removed, added: [] }); redoStack.length = 0; updateUndo(); }
    erasing = null;
  }

  // ---------------------------------------------------------------- lasso & selection

  function pointInPoly(x, y, pts) {
    let inside = false;
    for (let i = 0, j = pts.length - 2; i < pts.length; j = i, i += 2) {
      const xi = pts[i], yi = pts[i + 1], xj = pts[j], yj = pts[j + 1];
      if ((yi > y) !== (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside;
    }
    return inside;
  }
  function finishLasso() {
    const l = lasso; lasso = null;
    if (!l) { render(); return; }
    if (l.pts.length < 6 || Math.hypot(l.pts[l.pts.length - 2] - l.pts[0], l.pts[l.pts.length - 1] - l.pts[1]) < 6 && l.pts.length < 16) {
      // a click with the lasso selects the thing under it
      const hit = pickAt(l.slot, { x: l.pts[0], y: l.pts[1] });
      if (hit) setSelection(l.key, [hit]); else render();
      return;
    }
    const hits = [];
    for (const it of pageItems(l.key).values()) {
      if (it.meta) continue;
      const b = it.b;
      if (pointInPoly((b.x0 + b.x1) / 2, (b.y0 + b.y1) / 2, l.pts)) { hits.push(it); continue; }
      if (it.data.t === "ink") {
        const p = it.data.p; let n = 0, tot = 0;
        for (let i = 0; i < p.length; i += 8) { tot++; if (pointInPoly(p[i], p[i + 1], l.pts)) n++; }
        if (tot && n / tot >= 0.5) hits.push(it);
      }
    }
    if (hits.length) setSelection(l.key, hits); else render();
  }
  function setSelection(key, list) {
    let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
    for (const it of list) { x0 = Math.min(x0, it.b.x0); y0 = Math.min(y0, it.b.y0); x1 = Math.max(x1, it.b.x1); y1 = Math.max(y1, it.b.y1); }
    sel = { key, items: list, ids: new Set(list.map(i => i.id)), box: { x0, y0, x1, y1 }, dragging: false, m: null };
    buildSelColors(); placeSelbar(); render();
  }
  function clearSelection() { sel = null; $("selbar").classList.add("hidden"); render(); }
  function selScreenRect() {
    if (!sel) return null;
    const s = slotOf(sel.key); if (!s) return null;
    const m = sel.m || { s: 1, ox: 0, oy: 0, dx: 0, dy: 0 }, b = sel.box;
    const X = x => m.ox + (x - m.ox) * m.s + m.dx, Y = y => m.oy + (y - m.oy) * m.s + m.dy;
    const a = toScreen(s, X(b.x0) - 6, Y(b.y0) - 6), c = toScreen(s, X(b.x1) + 6, Y(b.y1) + 6);
    return { x: a.x, y: a.y, w: c.x - a.x, h: c.y - a.y };
  }
  function placeSelbar() {
    const bar = $("selbar");
    const r = selScreenRect();
    if (!r || (sel && sel.dragging)) { bar.classList.add("hidden"); return; }
    bar.classList.remove("hidden");
    const bw = bar.offsetWidth, bh = bar.offsetHeight;
    let y = r.y - bh - 10; if (y < 60) y = r.y + r.h + 10;
    bar.style.left = clamp(r.x + r.w / 2 - bw / 2, 8, W - bw - 8) + "px";
    bar.style.top = clamp(y, 60, H - bh - 70) + "px";
  }
  function buildSelColors() {
    const hasSticky = sel && sel.items.some(it => it.data.t === "sticky");
    document.querySelectorAll("#selbar .sticky-only").forEach(e => e.classList.toggle("hidden", !hasSticky));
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
  /** Topmost item under page point pt (frames only by their title or when nothing else is there). */
  function pickAt(s, pt) {
    let best = null, frame = null;
    for (const it of pageItems(s.page.key).values()) {
      if (it.meta) continue;
      const b = it.b, m = 8 / zoom;
      if (pt.x < b.x0 - m || pt.x > b.x1 + m || pt.y < b.y0 - m || pt.y > b.y1 + m) continue;
      if (it.data.t === "frame") { if (pt.y < it.data.y || !frame) frame = it; if (pt.y >= it.data.y) continue; return it; }
      if (it.data.t === "ink") {
        const p = it.data.p, rr = it.data.s / 2 + 10 / zoom; let near = false;
        for (let i = 0; i < p.length && !near; i += 4) near = Math.hypot(p[i] - pt.x, p[i + 1] - pt.y) <= rr;
        if (!near) continue;
      }
      if (it.data.t === "conn") {
        const e = it.ends, dx = e.bx - e.ax, dy = e.by - e.ay, L2 = dx * dx + dy * dy || 1, t = clamp(((pt.x - e.ax) * dx + (pt.y - e.ay) * dy) / L2, 0, 1);
        if (Math.hypot(pt.x - (e.ax + t * dx), pt.y - (e.ay + t * dy)) > 12 / zoom + (it.data.s || 3)) continue;
      }
      if (!best || zOrder(it) > zOrder(best) || (zOrder(it) === zOrder(best) && it.n > best.n)) best = it;
    }
    return best || frame;
  }
  function beginSelDrag(mode, pt) {
    // Moving a frame takes everything inside it along.
    if (mode === "move" && sel.items.some(it => it.data.t === "frame")) {
      for (const f of sel.items.filter(it => it.data.t === "frame")) {
        const d = f.data;
        for (const it of pageItems(sel.key).values()) {
          if (it.meta || sel.ids.has(it.id) || it.data.t === "conn") continue;
          if (it.b.x0 >= d.x - 2 && it.b.x1 <= d.x + d.w + 2 && it.b.y0 >= d.y - 2 && it.b.y1 <= d.y + d.h + 8) { sel.items.push(it); sel.ids.add(it.id); }
        }
      }
    }
    sel.dragging = true; sel.mode = mode; sel.start = pt; sel.dragKey = randomKey(6);
    sel.m = { s: 1, ox: sel.box.x0, oy: sel.box.y0, dx: 0, dy: 0 };
    invalidate(sel.key, sel.box.y0, sel.box.y1);
    $("selbar").classList.add("hidden"); render();
  }
  function moveSelDrag(pt) {
    const m = sel.m;
    if (sel.mode === "move") { m.dx = pt.x - sel.start.x; m.dy = pt.y - sel.start.y; }
    else {
      const w0 = Math.max(1, sel.box.x1 - sel.box.x0), h0 = Math.max(1, sel.box.y1 - sel.box.y0);
      m.s = clamp(Math.max((pt.x - sel.box.x0) / w0, (pt.y - sel.box.y0) / h0), 0.1, 20);
    }
    render();
  }
  function endSelDrag() {
    const m = sel.m; sel.dragging = false;
    invalidate(sel.key, sel.box.y0, sel.box.y1);
    if (Math.abs(m.dx) < 0.5 && Math.abs(m.dy) < 0.5 && Math.abs(m.s - 1) < 0.005) { sel.m = null; placeSelbar(); render(); return; }
    const moved = sel.items.map(it => makeItem(it.id, it.page, transformData(it.data, m.s, m.ox, m.oy, m.dx, m.dy)));
    const old = sel.items;
    sel.m = null;
    commit(sel.key, old, moved);
    setSelection(sel.key, moved);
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
    const c = p && slotAt(p.x, p.y) === s ? toPage(s, p.x, p.y) : toPage(s, W / 2, H / 2);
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
    if (tool !== "lasso") setTool("lasso");
    setSelection(s.page.key, list);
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
    measureCtx.font = FONT({ s: size, b: false });
    const longest = Math.max(...text.split("\n").map(l => measureCtx.measureText(l).width));
    const w = clamp(longest + 8, 160, page.w - 80);
    const x = clamp(t.x - w / 2, 40, Math.max(40, page.w - w - 40));
    const it = makeItem(newId(), page.key, { t: "text", x: r1(x), y: r1(clamp(t.y - size, 0, page.h - size)), w: r1(w), s: size, c: hexToArgb(penColor), b: false, v: text.slice(0, 20000) });
    commit(page.key, [], [it]);
    if (tool !== "lasso") setTool("lasso");
    setSelection(page.key, [it]);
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
    pressTimer = setTimeout(() => { if (pressAt && touches.size <= 1) { panning = null; lasso = null; if (sel && sel.dragging) { sel.m = { s: 1, ox: 0, oy: 0, dx: 0, dy: 0 }; endSelDrag(); } openContext(pressAt.x, pressAt.y); render(); } }, 550);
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

  // ---------------------------------------------------------------- text boxes

  let editing = null;
  const ta = $("text-input");
  /** Edits a sticky note's text in place (textarea styled like the note). */
  function openSticky(it) {
    const s = slotOf(it.page); if (!s) return;
    const d = it.data, f = it.fit || fitSticky(d);
    editing = { key: it.page, existing: it, sticky: true, x: d.x, y: d.y, w: d.w, h: d.h, size: f.s, color: d.c, bold: false };
    const sp = toScreen(s, d.x, d.y);
    ta.classList.add("sticky");
    ta.style.setProperty("--sticky-bg", css(d.c));
    Object.assign(ta.style, { left: sp.x + "px", top: sp.y + "px", width: d.w * zoom + "px", height: d.h * zoom + "px",
      fontSize: Math.max(f.s, 14) * zoom + "px", color: isDark(d.c) ? "#fff" : "#1d1f24", fontWeight: "400",
      padding: f.pad * zoom + "px" });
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
      w, h, c: stickyColor, s: Math.round(w / 6), v: "" });
    commit(s.page.key, [], [it]);
    openSticky(it);
  }
  const stickyAt = (s, pt) => [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "sticky" && pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1);

  function openText(x, y, hitItem) {
    const s = slotAt(x, y); if (!s) return;
    const pt = toPage(s, x, y);
    const hit = hitItem || [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "text" && pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1);
    const d = hit ? hit.data : null;
    editing = { key: s.page.key, x: d ? d.x : clamp(pt.x, 0, s.page.w - 40), y: d ? d.y : clamp(pt.y - textSize * 0.7, 0, s.page.h - 20), existing: hit };
    editing.size = d ? d.s : textSize; editing.w = d ? d.w : Math.max(200, s.page.w - editing.x - 40);
    editing.color = d ? d.c : hexToArgb(penColor); editing.bold = d ? d.b : false;
    const sp = toScreen(s, editing.x, editing.y);
    Object.assign(ta.style, { left: sp.x + "px", top: sp.y + "px", width: Math.min(editing.w * zoom, W - sp.x - 8) + "px", fontSize: editing.size * zoom + "px",
      color: css(editing.color), fontWeight: editing.bold ? "700" : "400", height: "auto" });
    ta.value = d ? d.v : "";
    ta.classList.remove("hidden");
    if (hit) { invalidate(s.page.key, hit.b.y0, hit.b.y1); hit.hidden = true; }
    ta.focus({ preventScroll: true });
    setTimeout(() => { if (editing && document.activeElement !== ta) ta.focus({ preventScroll: true }); }, 0);
  }
  function closeText(save) {
    if (!editing) return;
    const e = editing; editing = null;
    ta.blur(); // give the keyboard back to the board (shortcuts)
    ta.classList.add("hidden"); ta.classList.remove("sticky"); ta.style.padding = "0";
    if (e.existing) { e.existing.hidden = false; invalidate(e.key, e.existing.b.y0, e.existing.b.y1); render(); }
    if (!save) { render(); return; }
    const text = ta.value.replace(/\s+$/, "");
    if (e.sticky) { // an empty sticky stays (delete it with the lasso or eraser)
      if (text !== (e.existing.data.v || "")) commit(e.key, [e.existing], [makeItem(e.existing.id, e.key, Object.assign({}, e.existing.data, { v: text }))]);
      return;
    }
    if (e.existing) {
      if (!text) { commit(e.key, [e.existing], []); return; }
      if (text === e.existing.data.v) return;
      commit(e.key, [e.existing], [makeItem(e.existing.id, e.key, Object.assign({}, e.existing.data, { v: text }))]);
    } else if (text) {
      commit(e.key, [], [makeItem(newId(), e.key, { t: "text", x: r1(e.x), y: r1(e.y), w: r1(e.w), s: e.size, c: e.color, b: e.bold, v: text })]);
    }
  }
  ta.addEventListener("keydown", e => {
    if (e.key === "Escape" || (e.key === "Enter" && (e.ctrlKey || e.metaKey))) { e.preventDefault(); closeText(true); }
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "b" && editing) { e.preventDefault(); editing.bold = !editing.bold; ta.style.fontWeight = editing.bold ? "700" : "400"; }
    if (editing) e.stopPropagation(); else ta.blur();
  });
  ta.addEventListener("input", () => { if (editing && editing.sticky) return; ta.style.height = "auto"; ta.style.height = ta.scrollHeight + "px"; });
  ta.addEventListener("blur", () => closeText(true));

  // ---------------------------------------------------------------- images

  async function insertImageFile(file, at) {
    if (!file || !file.type.startsWith("image/")) return;
    const s = at ? slotAt(at.x, at.y) || currentSlot() : currentSlot(); if (!s) return;
    toast("Uploading image…", 0);
    try {
      const img = await prepareImage(file);
      const url = await upload(img.blob, img.ext);
      const page = s.page, maxW = page.w * 0.6, maxH = page.h * 0.5;
      const k = Math.min(maxW / img.w, maxH / img.h, 1.5), w = img.w * k, h = img.h * k;
      const c = at ? toPage(s, at.x, at.y) : toPage(s, W / 2, H / 2);
      const cx = clamp(c.x, w / 2, page.w - w / 2), cy = clamp(c.y, h / 2, Math.max(h / 2, page.h - h / 2));
      const it = makeItem(newId(), page.key, { t: "img", u: url, x0: r1(cx - w / 2), y0: r1(cy - h / 2), x1: r1(cx + w / 2), y1: r1(cy + h / 2) });
      const pre = images.get(url) || (image(url), images.get(url)); void pre;
      commit(page.key, [], [it]);
      setTool("lasso"); setSelection(page.key, [it]);
      toast("Image added", 1500);
    } catch (e) { toast(e.message, 6000); }
  }

  // ---------------------------------------------------------------- pointer input

  function panBy(dx, dy) { camX -= dx; camY -= dy; stopFollow(); anim = null; moved(); }

  canvas.addEventListener("pointerdown", e => {
    canvas.setPointerCapture(e.pointerId);
    $("menu").classList.add("hidden");
    if (editing) { closeText(true); return; }
    if (e.pointerType === "pen") sawPen = true;
    if (e.pointerType === "touch") {
      touches.set(e.pointerId, { x: e.offsetX, y: e.offsetY });
      if (touches.size === 2) {
        if (local) endStroke(local.p.length < 12);
        shapeDraft = null; lasso = null; finishErase(); panning = null;
        if (sel && sel.dragging) { sel.m = { s: 1, ox: 0, oy: 0, dx: 0, dy: 0 }; endSelDrag(); }
        const [a, b] = [...touches.values()];
        pinch = { d: Math.hypot(a.x - b.x, a.y - b.y), cx: (a.x + b.x) / 2, cy: (a.y + b.y) / 2 };
        stopFollow(); return;
      }
      if (touches.size > 2) return;
    }
    const panTool = tool === "hand" || spaceDown || e.button === 1 || (e.pointerType === "touch" && sawPen);
    if (panTool) { panning = { x: e.offsetX, y: e.offsetY }; canvas.style.cursor = "grabbing"; return; }
    if (e.button !== 0 && e.pointerType === "mouse") return;
    const s = slotAt(e.offsetX, e.offsetY);
    closeThread();
    if (s && tool !== "eraser") {
      const pt0 = toPage(s, e.offsetX, e.offsetY), pin = commentAt(s, pt0);
      if (pin) { openThread(pin); return; }
      const v = voteState();
      if (v && v.on) { const stk = stickyAt(s, pt0); if (stk) { toggleVote(stk); return; } }
    }
    if (tool === "connector" && s) { startConn(s, e); return; }
    if (tool === "frame" && s) { const p0 = toPage(s, e.offsetX, e.offsetY); frameDraft = { key: s.page.key, slot: s, a: p0, b: p0 }; return; }
    if (tool === "comment" && s) { addComment(s, toPage(s, e.offsetX, e.offsetY)); return; }
    if (tool === "emoji" && s) { stampAt(s, toPage(s, e.offsetX, e.offsetY)); return; }
    if (tool === "text" || tool === "sticky") {
      e.preventDefault(); // keep keyboard focus in the editor that opens now
      const hit = s && stickyAt(s, toPage(s, e.offsetX, e.offsetY));
      if (hit) { openSticky(hit); return; }
      if (tool === "sticky") { addSticky(e.offsetX, e.offsetY); return; }
      openText(e.offsetX, e.offsetY); return;
    }
    if (tool === "eraser") { eraseAt(e.offsetX, e.offsetY); return; }
    if (tool === "pen" || tool === "highlighter") { startStroke(e); return; }
    if (tool === "shape" && s) {
      shapeDraft = { key: s.page.key, slot: s, a: toPage(s, e.offsetX, e.offsetY), k: penKind === K.DASHED ? K.DASHED : penKind, c: hexToArgb(penColor), s: penSize, strokes: [] };
      return;
    }
    if (tool === "lasso") {
      const r = selScreenRect();
      if (sel && r) {
        const ss = slotOf(sel.key), pt = toPage(ss, e.offsetX, e.offsetY);
        if (Math.hypot(e.offsetX - (r.x + r.w), e.offsetY - (r.y + r.h)) < 16) { beginSelDrag("scale", pt); return; }
        if (e.offsetX >= r.x && e.offsetX <= r.x + r.w && e.offsetY >= r.y && e.offsetY <= r.y + r.h) { beginSelDrag("move", pt); return; }
        clearSelection();
      }
      if (s) { const pt = toPage(s, e.offsetX, e.offsetY); lasso = { key: s.page.key, slot: s, pts: [pt.x, pt.y] }; }
    }
  });

  canvas.addEventListener("dblclick", e => {
    if (tool !== "lasso" && tool !== "pen" && tool !== "hand") return;
    const s = slotAt(e.offsetX, e.offsetY); if (!s) return;
    const pt = toPage(s, e.offsetX, e.offsetY);
    const st = stickyAt(s, pt);
    if (st) { clearSelection(); if (local) endStroke(true); openSticky(st); return; }
    const fr0 = [...pageItems(s.page.key).values()].find(it => it.data.t === "frame" && pt.x >= it.data.x && pt.x <= it.data.x + it.data.w && pt.y >= it.data.y - 44 && pt.y < it.data.y);
    if (fr0) { prompt2("Rename frame", fr0.data.v).then(t => { if (t) renameFrame(fr0, t); }); return; }
    const hit = [...pageItems(s.page.key).values()].reverse().find(it => it.data.t === "text" && pt.x >= it.b.x0 && pt.x <= it.b.x1 && pt.y >= it.b.y0 && pt.y <= it.b.y1);
    if (hit) { clearSelection(); openText(e.offsetX, e.offsetY, hit); }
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
        pinch = { d, cx, cy }; moved(); return;
      }
    }
    if (panning) { panBy(e.offsetX - panning.x, e.offsetY - panning.y); panning = { x: e.offsetX, y: e.offsetY }; return; }
    if (local) {
      const evs = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
      const rect = canvas.getBoundingClientRect();
      for (const ce of evs.length ? evs : [e]) addPoint({ offsetX: ce.clientX - rect.left, offsetY: ce.clientY - rect.top, pressure: ce.pressure, pointerType: ce.pointerType || e.pointerType, timeStamp: ce.timeStamp });
      return;
    }
    if (shapeDraft) { updateShape(e); return; }
    if (connDraft) { moveConn(e); return; }
    if (frameDraft) { const p = toPage(frameDraft.slot, e.offsetX, e.offsetY); frameDraft.b = { x: r1(p.x), y: r1(p.y) }; cur = { pg: frameDraft.key, x: r1(p.x), y: r1(p.y) }; curDirty = true; render(); return; }
    if (lasso) { const p = toPage(lasso.slot, e.offsetX, e.offsetY); lasso.pts.push(p.x, p.y); render(); return; }
    if (sel && sel.dragging) { moveSelDrag(toPage(slotOf(sel.key), e.offsetX, e.offsetY)); return; }
    if (tool === "eraser" && (e.buttons & 1)) eraseAt(e.offsetX, e.offsetY);
    if (tool === "lasso" && sel) {
      const r = selScreenRect();
      canvas.style.cursor = r && Math.hypot(e.offsetX - (r.x + r.w), e.offsetY - (r.y + r.h)) < 16 ? "nwse-resize"
        : r && e.offsetX >= r.x && e.offsetX <= r.x + r.w && e.offsetY >= r.y && e.offsetY <= r.y + r.h ? "move" : "default";
    }
    const s = slotAt(e.offsetX, e.offsetY);
    if (s) { const p = toPage(s, e.offsetX, e.offsetY); cur = { pg: s.page.key, x: r1(p.x), y: r1(p.y) }; curDirty = true; }
    if (tool === "eraser") render();
  });

  const up = e => {
    touches.delete(e.pointerId);
    if (touches.size < 2) pinch = null;
    if (panning) { panning = null; canvas.style.cursor = tool === "hand" || spaceDown ? "grab" : canvas.style.cursor; setTool(tool); return; }
    if (local) endStroke(e.type === "pointercancel");
    if (shapeDraft) endShape();
    if (connDraft) endConn();
    if (frameDraft) endFrame();
    if (lasso) finishLasso();
    if (sel && sel.dragging) endSelDrag();
    finishErase();
  };
  canvas.addEventListener("pointerup", up);
  canvas.addEventListener("pointercancel", up);
  canvas.addEventListener("pointerleave", () => { pointer.x = null; render(); });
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
    const f = [...(e.dataTransfer.files || [])];
    const pdf = f.find(x => x.type === "application/pdf");
    if (pdf) importPdf(pdf); else f.filter(x => x.type.startsWith("image/")).forEach(x => insertImageFile(x, { x: e.offsetX, y: e.offsetY }));
  });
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
    if (typing(e)) return;
    e.preventDefault();
    const cd = e.clipboardData;
    const image = cd ? [...cd.files].find(f => f.type.startsWith("image/")) : null;
    pasteData({ html: cd ? cd.getData("text/html") : "", text: cd ? cd.getData("text/plain") : "", image });
  });

  window.addEventListener("keydown", e => {
    if (editing && e.key === "Escape") { e.preventDefault(); closeText(true); return; }
    const field = e.target.tagName === "INPUT" || (e.target.tagName === "TEXTAREA" && e.target !== ta);
    if (!code || editing || field || !$("modal").classList.contains("hidden")) return;
    const mod = e.ctrlKey || e.metaKey, k = e.key.toLowerCase();
    if (mod && k === "z") { e.preventDefault(); e.shiftKey ? redo() : undo(); return; }
    if (mod && k === "y") { e.preventDefault(); redo(); return; }
    if (mod && k === "d" && sel) { e.preventDefault(); duplicateSelection(); return; }
    if (mod && k === "a") { e.preventDefault(); selectAllOnPage(); return; }
    if (mod && k === "f") { e.preventDefault(); searchDialog(); return; }
    if (mod && (e.key === "=" || e.key === "+")) { e.preventDefault(); zoomAround(W / 2, H / 2, 1.2); moved(); return; }
    if (mod && e.key === "-") { e.preventDefault(); zoomAround(W / 2, H / 2, 1 / 1.2); moved(); return; }
    if (mod && e.key === "0") { e.preventDefault(); zoomFactor = 1; updateFit(); moved(); return; }
    if (mod) return;
    if ((e.key === "Delete" || e.key === "Backspace") && sel) { e.preventDefault(); deleteSelection(); return; }
    if (e.key === "Escape") { stopPresent(); closeThread(); clearSelection(); closeContext(); $("more").classList.add("hidden"); $("menu").classList.add("hidden"); return; }
    if (e.key === "?") { shortcutsDialog(); return; }
    if (e.key === " ") { spaceDown = true; canvas.style.cursor = "grab"; e.preventDefault(); return; }
    const map = { p: "pen", h: "highlighter", e: "eraser", t: "text", l: "lasso", s: "shape", n: "sticky", c: "connector", f: "frame", m: "comment" };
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
  function drawMovingConns(key, ids, m) {
    const page = pageByKey(key); if (!page) return;
    const X = x => m.ox + (x - m.ox) * m.s + m.dx, Y = y => m.oy + (y - m.oy) * m.s + m.dy;
    const xf = (id, b) => ids.has(id) ? { x0: X(b.x0), y0: Y(b.y0), x1: X(b.x1), y1: Y(b.y1) } : b;
    withPage(key, () => { for (const c of attachedConns(key, ids)) drawConnector(ctx, connEnds(c, xf), c.data.c, c.data.s, c.data.ar); });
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
    const pt = toPage(s, e.offsetX, e.offsetY), hit = connectTarget(s, pt);
    connDraft = { key: s.page.key, slot: s, a: hit ? { id: hit.id, x: r1(pt.x), y: r1(pt.y) } : { x: r1(pt.x), y: r1(pt.y) }, b: { x: r1(pt.x), y: r1(pt.y) }, target: null };
  }
  function moveConn(e) {
    const pt = toPage(connDraft.slot, e.offsetX, e.offsetY);
    connDraft.b = { x: r1(pt.x), y: r1(pt.y) };
    connDraft.target = connectTarget(connDraft.slot, pt, connDraft.a.id) || null;
    cur = { pg: connDraft.key, x: r1(pt.x), y: r1(pt.y) }; curDirty = true;
    render();
  }
  function endConn() {
    const d = connDraft; connDraft = null;
    if (!d) return;
    const len = Math.hypot(d.b.x - d.a.x, d.b.y - d.a.y);
    if (len < 20 && !(d.a.id && d.target)) { render(); return; }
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
    if (w < 60 || h < 60) { render(); return; }
    const n = allFrames().length + 1;
    const it = makeItem(newId(), d.key, { t: "frame", x: r1(x), y: r1(y), w: r1(w), h: r1(h), v: "Frame " + n, c: 0xFFFFFFFF | 0 });
    commit(d.key, [], [it]);
    setTool("lasso"); setSelection(d.key, [it]);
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
    camX = (s.left + x + w / 2) * zoom - W / 2; camY = (s.top + y + h / 2) * zoom - H / 2 + (title ? 10 : 0);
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
    commit(s.page.key, [], [makeItem(newId(), s.page.key, { t: "emo", x: r1(pt.x), y: r1(pt.y), e: stampEmoji, s: 64 })]);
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
  function drawVoteBadges() {
    const v = voteState(); if (!v || (!v.on && !v.res)) return;
    const { counts, mine } = votesOf();
    for (const s of slots) for (const it of pageItems(s.page.key).values()) {
      if (it.data.t !== "sticky") continue;
      const n = v.on ? mine.filter(id => id === it.id).length : counts.get(it.id) || 0;
      if (!n && !v.on) continue;
      const p = toScreen(s, it.data.x + it.data.w, it.data.y);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      if (v.on && !n) { ctx.globalAlpha = 0.35; }
      ctx.beginPath(); ctx.arc(p.x - 4, p.y + 4, 14, 0, 7); ctx.fillStyle = v.on ? css(me.color) : "#2f6bff"; ctx.fill();
      ctx.fillStyle = "#fff"; ctx.font = "bold 13px system-ui, sans-serif"; ctx.textAlign = "center"; ctx.textBaseline = "middle";
      ctx.fillText(v.on ? (n ? "✓" : "+") : String(n), p.x - 4, p.y + 5); ctx.globalAlpha = 1; ctx.textAlign = "start"; ctx.textBaseline = "alphabetic";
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
    "Flowchart": () => [st("s", 0, 0, "Start", SY[3], 240, 140), st("p", 0, 260, "Do something", SY[4], 240, 140), st("q", 0, 520, "Decision?", SY[0], 240, 140),
      st("y", -340, 780, "Yes → …", SY[3], 240, 140), st("n", 340, 780, "No → …", SY[2], 240, 140), st("e", 0, 1040, "End", SY[5], 240, 140),
      cn("s", "p"), cn("p", "q"), cn("q", "y"), cn("q", "n"), cn("y", "e"), cn("n", "e")],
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
    for (const d of list) if (d.t !== "conn") { const h = d.t === "frame" ? 44 : 0; x0 = Math.min(x0, d.x); y0 = Math.min(y0, d.y - h); x1 = Math.max(x1, d.x + d.w); y1 = Math.max(y1, d.y + d.h); }
    const page = s.page, k = page.inf ? 1 : Math.min(1, (page.w - 80) / (x1 - x0), (page.h - 80) / (y1 - y0));
    const c = toPage(s, W / 2, H / 2);
    const w = (x1 - x0) * k, h = (y1 - y0) * k;
    const left = clamp(c.x - w / 2, 40, Math.max(40, page.w - w - 40)), top = clamp(c.y - h / 2, 40 + 44 * k, Math.max(40, page.h - h - 40));
    const scaled = list.map(d => { const nd = transformData(d, k, x0, y0, left - x0, top - y0); return nd.t === "sticky" ? Object.assign(nd, { s: Math.round(nd.w / 6) }) : nd; });
    pasteItemsAt(s, scaled, 0, 0);
    zoomToBox(page.key, left - 40, top - 80, w + 80, h + 120);
  }

  // ================================================================== MENU ACTIONS

  function pageStyleDialog() {
    const s = currentSlot(); if (!s) return;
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
        for (const p of targets) { if (!p.bg) { p.tpl = tpl; p.inf = inf; } p.paper = paper; }
        caches.forEach(pc => pc.tiles.forEach(tl => tl.valid = false));
        relayout(); await pushPages(targets);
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
        if (s && it) { stopFollow(); scrollTo((s.top + it.b.y0) * zoom - H / 3); flash = { key: t.dataset.key, b: it.b, t: performance.now() + 380 }; }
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
    const t = await prompt2("Rename notebook", title); if (!t || t === title) return;
    try { await rpc("nt_rename_board", { p_code: code, p_title: t }); setTitle(t); channel && channel.send("sync", { u: me.id }); }
    catch (e) { toast(e.message); }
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
    toast("Preparing image…", 0);
    await imagesReady(pageUrls([s.page]));
    const scale = Math.min(2, 16000 / s.page.h, 16000 / s.page.w);
    const blob = await new Promise(r => renderPageCanvas(s.page, scale).toBlob(r, "image/png"));
    download(blob, `${safeName()} - page ${slots.indexOf(s) + 1}.png`); toast("Downloaded", 1500);
  }
  async function exportPdf() {
    toast("Preparing PDF…", 0);
    try {
      if (!window.jspdf) await loadScript("https://cdnjs.cloudflare.com/ajax/libs/jspdf/2.5.1/jspdf.umd.min.js");
      await imagesReady(pageUrls(pages));
      const { jsPDF } = window.jspdf;
      let doc = null;
      const PT = 595.28 / 1240; // A4 width in points per page unit
      let n = 0;
      for (const p of pages) {
        // infinite (tall) pages are split into A4-shaped sheets
        const sheetH = p.inf ? p.w * 1754 / 1240 : p.h;
        let lastInk = 0;
        if (p.inf) { for (const it of pageItems(p.key).values()) lastInk = Math.max(lastInk, it.b.y1); }
        const usedH = p.inf ? Math.max(sheetH, Math.ceil((lastInk + 40) / sheetH) * sheetH) : p.h;
        for (let top = 0; top < usedH - 1; top += sheetH) {
          const bottom = Math.min(top + sheetH, p.h);
          const c = renderPageCanvas(p, 1.6, top, bottom);
          const w = p.w * PT, h = (bottom - top) * PT, orient = w > h ? "l" : "p";
          if (!doc) doc = new jsPDF({ unit: "pt", format: [w, h], orientation: orient, compress: true });
          else doc.addPage([w, h], orient);
          doc.addImage(c.toDataURL("image/jpeg", 0.9), "JPEG", 0, 0, w, h, undefined, "FAST");
          toast(`Preparing PDF… page ${++n}`, 0);
        }
      }
      download(doc.output("blob"), safeName() + ".pdf"); toast("Downloaded", 1500);
    } catch (e) { toast("PDF export failed: " + e.message, 6000); }
  }

  // ---------------------------------------------------------------- PDF import

  async function importPdf(file) {
    if (!file) return;
    toast("Reading PDF…", 0);
    try {
      if (!window.pdfjsLib) {
        await loadScript("https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.min.js");
        window.pdfjsLib.GlobalWorkerOptions.workerSrc = "https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.worker.min.js";
      }
      const pdf = await window.pdfjsLib.getDocument({ data: await file.arrayBuffer() }).promise;
      let last = pages[pages.length - 1], firstKey = null;
      for (let i = 1; i <= pdf.numPages; i++) {
        toast(`Importing page ${i} of ${pdf.numPages}…`, 0);
        const pg = await pdf.getPage(i), vp1 = pg.getViewport({ scale: 1 });
        const scale = 1700 / vp1.width, vp = pg.getViewport({ scale });
        const c = document.createElement("canvas"); c.width = Math.round(vp.width); c.height = Math.round(vp.height);
        const g = c.getContext("2d"); g.fillStyle = "#fff"; g.fillRect(0, 0, c.width, c.height);
        await pg.render({ canvasContext: g, viewport: vp }).promise;
        const blob = await new Promise(r => c.toBlob(r, "image/jpeg", 0.85));
        const url = await upload(blob, "jpg");
        const p = newPageLike(last, { w: 1240, h: Math.round(1240 * vp1.height / vp1.width), tpl: "BLANK", paper: PAPERS[0], inf: false, bg: url });
        pages.push(p); relayout(); await pushPages([p]);
        last = p; if (!firstKey) firstKey = p.key;
      }
      toast(`Imported ${pdf.numPages} page${pdf.numPages > 1 ? "s" : ""}`, 2500);
      const s = slotOf(firstKey); if (s) scrollTo(s.top * zoom - 12);
    } catch (e) { toast("PDF import failed: " + e.message, 6000); }
  }

  // ---------------------------------------------------------------- wiring

  document.querySelectorAll("[data-tool]").forEach(b => b.addEventListener("click", () => {
    setTool(b.dataset.tool);
  }));
  const markKinds = () => {
    document.querySelectorAll("#pen-kinds button").forEach(x => x.classList.toggle("active", Number(x.dataset.kind) === penKind));
    document.querySelectorAll("#shape-kinds button").forEach(x => x.classList.toggle("active", x.dataset.shape === shapeKind));
  };
  document.querySelectorAll("#pen-kinds button").forEach(b => b.addEventListener("click", () => {
    penKind = Number(b.dataset.kind); store.set("nt.penKind", penKind); markKinds();
  }));
  document.querySelectorAll("#shape-kinds button").forEach(b => b.addEventListener("click", () => {
    shapeKind = b.dataset.shape; store.set("nt.shape", shapeKind); markKinds();
  }));
  markKinds();
  document.querySelectorAll("[data-sel]").forEach(b => b.addEventListener("click", () => {
    ({ delete: deleteSelection, duplicate: duplicateSelection, copy: () => copySelection(false), cut: cutSelection, image: copySelectionImage })[b.dataset.sel]();
  }));
  $("undo").onclick = undo; $("redo").onclick = redo;
  $("more-btn").onclick = e => { e.stopPropagation(); $("more").classList.toggle("hidden"); };
  $("more").innerHTML = `<div class="more-sec">Send a reaction (floats up for everyone)</div><div class="emojis">${REACTIONS.map(x => `<button data-react="${x}">${x}</button>`).join("")}</div>
    <div class="more-sec">Stamp on the board</div><div class="emojis">${STAMPS.map(x => `<button data-stamp="${x}">${x}</button>`).join("")}</div><hr>
    <button data-mact="templates">🧩 Templates…</button><button data-mact="frames">🖼 Frames &amp; present…</button>
    <button data-mact="timer">⏱ Timer…</button><button data-mact="vote">🗳 Voting…</button>`;
  $("more").addEventListener("click", e => {
    const b = e.target.closest("button"); if (!b) return;
    if (b.dataset.react) { sendReaction(b.dataset.react); return; }
    $("more").classList.add("hidden");
    if (b.dataset.stamp) { stampEmoji = b.dataset.stamp; store.set("nt.stamp", stampEmoji); setTool("emoji"); toast(`Click the board to stamp ${stampEmoji} — Esc or another tool to stop`, 2500); return; }
    ({ templates: templatesDialog, frames: framesDialog, timer: timerDialog, vote: voteDialog })[b.dataset.mact]();
  });
  document.addEventListener("click", e => { if (!e.target.closest("#more") && !e.target.closest("#more-btn")) $("more").classList.add("hidden"); });
  $("timer-pill").onclick = timerDialog;
  $("vote-end").onclick = endVote;
  $("present-prev").onclick = () => presenting && present(presenting.i - 1);
  $("present-next").onclick = () => presenting && present(presenting.i + 1);
  $("present-stop").onclick = stopPresent;
  $("zoom-in").onclick = () => { zoomAround(W / 2, H / 2, 1.25); moved(); };
  $("zoom-out").onclick = () => { zoomAround(W / 2, H / 2, 0.8); moved(); };
  $("zoom-label").onclick = () => { zoomFactor = 1; updateFit(); moved(); };
  $("page-label").onclick = async () => {
    if (slots.length < 2) { toast("This notebook has one page — add more from the ⋮ menu", 2200); return; }
    const v = await prompt2("Go to page", "", `1 – ${slots.length}`);
    const n = parseInt(v, 10);
    if (n >= 1 && n <= slots.length) { stopFollow(); scrollTo(slots[n - 1].top * zoom - 12); }
  };
  $("img-btn").onclick = () => $("file-image").click();
  $("file-image").onchange = e => { const f = e.target.files[0]; e.target.value = ""; insertImageFile(f); };
  $("file-pdf").onchange = e => { const f = e.target.files[0]; e.target.value = ""; importPdf(f); };
  $("back").onclick = () => { channel && channel.send("bye", { u: me.id }); location.hash = ""; location.reload(); };
  $("title").onclick = renameBoard;
  $("share").onclick = () => {
    const link = linkFor(code);
    const people = [...peers.values()].map(p => `<div class="p">${avatarEl(p.n, p.c, p.a, "", "").outerHTML}<span>${esc(p.n)}</span><small>here now</small></div>`).join("");
    const close = modal(`<h3>Share “${esc(title)}”</h3>
      <p>Anyone with this link can open the notebook and edit it with you, live — in a browser or in the pad app.</p>
      <div class="share-link"><input id="share-url" readonly value="${esc(link)}"><button class="primary" data-a="copy">Copy link</button></div>
      <div class="row"><span class="muted">Code</span><b style="font-family:ui-monospace,monospace;letter-spacing:.06em">${esc(code.match(/.{1,4}/g).join(" "))}</b>
        ${navigator.share ? `<span class="spacer" style="flex:1"></span><button class="secondary" data-a="native">Share via…</button>` : ""}</div>
      <label>In this notebook</label>
      <div class="people-list"><div class="p">${avatarEl(me.name, me.color, me.avatar, "", "").outerHTML}<span>${esc(me.name)} (you)</span></div>${people}</div>
      <div class="row end"><button class="link" data-a="close">Done</button></div>`, async (a, c) => {
      if (a === "copy") { await copyText(link); toast("Link copied — send it to your friend", 2200); }
      if (a === "native") { try { await navigator.share({ title, text: "Write with me live", url: link }); } catch { } }
      if (a === "close") c();
    });
    void close;
    const inp = $("share-url"); inp.onfocus = () => inp.select();
  };
  function shortcutsDialog() {
    const rows = [["Select / move", "L"], ["Pan", "Space + drag"], ["Pen", "P"], ["Highlighter", "H"], ["Eraser", "E"], ["Sticky note", "N"], ["Text", "T"], ["Shapes", "S"],
      ["Connector", "C"], ["Frame", "F"], ["Comment", "M"], ["Undo / Redo", "Ctrl Z / Ctrl Y"], ["Copy / Cut / Paste", "Ctrl C / X / V"], ["Duplicate", "Ctrl D"],
      ["Select all on page", "Ctrl A"], ["Delete selection", "Del"], ["Search", "Ctrl F"], ["Zoom", "Ctrl + scroll"], ["Scroll sideways", "Shift + scroll"], ["Next / previous frame (presenting)", "→ / ←"]];
    modal(`<h3>Keyboard shortcuts</h3><div class="shortcuts">${rows.map(([a, k]) => `<span>${esc(a)}</span><span>${k.split(" / ").map(x => `<kbd>${esc(x)}</kbd>`).join(" ")}</span>`).join("")}</div>
      <div class="row end"><button class="primary" data-a="close">Got it</button></div>`, (a, c) => { if (a === "close") c(); });
  }
  $("menu-btn").onclick = e => { e.stopPropagation(); $("menu").classList.toggle("hidden"); };
  document.addEventListener("click", e => { if (!e.target.closest("#menu") && !e.target.closest("#menu-btn")) $("menu").classList.add("hidden"); });
  $("menu").addEventListener("click", e => {
    const a = e.target.closest("button"); if (!a) return;
    $("menu").classList.add("hidden");
    ({
      "add-page": addPage, "page-style": pageStyleDialog, "delete-page": deletePage,
      image: () => $("file-image").click(), "import-pdf": () => $("file-pdf").click(),
      pdf: exportPdf, png: exportPng, search: searchDialog, rename: renameBoard,
      paste: () => paste(), "select-all": selectAllOnPage, shortcuts: shortcutsDialog,
    })[a.dataset.act]();
  });
  window.addEventListener("resize", () => { if (code) resize(); });
  matchMedia("(prefers-color-scheme: dark)").addEventListener("change", () => { desk = deskColor(); render(); });

  function setStatus(s) {
    const d = $("status-dot"); d.className = "dot " + s;
    d.title = s === "live" ? "Live" : s === "connecting" ? "Connecting…" : "Offline — changes are kept and sent when you're back";
  }

  // Test hook for the local QA suite only (never on the real site).
  if (/^(localhost|127\.0\.0\.1)$/.test(location.hostname)) window.__nt = {
    count: t => { let n = 0; for (const m of items.values()) for (const it of m.values()) if (!t || it.data.t === t) n++; return n; },
    texts: () => { const o = []; for (const m of items.values()) for (const it of m.values()) if (it.data.v != null) o.push(it.data.v); return o; },
    state: () => ({ pages: pages.length, outbox: outbox.size, peers: peers.size, live: !!(channel && channel.joined), tool, undo: undoStack.length }),
  };

  // ================================================================== START

  async function openEditor(c) {
    const b = await rpc("nt_join", { p_code: c });
    if (!b) throw new Error("No shared notebook with that code.");
    code = c;
    document.body.classList.add("editing");
    $("home").classList.add("hidden"); $("editor").classList.remove("hidden");
    desk = deskColor();
    setTitle(b.title || "Shared notebook");
    outbox = new Map(store.get("nt.outbox." + code, []));
    setStatus("connecting");
    resize(); setTool("pen"); updateUndo();
    $("loading").classList.remove("hidden");
    channel = new Channel("nt-" + code, onBroadcast, ok => { setStatus(ok ? "live" : "offline"); if (ok) { sync(); lastSent = 0; } });
    channel.connect();
    await sync();
    $("loading").classList.add("hidden");
    const pendingTpl = store.get("nt.pendingTpl", null);
    if (pendingTpl && TEMPLATES_BOARD[pendingTpl]) { store.del("nt.pendingTpl"); setTimeout(() => { insertTemplate(TEMPLATES_BOARD[pendingTpl]()); setTool("pen"); }, 350); }
    setInterval(tick, TICK_MS);
    setInterval(() => auth.refresh(), 60000);
    window.addEventListener("beforeunload", () => channel && channel.send("bye", { u: me.id }));
    window.addEventListener("online", () => { if (channel && !channel.ws) channel.connect(); });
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

  async function start() {
    if (!API || !KEY) { showHome("This site isn't connected to Supabase yet (web/config.js)."); return; }
    const err = auth.fromRedirect();
    if (auth.session) await auth.refresh();
    refreshMe();
    const c = parseCode(location.hash.slice(1));
    const allowed = auth.user || store.get("nt.guest", false);
    if (c && allowed) {
      try { await openEditor(c); } catch (e) { location.hash = ""; showHome(e.message); }
    } else showHome(err ? "Google sign-in failed: " + err : "");
  }
  start();
})();
