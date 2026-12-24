package main

import (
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
}

func newHub() *Hub {
	return &Hub{
		topics: make(map[string]map[*wsClient]struct{}),
	}
}

func (h *Hub) join(topic string, c *wsClient) {
	h.mu.Lock()
	defer h.mu.Unlock()
	peers := h.topics[topic]
	if peers == nil {
		peers = make(map[*wsClient]struct{})
		h.topics[topic] = peers
	}
	peers[c] = struct{}{}
	c.joined[topic] = struct{}{}
}

func (h *Hub) leave(topic string, c *wsClient) {
	h.mu.Lock()
	defer h.mu.Unlock()
	delete(c.joined, topic)
	if peers := h.topics[topic]; peers != nil {
		delete(peers, c)
		if len(peers) == 0 {
			delete(h.topics, topic)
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
			}
		}
	}
	clear(c.joined)
}

func (h *Hub) broadcast(topic string, sender *wsClient, msg []byte) {
	h.mu.RLock()
	peers := h.topics[topic]
	targets := make([]*wsClient, 0, len(peers))
	for p := range peers {
		if p != sender {
			targets = append(targets, p)
		}
	}
	h.mu.RUnlock()

	for _, p := range targets {
		p.tryEnqueue(msg)
	}
}

type wsClient struct {
	conn   *websocket.Conn
	send   chan []byte
	joined map[string]struct{}
	uid    string
	mu     sync.RWMutex
	closed bool
}

func (c *wsClient) tryEnqueue(msg []byte) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if c.closed {
		return
	}
	select {
	case c.send <- msg:
	default:
		// Drop packet for a stalled slow client instead of blocking active drawers.
	}
}

func (c *wsClient) close() {
	c.mu.Lock()
	if !c.closed {
		c.closed = true
		close(c.send)
	}
	c.mu.Unlock()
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
	}

	client := &wsClient{
		conn:   conn,
		send:   make(chan []byte, 128),
		joined: make(map[string]struct{}),
	}

	done := make(chan struct{})
	go func() {
		defer close(done)
		defer conn.Close()
		for msg := range client.send {
			_ = conn.SetWriteDeadline(time.Now().Add(15 * time.Second))
			if err := conn.WriteMessage(websocket.TextMessage, msg); err != nil {
				return
			}
		}
	}()

	defer func() {
		s.hub.leaveAll(client)
		client.close()
		<-done
	}()

	conn.SetReadLimit(512 * 1024)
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
			s.hub.join(msg.Topic, client)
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
			if !s.isJoined(client, msg.Topic) {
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
			s.hub.broadcast(msg.Topic, client, out)

		case "phx_leave":
			s.hub.leave(msg.Topic, client)
			if msg.Ref != "" {
				client.tryEnqueue(phxReply(msg.Topic, msg.Ref, msg.JoinRef, "ok", json.RawMessage(`{}`)))
			}
		}
	}
}

func (s *Server) isJoined(c *wsClient, topic string) bool {
	s.hub.mu.RLock()
	defer s.hub.mu.RUnlock()
	_, ok := c.joined[topic]
	return ok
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
