// Moves NoteTaker's data between the PostgreSQL server on this computer and the one on Cloudflare.
//   node data.mjs push <url>         copy everything from here to there, then compare
//   node data.mjs compare <url>      only compare
//   node data.mjs pull <url> <dir>   save everything from there as files (a backup)
// Needs ADMIN_TOKEN (the same secret as on the server), API_KEY, and for push/compare DATABASE_URL
// and UPLOADS (the folder with the images).
import { spawnSync } from "node:child_process";
import { mkdirSync, readFileSync, readdirSync, writeFileSync, existsSync } from "node:fs";
import { gzipSync } from "node:zlib";
import { canon } from "./src/boards.js";
const [what, url, dir] = process.argv.slice(2);
const { ADMIN_TOKEN, API_KEY, DATABASE_URL, UPLOADS } = process.env;
if (!["push", "compare", "pull"].includes(what) || !url || !ADMIN_TOKEN || !API_KEY) { console.error("usage: see the top of data.mjs"); process.exit(2); }

const us = c => `(extract(epoch from ${c}) * 1000000)::bigint`;
const TABLES = {
  users: `id, google_sub, email, name, avatar, ${us("created_at")}, ${us("updated_at")} from auth.users`,
  refresh_tokens: `token_hash, user_id, ${us("expires_at")}, ${us("created_at")} from auth.refresh_tokens`,
  boards: `code, title, ${us("created_at")}, ${us("updated_at")}, view_code from boards`,
  board_pages: `code, key, pos, width, height, template, paper, infinite::int, bg, deleted::int, ${us("updated_at")}, ${us("coalesce(changed_at, updated_at)")} from board_pages`,
  board_items: `code, id, page, data, deleted::int, ${us("updated_at")}, ${us("coalesce(changed_at, updated_at)")} from board_items`,
  board_members: `code, uid, name, avatar, ${us("last_open")} from board_members`,
  item_history: `code, id, ${us("until")}, page, data, deleted::int, ${us("at")} from item_history`,
  page_history: `code, key, ${us("until")}, data, deleted::int, ${us("at")} from page_history`,
  history_start: `${us("at")} from history_start`,
  card_reviews: `code, uid, card, state from card_reviews`,
};
const JSON_COLUMN = { board_items: 3, item_history: 4, page_history: 3, card_reviews: 3 };

function psql(query) {
  const r = spawnSync("psql", [DATABASE_URL, "-XAtq", "-v", "ON_ERROR_STOP=1", "-c", query], { encoding: "utf8", maxBuffer: 2 ** 30 });
  if (r.status !== 0) throw new Error(r.stderr);
  return r.stdout.split("\n").filter(Boolean);
}
async function ask(path, options = {}) {
  const r = await fetch(url + path, { ...options, headers: { Authorization: "Bearer " + ADMIN_TOKEN, ...options.headers } });
  if (!r.ok) throw new Error(`${path}: ${r.status} ${await r.text()}`);
  return r;
}
const rpc = async (fn, args) => (await ask("/rest/v1/rpc/" + fn, { method: "POST", headers: { apikey: API_KEY, Authorization: "" }, body: JSON.stringify(args) })).json();

function here(table) {
  const [columns, from] = TABLES[table].split(/ from (?=\S+$)/);
  return psql(`select json_build_array(${columns})::text from ${from}`).map(line => {
    const row = JSON.parse(line), j = JSON_COLUMN[table];
    if (j !== undefined) row[j] = canon(row[j]);
    return row;
  });
}
async function there(table) {
  const rows = [];
  for (;;) {
    const part = await (await ask(`/admin/export?table=${table}&after=${rows.length}`)).json();
    rows.push(...part);
    if (part.length < 500) return rows;
  }
}
const images = () => !UPLOADS || !existsSync(UPLOADS) ? [] : readdirSync(UPLOADS, { withFileTypes: true }).filter(d => d.isDirectory())
  .flatMap(d => readdirSync(`${UPLOADS}/${d.name}`).filter(f => !f.startsWith(".")).map(f => `${d.name}/${f}`));

async function push() {
  for (const table of Object.keys(TABLES)) {
    const rows = here(table);
    let part = [], size = 0, first = true;
    const flush = async () => {
      await ask(`/admin/import?table=${table}${first ? "&clear" : ""}`, { method: "POST", body: JSON.stringify(part) });
      part = []; size = 0; first = false;
    };
    for (const r of rows) {
      const n = JSON.stringify(r).length;
      if (part.length >= 500 || size + n > 3e6) await flush();
      part.push(r); size += n;
    }
    await flush();
    console.log(`${table}: ${rows.length} rows`);
  }
  const known = new Set(psql("select code from boards"));
  let n = 0;
  for (const path of images()) {
    if (!known.has(path.split("/")[0])) continue; // its notebook no longer exists
    await ask("/storage/v1/object/nt-files/" + path, { method: "POST", headers: { apikey: API_KEY, Authorization: "", "x-upsert": "true" }, body: readFileSync(`${UPLOADS}/${path}`) });
    n++;
  }
  console.log(`images: ${n}`);
}

async function compare() {
  let bad = 0;
  const check = (name, ok) => { if (!ok) bad++; console.log(`${ok ? "same     " : "DIFFERENT"}  ${name}`); };
  for (const table of Object.keys(TABLES)) {
    const text = rows => rows.map(r => JSON.stringify(r)).sort();
    const a = text(here(table)), b = text(await there(table));
    check(`${table} (${a.length})`, a.length === b.length && a.every((x, i) => x === b[i]));
  }
  // What the apps actually receive.
  const clean = s => canon({ title: s.title, pages: s.pages, items: [...s.items].sort((a, b) => a.id < b.id ? -1 : 1) });
  const codes = psql("select code from boards order by code");
  for (const [i, code] of codes.entries()) {
    const [line] = psql(`select nt_state('${code}')::text`), state = JSON.parse(line);
    check(`notebook ${i + 1} (${state.items.length} items)`, clean(state) === clean(await rpc("nt_state", { p_code: code })));
  }
  for (const path of images()) {
    if (!codes.includes(path.split("/")[0])) continue;
    const got = Buffer.from(await (await ask("/storage/v1/object/public/nt-files/" + path)).arrayBuffer());
    if (!got.equals(readFileSync(`${UPLOADS}/${path}`))) check("image " + path.split("/")[1], false);
  }
  console.log(bad ? `${bad} DIFFERENT` : "EVERYTHING IS THE SAME");
  process.exitCode = bad ? 1 : 0;
}

async function pull() {
  mkdirSync(dir, { recursive: true });
  for (const table of [...Object.keys(TABLES), "image_bytes"]) {
    const rows = await there(table);
    writeFileSync(`${dir}/${table}.jsonl.gz`, gzipSync(rows.map(r => JSON.stringify(r)).join("\n")));
    console.log(`${table}: ${rows.length} rows`);
    if (table !== "boards") continue;
    for (const [code] of rows) for (const f of await (await ask(`/admin/files?board=${code}`)).json()) {
      mkdirSync(`${dir}/uploads/${code}`, { recursive: true });
      writeFileSync(`${dir}/uploads/${code}/${f.name}`, Buffer.from(await (await ask(`/storage/v1/object/public/nt-files/${code}/${f.name}`)).arrayBuffer()));
    }
  }
}
if (what === "pull" && !dir) { console.error("pull needs a folder"); process.exit(2); }
await { push, compare, pull }[what]();
