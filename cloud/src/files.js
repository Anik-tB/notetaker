// The images of one notebook. An object may hold 1 GB on the free plan, so each notebook has its own.
import { DurableObject } from "cloudflare:workers";

const MAX_FILE = 15 * 1024 * 1024, MAX_NOTEBOOK = 900e6, CHUNK = 1.5 * 1024 * 1024;

/** What the file really is; its name and the Content-Type header could say anything. */
export function imageType(b) {
  const is = (at, ...bytes) => bytes.every((x, i) => b[at + i] === x);
  if (is(0, 0xff, 0xd8, 0xff)) return "image/jpeg";
  if (is(0, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) return "image/png";
  if (is(0, 0x52, 0x49, 0x46, 0x46) && is(8, 0x57, 0x45, 0x42, 0x50, 0x56, 0x50)) return "image/webp";
  return null;
}

/** The whole body, or null as soon as it turns out to be too big. */
async function readAll(body) {
  const parts = [];
  let size = 0;
  for await (const part of body || []) {
    size += part.byteLength;
    if (size > MAX_FILE) return null;
    parts.push(part);
  }
  const data = new Uint8Array(size);
  let at = 0;
  for (const p of parts) { data.set(p, at); at += p.byteLength; }
  return data;
}

export class Files extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    // Made on the first write, so that asking for a file that isn't there stores nothing.
    this.ready = this.sql.exec("SELECT 1 FROM sqlite_master WHERE name = 'chunk'").toArray().length > 0;
  }

  async fetch(request) {
    const url = new URL(request.url), name = url.pathname.slice(1);
    if (request.method === "PUT") return Response.json(this.write(name, await readAll(request.body), url.searchParams.get("replace") === "true"));
    const f = this.read(name);
    if (!f) return new Response(null, { status: 404 });
    return new Response(request.method === "HEAD" ? null : f.data, { headers: { "Content-Type": f.type, "Content-Length": String(f.size) } });
  }

  write(name, data, replace) {
    if (!data) return { status: 413, msg: "file exceeds 15 MB limit" };
    const type = imageType(data);
    if (!type) return { status: 415, msg: "only jpeg, png, and webp images are allowed" };
    if (!this.ready) {
      this.sql.exec(`
        CREATE TABLE IF NOT EXISTS file (name TEXT PRIMARY KEY, type TEXT NOT NULL, size INTEGER NOT NULL, at INTEGER NOT NULL) WITHOUT ROWID;
        CREATE TABLE IF NOT EXISTS chunk (name TEXT NOT NULL, n INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY (name, n));`);
      this.ready = true;
    }
    const [old] = this.sql.exec("SELECT size FROM file WHERE name = ?", name).toArray();
    if (old && !replace) return { status: 409, msg: "object already exists" };
    if (this.sql.databaseSize + data.length > MAX_NOTEBOOK) return { status: 413, msg: "this notebook has reached its storage limit" };
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM chunk WHERE name = ?", name);
      for (let n = 0, at = 0; at < data.length; n++, at += CHUNK)
        this.sql.exec("INSERT INTO chunk (name, n, data) VALUES (?, ?, ?)", name, n, data.slice(at, at + CHUNK).buffer);
      this.sql.exec("INSERT OR REPLACE INTO file (name, type, size, at) VALUES (?, ?, ?, ?)", name, type, data.length, Date.now());
    });
    return { added: data.length - (old ? old.size : 0) };
  }

  read(name) {
    if (!this.ready) return null;
    const [f] = this.sql.exec("SELECT type, size FROM file WHERE name = ?", name).toArray();
    if (!f) return null;
    const data = new Uint8Array(f.size);
    let at = 0;
    for (const c of this.sql.exec("SELECT data FROM chunk WHERE name = ? ORDER BY n", name)) { data.set(new Uint8Array(c.data), at); at += c.data.byteLength; }
    return { type: f.type, size: f.size, data: data.buffer };
  }

  list() {
    return this.ready ? this.sql.exec("SELECT name, size FROM file ORDER BY name").toArray() : [];
  }
}
