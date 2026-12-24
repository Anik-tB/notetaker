package main

import (
	"context"
	"log"
	"os/exec"
	"strings"
	"time"
)

const (
	awakeCheckEvery = 5 * time.Second
	// Outlasts short reconnects, so the laptop doesn't sleep in the middle of a session.
	awakeGrace = 3 * time.Minute
)

// liveSession reports whether at least two clients share a notebook right now.
func (h *Hub) liveSession() bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	for topic, peers := range h.topics {
		if strings.HasPrefix(topic, "realtime:nt-") && len(peers) >= 2 {
			return true
		}
	}
	return false
}

// keepAwakeLoop stops the laptop from sleeping (idle or lid closed) during a live session only.
func (s *Server) keepAwakeLoop(ctx context.Context) {
	if _, err := exec.LookPath("systemd-inhibit"); err != nil {
		return
	}
	t := time.NewTicker(awakeCheckEvery)
	defer t.Stop()
	var release context.CancelFunc
	var done chan struct{}
	var lastLive time.Time
	for {
		select {
		case <-ctx.Done():
			if release != nil {
				release()
				<-done
			}
			return
		case <-t.C:
		}
		if s.hub.liveSession() {
			lastLive = time.Now()
		}
		want := !lastLive.IsZero() && time.Since(lastLive) < awakeGrace
		if release != nil {
			select {
			case <-done: // the inhibitor exited on its own: allow a new one
				release()
				release = nil
			default:
			}
		}
		if want && release == nil {
			cctx, cancel := context.WithCancel(ctx)
			// cat holds the lock until its stdin closes, so it can't outlive this server.
			cmd := exec.CommandContext(cctx, "systemd-inhibit", "--what=idle:sleep:handle-lid-switch",
				"--who=NoteTaker", "--why=Live session in progress", "--mode=block", "cat")
			stdin, err := cmd.StdinPipe()
			if err == nil {
				err = cmd.Start()
			}
			if err != nil {
				cancel()
				log.Printf("keep awake: %v", err)
				continue
			}
			d := make(chan struct{})
			go func() { _ = cmd.Wait(); close(d) }()
			release = func() { _ = stdin.Close(); cancel() }
			done = d
			log.Println("Live session started: keeping the laptop awake")
		} else if !want && release != nil {
			release()
			<-done
			release = nil
			log.Println("Live session ended: laptop may sleep again")
		}
	}
}
