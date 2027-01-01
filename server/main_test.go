package main

import (
	"bytes"
	"context"
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func testServer(t *testing.T) *Server {
	t.Helper()
	s := &Server{
		cfg: Config{
			APIKey:          "nt_pub_test_key_1234567890abcdef",
			JWTSecret:       "test-jwt-secret-0123456789abcdef0123456789abcdef",
			GoogleClientID:  "test-google-client-id.apps.googleusercontent.com",
			WebURL:          "https://notetaker-live.ote-aker.workers.dev",
			AllowedOrigins:  []string{"https://notetaker-live.ote-aker.workers.dev"},
			DataDir:         t.TempDir(),
			MaxUploadBytes:  1024,
			MaxBoardBytes:   1500,
			MaxStorageBytes: 1 << 20,
			MinFreeBytes:    1,
		},
		hub:   newHub(),
		certs: newGoogleCertCache(),
	}
	s.guard = newUploadGuard(s.cfg)
	s.boardExists = func(_ context.Context, code string) (bool, error) { return code == "abc123def456", nil }
	s.resolveView = func(_ context.Context, view string) (string, bool, error) {
		return "abc123def456", view == "v-viewer123456", nil
	}
	return s
}

func TestJWTAndState(t *testing.T) {
	s := testServer(t)

	tok, err := s.signJWT(JWTClaims{
		Sub:   "550e8400-e29b-41d4-a716-446655440000",
		Email: "anik@example.com",
		Role:  "authenticated",
		UserMetadata: UserMetadata{
			FullName: "Anik",
			Name:     "Anik",
		},
		Iat: time.Now().Unix(),
		Exp: time.Now().Add(time.Hour).Unix(),
	})
	if err != nil {
		t.Fatalf("signJWT: %v", err)
	}
	claims, err := s.verifyJWT(tok)
	if err != nil {
		t.Fatalf("verifyJWT: %v", err)
	}
	if claims.Sub != "550e8400-e29b-41d4-a716-446655440000" || claims.Email != "anik@example.com" {
		t.Fatalf("unexpected claims: %+v", claims)
	}
	if _, err := s.verifyJWT(tok + "tamper"); err == nil {
		t.Fatal("expected tampered JWT to fail")
	}

	st := s.signState("https://notetaker-live.ote-aker.workers.dev/?app_auth=1")
	got, err := s.verifyState(st)
	if err != nil || got != "https://notetaker-live.ote-aker.workers.dev/?app_auth=1" {
		t.Fatalf("verifyState failed: got=%q err=%v", got, err)
	}
}

func TestVerifyGoogleIDToken(t *testing.T) {
	priv, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	cache := newGoogleCertCache()
	cache.keys["kid-1"] = &priv.PublicKey
	cache.expiresAt = time.Now().Add(time.Hour)

	rawNonce := "secret-raw-nonce"
	sum := sha256.Sum256([]byte(rawNonce))
	hashedNonce := hex.EncodeToString(sum[:])

	hdr, _ := json.Marshal(map[string]string{"alg": "RS256", "kid": "kid-1"})
	pay, _ := json.Marshal(googleIDClaims{
		Iss:     "https://accounts.google.com",
		Aud:     "test-client",
		Sub:     "1234567890",
		Email:   "anik@example.com",
		Name:    "Anik",
		Picture: "https://example.com/a.png",
		Nonce:   hashedNonce,
		Exp:     time.Now().Add(time.Hour).Unix(),
	})
	signingInput := base64.RawURLEncoding.EncodeToString(hdr) + "." + base64.RawURLEncoding.EncodeToString(pay)
	d := sha256.Sum256([]byte(signingInput))
	sig, err := rsa.SignPKCS1v15(rand.Reader, priv, crypto.SHA256, d[:])
	if err != nil {
		t.Fatal(err)
	}
	idTok := signingInput + "." + base64.RawURLEncoding.EncodeToString(sig)

	got, err := verifyGoogleIDToken(context.Background(), cache, idTok, "test-client", rawNonce)
	if err != nil {
		t.Fatalf("verifyGoogleIDToken: %v", err)
	}
	if got.Sub != "1234567890" || got.Email != "anik@example.com" {
		t.Fatalf("unexpected google claims: %+v", got)
	}
	if _, err := verifyGoogleIDToken(context.Background(), cache, idTok, "test-client", "wrong-nonce"); err == nil {
		t.Fatal("expected nonce mismatch error")
	}
}

func TestStorageUploadAndDownload(t *testing.T) {
	s := testServer(t)
	h := s.routes()

	pngBytes := []byte("\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR")
	req := httptest.NewRequest(http.MethodPost, "/storage/v1/object/nt-files/abc123def456/img1.png", bytes.NewReader(pngBytes))
	req.Header.Set("apikey", s.cfg.APIKey)
	req.Header.Set("Content-Type", "image/png")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("upload failed: %d %s", rec.Code, rec.Body.String())
	}

	// Duplicate without x-upsert must return 409.
	reqDup := httptest.NewRequest(http.MethodPost, "/storage/v1/object/nt-files/abc123def456/img1.png", bytes.NewReader(pngBytes))
	reqDup.Header.Set("apikey", s.cfg.APIKey)
	reqDup.Header.Set("Content-Type", "image/png")
	recDup := httptest.NewRecorder()
	h.ServeHTTP(recDup, reqDup)
	if recDup.Code != http.StatusConflict {
		t.Fatalf("expected 409 on duplicate, got %d", recDup.Code)
	}

	// Public download returns exact bytes + CORS header when Origin provided.
	getReq := httptest.NewRequest(http.MethodGet, "/storage/v1/object/public/nt-files/abc123def456/img1.png", nil)
	getReq.Header.Set("Origin", "https://notetaker-live.ote-aker.workers.dev")
	getRec := httptest.NewRecorder()
	h.ServeHTTP(getRec, getReq)
	if getRec.Code != http.StatusOK || !bytes.Equal(getRec.Body.Bytes(), pngBytes) {
		t.Fatalf("download mismatch: %d", getRec.Code)
	}
	if gotOrigin := getRec.Header().Get("Access-Control-Allow-Origin"); gotOrigin != "https://notetaker-live.ote-aker.workers.dev" {
		t.Fatalf("expected CORS header on public image, got %q", gotOrigin)
	}

	// Oversized file returns 413.
	big := make([]byte, 2048)
	reqBig := httptest.NewRequest(http.MethodPost, "/storage/v1/object/nt-files/abc123def456/big.png", bytes.NewReader(big))
	reqBig.Header.Set("apikey", s.cfg.APIKey)
	reqBig.Header.Set("Content-Type", "image/png")
	recBig := httptest.NewRecorder()
	h.ServeHTTP(recBig, reqBig)
	if recBig.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("expected 413 for oversized upload, got %d", recBig.Code)
	}
}

