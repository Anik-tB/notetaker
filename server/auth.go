package main

import (
	"context"
	"crypto"
	"crypto/hmac"
	"crypto/rsa"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

type UserMetadata struct {
	FullName  string `json:"full_name"`
	Name      string `json:"name"`
	AvatarURL string `json:"avatar_url"`
	Picture   string `json:"picture"`
}

type AuthUser struct {
	ID           string       `json:"id"`
	Email        string       `json:"email"`
	UserMetadata UserMetadata `json:"user_metadata"`
}

type JWTClaims struct {
	Sub          string       `json:"sub"`
	Email        string       `json:"email"`
	Role         string       `json:"role"`
	UserMetadata UserMetadata `json:"user_metadata"`
	Iat          int64        `json:"iat"`
	Exp          int64        `json:"exp"`
}

type SessionResponse struct {
	AccessToken  string   `json:"access_token"`
	TokenType    string   `json:"token_type"`
	ExpiresIn    int64    `json:"expires_in"`
	ExpiresAt    int64    `json:"expires_at"`
	RefreshToken string   `json:"refresh_token"`
	User         AuthUser `json:"user"`
}

type GoogleCertCache struct {
	mu        sync.RWMutex
	keys      map[string]*rsa.PublicKey
	expiresAt time.Time
	client    *http.Client
}

func newGoogleCertCache() *GoogleCertCache {
	return &GoogleCertCache{
		keys:   make(map[string]*rsa.PublicKey),
		client: &http.Client{Timeout: 10 * time.Second},
	}
}

type googleJWKS struct {
	Keys []struct {
		Kid string `json:"kid"`
		Kty string `json:"kty"`
		Alg string `json:"alg"`
		N   string `json:"n"`
		E   string `json:"e"`
	} `json:"keys"`
}

func (c *GoogleCertCache) getKey(ctx context.Context, kid string) (*rsa.PublicKey, error) {
	c.mu.RLock()
	k := c.keys[kid]
	fresh := time.Now().Before(c.expiresAt)
	c.mu.RUnlock()
	if k != nil && fresh {
		return k, nil
	}
	if err := c.refresh(ctx); err != nil {
		if k != nil {
			return k, nil
		}
		return nil, err
	}
	c.mu.RLock()
	k = c.keys[kid]
	c.mu.RUnlock()
	if k == nil {
		return nil, errors.New("unknown google signing key")
	}
	return k, nil
}

func (c *GoogleCertCache) refresh(ctx context.Context) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://www.googleapis.com/oauth2/v3/certs", nil)
	if err != nil {
		return err
	}
	resp, err := c.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("google certs HTTP %d", resp.StatusCode)
	}
	var jwks googleJWKS
	if err := json.NewDecoder(io.LimitReader(resp.Body, 512*1024)).Decode(&jwks); err != nil {
		return err
	}
	parsed := make(map[string]*rsa.PublicKey, len(jwks.Keys))
	for _, entry := range jwks.Keys {
		if entry.Kty != "RSA" || entry.Kid == "" {
			continue
		}
		nBytes, err1 := base64.RawURLEncoding.DecodeString(entry.N)
		eBytes, err2 := base64.RawURLEncoding.DecodeString(entry.E)
		if err1 != nil || err2 != nil || len(nBytes) == 0 || len(eBytes) == 0 {
			continue
		}
		var eInt int
		for _, b := range eBytes {
			eInt = (eInt << 8) | int(b)
		}
		if eInt <= 0 {
			continue
		}
		parsed[entry.Kid] = &rsa.PublicKey{
			N: new(big.Int).SetBytes(nBytes),
			E: eInt,
		}
	}
	ttl := 30 * time.Minute
	if cc := resp.Header.Get("Cache-Control"); cc != "" {
		for _, part := range strings.Split(cc, ",") {
			part = strings.TrimSpace(part)
			if strings.HasPrefix(part, "max-age=") {
				if sec, err := strconv.Atoi(strings.TrimPrefix(part, "max-age=")); err == nil && sec > 60 {
					ttl = time.Duration(sec) * time.Second
				}
			}
		}
	}
	c.mu.Lock()
	c.keys = parsed
	c.expiresAt = time.Now().Add(ttl)
	c.mu.Unlock()
	return nil
}

