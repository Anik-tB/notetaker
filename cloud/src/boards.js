// The notebooks: what server/schema.sql does in PostgreSQL, for SQLite inside a Durable Object.
// Times are whole microseconds. They only ever grow, so "changed after the last sync" can't miss anything.
import { UserError, randomHex } from "./http.js";

const SECOND = 1e6, HOUR = 3600 * SECOND, DAY = 24 * HOUR, KEEP = 30 * DAY, BIN = 300 * SECOND;

// WITHOUT ROWID saves a write for every row: the free plan allows 100,000 a day, indexes included.
// A new stroke costs 2, a changed or erased one 3.
export const SCHEMA = `
CREATE TABLE IF NOT EXISTS boards (
  code TEXT PRIMARY KEY, title TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, view_code TEXT UNIQUE
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS board_pages (
  code TEXT NOT NULL, key TEXT NOT NULL, pos REAL NOT NULL, width REAL NOT NULL, height REAL NOT NULL, template TEXT NOT NULL,
  paper INTEGER NOT NULL, infinite INTEGER NOT NULL, bg TEXT, deleted INTEGER NOT NULL, updated_at INTEGER NOT NULL, changed_at INTEGER NOT NULL,
  PRIMARY KEY (code, key)
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS board_items (
  code TEXT NOT NULL, id TEXT NOT NULL, page TEXT NOT NULL, data TEXT NOT NULL,
  deleted INTEGER NOT NULL, updated_at INTEGER NOT NULL, changed_at INTEGER NOT NULL, PRIMARY KEY (code, id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS board_items_since ON board_items (code, updated_at);
CREATE TABLE IF NOT EXISTS board_members (
  code TEXT NOT NULL, uid TEXT NOT NULL, name TEXT, avatar TEXT, last_open INTEGER NOT NULL, PRIMARY KEY (code, uid)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS board_members_uid ON board_members (uid);
-- What was there before each change, valid in [at, until).
CREATE TABLE IF NOT EXISTS item_history (
  code TEXT NOT NULL, id TEXT NOT NULL, page TEXT NOT NULL, data TEXT NOT NULL, deleted INTEGER NOT NULL, at INTEGER NOT NULL, until INTEGER NOT NULL,
  PRIMARY KEY (code, until, id)
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS page_history (
  code TEXT NOT NULL, key TEXT NOT NULL, data TEXT NOT NULL, deleted INTEGER NOT NULL, at INTEGER NOT NULL, until INTEGER NOT NULL,
  PRIMARY KEY (code, until, key)
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS history_start (at INTEGER PRIMARY KEY);
CREATE TABLE IF NOT EXISTS card_reviews (
  code TEXT NOT NULL, uid TEXT NOT NULL, card TEXT NOT NULL, state TEXT NOT NULL, PRIMARY KEY (code, uid, card)
) WITHOUT ROWID;
`;

/** JSON with sorted keys: equal content is equal text. */
export function canon(v) {
  if (v === null || typeof v !== "object") return JSON.stringify(v);
  if (Array.isArray(v)) return v.some(x => x !== null && typeof x === "object") ? "[" + v.map(canon).join() + "]" : JSON.stringify(v);
  return "{" + Object.keys(v).sort().map(k => JSON.stringify(k) + ":" + canon(v[k])).join() + "}";
}

export function formatTime(us) {
  const ms = Math.floor(us / 1000);
  return new Date(ms).toISOString().slice(0, -1) + String(us - ms * 1000).padStart(3, "0") + "+00:00";
}

/** Microseconds of an ISO time, null when there is none. */
export function parseTime(text) {
  if (text == null || text === "") return null;
  const m = /^(.+?)(?:\.(\d{1,9}))?(Z|[+-]\d\d(?::?\d\d)?)$/i.exec(String(text).trim());
  let zone = m && m[3];
  if (zone && /^[+-]\d\d$/.test(zone)) zone += ":00";
  const ms = m ? Date.parse(m[1].replace(" ", "T") + zone) : NaN;
  if (Number.isNaN(ms)) throw new UserError(`invalid time: "${text}"`);
  return ms * 1000 + Number((m[2] || "").padEnd(6, "0").slice(0, 6));
}

