// The front door: serves config.js, moves images in and out, and passes everything else to the store.
// It does next to no work itself, because the free plan gives it 10 ms of CPU time per request.
import { allowedOrigin, clientAddr, fail, isViewCode, json, objectPath } from "./http.js";

export { Store } from "./store.js";
export { Files } from "./files.js";

const PUBLIC = "/storage/v1/object/public/nt-files/", UPLOAD = "/storage/v1/object/nt-files/";
const MAX_FILE = 15 * 1024 * 1024;
const near = { locationHint: "apac" }; // only matters when an object is first made

const store = env => env.STORE.get(env.STORE.idFromName("main"), near);
const files = (env, board) => env.FILES.get(env.FILES.idFromName(board), near);

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/config.js") return config(url, env);
    // A WebSocket answer must go back untouched; the store checks its origin itself.
    if (request.headers.get("Upgrade") === "websocket") return store(env).fetch(request);

    let res;
    if (request.method === "OPTIONS") res = new Response(null, { status: 204 });
    else if (url.pathname.startsWith(PUBLIC)) res = await download(request, env, url);
    else if (url.pathname.startsWith(UPLOAD)) res = await upload(request, env, url);
    else res = await store(env).fetch(request);

    res = new Response(res.body, res);
    const origin = request.headers.get("Origin");
    if (allowedOrigin(origin, url.origin)) {
      res.headers.set("Access-Control-Allow-Origin", origin);
      res.headers.append("Vary", "Origin");
    }
    res.headers.set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
    res.headers.set("Access-Control-Allow-Headers", "apikey, authorization, content-type, x-upsert, x-client-info");
    res.headers.set("Access-Control-Max-Age", "86400");
    return res;
  },
};

// The website and the Pad app read the server's address from here: this very site, unless API_URL says otherwise.
function config(url, env) {
  const body = `window.NT_CONFIG = {
  SUPABASE_URL: ${JSON.stringify(env.API_URL || url.origin)},
  SUPABASE_KEY: ${JSON.stringify(env.API_KEY)},
  GOOGLE_CLIENT_ID: ${JSON.stringify(env.GOOGLE_CLIENT_ID)},
};
`;
  return new Response(body, { headers: { "Content-Type": "text/javascript; charset=utf-8", "Cache-Control": "no-store, max-age=0" } });
}

async function download(request, env, url) {
  if (request.method !== "GET" && request.method !== "HEAD") return fail(405, "method not allowed");
  const at = objectPath(PUBLIC, url.pathname);
  if (!at) return fail(404, "not found");
  let board = at.board, cache = "public, max-age=31536000, immutable";
  if (isViewCode(board)) {
    board = await store(env).resolveView(board);
    if (!board) return fail(404, "not found");
    cache = "private, max-age=86400"; // no shared cache may outlive the link
  }
  // Passed on as a stream, as are uploads: holding a big image here would use up the CPU time.
  const res = await files(env, board).fetch("https://files/" + at.file, { method: request.method });
  if (!res.ok) return fail(404, "not found");
  return new Response(res.body, { headers: { ...Object.fromEntries(res.headers), "Cache-Control": cache, "X-Content-Type-Options": "nosniff" } });
}

async function upload(request, env, url) {
  if (request.method !== "POST" && request.method !== "PUT") return fail(405, "method not allowed");
  const at = objectPath(UPLOAD, url.pathname);
  const length = request.headers.has("Content-Length") ? Number(request.headers.get("Content-Length")) : MAX_FILE;
  if (length > MAX_FILE) return fail(413, "file exceeds 15 MB limit");
  const no = await store(env).mayUpload({
    key: request.headers.get("apikey"), auth: request.headers.get("Authorization"),
    board: at && at.board, file: at && at.file, size: length, addr: clientAddr(request.headers),
  });
  if (no) return fail(no.status, no.msg, no.headers);
  const replace = (request.headers.get("x-upsert") || "").toLowerCase() === "true";
  const done = await (await files(env, at.board).fetch(`https://files/${at.file}?replace=${replace}`, { method: "PUT", body: request.body })).json();
  if (done.status) return fail(done.status, done.msg);
  await store(env).noteStored(at.board, done.added);
  return json({ Key: `nt-files/${at.board}/${at.file}` });
}
