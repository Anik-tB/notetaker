// Live sync over WebSockets, with the messages of Supabase Realtime. See server/realtime.go and synchint.go.
//
// Edits reach the others twice: at once as "ops", and through the database. When a saved edit was not
// relayed live (the sender's socket was dead, or someone joined in between), the server tells the
// notebook to fetch it. What is remembered for that lasts seconds, so losing it when the object
// sleeps only means one hint too many.
import { isViewCode } from "./http.js";

export const TOPIC = "realtime:nt-";
const RELAY_VALID = 4000;  // must stay below the time clients ignore older rows (OPS_GUARD_MS, 6 s)
const HINT_EVERY = 400;    // at most one hint per notebook in this time
const HINT_COVERS = 1000;  // a client's own "sync" adds nothing right after the server's
const SILENT_MS = 90e3;    // clients send a heartbeat far more often than this
const MAX_MESSAGE = 1024 * 1024;

export const hideCode = (text, code, view) => text.replaceAll(code, view);

function hash(s) {
  let a = 0xdeadbeef, b = 0x41c6ce57;
  for (let i = 0; i < s.length; i++) { const c = s.charCodeAt(i); a = Math.imul(a ^ c, 2654435761); b = Math.imul(b ^ c, 1597334677); }
  return (a >>> 0) * 2097152 + ((b >>> 0) & 2097151);
}
const DELETED = "deleted";
const edits = ops => [
  ...(Array.isArray(ops?.put) ? ops.put : []).map(i => [String(i?.id), hash(JSON.stringify(i?.data) ?? "")]),
  ...(Array.isArray(ops?.del) ? ops.del : []).map(id => [String(id), DELETED]),
];

export class Hub {
  constructor(ctx, verify, resolveView) {
    this.ctx = ctx; this.verify = verify; this.resolveView = resolveView;
    this.topics = new Map(); // topic -> { peers: Map(socket -> view code, "" = may also send), relayed, lastJoin, lastHint, pending }
    this.heard = new Map();  // socket -> when it last said something
    this.swept = Date.now();
    for (const ws of ctx.getWebSockets()) { // back from sleep
      this.heard.set(ws, Date.now());
      for (const [topic, view] of Object.entries(this.info(ws).joined)) this.add(topic, ws, view);
    }
  }

  info(ws) { return ws.deserializeAttachment() || { uid: "", joined: {} }; }
  edit(ws, change) { const i = this.info(ws); change(i); ws.serializeAttachment(i); }

