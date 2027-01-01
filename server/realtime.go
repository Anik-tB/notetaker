package main

import (
	"context"
	"encoding/json"
	"log"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

type Hub struct {
	mu     sync.RWMutex
	topics map[string]map[*wsClient]struct{}
	syncs  map[string]*topicSync
}

func newHub() *Hub {
	return &Hub{
		topics: make(map[string]map[*wsClient]struct{}),
		syncs:  make(map[string]*topicSync),
	}
}

func (h *Hub) join(topic string, c *wsClient) { h.joinAs(topic, "", c) }

// joinAs adds a client to a topic; view is the view code when it may only read.
func (h *Hub) joinAs(topic, view string, c *wsClient) {
	h.mu.Lock()
	defer h.mu.Unlock()
	peers := h.topics[topic]
	if peers == nil {
		peers = make(map[*wsClient]struct{})
		h.topics[topic] = peers
		h.syncs[topic] = &topicSync{relayed: make(map[string][]relayedEdit)}
	}
	h.syncs[topic].lastJoin = time.Now()
	peers[c] = struct{}{}
	c.joined[topic] = view
}

func (h *Hub) leave(topic string, c *wsClient) {
	h.mu.Lock()
	defer h.mu.Unlock()
	delete(c.joined, topic)
	if peers := h.topics[topic]; peers != nil {
		delete(peers, c)
		if len(peers) == 0 {
			delete(h.topics, topic)
			delete(h.syncs, topic)
		}
	}
}

func (h *Hub) leaveAll(c *wsClient) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for topic := range c.joined {
		if peers := h.topics[topic]; peers != nil {
			delete(peers, c)
			if len(peers) == 0 {
				delete(h.topics, topic)
				delete(h.syncs, topic)
			}
		}
	}
	clear(c.joined)
}

func (h *Hub) broadcast(topic string, sender *wsClient, msg []byte) {
	for _, p := range h.others(topic, sender) {
		_, frame := p.forPeer(topic, msg)
		p.tryEnqueue(frame)
	}
}

func (h *Hub) others(topic string, sender *wsClient) []peer {
	h.mu.RLock()
	defer h.mu.RUnlock()
	peers := h.topics[topic]
	targets := make([]peer, 0, len(peers))
	for p := range peers {
		if p != sender {
			targets = append(targets, peer{p, p.joined[topic]})
		}
	}
	return targets
}

type wsClient struct {
	conn   *websocket.Conn
	wake   chan struct{}
	joined map[string]string // topic -> view code ("" = may also send); guarded by the hub
	uid    string
	mu     sync.Mutex
	queue  []outMsg
	queued int // bytes waiting in queue
	closed bool
}

type phxMessage struct {
	Topic   string          `json:"topic"`
	Event   string          `json:"event"`
	Payload json.RawMessage `json:"payload"`
	Ref     string          `json:"ref,omitempty"`
	JoinRef string          `json:"join_ref,omitempty"`
}

func (s *Server) handleRealtimeWS(w http.ResponseWriter, r *http.Request) {
	if s.cfg.APIKey != "" && r.URL.Query().Get("apikey") != s.cfg.APIKey {
		http.Error(w, "invalid apikey", http.StatusUnauthorized)
		return
	}

	upgrader := websocket.Upgrader{
		ReadBufferSize:  8192,
		WriteBufferSize: 8192,
		CheckOrigin: func(r *http.Request) bool {
			origin := r.Header.Get("Origin")
			return origin == "" || s.isAllowedOrigin(origin)
		},
	}
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	if tc, ok := conn.UnderlyingConn().(*net.TCPConn); ok {
		_ = tc.SetNoDelay(true)
		// A small buffer keeps waiting ink in our queue, where it can still be merged.
		_ = tc.SetWriteBuffer(64 * 1024)
	}

	client := newWSClient(conn)

	done := make(chan struct{})
	go func() {
		defer close(done)
		defer conn.Close()
		client.writeLoop()
	}()

	defer func() {
		s.hub.leaveAll(client)
		client.close()
		<-done
	}()

	conn.SetReadLimit(1024 * 1024)
	_ = conn.SetReadDeadline(time.Now().Add(90 * time.Second))

	for {
		_, raw, err := conn.ReadMessage()
		if err != nil {
			return
		}
		_ = conn.SetReadDeadline(time.Now().Add(90 * time.Second))

		var msg phxMessage
		if err := json.Unmarshal(raw, &msg); err != nil {
			continue
		}

		switch msg.Event {
		case "heartbeat":
			client.tryEnqueue(phxReply(msg.Topic, msg.Ref, msg.JoinRef, "ok", json.RawMessage(`{}`)))

		case "phx_join":
			var jp struct {
				AccessToken string `json:"access_token"`
			}
			_ = json.Unmarshal(msg.Payload, &jp)
			if reason := s.authorizeJoin(client, msg.Topic, jp.AccessToken); reason != "" {
				errPayload, _ := json.Marshal(map[string]string{"reason": reason})
				client.tryEnqueue(phxReply(msg.Topic, msg.Ref, msg.JoinRef, "error", errPayload))
				continue
			}
			if code := strings.TrimPrefix(msg.Topic, notebookTopic); isViewCode(code) {
				if !s.joinView(r.Context(), client, code) {
					client.tryEnqueue(phxReply(msg.Topic, msg.Ref, msg.JoinRef, "error", json.RawMessage(`{"reason":"link turned off"}`)))
					continue
				}
			} else {
				s.hub.join(msg.Topic, client)
			}
			client.tryEnqueue(phxReply(msg.Topic, msg.Ref, msg.JoinRef, "ok", json.RawMessage(`{}`)))

		case "access_token":
			var tp struct {
				AccessToken string `json:"access_token"`
			}
			_ = json.Unmarshal(msg.Payload, &tp)
			if tp.AccessToken != "" && tp.AccessToken != s.cfg.APIKey {
				if claims, err := s.verifyJWT(tp.AccessToken); err == nil {
					client.uid = claims.Sub
				}
			}
			if msg.Ref != "" {
				client.tryEnqueue(phxReply(msg.Topic, msg.Ref, msg.JoinRef, "ok", json.RawMessage(`{}`)))
			}

		case "broadcast":
			if !s.maySend(client, msg.Topic) {
				continue
			}
			out, err := json.Marshal(phxMessage{
				Topic:   msg.Topic,
				Event:   "broadcast",
				Payload: msg.Payload,
			})
			if err != nil {
				log.Printf("broadcast marshal error: %v", err)
				continue
			}
			s.relay(client, msg, out)

		case "phx_leave":
			s.hub.leave(msg.Topic, client)
			if msg.Ref != "" {
				client.tryEnqueue(phxReply(msg.Topic, msg.Ref, msg.JoinRef, "ok", json.RawMessage(`{}`)))
			}
		}
	}
}