func TestRealtimeBroadcastAndUserAuth(t *testing.T) {
	s := testServer(t)
	ts := httptest.NewServer(s.routes())
	defer ts.Close()

	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/realtime/v1/websocket?apikey=" + s.cfg.APIKey + "&vsn=1.0.0"

	c1, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		t.Fatalf("dial c1: %v", err)
	}
	defer c1.Close()

	c2, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		t.Fatalf("dial c2: %v", err)
	}
	defer c2.Close()

	joinMsg := `{"topic":"realtime:nt-abcdefgh1234","event":"phx_join","payload":{"config":{"broadcast":{"self":false}}},"ref":"1","join_ref":"1"}`
	if err := c1.WriteMessage(websocket.TextMessage, []byte(joinMsg)); err != nil {
		t.Fatal(err)
	}
	if err := c2.WriteMessage(websocket.TextMessage, []byte(joinMsg)); err != nil {
		t.Fatal(err)
	}

	var r1, r2 phxMessage
	if err := c1.ReadJSON(&r1); err != nil || r1.Event != "phx_reply" {
		t.Fatalf("expected join reply c1, got %+v err=%v", r1, err)
	}
	if err := c2.ReadJSON(&r2); err != nil || r2.Event != "phx_reply" {
		t.Fatalf("expected join reply c2, got %+v err=%v", r2, err)
	}

	// Heartbeat returns phx_reply.
	if err := c1.WriteMessage(websocket.TextMessage, []byte(`{"topic":"phoenix","event":"heartbeat","payload":{},"ref":"2"}`)); err != nil {
		t.Fatal(err)
	}
	if err := c1.ReadJSON(&r1); err != nil || r1.Topic != "phoenix" || r1.Event != "phx_reply" {
		t.Fatalf("expected heartbeat reply, got %+v err=%v", r1, err)
	}

	// Broadcast from c1 reaches c2 only.
	bMsg := `{"topic":"realtime:nt-abcdefgh1234","event":"broadcast","payload":{"type":"broadcast","event":"live","payload":{"u":"peer1"}},"ref":"3","join_ref":"1"}`
	if err := c1.WriteMessage(websocket.TextMessage, []byte(bMsg)); err != nil {
		t.Fatal(err)
	}
	if err := c2.ReadJSON(&r2); err != nil || r2.Event != "broadcast" {
		t.Fatalf("expected broadcast on c2, got %+v err=%v", r2, err)
	}

	// User topic without token must be refused.
	badUserJoin := `{"topic":"realtime:user-550e8400-e29b-41d4-a716-446655440000","event":"phx_join","payload":{},"ref":"4","join_ref":"4"}`
	if err := c1.WriteMessage(websocket.TextMessage, []byte(badUserJoin)); err != nil {
		t.Fatal(err)
	}
	if err := c1.ReadJSON(&r1); err != nil || r1.Event != "phx_reply" || !strings.Contains(string(r1.Payload), `"error"`) {
		t.Fatalf("expected error reply for unauth user topic, got %s err=%v", string(r1.Payload), err)
	}
}

