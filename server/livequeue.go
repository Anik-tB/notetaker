package main

import (
	"bytes"
	"encoding/json"
	"time"

	"github.com/gorilla/websocket"
)

// A client this far behind is cut off: it reconnects and fetches what it missed from the database.
const maxQueuedBytes = 4 * 1024 * 1024

// outMsg is one frame waiting for a client. "live" frames (wet ink, cursors) can be merged with the
// next one from the same person while they wait; everything else is delivered as it came.
type outMsg struct {
	data   []byte
	size   int
	topic  string
	live   json.RawMessage            // the live payload, nil for other frames
	merged map[string]json.RawMessage // set once something was merged into it
}

func (m *outMsg) frame() []byte {
	if m.merged == nil {
		return m.data
	}
	inner, _ := json.Marshal(m.merged)
	payload, _ := json.Marshal(broadcastPayload{Type: "broadcast", Event: "live", Payload: inner})
	out, _ := json.Marshal(phxMessage{Topic: m.topic, Event: "broadcast", Payload: payload})
	return out
}

type broadcastPayload struct {
	Type    string          `json:"type,omitempty"`
	Event   string          `json:"event"`
	Payload json.RawMessage `json:"payload"`
}

func newWSClient(conn *websocket.Conn) *wsClient {
	return &wsClient{conn: conn, wake: make(chan struct{}, 1), joined: make(map[string]struct{})}
}

func (c *wsClient) signal() {
	select {
	case c.wake <- struct{}{}:
	default:
	}
}

// tryEnqueue queues a frame that must arrive. Nothing is ever dropped silently: a client that
// can't keep up is disconnected, and catches up from the database when it reconnects.
func (c *wsClient) tryEnqueue(msg []byte) {
	c.enqueue(outMsg{data: msg, size: len(msg)})
}

// enqueueLive queues a live frame, folding it into one that is still waiting. A slow client then
// gets fewer, bigger updates (with every ink point) instead of a growing delay.
func (c *wsClient) enqueueLive(topic string, live json.RawMessage, frame []byte) {
	c.enqueue(outMsg{data: frame, size: len(frame), topic: topic, live: live})
}

func (c *wsClient) enqueue(m outMsg) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return
	}
	if m.live != nil && c.mergeQueued(&m) {
		return
	}
	if c.queued+m.size > maxQueuedBytes && len(c.queue) > 0 {
		c.closed = true
		c.queue, c.queued = nil, 0
		if c.conn != nil {
			_ = c.conn.Close()
		}
		c.signal()
		return
	}
	c.queue = append(c.queue, m)
	c.queued += m.size
	c.signal()
}

// mergeQueued folds m into the newest waiting live frame of the same person. It never reaches
// past another kind of frame, so strokes and the edits that finish them stay in order.
func (c *wsClient) mergeQueued(m *outMsg) bool {
	if len(c.queue) == 0 {
		return false
	}
	var next map[string]json.RawMessage
	if json.Unmarshal(m.live, &next) != nil || next["u"] == nil {
		return false
	}
	for i := len(c.queue) - 1; i >= 0; i-- {
		q := &c.queue[i]
		if q.live == nil {
			return false
		}
		if q.topic != m.topic {
			continue
		}
		prev := q.merged
		if prev == nil {
			if json.Unmarshal(q.live, &prev) != nil {
				return false
			}
		}
		if !bytes.Equal(prev["u"], next["u"]) {
			continue
		}
		if !mergeLive(prev, next) {
			return false
		}
		q.merged = prev
		q.size += m.size
		c.queued += m.size
		return true
	}
	return false
}

// mergeLive adds a newer live update to an older one. Ink points are appended, the rest is replaced.
// Returns false, leaving prev untouched, when they can't share a message (two different strokes).
func mergeLive(prev, next map[string]json.RawMessage) bool {
	stroke := next["s"]
	if isSet(prev["s"]) && isSet(stroke) {
		var a, b map[string]json.RawMessage
		if json.Unmarshal(prev["s"], &a) != nil || json.Unmarshal(stroke, &b) != nil || !bytes.Equal(a["id"], b["id"]) {
			return false
		}
		b["p"] = joinArrays(a["p"], b["p"])
		stroke, _ = json.Marshal(b)
	}
	// The ids of moved items are only sent now and then: keep them when the newer message has none.
	act, hasAct := next["act"]
	if isSet(prev["act"]) && isSet(act) {
		var a, b map[string]json.RawMessage
		if json.Unmarshal(prev["act"], &a) == nil && json.Unmarshal(act, &b) == nil &&
			isSet(a["ids"]) && !isSet(b["ids"]) && bytes.Equal(a["k"], b["k"]) {
			b["ids"] = a["ids"]
			act, _ = json.Marshal(b)
		}
	}
	for k, v := range next {
		prev[k] = v
	}
	if isSet(stroke) {
		prev["s"] = stroke
	}
	if hasAct {
		prev["act"] = act
	}
	return true
}

func isSet(v json.RawMessage) bool { return len(v) > 0 && !bytes.Equal(v, []byte("null")) }

func joinArrays(a, b json.RawMessage) json.RawMessage {
	ai, bi := arrayBody(a), arrayBody(b)
	out := append(make([]byte, 0, len(ai)+len(bi)+3), '[')
	out = append(out, ai...)
	if len(ai) > 0 && len(bi) > 0 {
		out = append(out, ',')
	}
	return append(append(out, bi...), ']')
}

func arrayBody(v json.RawMessage) []byte {
	v = bytes.TrimSpace(v)
	if len(v) < 2 || v[0] != '[' {
		return nil
	}
	return bytes.TrimSpace(v[1 : len(v)-1])
}

// next waits for a frame to send; ok is false once the client is closed and the queue is empty.
func (c *wsClient) next() (frame []byte, ok bool) {
	for {
		c.mu.Lock()
		if len(c.queue) > 0 {
			m := c.queue[0]
			c.queue[0] = outMsg{}
			c.queue = c.queue[1:]
			c.queued -= m.size
			c.mu.Unlock()
			return m.frame(), true
		}
		closed := c.closed
		c.mu.Unlock()
		if closed {
			return nil, false
		}
		<-c.wake
	}
}

func (c *wsClient) close() {
	c.mu.Lock()
	c.closed = true
	c.mu.Unlock()
	c.signal()
}

func (c *wsClient) writeLoop() {
	for {
		frame, ok := c.next()
		if !ok {
			return
		}
		_ = c.conn.SetWriteDeadline(time.Now().Add(15 * time.Second))
		if err := c.conn.WriteMessage(websocket.TextMessage, frame); err != nil {
			return
		}
	}
}
