package chaturbate

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
)

func TestChaturbatePlaylistLeavesPlainHLSUnchanged(t *testing.T) {
	body := "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:2.0\nseg_1.ts\n"
	out, err := decodeMouflonScoped("", body, "", &entity.Config{})
	if err != nil {
		t.Fatalf("unexpected error for plain Chaturbate playlist: %v", err)
	}
	if out != body {
		t.Fatalf("plain playlist modified: got %q, want %q", out, body)
	}
}

func TestChaturbateFetchPlaylistDoesNotAcquireStripchatMouflonState(t *testing.T) {
	body := "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:2.0,\nsegment-001.ts\n"
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		_, _ = w.Write([]byte(body))
	}))
	defer server.Close()

	playlistURL := server.URL + "/master.m3u8"
	playlist, err := FetchPlaylist(
		context.Background(),
		playlistURL,
		720,
		30,
		"",
		"",
		&entity.Config{Domain: "https://chaturbate.com/"},
	)
	if err != nil {
		t.Fatalf("FetchPlaylist failed for plain Chaturbate HLS: %v", err)
	}
	if playlist.PlaylistURL != playlistURL {
		t.Fatalf("playlist URL changed: got %q, want %q", playlist.PlaylistURL, playlistURL)
	}
	if playlist.FileExt != ".ts" {
		t.Fatalf("playlist file extension = %q, want .ts", playlist.FileExt)
	}
	if playlist.MouflonPDKey != "" || playlist.MouflonScope != "" {
		t.Fatalf("plain Chaturbate playlist acquired Stripchat state: pdkey=%q scope=%q", playlist.MouflonPDKey, playlist.MouflonScope)
	}
}

func TestMouflonPlaylistWithoutKeyReturnsExplicitError(t *testing.T) {
	body := "#EXTM3U\n#EXT-X-MOUFLON:URI:https://media-hls.doppiocdn.net/b-hls-01/1_2_abc_3.mp4\nhttps://media-hls.doppiocdn.net/media.mp4\n"
	if _, err := decodeMouflonScoped("pl:test", body, "", &entity.Config{}); !errors.Is(err, internal.ErrMouflonDecrypt) {
		t.Fatalf("expected ErrMouflonDecrypt, got %v", err)
	}
}
