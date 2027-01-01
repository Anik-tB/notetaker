package main

import (
	"bufio"
	"crypto/rand"
	"encoding/hex"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

type Config struct {
	ListenAddr         string
	PublicURL          string
	WebURL             string
	DatabaseURL        string
	APIKey             string
	JWTSecret          string
	GoogleClientID     string
	GoogleClientSecret string
	AllowedOrigins     []string
	DataDir            string
	MaxUploadBytes     int64
	MaxBoardBytes      int64
	MaxStorageBytes    int64
	MinFreeBytes       int64
}

func loadConfig() Config {
	loadDotEnv(".env")
	originsRaw := envOr("ALLOWED_ORIGINS", "https://notetaker-live.ote-aker.workers.dev,http://localhost:8080,http://127.0.0.1:8080,http://localhost:3000")
	var origins []string
	for _, o := range strings.Split(originsRaw, ",") {
		o = strings.TrimRight(strings.TrimSpace(o), "/")
		if o != "" {
			origins = append(origins, o)
		}
	}

	dataDir := envOr("DATA_DIR", "./data")
	if abs, err := filepath.Abs(dataDir); err == nil {
		dataDir = abs
	}

	jwtSecret := strings.TrimSpace(os.Getenv("JWT_SECRET"))
	if jwtSecret == "" {
		jwtSecret = randomHex(32)
	}

	return Config{
		ListenAddr:         envOr("LISTEN_ADDR", "127.0.0.1:8787"),
		PublicURL:          strings.TrimRight(strings.TrimSpace(os.Getenv("PUBLIC_URL")), "/"),
		WebURL:             strings.TrimRight(envOr("WEB_URL", "https://notetaker-live.ote-aker.workers.dev"), "/"),
		DatabaseURL:        strings.TrimSpace(os.Getenv("DATABASE_URL")),
		APIKey:             strings.TrimSpace(os.Getenv("API_KEY")),
		JWTSecret:          jwtSecret,
		GoogleClientID:     envOr("GOOGLE_CLIENT_ID", "659108664306-oo101pbcagjgvaqmfkhaj47pdt6s3gdh.apps.googleusercontent.com"),
		GoogleClientSecret: strings.TrimSpace(os.Getenv("GOOGLE_CLIENT_SECRET")),
		AllowedOrigins:     origins,
		DataDir:            dataDir,
		MaxUploadBytes:     envBytes("MAX_UPLOAD_BYTES", 15<<20),
		MaxBoardBytes:      envBytes("MAX_BOARD_BYTES", 1<<30),
		MaxStorageBytes:    envBytes("MAX_STORAGE_BYTES", 20<<30),
		MinFreeBytes:       envBytes("MIN_FREE_BYTES", 5<<30),
	}
}

func loadDotEnv(path string) {
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		k = strings.TrimSpace(k)
		v = strings.TrimSpace(v)
		if len(v) >= 2 && ((v[0] == '"' && v[len(v)-1] == '"') || (v[0] == '\'' && v[len(v)-1] == '\'')) {
			v = v[1 : len(v)-1]
		}
		if os.Getenv(k) == "" {
			_ = os.Setenv(k, v)
		}
	}
}

func envOr(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}

func envBytes(key string, fallback int64) int64 {
	if n, err := strconv.ParseInt(strings.TrimSpace(os.Getenv(key)), 10, 64); err == nil && n > 0 {
		return n
	}
	return fallback
}

func randomHex(nBytes int) string {
	b := make([]byte, nBytes)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}
