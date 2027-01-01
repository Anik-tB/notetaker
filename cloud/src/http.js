// Small helpers shared by all parts of the server.

export const json = (data, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { "Content-Type": "application/json" } });

export const fail = (status, msg, headers = {}) =>
  new Response(JSON.stringify({ message: msg, msg, error_description: msg }), {
    status, headers: { "Content-Type": "application/json", ...headers },
  });

/** An error whose message the client may see. */
export class UserError extends Error {
  constructor(message, status = 400) { super(message); this.status = status; }
}

export const isViewCode = code => code.startsWith("v-");

export function randomHex(bytes) {
  return [...crypto.getRandomValues(new Uint8Array(bytes))].map(b => b.toString(16).padStart(2, "0")).join("");
}

export function allowedOrigin(origin, self) {
  if (!origin) return false;
  if (origin === self) return true;
  try { return ["localhost", "127.0.0.1"].includes(new URL(origin).hostname); } catch { return false; }
}

/** Who sent the request; one home usually has a whole IPv6 /64. */
export function clientAddr(headers) {
  const ip = headers.get("CF-Connecting-IP") || "unknown";
  if (!ip.includes(":") || ip.includes(".")) return ip;
  const [head, tail] = ip.split("::");
  const a = head ? head.split(":") : [], b = tail ? tail.split(":") : [];
  if (tail !== undefined) while (a.length + b.length < 8) a.push("0");
  return [...a, ...b].slice(0, 4).map(x => x.replace(/^0+(?=.)/, "")).join(":") + "::/64";
}

const BOARD = /^[a-zA-Z0-9_-]{6,64}$/, FILE = /^[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,127}$/;

export function objectPath(prefix, path) {
  const [board, file, more] = path.slice(prefix.length).split("/");
  return more === undefined && BOARD.test(board) && FILE.test(file || "") && !file.includes("..") ? { board, file } : null;
}
