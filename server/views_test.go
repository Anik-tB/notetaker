package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const (
	testCode = "abc123def456"
	testView = "v-viewer123456"
)

func TestViewersReadButNeverSeeTheCode(t *testing.T) {
	s := testServer(t)
	topic := notebookTopic + testCode
	editor, other, viewer := newWSClient(nil), newWSClient(nil), newWSClient(nil)
	s.hub.join(topic, editor)
	s.hub.join(topic, other)
	if !s.joinView(t.Context(), viewer, testView) {
		t.Fatal("the view link must work")
	}

	send := func(event, payload string) {
		b, _ := json.Marshal(broadcastPayload{Type: "broadcast", Event: event, Payload: json.RawMessage(payload)})
		msg := phxMessage{Topic: topic, Event: "broadcast", Payload: b}
		frame, _ := json.Marshal(msg)
		s.relay(editor, msg, frame)
	}
	send("ops", `{"u":"a","pg":"p","put":[{"id":"1","data":{"t":"img","u":"https://x/nt-files/`+testCode+`/a.png"}}]}`)
	send("live", `{"u":"a","s":{"id":"2","p":[1,2],"x":"`+testCode+`"}}`)
	send("live", `{"u":"a","s":{"id":"2","p":[3,4],"x":"`+testCode+`"}}`)
	s.hub.hintSync(topic, "a")

	got := queuedFrames(viewer)
	if len(got) != 3 {
		t.Fatalf("want the edit, the merged ink and the hint, got %q", got)
	}
	for _, f := range got {
		if strings.Contains(f, testCode) {
			t.Errorf("the edit code reached a viewer: %s", f)
		}
		if !strings.Contains(f, `"topic":"realtime:nt-`+testView+`"`) {
			t.Errorf("wrong topic for a viewer: %s", f)
		}
	}
	if !strings.Contains(got[0], "/nt-files/"+testView+"/a.png") || !strings.Contains(got[1], "[1,2,3,4]") {
		t.Errorf("viewers must get images and ink: %q", got[:2])
	}
	if f := queuedFrames(other); len(f) != 3 || !strings.Contains(f[0], testCode) {
		t.Errorf("editors must get frames unchanged: %q", f)
	}

	if s.maySend(viewer, topic) || s.maySend(viewer, notebookTopic+testView) {
		t.Error("a viewer may not send")
	}
	if !s.maySend(editor, topic) {
		t.Error("an editor may send")
	}

	s.hub.dropViewers(topic)
	if !viewer.closed || editor.closed {
		t.Error("turning the link off must disconnect viewers, and only them")
	}
	if s.joinView(t.Context(), newWSClient(nil), "v-turnedoff1234") {
		t.Error("a link that is off must not work")
	}
}

func TestViewCodeCannotChangeAnything(t *testing.T) {
	s := testServer(t) // has no database: anything let through would panic
	for _, fn := range []string{"nt_apply", "nt_pages", "nt_rename_board", "nt_create_board", "nt_view_link", "nt_leave_board", "nt_versions", "nt_version", "nt_restore", "nt_review"} {
		req := httptest.NewRequest(http.MethodPost, "/rest/v1/rpc/"+fn, strings.NewReader(`{"p_code":"`+testView+`","p_on":true}`))
		req.Header.Set("apikey", s.cfg.APIKey)
		rec := httptest.NewRecorder()
		s.routes().ServeHTTP(rec, req)
		if rec.Code != http.StatusForbidden {
			t.Errorf("%s with a view code: got %d, want 403", fn, rec.Code)
		}
	}
}

func TestViewersGetImages(t *testing.T) {
	s := testServer(t)
	dir := filepath.Join(s.cfg.DataDir, "uploads", testCode)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "a.png"), pngOf(50), 0o644); err != nil {
		t.Fatal(err)
	}
	for board, want := range map[string]int{testCode: 200, testView: 200, "v-turnedoff1234": 404} {
		rec := httptest.NewRecorder()
		s.routes().ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/storage/v1/object/public/nt-files/"+board+"/a.png", nil))
		if rec.Code != want {
			t.Errorf("%s: got %d, want %d", board, rec.Code, want)
		}
		if board == testView && !strings.HasPrefix(rec.Header().Get("Cache-Control"), "private") {
			t.Error("images of a view link must not stay in shared caches")
		}
	}
}
