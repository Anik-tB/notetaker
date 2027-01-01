package main

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

type Server struct {
	cfg   Config
	db    *pgxpool.Pool
	hub   *Hub
	certs *GoogleCertCache
	guard *uploadGuard
	// boardExists is a field so tests can run without a database.
	boardExists func(ctx context.Context, code string) (bool, error)
	resolveView func(ctx context.Context, view string) (code string, ok bool, err error)
}

func main() {
	cfg := loadConfig()
	if cfg.DatabaseURL == "" {
		log.Fatal("DATABASE_URL is required (see server/.env.example)")
	}
	if len(cfg.APIKey) <= 20 {
		log.Fatal("API_KEY must be set and longer than 20 characters")
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	poolCfg, err := pgxpool.ParseConfig(cfg.DatabaseURL)
	if err != nil {
		log.Fatalf("invalid DATABASE_URL: %v", err)
	}
	// Keep laptop memory/CPU footprint low while remaining responsive.
	poolCfg.MinConns = 1
	poolCfg.MaxConns = 8
	poolCfg.MaxConnIdleTime = 5 * time.Minute

	db, err := pgxpool.NewWithConfig(ctx, poolCfg)
	if err != nil {
		log.Fatalf("postgres connect failed: %v", err)
	}
	defer db.Close()

	if err := waitForPostgres(ctx, db.Ping, 15*time.Second, 500*time.Millisecond); err != nil {
		if errors.Is(err, context.Canceled) {
			log.Println("Shutting down before PostgreSQL became ready.")
			return
		}
		log.Fatalf("postgres ping failed: %v", err)
	}

	if err := os.MkdirAll(cfg.DataDir+"/uploads", 0o755); err != nil {
		log.Fatalf("data dir error: %v", err)
	}

	srv := &Server{
		cfg:   cfg,
		db:    db,
		hub:   newHub(),
		certs: newGoogleCertCache(),
		guard: newUploadGuard(cfg),
	}
	srv.boardExists = srv.queryBoardExists
	srv.resolveView = srv.queryView

	go srv.cleanupLoop(ctx)
	go srv.keepAwakeLoop(ctx)

	httpSrv := &http.Server{
		Addr:              cfg.ListenAddr,
		Handler:           srv.routes(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
	}

	go func() {
		log.Printf("NoteTaker server listening on http://%s", cfg.ListenAddr)
		if err := httpSrv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Fatalf("http server failed: %v", err)
		}
	}()

	<-ctx.Done()
	log.Println("Shutting down NoteTaker server...")
	shutCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = httpSrv.Shutdown(shutCtx)
}

func (s *Server) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", s.handleHealth)
	mux.HandleFunc("/rest/v1/rpc/", s.handleRPC)
	mux.HandleFunc("/realtime/v1/websocket", s.handleRealtimeWS)
	mux.HandleFunc("/storage/v1/object/public/nt-files/", s.handleStoragePublic)
	mux.HandleFunc("/storage/v1/object/nt-files/", s.handleStorageUpload)
	mux.HandleFunc("/auth/v1/authorize", s.handleAuthorize)
	mux.HandleFunc("/auth/v1/callback", s.handleOAuthCallback)
	mux.HandleFunc("/auth/v1/gsi", s.handleGSI)
	mux.HandleFunc("/auth/v1/token", s.handleToken)
	mux.HandleFunc("/auth/v1/user", s.handleUser)
	mux.HandleFunc("/auth/v1/logout", s.handleLogout)
	return s.corsMiddleware(mux)
}

func (s *Server) cleanupLoop(ctx context.Context) {
	t := time.NewTicker(1 * time.Hour)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
			_, _ = s.db.Exec(ctx, `DELETE FROM auth.refresh_tokens WHERE expires_at < now()`)
			// Keep in step with nt_history_from().
			_, _ = s.db.Exec(ctx, `DELETE FROM public.item_history WHERE until < now() - interval '30 days'`)
			_, _ = s.db.Exec(ctx, `DELETE FROM public.page_history WHERE until < now() - interval '30 days'`)
			s.guard.forgetIdle()
		}
	}
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	if err := s.db.Ping(r.Context()); err != nil {
		writeJSONError(w, http.StatusServiceUnavailable, "postgres unreachable")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func (s *Server) isAllowedOrigin(origin string) bool {
	origin = strings.TrimRight(origin, "/")
	for _, allowed := range s.cfg.AllowedOrigins {
		if allowed == "*" || strings.EqualFold(allowed, origin) {
			return true
		}
	}
	if s.cfg.PublicURL != "" && strings.EqualFold(s.cfg.PublicURL, origin) {
		return true
	}
	if s.cfg.WebURL != "" && strings.EqualFold(s.cfg.WebURL, origin) {
		return true
	}
	if u, err := url.Parse(origin); err == nil {
		h := u.Hostname()
		if h == "localhost" || h == "127.0.0.1" {
			return true
		}
	}
	return false
}

func (s *Server) corsMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		origin := r.Header.Get("Origin")
		if origin != "" && s.isAllowedOrigin(origin) {
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Set("Vary", "Origin")
		}
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS")
		w.Header().Set("Access-Control-Allow-Headers", "apikey, authorization, content-type, x-upsert, x-client-info")
		w.Header().Set("Access-Control-Max-Age", "86400")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func (s *Server) requireAPIKey(w http.ResponseWriter, r *http.Request) bool {
	if s.cfg.APIKey == "" {
		return true
	}
	if r.Header.Get("apikey") != s.cfg.APIKey {
		writeJSONError(w, http.StatusUnauthorized, "invalid apikey")
		return false
	}
	return true
}

// waitForPostgres retries ping until PostgreSQL responds, timeout elapses, or ctx is cancelled.
func waitForPostgres(ctx context.Context, ping func(context.Context) error, timeout, interval time.Duration) error {
	deadline := time.Now().Add(timeout)
	for {
		err := ping(ctx)
		if err == nil {
			return nil
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		remaining := time.Until(deadline)
		if remaining <= 0 {
			return err
		}
		wait := interval
		if remaining < wait {
			wait = remaining
		}
		timer := time.NewTimer(wait)
		select {
		case <-ctx.Done():
			timer.Stop()
			return ctx.Err()
		case <-timer.C:
		}
	}
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeJSONError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{
		"message":           msg,
		"msg":               msg,
		"error_description": msg,
	})
}
