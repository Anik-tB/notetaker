package main

import (
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

var (
	validBoardSeg = regexp.MustCompile(`^[a-zA-Z0-9_-]{6,64}$`)
	validFileSeg  = regexp.MustCompile(`^[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,127}$`)
	imageName     = regexp.MustCompile(`(?i)\.(jpe?g|png|webp)$`)
)

func parseObjectPath(prefix, path string) (board, file string, ok bool) {
	rest := strings.TrimPrefix(path, prefix)
	parts := strings.Split(rest, "/")
	if len(parts) != 2 {
		return "", "", false
	}
	b, f := parts[0], parts[1]
	if !validBoardSeg.MatchString(b) || !validFileSeg.MatchString(f) || strings.Contains(f, "..") || f == "." {
		return "", "", false
	}
	return b, f, true
}

func isAllowedImageMime(m string) bool {
	return m == "image/jpeg" || m == "image/png" || m == "image/webp"
}

func (s *Server) handleStorageUpload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodPut {
		writeJSONError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	if !s.requireAPIKey(w, r) {
		return
	}
	if authz := r.Header.Get("Authorization"); strings.HasPrefix(authz, "Bearer ") {
		token := strings.TrimSpace(strings.TrimPrefix(authz, "Bearer "))
		if token != "" && token != s.cfg.APIKey {
			if _, err := s.verifyJWT(token); err != nil {
				writeJSONError(w, http.StatusUnauthorized, "invalid or expired token")
				return
			}
		}
	}

	board, file, ok := parseObjectPath("/storage/v1/object/nt-files/", r.URL.Path)
	if !ok {
		writeJSONError(w, http.StatusBadRequest, "invalid object path")
		return
	}
	if !imageName.MatchString(file) {
		writeJSONError(w, http.StatusUnsupportedMediaType, "only jpeg, png, and webp images are allowed")
		return
	}
	if r.ContentLength > s.cfg.MaxUploadBytes {
		writeJSONError(w, http.StatusRequestEntityTooLarge, "file exceeds 15 MB limit")
		return
	}
	// A body of unknown length is charged as the largest one allowed.
	cost := r.ContentLength
	if cost < 0 {
		cost = s.cfg.MaxUploadBytes
	}
	if !s.allow(w, r, max(cost, minUploadCost)) {
		return
	}
	if exists, err := s.boardExists(r.Context(), board); err != nil {
		writeJSONError(w, http.StatusServiceUnavailable, "database unavailable")
		return
	} else if !exists {
		writeJSONError(w, http.StatusNotFound, "unknown board")
		return
	}

	limited := http.MaxBytesReader(w, r.Body, s.cfg.MaxUploadBytes+1)
	data, err := io.ReadAll(limited)
	if err != nil {
		var maxErr *http.MaxBytesError
		if errors.As(err, &maxErr) {
			writeJSONError(w, http.StatusRequestEntityTooLarge, "file exceeds 15 MB limit")
			return
		}
		writeJSONError(w, http.StatusBadRequest, "failed reading upload")
		return
	}
	if int64(len(data)) > s.cfg.MaxUploadBytes {
		writeJSONError(w, http.StatusRequestEntityTooLarge, "file exceeds 15 MB limit")
		return
	}

	// What the file really is; the Content-Type header could say anything.
	if !isAllowedImageMime(http.DetectContentType(data)) {
		writeJSONError(w, http.StatusUnsupportedMediaType, "only jpeg, png, and webp images are allowed")
		return
	}

	dir := filepath.Join(s.cfg.DataDir, "uploads", board)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		writeJSONError(w, http.StatusInternalServerError, "storage directory error")
		return
	}
	dst := filepath.Join(dir, file)
	upsert := strings.EqualFold(r.Header.Get("x-upsert"), "true")
	if !upsert {
		if _, err := os.Stat(dst); err == nil {
			writeJSONError(w, http.StatusConflict, "object already exists")
			return
		}
	}

	if status, msg := s.guard.reserve(board, int64(len(data))); status != 0 {
		writeJSONError(w, status, msg)
		return
	}
	stored := false
	defer func() {
		if !stored {
			s.guard.release(board, int64(len(data)))
		}
	}()

	tmp, err := os.CreateTemp(dir, ".up-*")
	if err != nil {
		writeJSONError(w, http.StatusInternalServerError, "storage write error")
		return
	}
	tmpName := tmp.Name()
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		os.Remove(tmpName)
		writeJSONError(w, http.StatusInternalServerError, "storage write failed")
		return
	}
	_ = tmp.Chmod(0o644)
	if err := tmp.Close(); err != nil {
		os.Remove(tmpName)
		writeJSONError(w, http.StatusInternalServerError, "storage close failed")
		return
	}
	if err := os.Rename(tmpName, dst); err != nil {
		os.Remove(tmpName)
		writeJSONError(w, http.StatusInternalServerError, "storage rename failed")
		return
	}
	stored = true

	writeJSON(w, http.StatusOK, map[string]string{
		"Key": "nt-files/" + board + "/" + file,
	})
}

func (s *Server) handleStoragePublic(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	board, file, ok := parseObjectPath("/storage/v1/object/public/nt-files/", r.URL.Path)
	if !ok {
		http.NotFound(w, r)
		return
	}
	cache := "public, max-age=31536000, immutable"
	if isViewCode(board) {
		code, ok, err := s.resolveView(r.Context(), board)
		if err != nil || !ok {
			http.NotFound(w, r)
			return
		}
		board, cache = code, "private, max-age=86400" // no shared cache may outlive the link
	}
	full := filepath.Join(s.cfg.DataDir, "uploads", board, file)
	f, err := os.Open(full)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil || st.IsDir() {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Cache-Control", cache)
	http.ServeContent(w, r, file, st.ModTime(), f)
}
