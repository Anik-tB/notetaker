// Sign-in with Google and NoteTaker's own sessions. See server/auth.go.
import { UserError, allowedOrigin, fail, json, randomHex } from "./http.js";
import { signInPage } from "./signin.js";

export const SCHEMA = `
CREATE TABLE IF NOT EXISTS users (
  id TEXT PRIMARY KEY, google_sub TEXT UNIQUE NOT NULL, email TEXT NOT NULL, name TEXT NOT NULL, avatar TEXT NOT NULL,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS refresh_tokens (
  token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL, expires_at INTEGER NOT NULL, created_at INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS refresh_tokens_user ON refresh_tokens (user_id);
`;

const HOUR = 3600, SESSION_US = 30 * 24 * 3600 * 1e6;
const utf8 = new TextEncoder();
const seconds = () => Math.floor(Date.now() / 1000);

export function b64(bytes) {
  let s = "";
  for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}
const unb64 = s => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/")), c => c.charCodeAt(0));
const readJSON = s => JSON.parse(new TextDecoder().decode(unb64(s)));
const writeJSON = v => b64(utf8.encode(JSON.stringify(v)));
const sha256 = async s => [...new Uint8Array(await crypto.subtle.digest("SHA-256", utf8.encode(s)))].map(b => b.toString(16).padStart(2, "0")).join("");

export class Auth {
  constructor(sql, env) {
    sql.exec(SCHEMA);
    this.sql = sql; this.env = env;
    this.certs = { keys: new Map(), until: 0 };
  }

  key() {
    if (!this.env.JWT_SECRET) throw new Error("JWT_SECRET is not set");
    return this.hmac ??= crypto.subtle.importKey("raw", utf8.encode(this.env.JWT_SECRET), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
  }
  async sign(s) { return b64(await crypto.subtle.sign("HMAC", await this.key(), utf8.encode(s))); }
  async signed(s, sig) { try { return await crypto.subtle.verify("HMAC", await this.key(), unb64(sig), utf8.encode(s)); } catch { return false; } }

  async makeToken(user) {
    const now = seconds();
    const body = writeJSON({ alg: "HS256", typ: "JWT" }) + "." +
      writeJSON({ sub: user.id, email: user.email, role: "authenticated", user_metadata: user.user_metadata, iat: now, exp: now + HOUR });
    return body + "." + await this.sign(body);
  }

  /** The signed-in user of a token, null for the public key, undefined when it isn't valid. */
  async verify(token) {
    if (!token || token === this.env.API_KEY) return null;
    const [head, body, sig, more] = token.split(".");
    if (!sig || more !== undefined || !await this.signed(head + "." + body, sig)) return undefined;
    try {
      const claims = readJSON(body);
      return claims.sub && claims.exp > seconds() ? claims : undefined;
    } catch { return undefined; }
  }
  bearer(header) { return this.verify(header?.startsWith("Bearer ") ? header.slice(7).trim() : ""); }

  // ---------------------------------------------------------------- Google

  async googleKey(kid) {
    if (this.certs.until < Date.now() || !this.certs.keys.has(kid)) {
      try {
        const r = await fetch(this.env.GOOGLE_CERTS_URL || "https://www.googleapis.com/oauth2/v3/certs");
        if (!r.ok) throw new Error("google certs HTTP " + r.status);
        const keys = new Map();
        for (const k of (await r.json()).keys)
          if (k.kty === "RSA" && k.kid) keys.set(k.kid, await crypto.subtle.importKey("jwk", { kty: "RSA", n: k.n, e: k.e }, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]));
        const age = Number(/max-age=(\d+)/.exec(r.headers.get("Cache-Control") || "")?.[1]);
        this.certs = { keys, until: Date.now() + (age > 60 ? age : 1800) * 1000 };
      } catch (e) { if (!this.certs.keys.has(kid)) throw e; }
    }
    const key = this.certs.keys.get(kid);
    if (!key) throw new UserError("unknown google signing key", 401);
    return key;
  }

