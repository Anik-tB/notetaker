// Two real browsers writing in one shared notebook, against a real server and database.
// Run by .github/workflows/tests.yml; each block is a way live sync has failed before.
import { chromium } from "playwright";
const { API_KEY: KEY, API_URL: API = "http://127.0.0.1:8787", SITE_URL: SITE = "http://localhost:8080" } = process.env;
const sleep = ms => new Promise(r => setTimeout(r, ms));
const key = () => Math.random().toString(36).slice(2, 12).padEnd(12, "x");
const rpc = (fn, a) => fetch(`${API}/rest/v1/rpc/${fn}`, { method: "POST", headers: { apikey: KEY, "Content-Type": "application/json" }, body: JSON.stringify(a) }).then(async r => { if (!r.ok) throw new Error(await r.text()); return r.json(); });
const browser = await chromium.launch({ channel: "chrome" }); // the runner has Chrome: nothing to download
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
const shot = (p, name) => p.screenshot({ path: `screenshots/${name}.png` });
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
{ // 5. a view-only link shows everything live, changes nothing and never gives the edit code away
  const c = await board(), a = await open(c);
  await a.click("#share"); await a.click('[data-a="view-on"]');
  const link = await a.inputValue("#view-url"), v = link.split("#")[1];
  await shot(a, "share");
  await a.click('[data-a="close"]');
  const seen = [];
  const b = await open(v, p => {
    p.on("websocket", ws => ws.on("framereceived", f => seen.push(String(f.payload))));
    p.on("response", async r => { if (r.url().startsWith(API)) seen.push(`${r.status()} ${r.url()}`, await r.text().catch(() => "")); });
  });
  const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
  await fetch(`${API}/storage/v1/object/nt-files/${c}/pic.png`, { method: "POST", headers: { apikey: KEY, "Content-Type": "image/png" }, body: png });
  await rpc("nt_apply", { p_code: c, p_put: [{ id: "pic", page: "page1", data: { t: "img", x0: 100, y0: 480, x1: 300, y1: 680, u: `${API}/storage/v1/object/public/nt-files/${c}/pic.png` } }], p_del: [] });
  await draw(a, 300);
  check("a viewer sees ink live", await until(b, 1, 4000) >= 0);
  await b.waitForFunction(() => __nt.count("img") === 1, null, { timeout: 5000 }).catch(() => { });
  await sleep(1000);
  const pics = seen.filter(s => /^\d+ http.*\/nt-files\//.test(s));
  check("a viewer gets images", await b.evaluate(() => __nt.count("img")) === 1 && pics.some(u => u.startsWith("200 ") && u.endsWith(`/nt-files/${v}/pic.png`)), pics.join(" ") || "no image was requested");
  await shot(b, "viewer");
  await b.keyboard.press("p"); await draw(b, 400);
  await b.keyboard.press("Control+a"); await b.keyboard.press("Delete"); await b.keyboard.press("Control+z");
  await b.mouse.dblclick(500, 500); await b.keyboard.type("hello");
  await sleep(1000);
  const s = await rpc("nt_state", { p_code: c, p_since: null });
  check("a viewer can't change anything", s.items.length === 2 && await count(a) === 1 && await count(b) === 1 && await b.evaluate(() => __nt.texts().length) === 0);
  const refused = await Promise.all(["nt_apply", "nt_pages", "nt_rename_board", "nt_create_board", "nt_view_link"].map(f => rpc(f, { p_code: v, p_title: "x", p_on: true }).then(() => false, () => true)));
  check("the server refuses a viewer's changes", refused.every(Boolean), refused.join());
  check("the edit code never reaches a viewer", seen.length > 5 && !seen.some(x => x.includes(c)), `${seen.length} messages checked`);
  await a.click("#share"); await a.click('[data-a="view-off"]');
  const ended = await b.waitForSelector("text=This link was turned off", { timeout: 8000 }).then(() => true, () => false);
  check("turning the link off ends it at once", ended && await rpc("nt_state", { p_code: v }) === null);
  await shot(b, "turned-off");
}
{ // 6. everything was erased by mistake: look at the version before it, then bring it back for everyone
  const c = await board(), a = await open(c), b = await open(c);
  const ink = i => ({ id: "s" + i, page: "page1", data: { t: "ink", k: 0, c: -16777216, s: 4, p: [100, 200 + i * 30, 50, 400, 210 + i * 30, 50] } });
  await rpc("nt_apply", { p_code: c, p_put: Array.from({ length: 12 }, (_, i) => ink(i)), p_del: [] });
  await until(b, 12, 4000);
  const before = (await rpc("nt_state", { p_code: c })).items.map(i => i.id + JSON.stringify(i.data)).sort().join();
  await rpc("nt_apply", { p_code: c, p_put: [], p_del: Array.from({ length: 12 }, (_, i) => "s" + i) });
  check("everything is erased for both", await until(a, 0, 4000) >= 0 && await until(b, 0, 4000) >= 0);
  await a.click("#menu-btn"); await a.click('[data-act="history"]');
  await a.waitForSelector(".hist-item:nth-of-type(2)");
  await a.click(".hist-item:nth-of-type(2)");
  await a.waitForFunction(() => __nt.previewing(), null, { timeout: 5000 });
  check("the version before the mistake is listed", await count(a) === 12);
  await shot(a, "history");
  await draw(b, 600); await sleep(600);
  await a.keyboard.press("p"); await draw(a, 700);
  check("looking at it changes nothing for the others", await count(a) === 12 && await count(b) === 1);
  await a.click("#preview-back");
  check("back to now shows what happened meanwhile", await until(a, 1, 4000) >= 0 && !await a.evaluate(() => __nt.previewing()));
  await draw(a, 650);
  check("writing works again afterwards", await until(b, 2, 4000) >= 0);
  await sleep(1000);
  await a.click("#menu-btn"); await a.click('[data-act="history"]');
  await a.waitForSelector(".hist-item:nth-of-type(2)");
  await a.click(".hist-item:nth-of-type(2)");
  await a.waitForFunction(() => __nt.previewing(), null, { timeout: 5000 });
  await a.click("#preview-restore"); await a.click('[data-a="ok"]');
  check("restoring brings it back for everyone", await until(a, 12, 5000) >= 0 && await until(b, 12, 5000) >= 0);
  const after = (await rpc("nt_state", { p_code: c })).items.map(i => i.id + JSON.stringify(i.data)).sort().join();
  check("exactly as it was", after === before);
}
await browser.close();
const ok = results.every(Boolean);
console.log(ok ? "ALL PASSED" : "SOME FAILED");
process.exit(ok ? 0 : 1);
