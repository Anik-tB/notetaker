// The Cloudflare server must answer like the PostgreSQL one. Both get the same random changes, and
// every answer is compared; then sign-in, images and limits are checked on the Cloudflare one.
//   OLD=http://127.0.0.1:8787 NEW=http://localhost:8790 node tests/server.mjs
import { createHmac, createSign, generateKeyPairSync, createHash, randomUUID } from "node:crypto";
import { createServer } from "node:http";
import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, readdirSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { gunzipSync } from "node:zlib";
const { OLD, NEW, API_KEY: KEY, JWT_SECRET, ADMIN_TOKEN } = process.env;
const results = [], sleep = ms => new Promise(r => setTimeout(r, ms));
const check = (name, ok, info = "") => { results.push(!!ok); console.log(`${ok ? "PASS" : "FAIL"}  ${name}  ${ok ? "" : info}`); };
const sorted = v => Array.isArray(v) ? v.map(sorted) : v && typeof v === "object" ? Object.fromEntries(Object.keys(v).sort().map(k => [k, sorted(v[k])])) : v;
const same = (a, b) => JSON.stringify(sorted(a)) === JSON.stringify(sorted(b));
const call = (base, fn, args, headers = {}) => fetch(`${base}/rest/v1/rpc/${fn}`, { method: "POST", headers: { apikey: KEY, "Content-Type": "application/json", ...headers }, body: JSON.stringify(args) });
async function rpc(base, fn, args, headers) { const r = await call(base, fn, args, headers); return { status: r.status, body: await r.json().catch(() => null) }; }
const both = (fn, args, headers) => Promise.all([rpc(OLD, fn, args, headers), rpc(NEW, fn, args, headers)]);
const byId = s => s && { title: s.title, pages: s.pages, items: [...s.items].sort((a, b) => a.id < b.id ? -1 : 1) };

let seed = 7;
const rnd = n => { seed = (seed * 1103515245 + 12345) % 2147483648; return Math.floor(seed / 65536) % n; };
const b64 = v => Buffer.from(typeof v === "string" ? v : JSON.stringify(v)).toString("base64url");
function token(sub, name, exp = 3600) {
  const body = b64({ alg: "HS256", typ: "JWT" }) + "." + b64({ sub, email: name + "@example.com", user_metadata: { full_name: name, avatar_url: "http://pic/" + name }, exp: Math.floor(Date.now() / 1000) + exp });
  return "Bearer " + body + "." + createHmac("sha256", JWT_SECRET).update(body).digest("base64url");
}