  async verifyGoogle(token, nonce) {
    const no = msg => { throw new UserError(msg, 401); };
    const [head, body, sig, more] = String(token || "").split(".");
    if (!sig || more !== undefined) no("malformed google id_token");
    let h, c;
    try { h = readJSON(head); c = readJSON(body); } catch { no("unreadable google token"); }
    if (h.alg !== "RS256" || !h.kid) no("unsupported google token algorithm");
    let good = false;
    const key = await this.googleKey(h.kid);
    try { good = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, unb64(sig), utf8.encode(head + "." + body)); } catch { /* not a signature */ }
    if (!good) no("invalid google token signature");
    if (c.iss !== "https://accounts.google.com" && c.iss !== "accounts.google.com") no("invalid google token issuer");
    if (!this.env.GOOGLE_CLIENT_ID || c.aud !== this.env.GOOGLE_CLIENT_ID) no("google token audience mismatch");
    if (!(c.exp > seconds() - 30)) no("google token expired");
    if (!c.sub) no("missing google subject");
    if (nonce && c.nonce !== nonce && c.nonce !== await sha256(nonce)) no("google token nonce mismatch");
    return c;
  }

  // ---------------------------------------------------------------- sessions

  async session(user) {
    const access_token = await this.makeToken(user), refresh_token = "nt_rt_" + randomHex(32), now = Date.now() * 1000;
    this.sql.exec("INSERT INTO refresh_tokens (token_hash, user_id, expires_at, created_at) VALUES (?, ?, ?, ?)", await sha256(refresh_token), user.id, now + SESSION_US, now);
    return { access_token, token_type: "bearer", expires_in: HOUR, expires_at: seconds() + HOUR, refresh_token, user };
  }

  signIn(g) {
    const name = (g.name || "").trim() || (g.email || "").split("@")[0], now = Date.now() * 1000;
    const [{ id }] = this.sql.exec(`INSERT INTO users (id, google_sub, email, name, avatar, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT (google_sub) DO UPDATE SET email = excluded.email, name = excluded.name, avatar = excluded.avatar, updated_at = excluded.updated_at
      RETURNING id`, crypto.randomUUID(), g.sub, g.email || "", name, g.picture || "", now, now).toArray();
    return this.session(userOf({ id, email: g.email || "", name, avatar: g.picture || "" }));
  }

  async refresh(token) {
    const hash = await sha256(token);
    const [old] = this.sql.exec("DELETE FROM refresh_tokens WHERE token_hash = ? RETURNING user_id, expires_at", hash).toArray();
    if (!old || old.expires_at < Date.now() * 1000) throw new UserError("invalid or expired refresh_token", 401);
    const [u] = this.sql.exec("SELECT id, email, name, avatar FROM users WHERE id = ?", old.user_id).toArray();
    if (!u) throw new UserError("user not found", 401);
    return this.session(userOf(u));
  }

  prune() { this.sql.exec("DELETE FROM refresh_tokens WHERE expires_at < ?", Date.now() * 1000); }

  // ---------------------------------------------------------------- requests

  async makeState(to) {
    const s = writeJSON({ r: to, e: seconds() + 600, n: randomHex(8) });
    return s + "." + await this.sign("oauth:" + s);
  }
  async readState(state, self) {
    const [s, sig] = String(state || "").split(".");
    if (sig && await this.signed("oauth:" + s, sig)) {
      const { r, e } = readJSON(s);
      if (e >= seconds() && allowedRedirect(r, self)) return r;
    }
    throw new UserError("invalid oauth state");
  }

  async handle(request, url) {
    const path = url.pathname.slice("/auth/v1/".length), q = url.searchParams;
    const method = ["token", "logout", "gsi"].includes(path) ? "POST" : "GET";
    if (request.method !== method) return fail(405, "method not allowed");
    if (["token", "user", "logout"].includes(path) && request.headers.get("apikey") !== this.env.API_KEY) return fail(401, "invalid apikey");
    const callback = url.origin + "/auth/v1/callback", secret = this.env.GOOGLE_CLIENT_SECRET;

    switch (path) {
      case "authorize": {
        if (q.get("provider") !== "google") return fail(400, "unsupported provider");
        const to = (q.get("redirect_to") || url.origin + "/").split("#")[0];
        if (!allowedRedirect(to, url.origin)) return fail(400, "disallowed redirect_to");
        const state = await this.makeState(to);
        if (!secret) return signInPage(state, this.env.GOOGLE_CLIENT_ID);
        return redirect("https://accounts.google.com/o/oauth2/v2/auth?" + new URLSearchParams({
          client_id: this.env.GOOGLE_CLIENT_ID, redirect_uri: callback, response_type: "code", scope: "openid email profile", state, prompt: "select_account",
        }));
      }
      case "callback": {
        const to = await this.readState(q.get("state"), url.origin);
        const back = msg => redirect(to + "#" + new URLSearchParams({ error: "auth_error", error_description: msg }));
        if (q.get("error")) return back(q.get("error_description") || q.get("error"));
        if (!q.get("code") || !secret) return back("missing authorization code");
        const r = await fetch("https://oauth2.googleapis.com/token", { method: "POST", body: new URLSearchParams({
          code: q.get("code"), client_id: this.env.GOOGLE_CLIENT_ID, client_secret: secret, redirect_uri: callback, grant_type: "authorization_code",
        }) });
        const t = await r.json().catch(() => ({}));
        if (!r.ok || !t.id_token) return back(t.error_description || "google token exchange rejected");
        try { return redirect(to + "#" + fragment(await this.signIn(await this.verifyGoogle(t.id_token)))); } catch (e) {
          if (e instanceof UserError) return back(e.message);
          throw e;
        }
      }
      case "gsi": {
        const b = await request.json().catch(() => ({}));
        const to = await this.readState(b.state, url.origin);
        return json({ redirect_url: to + "#" + fragment(await this.signIn(await this.verifyGoogle(b.credential))) });
      }
      case "token": {
        const b = await request.json().catch(() => null), grant = q.get("grant_type");
        if (!b) return fail(400, "invalid request body");
        if (grant === "refresh_token") return b.refresh_token ? json(await this.refresh(String(b.refresh_token))) : fail(400, "missing refresh_token");
        if (grant !== "id_token") return fail(400, "unsupported grant_type");
        if (b.provider && b.provider !== "google") return fail(400, "unsupported provider");
        return json(await this.signIn(await this.verifyGoogle(b.id_token, b.nonce)));
      }
      case "user": {
        const c = await this.bearer(request.headers.get("Authorization"));
        return c ? json({ id: c.sub, email: c.email, user_metadata: c.user_metadata }) : fail(401, "invalid or missing token");
      }
      case "logout": {
        const c = await this.bearer(request.headers.get("Authorization"));
        if (c) this.sql.exec("DELETE FROM refresh_tokens WHERE user_id = ?", c.sub);
        return new Response(null, { status: 204 });
      }
    }
    return fail(404, "not found");
  }
}

const userOf = u => ({ id: u.id, email: u.email, user_metadata: { full_name: u.name, name: u.name, avatar_url: u.avatar, picture: u.avatar } });
const redirect = to => new Response(null, { status: 302, headers: { Location: to, "Cache-Control": "no-store" } });
const fragment = s => new URLSearchParams({
  access_token: s.access_token, refresh_token: s.refresh_token, expires_in: s.expires_in, expires_at: s.expires_at, token_type: "bearer",
}).toString();

function allowedRedirect(to, self) {
  try { const u = new URL(to); return /^https?:$/.test(u.protocol) && allowedOrigin(u.origin, self); } catch { return false; }
}
