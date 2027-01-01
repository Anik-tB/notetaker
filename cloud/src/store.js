// The one object that holds every notebook and every live connection. One is enough for a few hundred
// people, makes each change atomic without effort, and can never use up the free plan's running time
// (awake all day is 11,000 of the 13,000 GB-s).
import { DurableObject } from "cloudflare:workers";
import { Auth } from "./auth.js";
import { Boards, parseTime } from "./boards.js";
import { UserError, allowedOrigin, clientAddr, fail, isViewCode, json } from "./http.js";
import { Hub, hideCode } from "./realtime.js";

const MAX_BODY = 8 * 1024 * 1024;
const MAX_DATABASE = 950e6;  // an object may hold 1 GB on the free plan,
const MAX_IMAGES = 3.8e9;    // and all objects together 5 GB
// The API key is public, so what one stranger can store is limited: each address has a budget of
// bytes that refills. The limits are far above normal use. See server/uploadguard.go.
const BUDGET = 2 ** 30, REFILL = 512 * 1024 /* per second */, MIN_UPLOAD = 128 * 1024, RESTORE = 4 * 2 ** 20, NEW_BOARD = 8 * 2 ** 20;
const PRUNE_EVERY = 24 * 3600 * 1000;

export class Store extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    ctx.blockConcurrencyWhile(async () => {
      ctx.storage.transactionSync(() => {
        this.boards = new Boards(this.sql);
        this.auth = new Auth(this.sql, env);
        this.sql.exec("CREATE TABLE IF NOT EXISTS image_bytes (code TEXT PRIMARY KEY, bytes INTEGER NOT NULL) WITHOUT ROWID");
      });
      if (await ctx.storage.getAlarm() === null) await ctx.storage.setAlarm(Date.now() + PRUNE_EVERY);
    });
    this.hub = new Hub(ctx, token => this.auth.verify(token), view => this.boards.resolveView(view));
    this.budgets = new Map();
  }

  async alarm() {
    this.boards.tick();
    this.boards.prune();
    this.auth.prune();
    await this.ctx.storage.setAlarm(Date.now() + PRUNE_EVERY);
  }

  async fetch(request) {
    const url = new URL(request.url), path = url.pathname;
    try {
      if (path === "/healthz") return json({ status: "ok" });
      if (path === "/realtime/v1/websocket") return this.connect(request, url);
      if (path.startsWith("/rest/v1/rpc/")) return await this.rpc(request, path.slice("/rest/v1/rpc/".length));
      if (path.startsWith("/auth/v1/")) return await this.auth.handle(request, url);
      if (path.startsWith("/admin/")) return await this.admin(request, path.slice("/admin/".length), url);
      return fail(404, "not found");
    } catch (e) {
      if (e instanceof UserError) return fail(e.status, e.message);
      console.error(path, e.stack || e);
      return fail(500, "something went wrong on the server");
    }
  }

  // ---------------------------------------------------------------- live sync

  connect(request, url) {
    if (url.searchParams.get("apikey") !== this.env.API_KEY) return fail(401, "invalid apikey");
    const origin = request.headers.get("Origin");
    if (origin && !allowedOrigin(origin, url.origin)) return fail(403, "origin not allowed");
    if (request.headers.get("Upgrade") !== "websocket") return fail(426, "expected a websocket");
    return this.hub.accept();
  }
  webSocketMessage(ws, message) { return this.hub.message(ws, message); }
  webSocketClose(ws) { this.hub.close(ws, 1000); }
  webSocketError(ws) { this.hub.gone(ws); }

  // ---------------------------------------------------------------- notebooks

  async rpc(request, fn) {
    if (request.method !== "POST") return fail(405, "method not allowed");
    if (request.headers.get("apikey") !== this.env.API_KEY) return fail(401, "invalid apikey");
    const user = await this.auth.bearer(request.headers.get("Authorization"));
    if (user === undefined) return fail(401, "invalid or expired token");
    const body = await request.text();
    if (body.length > MAX_BODY) return fail(413, "too much at once");
    let args;
    try { args = body.trim() ? JSON.parse(body) : {}; } catch { args = null; }
    if (!args || typeof args !== "object" || Array.isArray(args)) return fail(400, "invalid json body");

    // Nothing below waits for anything, so requests can't get in each other's way.
    const str = k => typeof args[k] === "string" ? args[k] : "";
    let code = str("p_code"), view = "";
    if (isViewCode(code)) {
      if (fn === "nt_join") fn = "nt_board"; // viewers don't become members
      if (fn !== "nt_board" && fn !== "nt_state") return fail(403, "this link can only be used to view the notebook");
      view = code;
      code = this.boards.resolveView(view);
      if (!code) return json(null);
    }
    const cost = { nt_create_board: NEW_BOARD, nt_restore: RESTORE, nt_apply: body.length, nt_pages: body.length, nt_review: body.length }[fn];
    if (cost !== undefined) {
      const no = this.spend(clientAddr(request.headers), cost);
      if (no) return fail(no.status, no.msg, no.headers);
      if (this.sql.databaseSize + body.length > MAX_DATABASE) return fail(507, "the server is out of storage space");
    }

    const b = this.boards, on = typeof args.p_on === "boolean" ? args.p_on : null;
    const run = {
      nt_create_board: () => b.create(code, str("p_title"), user),
      nt_board: () => b.board(code),
      nt_join: () => b.join(code, user),
      nt_my_boards: () => b.mine(user),
      nt_rename_board: () => b.rename(code, str("p_title")),
      nt_leave_board: () => b.leave(code, user),
      nt_view_link: () => b.viewLink(code, on),
      nt_apply: () => b.apply(code, args.p_put, args.p_del),
      nt_pages: () => b.pages(code, args.p_put, args.p_del),
      nt_versions: () => b.versions(code),
      nt_restore: () => b.restore(code, parseTime(args.p_at)),
      nt_reviews: () => b.reviews(code, user),
      nt_review: () => b.review(code, args.p_reviews, user),
    };
    const text = { nt_version: () => b.version(code, parseTime(args.p_at)) };
    if (fn === "nt_state") {
      const since = parseTime(args.p_since);
      b.tick();
      return inPieces(b.state(code, since), part => view ? hideCode(part, code, view) : part);
    }
    if (!Object.hasOwn(run, fn) && !Object.hasOwn(text, fn)) return fail(404, "unknown rpc: " + fn);

    b.tick();
    let out = this.ctx.storage.transactionSync(() => text[fn] ? text[fn]() : JSON.stringify(run[fn]() ?? null));

    const from = /^nt\/([A-Za-z0-9_-]{4,64})$/.exec(request.headers.get("x-client-info") || "")?.[1] || "server";
    if (["nt_apply", "nt_pages", "nt_rename_board", "nt_restore"].includes(fn)) this.hub.saved(fn, code, args, from);
    if (fn === "nt_view_link" && on === false) this.hub.dropViewers(code);
    if (view) out = hideCode(out, code, view);
    return new Response(out, { headers: { "Content-Type": "application/json" } });
  }

  // ---------------------------------------------------------------- limits

  /** Takes cost from the address's budget. Says no when it's used up. */
  spend(addr, cost) {
    const now = Date.now();
    if (this.budgets.size > 5000) for (const [a, b] of this.budgets) if (b.left + (now - b.at) / 1000 * REFILL >= BUDGET) this.budgets.delete(a);
    const b = this.budgets.get(addr) || { left: BUDGET, at: now };
    b.left = Math.min(BUDGET, b.left + (now - b.at) / 1000 * REFILL);
    b.at = now;
    this.budgets.set(addr, b);
    if (cost > b.left) return { status: 429, msg: "too much data from this address, try again later", headers: { "Retry-After": String(Math.ceil((cost - b.left) / REFILL) + 1) } };
    b.left -= cost;
    return null;
  }

  // ---------------------------------------------------------------- images (called by the Worker)

  resolveView(view) { return this.boards.resolveView(view); }

  async mayUpload({ key, auth, board, file, size, addr }) {
    const no = (status, msg) => ({ status, msg });
    if (key !== this.env.API_KEY) return no(401, "invalid apikey");
    if (await this.auth.bearer(auth) === undefined) return no(401, "invalid or expired token");
    if (!board) return no(400, "invalid object path");
    if (!/\.(jpe?g|png|webp)$/i.test(file)) return no(415, "only jpeg, png, and webp images are allowed");
    const broke = this.spend(addr, Math.max(size, MIN_UPLOAD));
    if (broke) return broke;
    if (!this.boards.exists(board)) return no(404, "unknown board");
    const { used } = this.boards.one("SELECT coalesce(sum(bytes), 0) AS used FROM image_bytes");
    return used + size > MAX_IMAGES ? no(507, "the server is out of storage space") : null;
  }
  noteStored(board, bytes) {
    this.sql.exec("INSERT INTO image_bytes VALUES (?1, ?2) ON CONFLICT (code) DO UPDATE SET bytes = bytes + ?2", board, bytes);
  }

  // ---------------------------------------------------------------- backups, and moving data in and out
  // Off unless the secret ADMIN_TOKEN is set. Used by ../data.mjs.

  async admin(request, what, url) {
    const token = this.env.ADMIN_TOKEN || "";
    if (token.length < 32 || request.headers.get("Authorization") !== "Bearer " + token) return fail(404, "not found");
    if (what === "files") {
      const code = url.searchParams.get("board") || "";
      return json(this.boards.exists(code) ? await this.env.FILES.get(this.env.FILES.idFromName(code)).list() : []);
    }
    const table = url.searchParams.get("table") || "", { key, columns } = TABLES[table] || {};
    if (!columns) return fail(400, "unknown table");
    if (what === "export") {
      // Page by page, each continuing after the last key of the one before.
      const after = JSON.parse(url.searchParams.get("after") || "null"), keys = columns.slice(0, key).join();
      const rows = [], from = after ? `WHERE (${keys}) > (${after.map(() => "?").join()})` : "";
      let size = 0, more = false;
      for (const r of this.sql.exec(`SELECT ${columns.join()} FROM ${table} ${from} ORDER BY ${keys} LIMIT 1000`, ...(after || []))) {
        rows.push(columns.map(c => r[c]));
        size += r.data ? r.data.length : 100;
        if ((more = rows.length === 1000 || size > 4e6)) break;
      }
      return json({ rows, more });
    }
    if (what !== "import" || request.method !== "POST") return fail(404, "not found");
    const rows = await request.json(), put = `INSERT OR REPLACE INTO ${table} (${columns.join()}) VALUES (${columns.map(() => "?").join()})`;
    this.ctx.storage.transactionSync(() => {
      if (url.searchParams.has("clear")) this.sql.exec(`DELETE FROM ${table}`);
      for (const r of rows) this.sql.exec(put, ...r);
    });
    return json({ rows: rows.length });
  }
}