func TestWaitForPostgres(t *testing.T) {
	t.Run("succeeds after transient failures", func(t *testing.T) {
		attempts := 0
		err := waitForPostgres(context.Background(), func(context.Context) error {
			attempts++
			if attempts < 3 {
				return errors.New("connection refused")
			}
			return nil
		}, 500*time.Millisecond, 5*time.Millisecond)
		if err != nil {
			t.Fatalf("expected success, got %v", err)
		}
		if attempts != 3 {
			t.Fatalf("expected 3 attempts, got %d", attempts)
		}
	})

	t.Run("returns ping error after timeout", func(t *testing.T) {
		want := errors.New("connection refused")
		err := waitForPostgres(context.Background(), func(context.Context) error {
			return want
		}, 20*time.Millisecond, 5*time.Millisecond)
		if !errors.Is(err, want) {
			t.Fatalf("expected %v, got %v", want, err)
		}
	})

	t.Run("stops promptly on context cancellation", func(t *testing.T) {
		ctx, cancel := context.WithCancel(context.Background())
		attempts := 0
		err := waitForPostgres(ctx, func(context.Context) error {
			attempts++
			cancel()
			return errors.New("connection refused")
		}, time.Second, 50*time.Millisecond)
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("expected context.Canceled, got %v", err)
		}
		if attempts != 1 {
			t.Fatalf("expected 1 attempt, got %d", attempts)
		}
	})
}

func TestLiveSessionNeedsTwoClientsOnANotebook(t *testing.T) {
	h := newHub()
	a := &wsClient{joined: map[string]string{}}
	b := &wsClient{joined: map[string]string{}}
	h.join("realtime:user-x", a)
	h.join("realtime:user-x", b)
	h.join("realtime:nt-abcdef123456", a)
	if h.liveSession() {
		t.Fatal("one client on a notebook is not a live session")
	}
	h.join("realtime:nt-abcdef123456", b)
	if !h.liveSession() {
		t.Fatal("two clients on a notebook is a live session")
	}
	h.leaveAll(b)
	if h.liveSession() {
		t.Fatal("session should end when a client leaves")
	}
}

func queuedFrames(c *wsClient) []string {
	c.mu.Lock()
	n := len(c.queue)
	c.mu.Unlock()
	var out []string
	for ; n > 0; n-- {
		f, _ := c.next()
		out = append(out, string(f))
	}
	return out
}

func TestSlowClientGetsMergedInkAndEveryEdit(t *testing.T) {
	const topic = "realtime:nt-abcdefgh1234"
	c := newWSClient(nil)
	live := func(payload string) {
		frame := `{"topic":"` + topic + `","event":"broadcast","payload":{"type":"broadcast","event":"live","payload":` + payload + `}}`
		c.enqueueLive(topic, json.RawMessage(payload), []byte(frame))
	}
	for i := 0; i < 500; i++ {
		live(`{"u":"a","s":{"id":"1","p":[1,2,0.5],"e":false}}`)
	}
	live(`{"u":"b","cur":{"x":1}}`)
	live(`{"u":"a","s":{"id":"1","p":[3,4,0.5],"e":true}}`)
	for i := 0; i < 500; i++ {
		c.tryEnqueue([]byte(`ops`)) // far more than the old 128-message limit
	}
	live(`{"u":"a","s":{"id":"2","p":[5,6,0.5],"e":false}}`)

	frames := queuedFrames(c)
	if len(frames) != 503 {
		t.Fatalf("want 2 merged live frames, 500 edits and 1 new stroke, got %d frames", len(frames))
	}
	var m struct {
		Topic, Event string
		Payload      struct {
			Event   string
			Payload struct {
				U string
				S struct {
					ID string
					P  []float64
					E  bool
				}
			}
		}
	}
	if err := json.Unmarshal([]byte(frames[0]), &m); err != nil {
		t.Fatal(err)
	}
	s := m.Payload.Payload.S
	if m.Topic != topic || m.Payload.Event != "live" || m.Payload.Payload.U != "a" || s.ID != "1" || len(s.P) != 501*3 || !s.E || s.P[1500] != 3 {
		t.Fatalf("ink was lost while merging: %d numbers, ended=%v", len(s.P), s.E)
	}
	if c.queued != 0 {
		t.Fatalf("queued bytes should be back to 0, got %d", c.queued)
	}
}