const text = v => v == null ? null : typeof v === "string" ? v : typeof v === "object" ? canon(v) : String(v);
function number(v, name, fallback) {
  if (v == null && fallback !== undefined) return fallback;
  const n = v == null || v === "" ? NaN : Number(v);
  if (!Number.isFinite(n)) throw new UserError(`invalid page: ${name} must be a number`);
  return n;
}
function list(v) {
  if (v == null) return [];
  if (!Array.isArray(v)) throw new UserError("expected a list");
  return v;
}

const pageJSON = p => canon({
  key: p.key, pos: p.pos, w: p.width, h: p.height, tpl: p.template, paper: p.paper, inf: !!p.infinite, bg: p.bg, del: !!p.deleted,
});
const itemJSON = (i, more = "") => `{"id":${JSON.stringify(i.id)},"page":${JSON.stringify(i.page)},"data":${i.data}${more}}`;

export class Boards {
  constructor(sql) {
    this.sql = sql;
    sql.exec(SCHEMA);
    this.last = 0;
    for (const { code } of this.all("SELECT code FROM boards"))
      this.last = Math.max(this.last, this.one("SELECT max(updated_at) AS t FROM board_items WHERE code = ?", code).t || 0);
    if (!this.one("SELECT at FROM history_start")) sql.exec("INSERT INTO history_start VALUES (?)", this.tick());
  }

  all(query, ...args) { return this.sql.exec(query, ...args).toArray(); }
  one(query, ...args) { return this.all(query, ...args)[0]; }

  /** The time of the change being made. Called once per request, like now() in a transaction. */
  tick() { return this.now = this.last = Math.max(Date.now() * 1000, this.last + 1); }

  exists(code) { return !!this.one("SELECT 1 FROM boards WHERE code = ?", code); }
  mustExist(code) { if (!this.exists(code)) throw new UserError("unknown board"); }
  resolveView(view) { return this.one("SELECT code FROM boards WHERE view_code = ?", view)?.code ?? null; }

  touchMember(code, user) {
    if (!user || !this.exists(code)) return;
    const m = user.user_metadata || {};
    this.sql.exec(`INSERT INTO board_members (code, uid, name, avatar, last_open) VALUES (?, ?, ?, ?, ?)
      ON CONFLICT (code, uid) DO UPDATE SET last_open = excluded.last_open, name = excluded.name, avatar = excluded.avatar`,
      code, user.sub, m.full_name ?? m.name ?? user.email ?? null, m.avatar_url ?? null, this.now);
  }

  create(code, title, user) {
    if (code.length < 10 || code.length > 32) throw new UserError("invalid notebook code");
    this.sql.exec(`INSERT INTO boards (code, title, created_at, updated_at) VALUES (?, ?, ?, ?)
      ON CONFLICT (code) DO UPDATE SET title = excluded.title, updated_at = excluded.updated_at`, code, title || "Shared notebook", this.now, this.now);
    this.touchMember(code, user);
  }

  board(code) { return this.one("SELECT code, title FROM boards WHERE code = ?", code) ?? null; }

  join(code, user) {
    const b = this.board(code);
    if (b) this.touchMember(code, user);
    return b;
  }

  mine(user) {
    if (!user) return [];
    return this.all(`SELECT b.code, b.title, b.updated_at, m.last_open,
        (SELECT count(*) FROM board_pages p WHERE p.code = b.code AND NOT p.deleted) AS pages
      FROM board_members m JOIN boards b ON b.code = m.code WHERE m.uid = ? ORDER BY max(b.updated_at, m.last_open) DESC`, user.sub)
      .map(b => ({
        code: b.code, title: b.title, updated: formatTime(b.updated_at), opened: formatTime(b.last_open), pages: b.pages,
        people: this.all("SELECT name, avatar FROM board_members WHERE code = ? AND uid <> ?", b.code, user.sub),
      }));
  }