/** An answer made while it is being sent. */
function inPieces(parts, change) {
  const utf8 = new TextEncoder();
  const body = new ReadableStream({
    type: "bytes",
    pull(out) {
      const { value, done } = parts.next();
      if (done) { out.close(); out.byobRequest?.respond(0); } else if (value) out.enqueue(utf8.encode(change(value))); else return this.pull(out);
    },
    cancel() { parts.return(); },
  });
  return new Response(body, { headers: { "Content-Type": "application/json" } });
}

/** What backups contain. The first [key] columns are the primary key. */
export const TABLES = {
  users: { key: 1, columns: ["id", "google_sub", "email", "name", "avatar", "created_at", "updated_at"] },
  refresh_tokens: { key: 1, columns: ["token_hash", "user_id", "expires_at", "created_at"] },
  boards: { key: 1, columns: ["code", "title", "created_at", "updated_at", "view_code"] },
  board_pages: { key: 2, columns: ["code", "key", "pos", "width", "height", "template", "paper", "infinite", "bg", "deleted", "updated_at", "changed_at"] },
  board_items: { key: 2, columns: ["code", "id", "page", "data", "deleted", "updated_at", "changed_at"] },
  board_members: { key: 2, columns: ["code", "uid", "name", "avatar", "last_open"] },
  item_history: { key: 3, columns: ["code", "until", "id", "page", "data", "deleted", "at"] },
  page_history: { key: 3, columns: ["code", "until", "key", "data", "deleted", "at"] },
  history_start: { key: 1, columns: ["at"] },
  card_reviews: { key: 3, columns: ["code", "uid", "card", "state"] },
};
