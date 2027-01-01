// Shown when there is no GOOGLE_CLIENT_SECRET: Google's own sign-in button.
const quote = v => JSON.stringify(v).replace(/</g, "\\u003c");

export const signInPage = (state, clientID) => new Response(`<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Sign in · NoteTaker</title>
<script src="https://accounts.google.com/gsi/client" async defer></script>
<style>
  body{margin:0;min-height:100vh;display:grid;place-items:center;font-family:system-ui,sans-serif;background:#111318;color:#eef1f6}
  .card{background:#1b1f27;border:1px solid #2c3240;border-radius:16px;padding:28px 32px;text-align:center;max-width:340px;width:90%;box-shadow:0 20px 50px rgba(0,0,0,.4)}
  h2{margin:0 0 8px;font-size:20px} p{margin:0 0 20px;color:#9aa3b2;font-size:14px}
  #btn{display:flex;justify-content:center} #err{color:#f87171;font-size:13px;margin-top:14px}
</style></head><body>
<div class="card">
  <h2>Sign in to NoteTaker</h2>
  <p>Continue with your Google account</p>
  <div id="btn"></div>
  <div id="err"></div>
</div>
<script>
const STATE = ${quote(state)};
const CLIENT_ID = ${quote(clientID)};
window.onload = () => {
  if (!window.google || !google.accounts || !google.accounts.id) {
    document.getElementById("err").textContent = "Could not load Google Sign-In.";
    return;
  }
  google.accounts.id.initialize({
    client_id: CLIENT_ID,
    callback: async (res) => {
      try {
        const r = await fetch("/auth/v1/gsi", {
          method: "POST",
          headers: {"Content-Type": "application/json"},
          body: JSON.stringify({credential: res.credential, state: STATE})
        });
        const j = await r.json();
        if (!r.ok) throw new Error(j.msg || "Sign-in failed");
        location.replace(j.redirect_url);
      } catch (e) {
        document.getElementById("err").textContent = e.message;
      }
    }
  });
  google.accounts.id.renderButton(document.getElementById("btn"), {theme:"outline",size:"large",shape:"pill",width:260});
};
</script></body></html>`, { headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" } });