type googleIDClaims struct {
	Iss     string `json:"iss"`
	Aud     string `json:"aud"`
	Sub     string `json:"sub"`
	Email   string `json:"email"`
	Name    string `json:"name"`
	Picture string `json:"picture"`
	Nonce   string `json:"nonce"`
	Exp     int64  `json:"exp"`
}

func verifyGoogleIDToken(ctx context.Context, certs *GoogleCertCache, idToken, expectedAud, rawNonce string) (*googleIDClaims, error) {
	parts := strings.Split(idToken, ".")
	if len(parts) != 3 {
		return nil, errors.New("malformed google id_token")
	}
	hdrBytes, err := base64.RawURLEncoding.DecodeString(parts[0])
	if err != nil {
		return nil, errors.New("invalid google token header")
	}
	var hdr struct {
		Alg string `json:"alg"`
		Kid string `json:"kid"`
	}
	if err := json.Unmarshal(hdrBytes, &hdr); err != nil || hdr.Alg != "RS256" || hdr.Kid == "" {
		return nil, errors.New("unsupported google token algorithm")
	}
	pub, err := certs.getKey(ctx, hdr.Kid)
	if err != nil {
		return nil, err
	}
	sig, err := base64.RawURLEncoding.DecodeString(parts[2])
	if err != nil {
		return nil, errors.New("invalid google signature")
	}
	digest := sha256.Sum256([]byte(parts[0] + "." + parts[1]))
	if err := rsa.VerifyPKCS1v15(pub, crypto.SHA256, digest[:], sig); err != nil {
		return nil, errors.New("invalid google token signature")
	}
	payloadBytes, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil {
		return nil, errors.New("invalid google token payload")
	}
	var claims googleIDClaims
	if err := json.Unmarshal(payloadBytes, &claims); err != nil {
		return nil, errors.New("unreadable google token claims")
	}
	if claims.Iss != "https://accounts.google.com" && claims.Iss != "accounts.google.com" {
		return nil, errors.New("invalid google token issuer")
	}
	if expectedAud != "" && claims.Aud != expectedAud {
		return nil, errors.New("google token audience mismatch")
	}
	if claims.Exp <= time.Now().Unix()-30 {
		return nil, errors.New("google token expired")
	}
	if claims.Sub == "" {
		return nil, errors.New("missing google subject")
	}
	if rawNonce != "" {
		sum := sha256.Sum256([]byte(rawNonce))
		hashed := hex.EncodeToString(sum[:])
		if claims.Nonce != rawNonce && claims.Nonce != hashed {
			return nil, errors.New("google token nonce mismatch")
		}
	}
	return &claims, nil
}

func (s *Server) signJWT(claims JWTClaims) (string, error) {
	hdr, _ := json.Marshal(map[string]string{"alg": "HS256", "typ": "JWT"})
	body, err := json.Marshal(claims)
	if err != nil {
		return "", err
	}
	signingInput := base64.RawURLEncoding.EncodeToString(hdr) + "." + base64.RawURLEncoding.EncodeToString(body)
	mac := hmac.New(sha256.New, []byte(s.cfg.JWTSecret))
	mac.Write([]byte(signingInput))
	sig := base64.RawURLEncoding.EncodeToString(mac.Sum(nil))
	return signingInput + "." + sig, nil
}

func (s *Server) verifyJWT(token string) (*JWTClaims, error) {
	parts := strings.Split(token, ".")
	if len(parts) != 3 {
		return nil, errors.New("invalid jwt")
	}
	mac := hmac.New(sha256.New, []byte(s.cfg.JWTSecret))
	mac.Write([]byte(parts[0] + "." + parts[1]))
	expectedSig := mac.Sum(nil)
	gotSig, err := base64.RawURLEncoding.DecodeString(parts[2])
	if err != nil || !hmac.Equal(expectedSig, gotSig) {
		return nil, errors.New("invalid jwt signature")
	}
	body, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil {
		return nil, errors.New("invalid jwt payload")
	}
	var claims JWTClaims
	if err := json.Unmarshal(body, &claims); err != nil {
		return nil, errors.New("invalid jwt claims")
	}
	if claims.Exp <= time.Now().Unix() {
		return nil, errors.New("jwt expired")
	}
	if claims.Sub == "" {
		return nil, errors.New("jwt missing sub")
	}
	return &claims, nil
}