  rename(code, title) {
    this.sql.exec("UPDATE boards SET title = coalesce(nullif(?, ''), title), updated_at = ? WHERE code = ?",
      [...title.trim()].slice(0, 120).join(""), this.now, code);
  }

  /** The notebook's view-only link: on true makes one, false turns it off, null only asks. */
  viewLink(code, on) {
    if (on) this.sql.exec("UPDATE boards SET view_code = ? WHERE code = ? AND view_code IS NULL", "v-" + randomHex(12), code);
    else if (on === false) this.sql.exec("UPDATE boards SET view_code = NULL WHERE code = ?", code);
    return this.one("SELECT view_code FROM boards WHERE code = ?", code)?.view_code ?? null;
  }

  leave(code, user) { if (user) this.sql.exec("DELETE FROM board_members WHERE code = ? AND uid = ?", code, user.sub); }

  /**
   * As JSON text, in pieces: the items are stored as text, so a big notebook costs hardly any CPU time,
   * and only a piece of it is in memory at once. What changes while the pieces go out has a later time
   * than "now", so the client gets it with its next sync.
   */
  *state(code, since) {
    const b = this.board(code);
    if (!b) { yield "null"; return; }
    const where = since == null ? "deleted = 0" : "updated_at > ?", args = since == null ? [code] : [code, since];
    const pages = this.all(`SELECT * FROM board_pages WHERE code = ? AND ${where} ORDER BY pos`, ...args).map(pageJSON);
    const text = rows => rows.map(i => itemJSON(i, i.deleted ? ',"del":true' : ',"del":false')).join();
    yield `{"now":"${formatTime(this.now)}","title":${JSON.stringify(b.title)},"pages":[${pages.join()}],"items":[`;
    if (since != null) yield text(this.all("SELECT id, page, data, deleted FROM board_items WHERE code = ? AND updated_at > ?", ...args));
    else for (let after = "", first = true; ;) {
      const rows = this.all("SELECT id, page, data, deleted FROM board_items WHERE code = ? AND id > ? AND deleted = 0 ORDER BY id LIMIT 250", code, after);
      if (rows.length) yield (first ? "" : ",") + text(rows);
      if (rows.length < 250) break;
      after = rows[rows.length - 1].id; first = false;
    }
    yield "]}";
  }

  // ---------------------------------------------------------------- changes

  /** Keeps what was there in the history. Returns when the content last changed. */
  keepItem(code, old, page, data, deleted) {
    if (old.page === page && !!old.deleted === deleted && old.data === data) return old.changed_at;
    if (old.changed_at < this.now)
      this.sql.exec("INSERT INTO item_history (code, id, page, data, deleted, at, until) VALUES (?, ?, ?, ?, ?, ?, ?)",
        code, old.id, old.page, old.deleted ? "{}" : old.data, old.deleted, old.changed_at, this.now);
    return this.now;
  }

  putItem(code, id, page, data) {
    const old = this.one("SELECT * FROM board_items WHERE code = ? AND id = ?", code, id);
    if (!old) this.sql.exec("INSERT INTO board_items (code, id, page, data, deleted, updated_at, changed_at) VALUES (?, ?, ?, ?, 0, ?, ?)", code, id, page, data, this.now, this.now);
    else this.sql.exec("UPDATE board_items SET page = ?, data = ?, deleted = 0, updated_at = ?, changed_at = ? WHERE code = ? AND id = ?",
      page, data, this.now, this.keepItem(code, old, page, data, false), code, id);
  }

  deleteItem(code, old) {
    this.sql.exec("UPDATE board_items SET deleted = 1, updated_at = ?, changed_at = ? WHERE code = ? AND id = ?",
      this.now, this.keepItem(code, old, old.page, old.data, true), code, old.id);
  }

  apply(code, put, del) {
    this.mustExist(code);
    const rows = list(put).map(r => {
      const id = text(r?.id), page = text(r?.page);
      if (id === null || page === null || r.data === undefined) throw new UserError("invalid item");
      return [id, page, canon(r.data)];
    });
    const putting = new Set(rows.map(r => r[0]));
    for (const id of new Set(list(del).map(text))) {
      const old = putting.has(id) ? null : this.one("SELECT * FROM board_items WHERE code = ? AND id = ?", code, id);
      if (old) this.deleteItem(code, old);
    }
    for (const r of rows) this.putItem(code, ...r);
    this.sql.exec("UPDATE boards SET updated_at = ? WHERE code = ? AND updated_at < ?", this.now, code, this.now - 15 * SECOND);
  }

