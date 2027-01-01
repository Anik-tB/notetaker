package main

import (
	"context"
	"io/fs"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"syscall"
	"time"
)

// The API key is public (every web page has it), so what one stranger can store on this computer is
// limited here: files only go into notebooks that exist, each notebook and the whole folder have a
// size limit, the disk keeps some free space, and each address has a budget of bytes that refills.
// The limits are far above normal use: a 1000-page PDF is about 400 MB.

const (
	// Budget per address: a large import at once, then a steady trickle.
	budgetBytes  = 1 << 30
	budgetRefill = 512 << 10 // per second
	// Small requests cost at least this much, which also limits how many there can be.
	minUploadCost = 128 << 10
	restoreCost   = 4 << 20
	newBoardCost  = 8 << 20 // 128 new notebooks at once, then one every 16 s
)

type uploadGuard struct {
	dir           string
	maxBoard      int64
	maxTotal      int64
	minFree       int64
	freeDisk      func(dir string) (int64, error)
	now           func() time.Time
	mu            sync.Mutex
	total         int64
	boards        map[string]int64
	budgets       map[string]*budget
	lastFreeCheck time.Time
	lastFree      int64
}

type budget struct {
	left float64
	at   time.Time
}

func newUploadGuard(cfg Config) *uploadGuard {
	g := &uploadGuard{
		dir:      filepath.Join(cfg.DataDir, "uploads"),
		maxBoard: cfg.MaxBoardBytes,
		maxTotal: cfg.MaxStorageBytes,
		minFree:  cfg.MinFreeBytes,
		freeDisk: freeDiskBytes,
		now:      time.Now,
		boards:   make(map[string]int64),
		budgets:  make(map[string]*budget),
	}
	g.total = dirSize(g.dir)
	return g
}

// reserve claims room for a file of the notebook. Call release if it isn't stored after all.
func (g *uploadGuard) reserve(board string, size int64) (status int, msg string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	used, known := g.boards[board]
	if !known {
		used = dirSize(filepath.Join(g.dir, board))
		g.boards[board] = used
	}
	switch {
	case used+size > g.maxBoard:
		return http.StatusRequestEntityTooLarge, "this notebook has reached its storage limit"
	case g.total+size > g.maxTotal || !g.diskHasRoom(size):
		return http.StatusInsufficientStorage, "the server is out of storage space"
	}
	g.boards[board] = used + size
	g.total += size
	return 0, ""
}

func (g *uploadGuard) release(board string, size int64) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.boards[board] -= size
	g.total -= size
}

func (g *uploadGuard) hasRoom(size int64) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	return g.diskHasRoom(size)
}

func (g *uploadGuard) diskHasRoom(size int64) bool {
	if now := g.now(); now.Sub(g.lastFreeCheck) > 10*time.Second {
		free, err := g.freeDisk(g.dir)
		if err != nil {
			return true // can't tell: the other limits still hold
		}
		g.lastFree, g.lastFreeCheck = free, now
	}
	if g.lastFree-size < g.minFree {
		return false
	}
	g.lastFree -= size
	return true
}

// spend takes cost from the address's budget. When it's used up, wait says when to try again.
func (g *uploadGuard) spend(addr string, cost int64) (ok bool, wait time.Duration) {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := g.now()
	b := g.budgets[addr]
	if b == nil {
		b = &budget{left: budgetBytes, at: now}
		g.budgets[addr] = b
	}
	b.left = min(budgetBytes, b.left+now.Sub(b.at).Seconds()*budgetRefill)
	b.at = now
	if missing := float64(cost) - b.left; missing > 0 {
		return false, time.Duration(missing/budgetRefill*float64(time.Second)) + time.Second
	}
	b.left -= float64(cost)
	return true, 0
}

// forgetIdle drops addresses whose budget is full again.
func (g *uploadGuard) forgetIdle() {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := g.now()
	for addr, b := range g.budgets {
		if b.left+now.Sub(b.at).Seconds()*budgetRefill >= budgetBytes {
			delete(g.budgets, addr)
		}
	}
}

// allow charges a request to its sender and answers 429 when the budget is used up.
func (s *Server) allow(w http.ResponseWriter, r *http.Request, cost int64) bool {
	ok, wait := s.guard.spend(clientAddr(r), cost)
	if !ok {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())))
		writeJSONError(w, http.StatusTooManyRequests, "too much data from this address, try again later")
	}
	return ok
}

// clientAddr is who sent the request. The server only listens on this computer and is reached through
// the Cloudflare tunnel, which sets CF-Connecting-IP itself.
func clientAddr(r *http.Request) string {
	host := r.Header.Get("CF-Connecting-IP")
	if host == "" {
		host, _, _ = net.SplitHostPort(r.RemoteAddr)
	}
	ip, err := netip.ParseAddr(host)
	if err != nil {
		return "unknown"
	}
	if ip.Is6() && !ip.Is4In6() { // one home usually has a whole /64
		if p, err := ip.WithZone("").Prefix(64); err == nil {
			return p.String()
		}
	}
	return ip.Unmap().String()
}

func (s *Server) queryBoardExists(ctx context.Context, code string) (ok bool, err error) {
	err = s.db.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM public.boards WHERE code = $1)`, code).Scan(&ok)
	return ok, err
}

func dirSize(dir string) (n int64) {
	_ = filepath.WalkDir(dir, func(_ string, d fs.DirEntry, err error) error {
		if err == nil && d.Type().IsRegular() {
			if info, err := d.Info(); err == nil {
				n += info.Size()
			}
		}
		return nil
	})
	return n
}

func freeDiskBytes(dir string) (int64, error) {
	var st syscall.Statfs_t
	if err := syscall.Statfs(dir, &st); err != nil {
		if os.IsNotExist(err) {
			err = syscall.Statfs(filepath.Dir(dir), &st)
		}
		if err != nil {
			return 0, err
		}
	}
	return int64(st.Bavail) * int64(st.Bsize), nil
}
