package main

import (
	"encoding/json"
	"hash/maphash"
	"net/http"
	"regexp"
	"time"
)

// Edits reach the others twice: at once over the WebSocket ("ops"), and through the database. When
// a saved edit was not relayed live (the sender's socket was dead, it was too big, or someone joined
// in between), the server tells the notebook to fetch it, so nobody waits for the next sync.

const (
	// A relayed edit counts as delivered only if it is saved this soon. Must stay below the time
	// clients ignore older database rows for an edit they got live (OPS_GUARD_MS, 6 s).
	relayValid = 4 * time.Second
	// At most one hint per notebook in this time (a first upload saves many batches).
	hintEvery = 400 * time.Millisecond
	// A client's own "sync" message adds nothing right after the server's.
	hintCovers   = time.Second
	maxRelayedID = 1024
)

var (
	hashSeed   = maphash.MakeSeed()
	deletedRow = maphash.String(hashSeed, "deleted")
	clientIDRe = regexp.MustCompile(`^nt/([A-Za-z0-9_-]{4,64})$`)
)

type relayedEdit struct {
	hash uint64
	at   time.Time
}

// topicSync is what the hub remembers about a notebook while someone has it open.
type topicSync struct {
	relayed  map[string][]relayedEdit
	lastJoin time.Time
	lastHint time.Time
	pending  *time.Timer
	pendingU string
}

type opsPayload struct {
	Put []savedItem `json:"put"`
	Del []string    `json:"del"`
}

type savedItem struct {
	ID   string          `json:"id"`
	Data json.RawMessage `json:"data"`
}

func (h *Hub) noteRelayed(topic string, ops opsPayload) {
	h.mu.Lock()
	defer h.mu.Unlock()
	t := h.syncs[topic]
	if t == nil {
		return
	}
	now := time.Now()
	if len(t.relayed) > maxRelayedID {
		for id, edits := range t.relayed {
			if now.Sub(edits[len(edits)-1].at) > relayValid {
				delete(t.relayed, id)
			}
		}
	}
	add := func(id string, hash uint64) {
		edits := t.relayed[id]
		for len(edits) > 0 && now.Sub(edits[0].at) > relayValid {
			edits = edits[1:]
		}
		t.relayed[id] = append(edits, relayedEdit{hash, now})
	}
	for _, it := range ops.Put {
		add(it.ID, maphash.Bytes(hashSeed, it.Data))
	}
	for _, id := range ops.Del {
		add(id, deletedRow)
	}
}

// allRelayed reports whether everyone in the notebook already got these edits live.
func (h *Hub) allRelayed(topic string, ops opsPayload) bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	t := h.syncs[topic]
	if t == nil {
		return true // nobody has it open
	}
	now := time.Now()
	seen := func(id string, hash uint64) bool {
		for _, e := range t.relayed[id] {
			if e.hash == hash && e.at.After(t.lastJoin) && now.Sub(e.at) < relayValid {
				return true
			}
		}
		return false
	}
	for _, it := range ops.Put {
		if !seen(it.ID, maphash.Bytes(hashSeed, it.Data)) {
			return false
		}
	}
	for _, id := range ops.Del {
		if !seen(id, deletedRow) {
			return false
		}
	}
	return true
}

// hintSync tells everyone in the notebook, except the client [from], that the database has news.
func (h *Hub) hintSync(topic, from string) {
	h.mu.Lock()
	t := h.syncs[topic]
	if t == nil {
		h.mu.Unlock()
		return
	}
	if t.pending != nil {
		if t.pendingU != from {
			t.pendingU = "server" // news from several people: nobody may skip it
		}
		h.mu.Unlock()
		return
	}
	if wait := hintEvery - time.Since(t.lastHint); wait > 0 {
		t.pendingU = from
		t.pending = time.AfterFunc(wait, func() {
			h.mu.Lock()
			u := t.pendingU
			t.pending = nil
			t.lastHint = time.Now()
			h.mu.Unlock()
			h.broadcast(topic, nil, syncFrame(topic, u))
		})
		h.mu.Unlock()
		return
	}
	t.lastHint = time.Now()
	h.mu.Unlock()
	h.broadcast(topic, nil, syncFrame(topic, from))
}

// hintedJustNow: a hint went out a moment ago, or is about to.
func (h *Hub) hintedJustNow(topic string) bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	t := h.syncs[topic]
	return t != nil && (t.pending != nil || time.Since(t.lastHint) < hintCovers)
}

func syncFrame(topic, from string) []byte { return eventFrame(topic, "sync", from) }

func eventFrame(topic, event, from string) []byte {
	inner, _ := json.Marshal(map[string]string{"u": from})
	payload, _ := json.Marshal(broadcastPayload{Type: "broadcast", Event: event, Payload: inner})
	out, _ := json.Marshal(phxMessage{Topic: topic, Event: "broadcast", Payload: payload})
	return out
}

// clientID is the collaborator id ("u" in realtime messages) of the device making a request.
func clientID(r *http.Request) string {
	if m := clientIDRe.FindStringSubmatch(r.Header.Get("x-client-info")); m != nil {
		return m[1]
	}
	return "server"
}

// announceSaved runs after a change was committed.
func (s *Server) announceSaved(fn string, args map[string]json.RawMessage, from string) {
	topic := "realtime:nt-" + argString(args, "p_code")
	switch fn {
	case "nt_apply":
		ops := opsPayload{Del: argStringSlice(args, "p_del")}
		if raw := args["p_put"]; isSet(raw) && json.Unmarshal(raw, &ops.Put) != nil {
			s.hub.hintSync(topic, from)
			return
		}
		if !s.hub.allRelayed(topic, ops) {
			s.hub.hintSync(topic, from)
		}
	case "nt_restore":
		// Tells clients that the database is now newer than anything they got live before this.
		s.hub.broadcast(topic, nil, eventFrame(topic, "restored", from))
		s.hub.hintSync(topic, from)
	case "nt_pages", "nt_rename_board":
		s.hub.hintSync(topic, from)
	}
}