  savePage(code, old, p) {
    let changed = this.now;
    if (old) {
      const was = pageJSON(old);
      if (was === pageJSON(p)) changed = old.changed_at;
      else if (old.changed_at < this.now)
        this.sql.exec("INSERT INTO page_history (code, key, data, deleted, at, until) VALUES (?, ?, ?, ?, ?, ?)", code, old.key, was, old.deleted, old.changed_at, this.now);
    }
    this.sql.exec("INSERT OR REPLACE INTO board_pages (code, key, pos, width, height, template, paper, infinite, bg, deleted, updated_at, changed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
      code, p.key, p.pos, p.width, p.height, p.template, p.paper, +p.infinite, p.bg, +p.deleted, this.now, changed);
  }

  pages(code, put, del) {
    this.mustExist(code);
    const page = key => this.one("SELECT * FROM board_pages WHERE code = ? AND key = ?", code, key);
    for (const r of list(put)) {
      const key = text(r?.key);
      if (key === null) throw new UserError("invalid page");
      const old = page(key);
      this.savePage(code, old, {
        key, pos: number(r.pos, "pos"), width: number(r.w, "w"), height: Math.max(number(r.h, "h"), old ? old.height : -Infinity),
        template: text(r.tpl) ?? "BLANK", paper: Math.trunc(number(r.paper, "paper", -1)), infinite: r.inf === true || r.inf === "true",
        bg: text(r.bg) || (old ? old.bg : null), deleted: false,
      });
    }
    for (const key of new Set(list(del).map(text))) {
      const old = page(key);
      if (old) this.savePage(code, old, { ...old, deleted: true });
      for (const i of this.all("SELECT * FROM board_items WHERE code = ? AND deleted = 0 AND page = ?", code, key)) this.deleteItem(code, i);
    }
    this.sql.exec("UPDATE boards SET updated_at = ? WHERE code = ?", this.now, code);
  }

  // ---------------------------------------------------------------- version history

  historyFrom() { return Math.max(this.one("SELECT min(at) AS at FROM history_start").at, this.now - KEEP); }

  itemsAt(code, at) {
    return this.all(`SELECT id, page, data FROM board_items WHERE code = ?1 AND NOT deleted AND changed_at <= ?2
      UNION ALL SELECT id, page, data FROM item_history WHERE code = ?1 AND until > ?2 AND at <= ?2 AND NOT deleted`, code, at);
  }

  pagesAt(code, at) {
    const now = this.all("SELECT * FROM board_pages WHERE code = ? AND NOT deleted AND changed_at <= ?", code, at).map(pageJSON);
    const then = this.all("SELECT data FROM page_history WHERE code = ?1 AND until > ?2 AND at <= ?2 AND NOT deleted", code, at).map(p => p.data);
    return [...now, ...then].map(t => ({ text: t, ...JSON.parse(t) })).sort((a, b) => a.pos - b.pos);
  }

  /**
   * The moments worth going back to, newest first: the end of every 5 minutes with changes, and the
   * moment right before a lot was removed at once.
   */
  versions(code) {
    const from = this.historyFrom(), moments = new Map();
    const event = (t, n, gone, weight) => {
      const key = Math.max(t, from);
      let m = moments.get(key);
      if (!m) moments.set(key, m = { t: key, n: 0, gone: 0, weight: 0 });
      if (t > from) { m.n += n; m.gone += gone; m.weight += weight; }
    };
    for (const e of this.sql.exec("SELECT changed_at AS t, deleted AS d FROM board_items WHERE code = ?1 UNION ALL SELECT at, deleted FROM item_history WHERE code = ?1", code)) event(e.t, 1, e.d, e.d);
    for (const e of this.sql.exec("SELECT changed_at AS t, deleted AS d FROM board_pages WHERE code = ?1 UNION ALL SELECT at, deleted FROM page_history WHERE code = ?1", code)) event(e.t, 0, 0, e.d * 10);
    const out = [];
    let bin = null;
    for (const m of [...moments.values()].sort((a, b) => a.t - b.t)) {
      const b = Math.floor(m.t / BIN);
      if (m.weight >= 10 || b !== bin) out.push({ at: 0, changes: 0, removed: 0 });
      bin = b;
      const v = out[out.length - 1];
      v.at = m.t; v.changes += m.n; v.removed += m.gone;
    }
    return out.reverse().slice(0, 500).map(v => ({ ...v, at: formatTime(v.at) }));
  }