func TestMergeLiveRules(t *testing.T) {
	parse := func(s string) map[string]json.RawMessage {
		var m map[string]json.RawMessage
		if err := json.Unmarshal([]byte(s), &m); err != nil {
			t.Fatal(err)
		}
		return m
	}
	a := parse(`{"u":"a","s":{"id":"1","p":[1]}}`)
	if mergeLive(a, parse(`{"u":"a","s":{"id":"2","p":[2]}}`)) {
		t.Fatal("two strokes must not be merged")
	}
	if string(a["s"]) != `{"id":"1","p":[1]}` {
		t.Fatalf("refused merge changed the message: %s", a["s"])
	}
	if !mergeLive(a, parse(`{"u":"a","cur":{"x":2}}`)) || a["s"] == nil || a["cur"] == nil {
		t.Fatal("a cursor update must keep the waiting ink")
	}
	b := parse(`{"u":"a","act":{"k":"mv","ids":["7"],"m":{"dx":1}}}`)
	if !mergeLive(b, parse(`{"u":"a","act":{"k":"mv","m":{"dx":9}}}`)) || !strings.Contains(string(b["act"]), `"ids":["7"]`) || !strings.Contains(string(b["act"]), `"dx":9`) {
		t.Fatalf("moved ids lost: %s", b["act"])
	}
	if !mergeLive(b, parse(`{"u":"a","act":null}`)) || string(b["act"]) != "null" {
		t.Fatalf("the end of a move must win: %s", b["act"])
	}
}

func TestClientTooFarBehindIsClosed(t *testing.T) {
	c := newWSClient(nil)
	for i := 0; i < 5; i++ {
		c.tryEnqueue(make([]byte, 1024*1024))
	}
	if _, ok := c.next(); ok || !c.closed {
		t.Fatal("a client with more than 4 MB waiting must be closed so it reconnects and syncs")
	}
}

func TestSavedEditsNotRelayedAreHinted(t *testing.T) {
	const code = "abcdefgh1234"
	const topic = "realtime:nt-" + code
	s := testServer(t)
	a, b := newWSClient(nil), newWSClient(nil)
	s.hub.join(topic, a)
	s.hub.join(topic, b)
	save := func(data string) {
		s.announceSaved("nt_apply", map[string]json.RawMessage{
			"p_code": json.RawMessage(`"` + code + `"`),
			"p_put":  json.RawMessage(`[{"id":"1","page":"p","data":` + data + `}]`),
			"p_del":  json.RawMessage(`["2"]`),
		}, "devA")
	}
	relay := func(data string) {
		payload := `{"type":"broadcast","event":"ops","payload":{"u":"devA","pg":"p","put":[{"id":"1","data":` + data + `}],"del":["2"]}}`
		s.relay(a, phxMessage{Topic: topic, Payload: json.RawMessage(payload)}, []byte("ops"))
	}

	relay(`{"x":1}`)
	relay(`{"x":2}`)
	save(`{"x":1}`)
	save(`{"x":2}`)
	if got := queuedFrames(b); len(got) != 2 {
		t.Fatalf("edits that were relayed need no hint, got %q", got)
	}

	save(`{"x":3}`) // never relayed: the sender's socket was dead
	got := queuedFrames(b)
	if len(got) != 1 || !strings.Contains(got[0], `"event":"sync"`) || !strings.Contains(got[0], `"u":"devA"`) {
		t.Fatalf("want one sync hint, got %q", got)
	}

	time.Sleep(hintEvery + 50*time.Millisecond)
	relay(`{"x":4}`)
	late := newWSClient(nil)
	s.hub.join(topic, late) // joined after the relay, before the save
	save(`{"x":4}`)
	if got := queuedFrames(late); len(got) != 1 {
		t.Fatalf("someone who joined in between must be told to sync, got %q", got)
	}

	save(`{"x":5}`)
	save(`{"x":6}`)
	time.Sleep(hintEvery + 150*time.Millisecond)
	if got := queuedFrames(late); len(got) != 1 {
		t.Fatalf("a burst of saves should give one more hint, got %q", got)
	}
}
