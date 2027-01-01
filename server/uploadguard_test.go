package main

import (
	"bytes"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func pngOf(size int) []byte {
	return append([]byte("\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR"), make([]byte, size-16)...)
}

func TestUploadsAreLimited(t *testing.T) {
	s := testServer(t)
	h := s.routes()
	put := func(path string, body []byte, ip string) int {
		req := httptest.NewRequest(http.MethodPost, "/storage/v1/object/nt-files/"+path, bytes.NewReader(body))
		req.Header.Set("apikey", s.cfg.APIKey)
		req.Header.Set("Content-Type", "image/png")
		req.Header.Set("CF-Connecting-IP", ip)
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		return rec.Code
	}
	want := func(name string, got, want int) {
		t.Helper()
		if got != want {
			t.Errorf("%s: got %d, want %d", name, got, want)
		}
	}

	want("unknown notebook", put("nosuchboard1/a.png", pngOf(100), "1.1.1.1"), http.StatusNotFound)
	if _, err := os.Stat(filepath.Join(s.cfg.DataDir, "uploads", "nosuchboard1")); err == nil {
		t.Error("a folder was made for a notebook that doesn't exist")
	}
	want("html called an image", put("abc123def456/a.png", []byte("<html><script>alert(1)</script>"), "1.1.1.1"), http.StatusUnsupportedMediaType)
	want("image with an html name", put("abc123def456/a.html", pngOf(100), "1.1.1.1"), http.StatusUnsupportedMediaType)
	want("hidden file", put("abc123def456/.png", pngOf(100), "1.1.1.1"), http.StatusBadRequest)
	want("first image", put("abc123def456/a.png", pngOf(1000), "1.1.1.1"), http.StatusOK)
	want("over the notebook limit", put("abc123def456/b.png", pngOf(600), "1.1.1.1"), http.StatusRequestEntityTooLarge)
	want("still room for a small one", put("abc123def456/c.png", pngOf(400), "1.1.1.1"), http.StatusOK)

	// A restarted server knows what is already stored.
	again := newUploadGuard(s.cfg)
	if again.total != 1400 {
		t.Errorf("stored bytes after a restart: got %d, want 1400", again.total)
	}
	if status, _ := again.reserve("abc123def456", 200); status != http.StatusRequestEntityTooLarge {
		t.Errorf("the notebook limit was forgotten after a restart: %d", status)
	}

	s.guard.budgets["2.2.2.2"] = &budget{left: 0, at: time.Now()}
	want("address out of budget", put("abc123def456/d.png", pngOf(50), "2.2.2.2"), http.StatusTooManyRequests)
	want("other addresses are not affected", put("abc123def456/d.png", pngOf(50), "3.3.3.3"), http.StatusOK)
}

func TestStorageStopsBeforeTheDiskIsFull(t *testing.T) {
	cfg := testServer(t).cfg
	cfg.MinFreeBytes = 1000
	g := newUploadGuard(cfg)
	g.freeDisk = func(string) (int64, error) { return 1500, nil }
	if status, _ := g.reserve("abc123def456", 400); status != 0 {
		t.Fatalf("there was room: %d", status)
	}
	if status, _ := g.reserve("abc123def456", 400); status != http.StatusInsufficientStorage {
		t.Fatalf("the free space must be kept: %d", status)
	}
}

func TestBudgetRefills(t *testing.T) {
	g := newUploadGuard(testServer(t).cfg)
	now := time.Now()
	g.now = func() time.Time { return now }
	if ok, _ := g.spend("a", budgetBytes); !ok {
		t.Fatal("a full budget must cover a large import")
	}
	ok, wait := g.spend("a", budgetRefill*10)
	if ok || wait < 10*time.Second || wait > 12*time.Second {
		t.Fatalf("want a wait of about 11 s, got ok=%v wait=%v", ok, wait)
	}
	now = now.Add(wait)
	if ok, _ := g.spend("a", budgetRefill*10); !ok {
		t.Fatal("the budget did not refill")
	}
	now = now.Add(2 * time.Hour)
	g.forgetIdle()
	if len(g.budgets) != 0 {
		t.Fatal("idle addresses must be forgotten")
	}
}

func TestClientAddr(t *testing.T) {
	for in, want := range map[string]string{
		"203.0.113.9":          "203.0.113.9",
		"2001:db8:1:2:3:4:5:6": "2001:db8:1:2::/64",
		"nonsense":             "unknown",
		"":                     "192.0.2.1", // httptest's RemoteAddr
	} {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		if in != "" {
			r.Header.Set("CF-Connecting-IP", in)
		}
		if got := clientAddr(r); got != want {
			t.Errorf("%q: got %q, want %q", in, got, want)
		}
	}
}