  accept() {
    const { 0: client, 1: server } = new WebSocketPair();
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ uid: "", joined: {} });
    this.heard.set(server, Date.now());
    return new Response(null, { status: 101, webSocket: client });
  }

  add(topic, ws, view) {
    let t = this.topics.get(topic);
    if (!t) this.topics.set(topic, t = { peers: new Map(), relayed: new Map(), lastJoin: 0, lastHint: 0, pending: null });
    t.lastJoin = Date.now();
    t.peers.set(ws, view);
  }
  join(topic, ws, view) { this.add(topic, ws, view); this.edit(ws, i => { i.joined[topic] = view; }); }
  drop(topic, ws) {
    const t = this.topics.get(topic);
    if (t && t.peers.delete(ws) && !t.peers.size) this.topics.delete(topic);
  }
  leave(topic, ws) { this.drop(topic, ws); this.edit(ws, i => { delete i.joined[topic]; }); }
  gone(ws) { for (const topic of [...this.topics.keys()]) this.drop(topic, ws); this.heard.delete(ws); }

  send(ws, frame) { try { if (ws.readyState === WebSocket.OPEN) ws.send(frame); } catch { this.gone(ws); } }
  reply(ws, m, status, response = {}) {
    this.send(ws, JSON.stringify({ topic: m.topic, event: "phx_reply", payload: { status, response }, ref: m.ref || undefined, join_ref: m.join_ref || undefined }));
  }

  /** Viewers get everything with their view code in place of the real one. */
  broadcast(topic, sender, payload) {
    const t = this.topics.get(topic);
    if (!t) return;
    const frame = JSON.stringify({ topic, event: "broadcast", payload });
    for (const [ws, view] of [...t.peers]) if (ws !== sender) this.send(ws, view ? hideCode(frame, topic.slice(TOPIC.length), view) : frame);
  }
  event(topic, event, from) { this.broadcast(topic, null, { type: "broadcast", event, payload: { u: from } }); }

  async message(ws, raw) {
    this.heard.set(ws, Date.now());
    if (typeof raw !== "string") return;
    if (raw.length > MAX_MESSAGE) { this.close(ws, 1009); return; }
    let m;
    try { m = JSON.parse(raw); } catch { return; }
    if (!m || typeof m.topic !== "string") return;
    switch (m.event) {
      case "heartbeat": this.reply(ws, m, "ok"); this.sweep(); break;
      case "phx_join": await this.onJoin(ws, m); break;
      case "access_token": {
        const user = m.payload?.access_token && await this.verify(m.payload.access_token);
        if (user) this.edit(ws, i => { i.uid = user.sub; });
        if (m.ref) this.reply(ws, m, "ok");
        break;
      }
      case "broadcast": this.relay(ws, m); break;
      case "phx_leave": {
        for (const [topic, view] of Object.entries(this.info(ws).joined)) if (topic === m.topic || (view && TOPIC + view === m.topic)) this.leave(topic, ws);
        if (m.ref) this.reply(ws, m, "ok");
      }
    }
  }

  async onJoin(ws, m) {
    const token = m.payload?.access_token;
    if (token) {
      const user = await this.verify(token); // null: the public key, undefined: not valid
      if (user === undefined) { this.reply(ws, m, "error", { reason: "unauthorized" }); return; }
      if (user) this.edit(ws, i => { i.uid = user.sub; });
    }
    let topic = m.topic, view = "";
    if (topic.startsWith("realtime:user-")) {
      const uid = this.info(ws).uid;
      if (!uid || topic !== "realtime:user-" + uid) { this.reply(ws, m, "error", { reason: "unauthorized" }); return; }
    } else if (topic.startsWith(TOPIC)) {
      const code = topic.slice(TOPIC.length);
      if (code.length < 6 || code.length > 64) { this.reply(ws, m, "error", { reason: "invalid topic" }); return; }
      if (isViewCode(code)) {
        const real = this.resolveView(code);
        if (!real) { this.reply(ws, m, "error", { reason: "link turned off" }); return; }
        topic = TOPIC + real; view = code;
      }
    } else { this.reply(ws, m, "error", { reason: "unknown topic" }); return; }
    this.join(topic, ws, view);
    this.reply(ws, m, "ok");
  }

  relay(ws, m) {
    const t = this.topics.get(m.topic);
    if (!t || t.peers.get(ws) !== "") return; // not joined, or may only read
    const b = m.payload;
    if (m.topic.startsWith(TOPIC) && b?.event === "sync" && (t.pending || Date.now() - t.lastHint < HINT_COVERS)) return;
    this.broadcast(m.topic, ws, b);
    if (m.topic.startsWith(TOPIC) && b?.event === "ops") this.noteRelayed(t, b.payload);
  }

  noteRelayed(t, ops) {
    const now = Date.now();
    if (t.relayed.size > 1024) for (const [id, list] of t.relayed) if (now - list[list.length - 1].at > RELAY_VALID) t.relayed.delete(id);
    for (const [id, h] of edits(ops)) t.relayed.set(id, [...(t.relayed.get(id) || []).filter(e => now - e.at <= RELAY_VALID), { h, at: now }]);
  }

  /** Runs after a change was saved. */
  saved(fn, code, args, from) {
    const topic = TOPIC + code, t = this.topics.get(topic);
    if (!t) return; // nobody has it open
    if (fn === "nt_restore") this.event(topic, "restored", from); // the database is now newer than anything they got live
    if (fn === "nt_apply") {
      const now = Date.now();
      const seen = ([id, h]) => (t.relayed.get(id) || []).some(e => e.h === h && e.at > t.lastJoin && now - e.at < RELAY_VALID);
      if (edits({ put: args.p_put, del: args.p_del }).every(seen)) return;
    }
    this.hint(topic, t, from);
  }

  /** Tells everyone in the notebook, except the client [from], that the database has news. */
  hint(topic, t, from) {
    if (t.pending) { if (t.pending.from !== from) t.pending.from = "server"; return; } // news from several people: nobody may skip it
    const send = u => { t.lastHint = Date.now(); this.event(topic, "sync", u); };
    const wait = HINT_EVERY - (Date.now() - t.lastHint);
    if (wait <= 0) { send(from); return; }
    t.pending = { from };
    setTimeout(() => { const u = t.pending.from; t.pending = null; send(u); }, wait);
  }

  dropViewers(code) {
    for (const [ws, view] of [...(this.topics.get(TOPIC + code)?.peers || [])]) if (view) this.close(ws, 1000);
  }

  close(ws, code) { this.gone(ws); try { ws.close(code); } catch { /* already closed */ } }

  /** Lets go of sockets whose device disappeared without saying so. */
  sweep() {
    const now = Date.now();
    if (now - this.swept < 30e3) return;
    this.swept = now;
    for (const [ws, at] of [...this.heard]) if (now - at > SILENT_MS) this.close(ws, 1001);
  }
}
