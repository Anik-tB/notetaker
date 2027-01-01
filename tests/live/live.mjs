// Two real browsers writing in one shared notebook, against a real server and database.
// Run by .github/workflows/tests.yml; each block is a way live sync has failed before.
import { chromium } from "playwright";
const { API_KEY: KEY, API_URL: API = "http://127.0.0.1:8787", SITE_URL: SITE = "http://localhost:8080" } = process.env;
const sleep = ms => new Promise(r => setTimeout(r, ms));
const key = () => Math.random().toString(36).slice(2, 12).padEnd(12, "x");
const rpc = (fn, a) => fetch(`${API}/rest/v1/rpc/${fn}`, { method: "POST", headers: { apikey: KEY, "Content-Type": "application/json" }, body: JSON.stringify(a) }).then(async r => { if (!r.ok) throw new Error(await r.text()); return r.json(); });
const browser = await chromium.launch();
const results = [];
const check = (name, ok, info = "") => { results.push(ok); console.log(`${ok ? "PASS" : "FAIL"}  ${name}  ${info}`); };

async function board() {
  const c = key();
  await rpc("nt_create_board", { p_code: c, p_title: "CI" });
  await rpc("nt_pages", { p_code: c, p_put: [{ key: "page1", pos: 0, w: 1240, h: 1754, tpl: "BLANK", paper: -1, inf: false }], p_del: [] });
  return c;
}
async function open(c, prep) {
  const ctx = await browser.newContext({ viewport: { width: 1000, height: 800 }, serviceWorkers: "block" });
  const p = await ctx.newPage();
  p.on("pageerror", e => check("no page errors", false, e.message));
  if (prep) await prep(p);
  await p.goto(SITE + "/#" + c);
  await p.waitForFunction(() => window.__nt && __nt.state().live && __nt.state().pages === 1, null, { timeout: 15000 });
  await sleep(600);
  return p;
}
const count = p => p.evaluate(() => __nt.count("ink"));
async function draw(p, y) {
  await p.mouse.move(300, y); await p.mouse.down();
  for (let i = 1; i <= 15; i++) await p.mouse.move(300 + i * 15, y + (i % 3) * 5);
  await p.mouse.up();
}
async function until(p, n, ms) {
  const t = Date.now();
  while (Date.now() - t < ms) { if (await count(p) === n) return Date.now() - t; await sleep(4); }
  return -1;
}

{ // 1. two people writing
  const c = await board(), a = await open(c), b = await open(c);
  const times = [];
  for (let i = 1; i <= 8; i++) { await draw(i % 2 ? a : b, 250 + i * 40); times.push(await until(i % 2 ? b : a, i, 4000)); }
  check("strokes reach the other person", times.every(t => t >= 0), `ms after pen up: ${times.join(" ")}`);
  await sleep(1500);
  const s = await rpc("nt_state", { p_code: c, p_since: null });
  check("everything is saved", s.items.length === 8 && await count(a) === 8 && await count(b) === 8);
}
{ // 2. A's socket is dead but still looks open; saving over HTTP works
  let dead = false;
  const c = await board(), b = await open(c);
  const a = await open(c, p => p.routeWebSocket(/realtime/, ws => {
    const s = ws.connectToServer();
    ws.onMessage(m => { if (!dead) s.send(m); });
    s.onMessage(m => { if (!dead) ws.send(m); });
  }));
  dead = true;
  await draw(a, 300);
  const t = await until(b, 1, 9000);
  check("an edit sent into a dead socket still arrives", t >= 0, t >= 0 ? `after ${t} ms` : "never arrived in 9 s");
}
{ // 3. a stroke that was just undone must not come back when the other side re-reads the database
  let slow = false;
  const c = await board(), b = await open(c);
  const a = await open(c, p => p.route(/nt_apply/, async r => { if (slow && r.request().method() === "POST") await sleep(2000); await r.continue(); }));
  await draw(a, 300); await until(b, 1, 3000); await sleep(900);
  slow = true;
  await a.keyboard.press("Control+z");
  await until(b, 0, 3000);
  await rpc("nt_rename_board", { p_code: c, p_title: "CI 2" });
  const ws = new WebSocket(`${API.replace(/^http/, "ws")}/realtime/v1/websocket?apikey=${KEY}`);
  await new Promise(r => ws.onopen = r);
  const send = (event, payload, ref) => ws.send(JSON.stringify({ topic: "realtime:nt-" + c, event, payload, ref, join_ref: "1" }));
  send("phx_join", {}, "1"); await sleep(200);
  send("broadcast", { type: "broadcast", event: "sync", payload: { u: "x" } }, "2");
  let back = false;
  for (let i = 0; i < 40; i++) { if (await count(b) !== 0) back = true; await sleep(25); }
  check("an undone stroke does not reappear", !back);
  await sleep(8000);
  check("both sides end up the same", await count(a) === 0 && await count(b) === 0, `a=${await count(a)} b=${await count(b)}`);
}
{ // 4. images go only into notebooks that exist
  const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
  const put = (c, body) => fetch(`${API}/storage/v1/object/nt-files/${c}/${key()}.png`, { method: "POST", headers: { apikey: KEY, "Content-Type": "image/png" }, body }).then(r => r.status);
  const c = await board(), got = [await put(c, png), await put("nosuchboard1", png), await put(c, "<html></html>")];
  check("uploads are checked", got.join() === "200,404,415", got.join());
}
await browser.close();
const ok = results.every(Boolean);
console.log(ok ? "ALL PASSED" : "SOME FAILED");
process.exit(ok ? 0 : 1);