func (s *Server) signState(redirectTo string) string {
	payload, _ := json.Marshal(struct {
		R string `json:"r"`
		E int64  `json:"e"`
		N string `json:"n"`
	}{R: redirectTo, E: time.Now().Add(10 * time.Minute).Unix(), N: randomHex(8)})
	enc := base64.RawURLEncoding.EncodeToString(payload)
	mac := hmac.New(sha256.New, []byte(s.cfg.JWTSecret))
	mac.Write([]byte("oauth:" + enc))
	return enc + "." + base64.RawURLEncoding.EncodeToString(mac.Sum(nil))
}

func (s *Server) verifyState(state string) (string, error) {
	enc, sigB64, ok := strings.Cut(state, ".")
	if !ok {
		return "", errors.New("invalid oauth state")
	}
	mac := hmac.New(sha256.New, []byte(s.cfg.JWTSecret))
	mac.Write([]byte("oauth:" + enc))
	gotSig, err := base64.RawURLEncoding.DecodeString(sigB64)
	if err != nil || !hmac.Equal(mac.Sum(nil), gotSig) {
		return "", errors.New("invalid oauth state signature")
	}
	raw, err := base64.RawURLEncoding.DecodeString(enc)
	if err != nil {
		return "", errors.New("invalid oauth state payload")
	}
	var st struct {
		R string `json:"r"`
		E int64  `json:"e"`
	}
	if err := json.Unmarshal(raw, &st); err != nil || st.E < time.Now().Unix() {
		return "", errors.New("oauth state expired")
	}
	return st.R, nil
}

func hashToken(raw string) string {
	sum := sha256.Sum256([]byte(raw))
	return hex.EncodeToString(sum[:])
}

func upsertGoogleUser(ctx context.Context, db *pgxpool.Pool, g *googleIDClaims) (AuthUser, error) {
	name := strings.TrimSpace(g.Name)
	if name == "" {
		name = strings.Split(g.Email, "@")[0]
	}
	var uid string
	err := db.QueryRow(ctx, `
		INSERT INTO auth.users (google_sub, email, name, avatar, updated_at)
		VALUES ($1, $2, $3, $4, now())
		ON CONFLICT (google_sub) DO UPDATE
		  SET email = excluded.email,
		      name = excluded.name,
		      avatar = excluded.avatar,
		      updated_at = now()
		RETURNING id::text
	`, g.Sub, g.Email, name, g.Picture).Scan(&uid)
	if err != nil {
		return AuthUser{}, err
	}
	return AuthUser{
		ID:    uid,
		Email: g.Email,
		UserMetadata: UserMetadata{
			FullName:  name,
			Name:      name,
			AvatarURL: g.Picture,
			Picture:   g.Picture,
		},
	}, nil
}

func (s *Server) issueSession(ctx context.Context, u AuthUser) (SessionResponse, error) {
	now := time.Now().Unix()
	const ttl int64 = 3600
	exp := now + ttl
	accessToken, err := s.signJWT(JWTClaims{
		Sub:          u.ID,
		Email:        u.Email,
		Role:         "authenticated",
		UserMetadata: u.UserMetadata,
		Iat:          now,
		Exp:          exp,
	})
	if err != nil {
		return SessionResponse{}, err
	}
	refreshRaw := "nt_rt_" + randomHex(32)
	_, err = s.db.Exec(ctx, `
		INSERT INTO auth.refresh_tokens (token_hash, user_id, expires_at)
		VALUES ($1, $2::uuid, $3)
	`, hashToken(refreshRaw), u.ID, time.Now().Add(30*24*time.Hour))
	if err != nil {
		return SessionResponse{}, err
	}
	return SessionResponse{
		AccessToken:  accessToken,
		TokenType:    "bearer",
		ExpiresIn:    ttl,
		ExpiresAt:    exp,
		RefreshToken: refreshRaw,
		User:         u,
	}, nil
}

