package main

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
)

func (s *Server) handleRPC(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSONError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	if !s.requireAPIKey(w, r) {
		return
	}

	fn := strings.TrimPrefix(r.URL.Path, "/rest/v1/rpc/")
	if fn == "" || strings.Contains(fn, "/") {
		writeJSONError(w, http.StatusNotFound, "unknown rpc")
		return
	}

	var claimsJSON string
	if authz := r.Header.Get("Authorization"); strings.HasPrefix(authz, "Bearer ") {
		token := strings.TrimSpace(strings.TrimPrefix(authz, "Bearer "))
		if token != "" && token != s.cfg.APIKey {
			claims, err := s.verifyJWT(token)
			if err != nil {
				writeJSONError(w, http.StatusUnauthorized, "invalid or expired token")
				return
			}
			b, _ := json.Marshal(claims)
			claimsJSON = string(b)
		}
	}

	rawBody, err := io.ReadAll(io.LimitReader(r.Body, 8*1024*1024))
	if err != nil {
		writeJSONError(w, http.StatusBadRequest, "failed reading body")
		return
	}

	var args map[string]json.RawMessage
	if len(strings.TrimSpace(string(rawBody))) == 0 {
		args = map[string]json.RawMessage{}
	} else if err := json.Unmarshal(rawBody, &args); err != nil {
		writeJSONError(w, http.StatusBadRequest, "invalid json body")
		return
	}

	view := ""
	if code := argString(args, "p_code"); isViewCode(code) {
		switch fn {
		case "nt_join":
			fn = "nt_board" // viewers don't become members
		case "nt_board", "nt_state":
		default:
			writeJSONError(w, http.StatusForbidden, "this link can only be used to view the notebook")
			return
		}
		real, ok, err := s.resolveView(r.Context(), code)
		if err != nil {
			writeJSONError(w, http.StatusServiceUnavailable, "database unavailable")
			return
		}
		if !ok {
			writeJSON(w, http.StatusOK, nil)
			return
		}
		view = code
		args["p_code"], _ = json.Marshal(real)
	}

	switch fn {
	case "nt_create_board":
		if !s.allow(w, r, newBoardCost) {
			return
		}
	case "nt_restore":
		if !s.allow(w, r, restoreCost) {
			return
		}
	case "nt_apply", "nt_pages", "nt_review":
		if !s.allow(w, r, int64(len(rawBody))) {
			return
		}
		if !s.guard.hasRoom(int64(len(rawBody))) {
			writeJSONError(w, http.StatusInsufficientStorage, "the server is out of storage space")
			return
		}
	}

	tx, err := s.db.Begin(r.Context())
	if err != nil {
		writeJSONError(w, http.StatusInternalServerError, "database unavailable")
		return
	}
	defer tx.Rollback(r.Context())

	if claimsJSON != "" {
		if _, err := tx.Exec(r.Context(), `SELECT set_config('request.jwt.claims', $1, true)`, claimsJSON); err != nil {
			writeJSONError(w, http.StatusInternalServerError, "failed setting auth context")
			return
		}
	}

	var out []byte
	var execErr error

	switch fn {
	case "nt_create_board":
		_, execErr = tx.Exec(r.Context(), `SELECT public.nt_create_board($1, $2)`, argString(args, "p_code"), argString(args, "p_title"))
	case "nt_board":
		execErr = tx.QueryRow(r.Context(), `SELECT public.nt_board($1)::text`, argString(args, "p_code")).Scan(&out)
	case "nt_join":
		execErr = tx.QueryRow(r.Context(), `SELECT public.nt_join($1)::text`, argString(args, "p_code")).Scan(&out)
	case "nt_my_boards":
		execErr = tx.QueryRow(r.Context(), `SELECT public.nt_my_boards()::text`).Scan(&out)
	case "nt_rename_board":
		_, execErr = tx.Exec(r.Context(), `SELECT public.nt_rename_board($1, $2)`, argString(args, "p_code"), argString(args, "p_title"))
	case "nt_leave_board":
		_, execErr = tx.Exec(r.Context(), `SELECT public.nt_leave_board($1)`, argString(args, "p_code"))
	case "nt_state":
		execErr = tx.QueryRow(r.Context(), `SELECT public.nt_state($1, $2::timestamptz)::text`, argString(args, "p_code"), argOptString(args, "p_since")).Scan(&out)
	case "nt_versions":
		execErr = tx.QueryRow(r.Context(), `SELECT public.nt_versions($1)::text`, argString(args, "p_code")).Scan(&out)
	case "nt_version":
		execErr = tx.QueryRow(r.Context(), `SELECT public.nt_version($1, $2::timestamptz)::text`, argString(args, "p_code"), argOptString(args, "p_at")).Scan(&out)
	case "nt_restore":
		_, execErr = tx.Exec(r.Context(), `SELECT public.nt_restore($1, $2::timestamptz)`, argString(args, "p_code"), argOptString(args, "p_at"))
	case "nt_reviews":
		execErr = tx.QueryRow(r.Context(), `SELECT public.nt_reviews($1)::text`, argString(args, "p_code")).Scan(&out)
	case "nt_review":
		_, execErr = tx.Exec(r.Context(), `SELECT public.nt_review($1, $2::jsonb)`, argString(args, "p_code"), argJSON(args, "p_reviews", "{}"))
	case "nt_view_link":
		execErr = tx.QueryRow(r.Context(), `SELECT to_json(public.nt_view_link($1, $2))::text`, argString(args, "p_code"), argOptBool(args, "p_on")).Scan(&out)
	case "nt_apply":
		_, execErr = tx.Exec(r.Context(), `SELECT public.nt_apply($1, $2::jsonb, $3::text[])`,
			argString(args, "p_code"), argJSON(args, "p_put", "[]"), argStringSlice(args, "p_del"))
	case "nt_pages":
		_, execErr = tx.Exec(r.Context(), `SELECT public.nt_pages($1, $2::jsonb, $3::text[])`,
			argString(args, "p_code"), argJSON(args, "p_put", "[]"), argStringSlice(args, "p_del"))
	default:
		writeJSONError(w, http.StatusNotFound, "unknown rpc: "+fn)
		return
	}

	if execErr != nil && !errors.Is(execErr, pgx.ErrNoRows) {
		var pgErr *pgconn.PgError
		if errors.As(execErr, &pgErr) {
			writeJSONError(w, http.StatusBadRequest, pgErr.Message)
			return
		}
		writeJSONError(w, http.StatusInternalServerError, execErr.Error())
		return
	}

	if err := tx.Commit(r.Context()); err != nil {
		writeJSONError(w, http.StatusInternalServerError, "commit failed")
		return
	}
	s.announceSaved(fn, args, clientID(r))
	if on := argOptBool(args, "p_on"); fn == "nt_view_link" && on != nil && !*on {
		s.hub.dropViewers(notebookTopic + argString(args, "p_code"))
	}
	if view != "" {
		out = hideCode(out, argString(args, "p_code"), view)
	}

	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusOK)
	if len(out) == 0 {
		_, _ = w.Write([]byte("null"))
	} else {
		_, _ = w.Write(out)
	}
}

func argString(args map[string]json.RawMessage, key string) string {
	raw, ok := args[key]
	if !ok || string(raw) == "null" {
		return ""
	}
	var s string
	if err := json.Unmarshal(raw, &s); err == nil {
		return s
	}
	return ""
}

func argOptString(args map[string]json.RawMessage, key string) *string {
	raw, ok := args[key]
	if !ok || len(raw) == 0 || string(raw) == "null" {
		return nil
	}
	var s string
	if err := json.Unmarshal(raw, &s); err != nil || s == "" {
		return nil
	}
	return &s
}

func argOptBool(args map[string]json.RawMessage, key string) *bool {
	var b *bool
	_ = json.Unmarshal(args[key], &b)
	return b
}

func argJSON(args map[string]json.RawMessage, key, fallback string) string {
	raw, ok := args[key]
	if !ok || len(raw) == 0 || string(raw) == "null" {
		return fallback
	}
	return string(raw)
}

func argStringSlice(args map[string]json.RawMessage, key string) []string {
	raw, ok := args[key]
	if !ok || len(raw) == 0 || string(raw) == "null" {
		return []string{}
	}
	var arr []string
	if err := json.Unmarshal(raw, &arr); err != nil || arr == nil {
		return []string{}
	}
	return arr
}
