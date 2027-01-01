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
async function open(c, prep, pages = 1) {
  const ctx = await browser.newContext({ viewport: { width: 1000, height: 800 }, serviceWorkers: "block" });
  const p = await ctx.newPage();
  p.on("pageerror", e => check("no page errors", false, e.message));
  if (prep) await prep(p);
  await p.goto(SITE + "/#" + c);
  await p.waitForFunction(n => window.__nt && __nt.state().live && __nt.state().pages === n, pages, { timeout: 15000 });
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
  check("restoring brings it back for everyone", await until(a, 12, 5000) >= 0 && await until(b, 12, 3000) >= 0, `a=${await count(a)} b=${await count(b)}`);
  const after = (await rpc("nt_state", { p_code: c })).items.map(i => i.id + JSON.stringify(i.data)).sort().join();
  check("exactly as it was", after === before);
}
{ // 7. a link on page 1 goes to page 3, for writers and viewers
  const c = await board();
  await rpc("nt_pages", { p_code: c, p_put: [2, 3].map(i => ({ key: "page" + i, pos: i, w: 1240, h: 1754, tpl: "BLANK", paper: -1, inf: false })), p_del: [] });
  const a = await open(c, null, 3), b = await open(await rpc("nt_view_link", { p_code: c, p_on: true }), null, 3);
  const label = p => p.textContent("#page-label").then(t => t.trim());
  await a.click("#more-btn"); await a.click('[data-mact="pagelink"]');
  await a.selectOption("#pl-page", "page3"); await a.fill("#pl-text", "Chapter 3"); await sleep(400); await shot(a, "link-new"); await a.click('[data-a="ok"]');
  await b.waitForFunction(() => __nt.count("plink") === 1, null, { timeout: 5000 });
  await sleep(500); await shot(a, "page-link");
  const mid = { x: 500, y: 400 };
  await b.mouse.click(mid.x, mid.y); await sleep(900);
  check("a viewer's click on a page link opens the page", (await label(b)).startsWith("3"), await label(b));
  await a.mouse.dblclick(mid.x, mid.y); await sleep(900);
  check("a double click opens it while selecting", (await label(a)).startsWith("3"), await label(a));
}
{ // 8. flashcards: make one from handwriting, study it, find it again after a reload
  const c = await board(), a = await open(c);
  await draw(a, 300);
  await a.keyboard.press("v"); await a.keyboard.press("Control+a"); await a.waitForSelector('[data-sel="card"]');
  await a.click('[data-sel="card"]');
  await a.click('[data-a="ok"]');
  check("a card needs a question", (await a.textContent("#fc-err")).includes("question"));
  await a.fill("#fc-q", "What is this line?"); await sleep(400); await shot(a, "card-new");
  check("nothing covers the card dialog", !await a.isVisible("#selbar") && await a.isVisible("#fc-pic canvas"));
  await a.click('[data-a="ok"]');
  await sleep(1200);
  const v = await rpc("nt_view_link", { p_code: c, p_on: true }), b = await open(v);
  const openCards = async p => { await p.click("#menu-btn"); await p.click('[data-act="cards"]'); await p.waitForSelector(".fc-row"); };
  await openCards(a); await sleep(400); await shot(a, "cards");
  await a.click('[data-a="due"]');
  await a.keyboard.press("Space"); await sleep(300); await shot(a, "card-study");
  check("the answer shows the handwriting", await a.locator(".fc-answer canvas").count() === 1);
  await a.keyboard.press("1");
  check("a card that was wrong comes back", (await a.textContent("#fc-stage")).includes("What is this line?"));
  await a.keyboard.press("Space"); await a.keyboard.press("3");
  check("then the review is done", (await a.textContent("#fc-stage")).includes("All done"));
  await a.click('[data-a="end"]'); await a.reload(); await a.waitForFunction(() => window.__nt && __nt.state().live); await sleep(800);
  await openCards(a);
  check("it is remembered after a reload", (await a.textContent(".fc-row small")) === "in 1 day", await a.textContent(".fc-row small"));
  await openCards(b);
  check("viewers can study but not edit", await b.locator('[data-a="due"]').count() === 1 && await b.locator('[data-a="edit"],[data-a="new"],[data-a="del"]').count() === 0);
  const ivs = await a.evaluate(() => { let r = null, t = Date.now(); const o = []; for (const g of [2, 2, 2, 2, 0, 2, 3]) { r = __nt.nextReview(r, g, t); o.push(r.iv); t += r.iv * 864e5; } return o.join(); });
  check("intervals grow, and start again after a mistake", ivs === "1,3,8,20,0,1,4", ivs);
}
{ // 9. a notebook too big for localStorage (5 MB): what couldn't be sent before a reload is not lost
  const c = await board();
  const ink = i => ({ id: "b" + i, page: "page1", data: { t: "ink", k: 0, c: -16777216, s: 2, p: Array.from({ length: 800 }, (_, j) => j % 4 === 2 ? 0.5 : j % 4 === 3 ? j : 900 + (i * 7 + j) % 300 + 0.25) } });
  for (let i = 0; i < 1500; i += 150) await rpc("nt_apply", { p_code: c, p_put: Array.from({ length: 150 }, (_, j) => ink(i + j)), p_del: [] });
  const a = await open(c);
  await draw(a, 300); await sleep(2000);
  const strokes = async () => (await rpc("nt_state", { p_code: c })).items.filter(i => !i.id.startsWith("b"));
  const before = await strokes();
  let down = true;
  await a.route(/nt_apply/, r => down ? r.abort() : r.continue());
  await a.keyboard.press("v"); await a.mouse.click(390, 302); await sleep(200);
  await a.mouse.move(390, 302); await a.mouse.down(); await a.mouse.move(420, 330); await a.mouse.move(450, 352); await a.mouse.up();
  await sleep(300); await a.keyboard.press("Escape");
  await a.keyboard.press("p"); await draw(a, 500); await sleep(1500);
  check("the edits are waiting", before.length === 1 && await a.evaluate(() => __nt.state().outbox) === 2, `${before.length} ${await a.evaluate(() => __nt.state().outbox)}`);
  down = false;
  await a.reload(); await a.waitForFunction(() => window.__nt && __nt.state().live, null, { timeout: 20000 }); await sleep(3500);
  const after = await strokes(), moved = after.find(i => i.id === before[0].id);
  check("a stroke drawn while the server was away is saved after a reload", after.length - (moved ? 1 : 0) === 1, `${after.length} strokes`);
  check("a stroke moved meanwhile is kept, and moved", !!moved && JSON.stringify(moved.data) !== JSON.stringify(before[0].data), moved ? "not moved" : "it was DELETED");
  check("nothing else was touched", (await rpc("nt_state", { p_code: c })).items.length === 1500 + after.length && await count(a) === 1500 + after.length, `${await count(a)}`);
}
await browser.close();
const ok = results.every(Boolean);
console.log(ok ? "ALL PASSED" : "SOME FAILED");
process.exit(ok ? 0 : 1);