// relay passes a broadcast on to everyone else in the topic.
func (s *Server) relay(client *wsClient, msg phxMessage, frame []byte) {
	var b broadcastPayload
	if json.Unmarshal(msg.Payload, &b) != nil || !strings.HasPrefix(msg.Topic, "realtime:nt-") {
		s.hub.broadcast(msg.Topic, client, frame)
		return
	}
	switch b.Event {
	case "live":
		for _, p := range s.hub.others(msg.Topic, client) {
			topic, out := p.forPeer(msg.Topic, frame)
			_, live := p.forPeer(msg.Topic, b.Payload)
			p.enqueueLive(topic, live, out)
		}
		return
	case "sync":
		if s.hub.hintedJustNow(msg.Topic) {
			return
		}
	}
	s.hub.broadcast(msg.Topic, client, frame)
	if b.Event == "ops" {
		var ops opsPayload
		if json.Unmarshal(b.Payload, &ops) == nil {
			s.hub.noteRelayed(msg.Topic, ops)
		}
	}
}

// maySend: viewers are joined under the notebook's real topic, which they don't know, and read only.
func (s *Server) maySend(c *wsClient, topic string) bool {
	s.hub.mu.RLock()
	defer s.hub.mu.RUnlock()
	view, ok := c.joined[topic]
	return ok && view == ""
}

func (s *Server) joinView(ctx context.Context, c *wsClient, view string) bool {
	code, ok, err := s.resolveView(ctx, view)
	if err != nil || !ok {
		return false
	}
	topic := notebookTopic + code
	s.hub.joinAs(topic, view, c)
	// Turned off while joining: dropViewers may have run just before we were in the list.
	if _, ok, err := s.resolveView(ctx, view); err != nil || !ok {
		s.hub.leave(topic, c)
		return false
	}
	return true
}

func (s *Server) authorizeJoin(c *wsClient, topic, accessToken string) string {
	if accessToken != "" && accessToken != s.cfg.APIKey {
		claims, err := s.verifyJWT(accessToken)
		if err != nil {
			return "unauthorized"
		}
		c.uid = claims.Sub
	}
	if strings.HasPrefix(topic, "realtime:user-") {
		expectedUID := strings.TrimPrefix(topic, "realtime:user-")
		if c.uid == "" || c.uid != expectedUID {
			return "unauthorized"
		}
		return ""
	}
	if strings.HasPrefix(topic, "realtime:nt-") {
		code := strings.TrimPrefix(topic, "realtime:nt-")
		if len(code) < 6 || len(code) > 64 {
			return "invalid topic"
		}
		return ""
	}
	return "unknown topic"
}

func phxReply(topic, ref, joinRef, status string, resp json.RawMessage) []byte {
	payload, _ := json.Marshal(struct {
		Status   string          `json:"status"`
		Response json.RawMessage `json:"response"`
	}{Status: status, Response: resp})
	b, _ := json.Marshal(phxMessage{
		Topic:   topic,
		Event:   "phx_reply",
		Payload: payload,
		Ref:     ref,
		JoinRef: joinRef,
	})
	return b
}