{ // 1. the same changes, in the same order
  const left = 300 - (Date.now() / 1000) % 300;
  if (left < 60) await sleep(left * 1000 + 500); // versions are cut every 5 minutes: don't straddle one
  const code = "parity" + randomUUID().slice(0, 8);
  await both("nt_create_board", { p_code: code, p_title: "Parity" });
  const item = () => ({ id: "i" + rnd(60), page: "p" + rnd(4), data: [
    { t: "ink", c: -16777216, s: 4.5, p: Array.from({ length: 30 }, () => rnd(9999) / 10) },
    { t: "text", v: 'ক খ "quoted" \\ \n 😀 ' + rnd(5), x: rnd(100), b: { z: 1, a: [{ y: null, x: false }] } }, { t: "card", q: "q", a: "a" }][rnd(3)] });
  const moments = [];
  let wrong = 0, first = "", oldWrong = 0, newWrong = 0;
  for (let i = 0; i < 400; i++) {
    const k = rnd(20);
    let fn = "nt_apply", args = { p_code: code };
    if (k < 12) { const put = new Map(Array.from({ length: 1 + rnd(5) }, item).map(x => [x.id, x])); args.p_put = [...put.values()]; args.p_del = Array.from({ length: rnd(4) }, () => "i" + rnd(60)); }
    else if (k < 13) { args.p_del = Array.from({ length: 30 }, (_, j) => "i" + j); }
    else if (k < 17) { fn = "nt_pages"; args.p_put = [{ key: "p" + rnd(4), pos: rnd(50), w: 1240, h: 1000 + rnd(900), tpl: rnd(2) ? "GRID" : undefined, paper: rnd(3) - 1, inf: !rnd(2), bg: rnd(3) ? undefined : "http://x/" + rnd(3) }]; }
    else if (k < 18) { fn = "nt_pages"; args.p_del = ["p" + rnd(4)]; }
    else if (k < 19) { fn = "nt_rename_board"; args.p_title = rnd(3) ? "  Title " + rnd(9) + " " : "   "; }
    else if (moments.length > 5) { fn = "nt_restore"; const m = moments[rnd(moments.length)]; args = m; }
    const [a, b] = Array.isArray(args) ? await Promise.all([rpc(OLD, fn, { p_code: code, p_at: args[0] }), rpc(NEW, fn, { p_code: code, p_at: args[1] })]) : await both(fn, args);
    const [x, y] = await both("nt_state", { p_code: code });
    if (a.status !== b.status || !same(byId(x.body), byId(y.body))) { wrong++; first ||= `step ${i} ${fn}: ${JSON.stringify(a)} / ${JSON.stringify(b)}`; }
    if (fn === "nt_restore") { // against what each server itself said back then
      const items = st => JSON.stringify(sorted(byId(st).items)), m = moments.find(m => m[0] === args[0]);
      if (items(x.body) !== items(m[2])) oldWrong++;
      if (items(y.body) !== items(m[3])) newWrong++;
    }
    moments.push([x.body.now, y.body.now, x.body, y.body]);
  }
  check("going back gives exactly what was there", newWrong + oldWrong === 0, `wrong: ${newWrong}, PostgreSQL: ${oldWrong}`);
  check("400 random changes give the same notebook every time", wrong === 0, `${wrong} differ, first: ${first}`);

  let bad = 0;
  for (let i = 0; i < moments.length; i += 7) {
    const [x, y] = await Promise.all([rpc(OLD, "nt_version", { p_code: code, p_at: moments[i][0] }), rpc(NEW, "nt_version", { p_code: code, p_at: moments[i][1] })]);
    const order = s => byId({ ...s, pages: [...s.pages].sort((a, b) => a.key < b.key ? -1 : 1) });
    if (!same(order(x.body), order(y.body))) bad++;
  }
  check("old versions are the same", bad === 0, `${bad} differ`);
  const [v, w] = await both("nt_versions", { p_code: code });
  const shape = l => l.map(e => [e.changes, e.removed]);
  check("the list of versions is the same", v.body.length > 3 && same(shape(v.body), shape(w.body)), JSON.stringify([shape(v.body), shape(w.body)]).slice(0, 600));
  const mid = moments[390];
  const [s, t] = await Promise.all([rpc(OLD, "nt_state", { p_code: code, p_since: mid[0] }), rpc(NEW, "nt_state", { p_code: code, p_since: mid[1] })]);
  check("only what changed since the last sync is sent", s.body.items.length > 0 && same(byId(s.body), byId(t.body)), `${s.body.items.length} / ${t.body.items.length}`);
  check("times can be read by the clients", !Number.isNaN(Date.parse(t.body.now.replace(/(\.\d{3})\d+/, "$1"))) && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{6}\+00:00$/.test(t.body.now), t.body.now);
  const early = new Date(Date.now() - 864e5 * 40).toISOString();
  const no = await both("nt_restore", { p_code: code, p_at: early });
  check("a version that is too old is refused", no.every(r => r.status === 400) && no[0].body.message === no[1].body.message, JSON.stringify(no));
  const odd = [["nt_apply", { p_code: "nosuchboard1", p_put: [] }], ["nt_pages", { p_code: "nosuchboard1" }], ["nt_state", { p_code: "nosuchboard1" }], ["nt_board", { p_code: "nosuchboard1" }],
    ["nt_apply", { p_code: code, p_put: [{ id: "x" }] }], ["nt_create_board", { p_code: "short", p_title: "x" }], ["nt_pages", { p_code: code, p_put: [{ key: "z" }] }], ["nt_nothing", {}], ["nt_version", { p_code: code }], ["nt_restore", { p_code: code }]];
  const answers = await Promise.all(odd.map(([f, a]) => both(f, a)));
  check("mistakes get the same answer", answers.every(([a, b]) => a.status === b.status && (a.status !== 200 || same(a.body, b.body))), answers.map(([a, b], i) => `${odd[i][0]} ${a.status}/${b.status}`).join(", "));

  // members and personal reviews
  const A = { Authorization: token("11111111-1111-1111-1111-111111111111", "ana") }, B = { Authorization: token("22222222-2222-2222-2222-222222222222", "bo") };
  await both("nt_join", { p_code: code }, A); await both("nt_join", { p_code: code }, B);
  const bare = r => r.body.map(({ updated, opened, ...b }) => b);
  const [m, n] = await both("nt_my_boards", {}, A);
  check("my notebooks and the people in them", m.body.length === 1 && same(bare(m), bare(n)) && n.body[0].people[0].name === "bo", JSON.stringify([m.body, n.body]));
  await both("nt_apply", { p_code: code, p_put: [{ id: "card1", page: "p0", data: { t: "card", q: "q" } }] });
  for (const r of [{ card1: { t: 5, iv: 1 }, i1: { t: 5 }, gone: { t: 1 } }, { card1: { t: 4, iv: 9 } }, { card1: { t: 6, iv: 3 } }]) await both("nt_review", { p_code: code, p_reviews: r }, A);
  const [q, r] = await both("nt_reviews", { p_code: code }, A), [q2, r2] = await both("nt_reviews", { p_code: code }, B);
  check("flashcard reviews are personal and the later one wins", r.body.card1?.iv === 3 && same(q.body.card1, r.body.card1) && same(q2.body, r2.body) && same(r2.body, {}), JSON.stringify([q.body, r.body]));
  await both("nt_leave_board", { p_code: code }, A);
  check("leaving a notebook", (await rpc(NEW, "nt_my_boards", {}, A)).body.length === 0);
  check("an expired or made-up token is refused", (await rpc(NEW, "nt_my_boards", {}, { Authorization: token("x", "x", -10) })).status === 401 && (await rpc(NEW, "nt_my_boards", {}, { Authorization: A.Authorization.slice(0, -4) + "AAAA" })).status === 401);
  check("nothing works without the key", (await fetch(`${NEW}/rest/v1/rpc/nt_state`, { method: "POST", body: "{}" })).status === 401);
}

