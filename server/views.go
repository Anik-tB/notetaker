package main

import (
	"bytes"
	"context"
	"errors"
	"strings"

	"github.com/jackc/pgx/v5"
)

// A notebook's code lets anyone edit it. Its view code ("v-…", made on request) only lets them read:
// the server refuses their changes, and puts the view code in place of the real one in everything
// they receive (the real code is part of image links and realtime topics).

const notebookTopic = "realtime:nt-"

func isViewCode(code string) bool { return strings.HasPrefix(code, "v-") }

// queryView finds the notebook a view code belongs to. Not cached: a link that was turned off must
// stop working at once.
func (s *Server) queryView(ctx context.Context, view string) (code string, ok bool, err error) {
	err = s.db.QueryRow(ctx, `SELECT code FROM public.boards WHERE view_code = $1`, view).Scan(&code)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", false, nil
	}
	return code, err == nil, err
}

func hideCode(data []byte, code, view string) []byte {
	return bytes.ReplaceAll(data, []byte(code), []byte(view))
}

// peer is someone who should get a frame; view is set when they only have the view code.
type peer struct {
	*wsClient
	view string
}

// forPeer returns the topic and data as this peer may see them.
func (p peer) forPeer(topic string, data []byte) (string, []byte) {
	if p.view == "" {
		return topic, data
	}
	return notebookTopic + p.view, hideCode(data, strings.TrimPrefix(topic, notebookTopic), p.view)
}

// dropViewers disconnects everyone who has the notebook open through its view link.
func (h *Hub) dropViewers(topic string) {
	for _, p := range h.others(topic, nil) {
		if p.view != "" {
			h.leave(topic, p.wsClient)
			p.close()
		}
	}
}