func (s *Server) isAllowedRedirect(raw string) bool {
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Host == "" {
		return false
	}
	origin := u.Scheme + "://" + u.Host
	if s.isAllowedOrigin(origin) {
		return true
	}
	host := u.Hostname()
	return host == "localhost" || host == "127.0.0.1"
}

func (s *Server) publicBaseURL(r *http.Request) string {
	if s.cfg.PublicURL != "" {
		return s.cfg.PublicURL
	}
	proto := r.Header.Get("X-Forwarded-Proto")
	if proto == "" {
		if r.TLS != nil {
			proto = "https"
		} else {
			proto = "http"
		}
	}
	return proto + "://" + r.Host
}

func sessionFragment(sess SessionResponse) string {
	q := url.Values{}
	q.Set("access_token", sess.AccessToken)
	q.Set("refresh_token", sess.RefreshToken)
	q.Set("expires_in", strconv.FormatInt(sess.ExpiresIn, 10))
	q.Set("expires_at", strconv.FormatInt(sess.ExpiresAt, 10))
	q.Set("token_type", "bearer")
	return q.Encode()
}

func redirectWithError(w http.ResponseWriter, r *http.Request, target, msg string) {
	q := url.Values{}
	q.Set("error", "auth_error")
	q.Set("error_description", msg)
	http.Redirect(w, r, target+"#"+q.Encode(), http.StatusFound)
}

func (s *Server) handleAuthorize(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if r.URL.Query().Get("provider") != "google" {
		http.Error(w, "unsupported provider", http.StatusBadRequest)
		return
	}
	redirectTo := r.URL.Query().Get("redirect_to")
	if redirectTo == "" {
		redirectTo = s.cfg.WebURL + "/"
	}
	redirectTo = strings.SplitN(redirectTo, "#", 2)[0]
	if !s.isAllowedRedirect(redirectTo) {
		http.Error(w, "disallowed redirect_to", http.StatusBadRequest)
		return
	}
	state := s.signState(redirectTo)

	if s.cfg.GoogleClientSecret != "" {
		callbackURL := s.publicBaseURL(r) + "/auth/v1/callback"
		v := url.Values{}
		v.Set("client_id", s.cfg.GoogleClientID)
		v.Set("redirect_uri", callbackURL)
		v.Set("response_type", "code")
		v.Set("scope", "openid email profile")
		v.Set("state", state)
		v.Set("prompt", "select_account")
		http.Redirect(w, r, "https://accounts.google.com/o/oauth2/v2/auth?"+v.Encode(), http.StatusFound)
		return
	}

	stateJS, _ := json.Marshal(state)
	clientIDJS, _ := json.Marshal(s.cfg.GoogleClientID)

	// Fallback when GOOGLE_CLIENT_SECRET is omitted: render Google Identity Services button.
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	fmt.Fprintf(w, `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Sign in · NoteTaker</title>
<script src="https://accounts.google.com/gsi/client" async defer></script>
<style>
  body{margin:0;min-height:100vh;display:grid;place-items:center;font-family:system-ui,sans-serif;background:#111318;color:#eef1f6}
  .card{background:#1b1f27;border:1px solid #2c3240;border-radius:16px;padding:28px 32px;text-align:center;max-width:340px;width:90%%;box-shadow:0 20px 50px rgba(0,0,0,.4)}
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
const STATE = %s;
const CLIENT_ID = %s;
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
</script></body></html>`, stateJS, clientIDJS)
}