{ // 2. sign-in with Google, against a stand-in for Google's keys
  const { publicKey, privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const certs = createServer((_, res) => res.end(JSON.stringify({ keys: [{ ...publicKey.export({ format: "jwk" }), kid: "k1", alg: "RS256" }] }))).listen(8799);
  const google = (claims = {}, kid = "k1") => {
    const body = b64({ alg: "RS256", kid }) + "." + b64({ iss: "https://accounts.google.com", aud: process.env.GOOGLE_CLIENT_ID, sub: "g1", email: "ana@example.com", name: "Ana", picture: "http://pic", exp: Math.floor(Date.now() / 1000) + 600, ...claims });
    return body + "." + createSign("RSA-SHA256").update(body).sign(privateKey, "base64url");
  };
  const auth = (path, body, headers = {}) => fetch(`${NEW}/auth/v1/${path}`, { method: body ? "POST" : "GET", redirect: "manual", headers: { apikey: KEY, "Content-Type": "application/json", ...headers }, body: body && JSON.stringify(body) });
  const signIn = (t, nonce) => auth("token?grant_type=id_token", { provider: "google", id_token: t, nonce });
  const nonce = "n-123", s = await (await signIn(google({ nonce: createHash("sha256").update(nonce).digest("hex") }), nonce)).json();
  check("signing in gives a session", s.access_token && s.refresh_token?.startsWith("nt_rt_") && s.user.user_metadata.full_name === "Ana", JSON.stringify(s));
  const me = await (await auth("user", null, { Authorization: "Bearer " + s.access_token })).json();
  check("the session is accepted", me.id === s.user.id && me.email === "ana@example.com");
  const t = google(), forged = t.slice(0, -6) + (t.endsWith("AAAAAA") ? "BBBBBB" : "AAAAAA");
  const bad = await Promise.all([forged, google({ aud: "someone-else" }), google({ exp: 1000 }), google({ iss: "evil" }), google({}, "k2"), "x.y.z", ""].map(x => signIn(x).then(r => r.status)));
  check("other tokens are refused", bad.every(x => x === 401), bad.join()); check("a wrong nonce is refused", (await signIn(google({ nonce: "a" }), "b")).status === 401);
  const next = await (await auth("token?grant_type=refresh_token", { refresh_token: s.refresh_token })).json();
  check("a session can be renewed once", next.user?.id === s.user.id && (await auth("token?grant_type=refresh_token", { refresh_token: s.refresh_token })).status === 401);
  const again = await (await signIn(google({ name: "Ana B" }))).json();
  check("signing in again is the same person", again.user.id === s.user.id && again.user.user_metadata.name === "Ana B");
  await auth("logout", {}, { Authorization: "Bearer " + next.access_token });
  check("signing out ends the session", (await auth("token?grant_type=refresh_token", { refresh_token: next.refresh_token })).status === 401);
  check("sign-in only returns to this site", (await auth("authorize?provider=google&redirect_to=https://evil.example/")).status === 400 && (await auth(`authorize?provider=google&redirect_to=${NEW}/`)).status === 200);
  certs.close();
}

{ // 3. images
  const code = "images" + randomUUID().slice(0, 8);
  await rpc(NEW, "nt_create_board", { p_code: code, p_title: "x" });
  const jpg = Buffer.alloc(5e6, 7); jpg.set([0xff, 0xd8, 0xff, 0xe0]); for (let i = 4; i < jpg.length; i += 997) jpg[i] = i % 251;
  const put = (path, body, headers = {}) => fetch(`${NEW}/storage/v1/object/nt-files/${path}`, { method: "POST", headers: { apikey: KEY, ...headers }, body }).then(r => r.status);
  const get = path => fetch(`${NEW}/storage/v1/object/public/nt-files/${path}`);
  check("a 5 MB image is stored", await put(`${code}/a.jpg`, jpg) === 200);
  const r = await get(`${code}/a.jpg`), data = Buffer.from(await r.arrayBuffer());
  check("and comes back exactly", data.equals(jpg) && r.headers.get("content-type") === "image/jpeg" && r.headers.get("cache-control").includes("immutable"));
  const got = [await put(`${code}/a.jpg`, jpg), await put(`${code}/a.jpg`, jpg.subarray(0, 999), { "x-upsert": "true" }), await put(`${code}/big.jpg`, Buffer.concat([jpg, jpg, jpg, jpg])), await put(`${code}/x.svg`, "<svg>"), await put(`${code}/../x.png`, jpg), await put("nosuchboard1/a.jpg", jpg), (await get(`${code}/none.jpg`)).status, (await get(`${code}/..%2fa.jpg`)).status];
  check("everything else is refused", got.join() === "409,200,413,415,400,404,404,404", got.join());
  check("a replaced image is the new one", (await (await get(`${code}/a.jpg`)).arrayBuffer()).byteLength === 999);
  const view = (await rpc(NEW, "nt_view_link", { p_code: code, p_on: true })).body, v = await get(`${view}/a.jpg`);
  check("the view link shows images, until it is turned off", v.status === 200 && v.headers.get("cache-control").startsWith("private") && await rpc(NEW, "nt_view_link", { p_code: code, p_on: false }) && (await get(`${view}/a.jpg`)).status === 404);
}

{ // 4. moving data
  const admin = (path, t, body) => fetch(`${NEW}/admin/${path}`, { method: body ? "POST" : "GET", headers: { Authorization: "Bearer " + t }, body: body && JSON.stringify(body) });
  check("the admin door needs its token", (await admin("export?table=boards", "x".repeat(40))).status === 404 && (await fetch(`${NEW}/admin/export?table=boards`)).status === 404);
  const boards = (await (await admin("export?table=boards", ADMIN_TOKEN)).json()).rows;
  check("data can be taken out and put back", boards.length >= 2 && (await (await admin("import?table=boards", ADMIN_TOKEN, boards)).json()).rows === boards.length && same(boards, (await (await admin("export?table=boards", ADMIN_TOKEN)).json()).rows));

  // A backup, a mistake, and the backup put back: everything is there again, images too.
  const tmp = mkdtempSync(join(tmpdir(), "nt-")), run = (...a) => { const r = spawnSync("node", ["data.mjs", ...a], { encoding: "utf8" }); return r.status === 0 ? r.stdout : "FAILED " + r.stderr; };
  const files = d => readdirSync(d, { recursive: true }).filter(f => statSync(join(d, f)).isFile()).sort();
  const text = d => files(d).map(f => f + " " + (f.endsWith(".gz") ? gunzipSync(readFileSync(join(d, f))) : readFileSync(join(d, f))).toString("base64")).join("\n");
  const code = "backup" + randomUUID().slice(0, 8);
  await rpc(NEW, "nt_create_board", { p_code: code, p_title: "b" }); await rpc(NEW, "nt_pages", { p_code: code, p_put: [{ key: "p", pos: 0, w: 1, h: 1 }] });
  for (let i = 0; i < 2500; i += 500) await rpc(NEW, "nt_apply", { p_code: code, p_put: Array.from({ length: 500 }, (_, j) => ({ id: "s" + (i + j), page: "p", data: { t: "ink", p: [i, j], s: "x".repeat(j === 7 ? 1e6 : 900) } })) });
  await fetch(`${NEW}/storage/v1/object/nt-files/${code}/a.jpg`, { method: "POST", headers: { apikey: KEY }, body: new Uint8Array(2e6).fill(1).with(0, 0xff).with(1, 0xd8).with(2, 0xff) });
  const one = run("pull", NEW, join(tmp, "1"));
  await rpc(NEW, "nt_apply", { p_code: code, p_del: Array.from({ length: 2500 }, (_, i) => "s" + i) }); await rpc(NEW, "nt_rename_board", { p_code: code, p_title: "oops" });
  const back = run("load", NEW, join(tmp, "1")), two = run("pull", NEW, join(tmp, "2"), join(tmp, "1"));
  check("a backup can be put back completely", !/FAILED/.test(one + back + two) && text(join(tmp, "1")) === text(join(tmp, "2")) && (await rpc(NEW, "nt_state", { p_code: code })).body.items.length === 2500, (one + back + two).slice(0, 800));
  check("unchanged images take no extra room in the next backup", statSync(join(tmp, "2/uploads", code, "a.jpg")).nlink === 2);
  rmSync(tmp, { recursive: true });
}
const ok = results.every(Boolean);
console.log(ok ? "ALL PASSED" : "SOME FAILED");
process.exit(ok ? 0 : 1);
