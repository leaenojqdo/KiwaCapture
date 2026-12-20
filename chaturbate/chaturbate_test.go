package chaturbate

import (
	"errors"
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

func TestMouflonPlaylistWithoutKeyReturnsExplicitError(t *testing.T) {
	body := "#EXTM3U\n#EXT-X-MOUFLON:URI:https://media-hls.doppiocdn.net/b-hls-01/1_2_abc_3.mp4\nhttps://media-hls.doppiocdn.net/media.mp4\n"
	if _, err := decodeMouflonScoped("pl:test", body, "", &entity.Config{}); !errors.Is(err, internal.ErrMouflonDecrypt) {
		t.Fatalf("expected ErrMouflonDecrypt, got %v", err)
	}
}