  /** The notebook as it was at that time, in the form of state(). */
  version(code, at) {
    if (at == null || !this.exists(code) || at < this.historyFrom() - HOUR) return "null";
    return `{"pages":[${this.pagesAt(code, at).map(p => p.text).join()}],"items":[${this.itemsAt(code, at).map(i => itemJSON(i)).join()}]}`;
  }

  /** Makes the notebook what it was. This is a change like any other: it can be taken back the same way. */
  restore(code, at) {
    if (at != null && at < this.historyFrom() - HOUR) throw new UserError("this version is no longer kept");
    const pages = at == null ? [] : this.pagesAt(code, at);
    if (!pages.length) throw new UserError("there were no pages at that time");
    const current = new Map(this.all("SELECT * FROM board_pages WHERE code = ?", code).map(p => [p.key, p]));
    const keys = new Set(pages.map(p => p.key));
    const putPages = pages.filter(p => !current.has(p.key) || pageJSON(current.get(p.key)) !== p.text);
    const delPages = [...current.values()].filter(p => !p.deleted && !keys.has(p.key)).map(p => p.key);

    const items = this.itemsAt(code, at), ids = new Set(items.map(i => i.id));
    const have = new Map(this.all("SELECT * FROM board_items WHERE code = ?", code).map(i => [i.id, i]));
    this.pages(code, putPages, delPages);
    for (const i of items) {
      const h = have.get(i.id);
      // Deleted just now together with its page, or different: put it back as it was.
      if (!h || h.deleted || h.page !== i.page || h.data !== i.data || delPages.includes(h.page)) this.putItem(code, i.id, i.page, i.data);
    }
    for (const h of have.values()) if (!h.deleted && !ids.has(h.id) && !delPages.includes(h.page)) this.deleteItem(code, h);
  }

  prune() {
    for (const { code } of this.all("SELECT code FROM boards")) {
      this.sql.exec("DELETE FROM item_history WHERE code = ? AND until < ?", code, this.now - KEEP);
      this.sql.exec("DELETE FROM page_history WHERE code = ? AND until < ?", code, this.now - KEEP);
    }
  }

  // ---------------------------------------------------------------- flashcards

  reviews(code, user) {
    if (!user) return {};
    return Object.fromEntries(this.all("SELECT card, state FROM card_reviews WHERE code = ? AND uid = ?", code, user.sub).map(r => [r.card, JSON.parse(r.state)]));
  }

  /** Of two devices the later review ("t") wins. Cards that are gone are forgotten. */
  review(code, reviews, user) {
    if (!user) return;
    for (const [card, state] of Object.entries(reviews || {})) {
      const item = this.one("SELECT data FROM board_items WHERE code = ? AND id = ?", code, card);
      if (!item || JSON.parse(item.data)?.t !== "card") continue;
      const next = canon(state);
      if (card.length > 40 || next.length > 1000) throw new UserError("invalid review");
      const old = this.one("SELECT state FROM card_reviews WHERE code = ? AND uid = ? AND card = ?", code, user.sub, card);
      if (old && (Number(state?.t) || 0) < (Number(JSON.parse(old.state)?.t) || 0)) continue;
      this.sql.exec("INSERT OR REPLACE INTO card_reviews (code, uid, card, state) VALUES (?, ?, ?, ?)", code, user.sub, card, next);
    }
  }
}