func (s *Server) handleOAuthCallback(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	q := r.URL.Query()
	redirectTo, err := s.verifyState(q.Get("state"))
	if err != nil || !s.isAllowedRedirect(redirectTo) {
		http.Error(w, "invalid oauth state", http.StatusBadRequest)
		return
	}
	if errStr := q.Get("error"); errStr != "" {
		desc := q.Get("error_description")
		if desc == "" {
			desc = errStr
		}
		redirectWithError(w, r, redirectTo, desc)
		return
	}
	code := q.Get("code")
	if code == "" || s.cfg.GoogleClientSecret == "" {
		redirectWithError(w, r, redirectTo, "missing authorization code")
		return
	}

	form := url.Values{}
	form.Set("code", code)
	form.Set("client_id", s.cfg.GoogleClientID)
	form.Set("client_secret", s.cfg.GoogleClientSecret)
	form.Set("redirect_uri", s.publicBaseURL(r)+"/auth/v1/callback")
	form.Set("grant_type", "authorization_code")

	req, err := http.NewRequestWithContext(r.Context(), http.MethodPost, "https://oauth2.googleapis.com/token", strings.NewReader(form.Encode()))
	if err != nil {
		redirectWithError(w, r, redirectTo, "oauth request build failed")
		return
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	resp, err := (&http.Client{Timeout: 12 * time.Second}).Do(req)
	if err != nil {
		redirectWithError(w, r, redirectTo, "google token exchange failed")
		return
	}
	defer resp.Body.Close()

	var tokResp struct {
		IDToken string `json:"id_token"`
		Error   string `json:"error_description"`
	}
	_ = json.NewDecoder(io.LimitReader(resp.Body, 512*1024)).Decode(&tokResp)
	if resp.StatusCode != http.StatusOK || tokResp.IDToken == "" {
		msg := tokResp.Error
		if msg == "" {
			msg = "google token exchange rejected"
		}
		redirectWithError(w, r, redirectTo, msg)
		return
	}

	gClaims, err := verifyGoogleIDToken(r.Context(), s.certs, tokResp.IDToken, s.cfg.GoogleClientID, "")
	if err != nil {
		redirectWithError(w, r, redirectTo, err.Error())
		return
	}
	user, err := upsertGoogleUser(r.Context(), s.db, gClaims)
	if err != nil {
		redirectWithError(w, r, redirectTo, "database error")
		return
	}
	sess, err := s.issueSession(r.Context(), user)
	if err != nil {
		redirectWithError(w, r, redirectTo, "session error")
		return
	}
	http.Redirect(w, r, redirectTo+"#"+sessionFragment(sess), http.StatusFound)
}

func (s *Server) handleGSI(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSONError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	var body struct {
		Credential string `json:"credential"`
		State      string `json:"state"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&body); err != nil {
		writeJSONError(w, http.StatusBadRequest, "invalid json")
		return
	}
	redirectTo, err := s.verifyState(body.State)
	if err != nil || !s.isAllowedRedirect(redirectTo) {
		writeJSONError(w, http.StatusBadRequest, "invalid state")
		return
	}
	gClaims, err := verifyGoogleIDToken(r.Context(), s.certs, body.Credential, s.cfg.GoogleClientID, "")
	if err != nil {
		writeJSONError(w, http.StatusUnauthorized, err.Error())
		return
	}
	user, err := upsertGoogleUser(r.Context(), s.db, gClaims)
	if err != nil {
		writeJSONError(w, http.StatusInternalServerError, "failed saving user")
		return
	}
	sess, err := s.issueSession(r.Context(), user)
	if err != nil {
		writeJSONError(w, http.StatusInternalServerError, "failed issuing session")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{
		"redirect_url": redirectTo + "#" + sessionFragment(sess),
	})
}

func (s *Server) handleToken(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSONError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	if !s.requireAPIKey(w, r) {
		return
	}
	grant := r.URL.Query().Get("grant_type")
	switch grant {
	case "id_token":
		var body struct {
			Provider string `json:"provider"`
			IDToken  string `json:"id_token"`
			Nonce    string `json:"nonce"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&body); err != nil {
			writeJSONError(w, http.StatusBadRequest, "invalid request body")
			return
		}
		if body.Provider != "" && body.Provider != "google" {
			writeJSONError(w, http.StatusBadRequest, "unsupported provider")
			return
		}
		gClaims, err := verifyGoogleIDToken(r.Context(), s.certs, body.IDToken, s.cfg.GoogleClientID, body.Nonce)
		if err != nil {
			writeJSONError(w, http.StatusUnauthorized, err.Error())
			return
		}
		user, err := upsertGoogleUser(r.Context(), s.db, gClaims)
		if err != nil {
			writeJSONError(w, http.StatusInternalServerError, "database error")
			return
		}
		sess, err := s.issueSession(r.Context(), user)
		if err != nil {
			writeJSONError(w, http.StatusInternalServerError, "session error")
			return
		}
		writeJSON(w, http.StatusOK, sess)

	case "refresh_token":
		var body struct {
			RefreshToken string `json:"refresh_token"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&body); err != nil || body.RefreshToken == "" {
			writeJSONError(w, http.StatusBadRequest, "missing refresh_token")
			return
		}
		tx, err := s.db.Begin(r.Context())
		if err != nil {
			writeJSONError(w, http.StatusInternalServerError, "database error")
			return
		}
		defer tx.Rollback(r.Context())

		var user AuthUser
		var name, avatar string
		var expiresAt time.Time
		err = tx.QueryRow(r.Context(), `
			DELETE FROM auth.refresh_tokens
			WHERE token_hash = $1
			RETURNING user_id::text, expires_at
		`, hashToken(body.RefreshToken)).Scan(&user.ID, &expiresAt)
		if err != nil || time.Now().After(expiresAt) {
			writeJSONError(w, http.StatusUnauthorized, "invalid or expired refresh_token")
			return
		}
		err = tx.QueryRow(r.Context(), `
			SELECT email, name, avatar FROM auth.users WHERE id = $1::uuid
		`, user.ID).Scan(&user.Email, &name, &avatar)
		if err != nil {
			writeJSONError(w, http.StatusUnauthorized, "user not found")
			return
		}
		user.UserMetadata = UserMetadata{FullName: name, Name: name, AvatarURL: avatar, Picture: avatar}

		now := time.Now().Unix()
		const ttl int64 = 3600
		exp := now + ttl
		accessToken, err := s.signJWT(JWTClaims{
			Sub: user.ID, Email: user.Email, Role: "authenticated", UserMetadata: user.UserMetadata, Iat: now, Exp: exp,
		})
		if err != nil {
			writeJSONError(w, http.StatusInternalServerError, "jwt sign error")
			return
		}
		newRefresh := "nt_rt_" + randomHex(32)
		if _, err := tx.Exec(r.Context(), `
			INSERT INTO auth.refresh_tokens (token_hash, user_id, expires_at)
			VALUES ($1, $2::uuid, $3)
		`, hashToken(newRefresh), user.ID, time.Now().Add(30*24*time.Hour)); err != nil {
			writeJSONError(w, http.StatusInternalServerError, "database error")
			return
		}
		if err := tx.Commit(r.Context()); err != nil {
			writeJSONError(w, http.StatusInternalServerError, "commit error")
			return
		}
		writeJSON(w, http.StatusOK, SessionResponse{
			AccessToken:  accessToken,
			TokenType:    "bearer",
			ExpiresIn:    ttl,
			ExpiresAt:    exp,
			RefreshToken: newRefresh,
			User:         user,
		})

	default:
		writeJSONError(w, http.StatusBadRequest, "unsupported grant_type")
	}
}

func (s *Server) handleUser(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSONError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	if !s.requireAPIKey(w, r) {
		return
	}
	claims, ok := s.bearerClaims(r)
	if !ok {
		writeJSONError(w, http.StatusUnauthorized, "invalid or missing token")
		return
	}
	writeJSON(w, http.StatusOK, AuthUser{
		ID:           claims.Sub,
		Email:        claims.Email,
		UserMetadata: claims.UserMetadata,
	})
}

func (s *Server) handleLogout(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSONError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	if !s.requireAPIKey(w, r) {
		return
	}
	if claims, ok := s.bearerClaims(r); ok {
		_, _ = s.db.Exec(r.Context(), `DELETE FROM auth.refresh_tokens WHERE user_id = $1::uuid`, claims.Sub)
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) bearerClaims(r *http.Request) (*JWTClaims, bool) {
	authz := r.Header.Get("Authorization")
	if !strings.HasPrefix(authz, "Bearer ") {
		return nil, false
	}
	token := strings.TrimSpace(strings.TrimPrefix(authz, "Bearer "))
	if token == "" || token == s.cfg.APIKey {
		return nil, false
	}
	claims, err := s.verifyJWT(token)
	if err != nil {
		return nil, false
	}
	return claims, true
}
