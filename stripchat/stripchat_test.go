package stripchat

import (
	"context"
	"errors"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
)

func TestSelectBrowserPlaylistURLPrefersRootPlaylist(t *testing.T) {
	urls := []string{
		"https://media-hls.doppiocdn.net/b-hls-06/266279385/266279385_240p.m3u8?playlistType=lowLatency&psch=v2&pkey=abc",
		"https://media-hls.doppiocdn.net/b-hls-06/266279385/266279385.m3u8?playlistType=lowLatency&psch=v2&pkey=abc&_HLS_msn=1304&_HLS_part=1",
		"https://media-hls.doppiocdn.net/b-hls-06/266279385/266279385_480p.m3u8?playlistType=lowLatency&psch=v2&pkey=abc",
	}

	got := selectBrowserPlaylistURL(urls)
	want := "https://media-hls.doppiocdn.net/b-hls-06/266279385/266279385.m3u8?playlistType=lowLatency&psch=v2&pkey=abc&_HLS_msn=1304&_HLS_part=1"
	if got != want {
		t.Fatalf("selectBrowserPlaylistURL() = %q, want %q", got, want)
	}
}

func TestSelectBrowserPlaylistURLIgnoresNonPlaylists(t *testing.T) {
	urls := []string{
		"https://stripchat.com/api/front/v3/config/initial-dynamic?requestPath=%2Ffoo",
		"https://media-hls.doppiocdn.net/b-hls-06/media.mp4",
		"https://static-proxy.strpst.com/previews/example-thumb.jpg",
	}

	if got := selectBrowserPlaylistURL(urls); got != "" {
		t.Fatalf("selectBrowserPlaylistURL() = %q, want empty", got)
	}
}

func TestSelectBrowserPlaylistURLPrefersMediaHLSOverEdgeMaster(t *testing.T) {
	urls := []string{
		"https://edge-hls.doppiocdn.net/hls/266279385/master/266279385_auto.m3u8?playlistType=lowLatency",
		"https://media-hls.doppiocdn.net/b-hls-06/266279385/266279385.m3u8?playlistType=lowLatency&psch=v2&pkey=realkey&_HLS_msn=1304&_HLS_part=1",
	}

	got := selectBrowserPlaylistURL(urls)
	want := "https://media-hls.doppiocdn.net/b-hls-06/266279385/266279385.m3u8?playlistType=lowLatency&psch=v2&pkey=realkey&_HLS_msn=1304&_HLS_part=1"
	if got != want {
		t.Fatalf("selectBrowserPlaylistURL() = %q, want %q", got, want)
	}
}

func TestSelectSummaryCardURLPrefersPreviewThumbBig(t *testing.T) {
	urls := []string{
		"https://static-proxy.strpst.com/avatars/9/1/8/example-thumb",
		"https://static-proxy.strpst.com/previews/7/2/8/example-thumb-big",
		"https://static-proxy.strpst.com/previews/7/2/8/example-full",
	}

	got := selectSummaryCardURL(urls)
	want := "https://static-proxy.strpst.com/previews/7/2/8/example-thumb-big"
	if got != want {
		t.Fatalf("selectSummaryCardURL() = %q, want %q", got, want)
	}
}

func TestSelectLiveThumbURLPrefersDoppioThumb(t *testing.T) {
	urls := []string{
		"https://static-proxy.strpst.com/previews/7/2/8/example-thumb-big",
		"https://img.doppiocdn.net/thumbs/1788052059/266279385",
	}

	got := selectLiveThumbURL(urls)
	want := "https://img.doppiocdn.net/thumbs/1788052059/266279385"
	if got != want {
		t.Fatalf("selectLiveThumbURL() = %q, want %q", got, want)
	}
}

func TestStreamInfoStatusClassification(t *testing.T) {
	cases := []struct {
		status string
		want   error
	}{
		{"private", internal.ErrPrivateStream},
		{"p2p", internal.ErrPrivateStream},
		{"groupShow", internal.ErrGroupShow},
		{"ticketShow", internal.ErrGroupShow},
		{"hidden", internal.ErrHiddenStream},
		{"offline", internal.ErrChannelOffline},
	}

	for _, tc := range cases {
		var resp camResponse
		resp.User.User.Status = tc.status
		resp.User.User.IsOnline = true
		resp.Cam.IsCamActive = true
		if _, err := streamInfoFromCamResponse(resp); !errors.Is(err, tc.want) {
			t.Fatalf("status %q err = %v, want %v", tc.status, err, tc.want)
		}
	}
}

func TestCDNFailoverAndLastWorkingHostMemory(t *testing.T) {
	ResetBrowserRecoveryCache()
	primary := "https://b-hls-05.doppiocdn.com/hls/12345/master_12345.m3u8"
	candidates := CandidateCDNURLs(primary, "stream_12345")
	if len(candidates) != 2 {
		t.Fatalf("expected 2 doppiocdn candidates, got %v", candidates)
	}
	if candidates[1] != "https://b-hls-05.doppiocdn.net/hls/12345/master_12345.m3u8" {
		t.Fatalf("unexpected alternate CDN candidate: %q", candidates[1])
	}

	RecordWorkingCDNHost("stream_12345", candidates[1])
	reordered := CandidateCDNURLs(primary, "stream_12345")
	if reordered[0] != candidates[1] {
		t.Fatalf("expected last working host first, got %v", reordered)
	}

	// Non-doppiocdn URLs (e.g. Chaturbate) must remain untouched.
	cbURL := "https://edge12.stream.highwebmedia.com/live-edge/amlst:demo/playlist.m3u8"
	cbCandidates := CandidateCDNURLs(cbURL, "cb_demo")
	if len(cbCandidates) != 1 || cbCandidates[0] != cbURL {
		t.Fatalf("Chaturbate URL should not be modified: %v", cbCandidates)
	}

	// The HAR-observed .media host is valid, but is not a .com/.net mirror
	// candidate and must be used exactly as observed.
	mediaURL := "https://media-hls.doppiocdn.media/live/master.m3u8?playlistType=lowLatency"
	mediaCandidates := CandidateCDNURLs(mediaURL, "sc_media")
	if len(mediaCandidates) != 1 || mediaCandidates[0] != mediaURL {
		t.Fatalf("observed .media CDN URL should remain untouched: %v", mediaCandidates)
	}
}

func TestBrowserRecoveryValidationAndConsumption(t *testing.T) {
	ResetBrowserRecoveryCache()
	if err := SubmitBrowserRecovery(BrowserRecoveryPayload{
		Username:    "demo",
		PlaylistURL: "http://edge-hls.doppiocdn.net/hls/1/master.m3u8?playlistType=lowLatency",
	}); err == nil {
		t.Fatal("expected non-HTTPS recovery URL to be rejected")
	}

	if err := SubmitBrowserRecovery(BrowserRecoveryPayload{
		Username:    "demo",
		PlaylistURL: "https://evil.example.com/hls/1/master.m3u8?playlistType=lowLatency",
	}); err == nil {
		t.Fatal("expected disallowed host recovery URL to be rejected")
	}
	if err := SubmitBrowserRecovery(BrowserRecoveryPayload{
		Username:    "demo",
		PlaylistURL: "https://doppiocdn.media.attacker.example/hls/1/master.m3u8?playlistType=lowLatency",
	}); err == nil {
		t.Fatal("expected spoofed .media host recovery URL to be rejected")
	}

	goodPlaylist := "https://media-hls.doppiocdn.media/b-hls-06/123/123.m3u8?playlistType=lowLatency&psch=v2&pkey=abc"
	if err := SubmitBrowserRecovery(BrowserRecoveryPayload{
		Username:    "DemoUser",
		PlaylistURL: goodPlaylist,
		ResourceURLs: []string{
			goodPlaylist,
			"https://evil.example.com/tracker.js",
		},
	}); err != nil {
		t.Fatalf("unexpected error submitting valid recovery hint: %v", err)
	}

	hint, ok := ConsumeBrowserRecovery("demouser")
	if !ok || hint.PlaylistURL != goodPlaylist {
		t.Fatalf("ConsumeBrowserRecovery = (%+v, %v), want %q", hint, ok, goodPlaylist)
	}
	if len(hint.ResourceURLs) != 1 || hint.ResourceURLs[0] != goodPlaylist {
		t.Fatalf("disallowed resource URL was not filtered: %v", hint.ResourceURLs)
	}
	if _, again := ConsumeBrowserRecovery("demouser"); again {
		t.Fatal("recovery hint should be consumed once")
	}
}

func TestSubmitBrowserRecoveryRemovesVolatileLLHLSReloadParams(t *testing.T) {
	ResetBrowserRecoveryCache()
	t.Cleanup(ResetBrowserRecoveryCache)

	const submitted = "https://media-hls.doppiocdn.media/live/master.m3u8?playlistType=lowLatency&psch=v2&pkey=a%2Fb&_HLS_msn=1304&_HLS_part=1&_HLS_skip=YES"
	const want = "https://media-hls.doppiocdn.media/live/master.m3u8?playlistType=lowLatency&psch=v2&pkey=a%2Fb"
	for _, tc := range []struct {
		name    string
		payload BrowserRecoveryPayload
	}{
		{name: "explicit playlist", payload: BrowserRecoveryPayload{Username: "reload-demo", PlaylistURL: submitted}},
		{name: "selected resource", payload: BrowserRecoveryPayload{Username: "reload-demo", ResourceURLs: []string{submitted}}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			ResetBrowserRecoveryCache()
			if err := SubmitBrowserRecovery(tc.payload); err != nil {
				t.Fatalf("SubmitBrowserRecovery: %v", err)
			}
			hint, ok := GetBrowserRecovery("reload-demo")
			if !ok {
				t.Fatal("recovery hint was not stored")
			}
			if hint.PlaylistURL != want {
				t.Fatalf("recovered playlist = %q, want %q", hint.PlaylistURL, want)
			}
		})
	}
}


func TestRecoveryHintIsRejectedWhenPlaylistPrefetchFails(t *testing.T) {
	const playlist = "https://media-hls.doppiocdn.media/live/master.m3u8?playlistType=lowLatency"
	hint := BrowserRecoveryPayload{Username: "prefetch-failure", PlaylistURL: playlist}
	called := false

	info, err := buildStreamInfoFromRecoveryHintWithFetcher(
		context.Background(),
		hint,
		&entity.Config{},
		func(_ context.Context, gotURL string) (string, error) {
			called = true
			if gotURL != playlist {
				t.Fatalf("prefetch URL = %q, want %q", gotURL, playlist)
			}
			return "", errors.New("HTTP 403")
		},
	)
	if !called {
		t.Fatal("recovery playlist was not validated")
	}
	if err == nil {
		t.Fatal("expected failed playlist prefetch to reject the recovery hint")
	}
	if info != nil {
		t.Fatalf("failed recovery returned stream info: %+v", info)
	}
}

func TestRecoveryHintValidatesPlaylistEvenWithoutObservedResources(t *testing.T) {
	const playlist = "https://media-hls.doppiocdn.media/live/master.m3u8?playlistType=lowLatency"
	hint := BrowserRecoveryPayload{Username: "no-resources", PlaylistURL: playlist}
	called := false

	info, err := buildStreamInfoFromRecoveryHintWithFetcher(
		context.Background(),
		hint,
		&entity.Config{},
		func(_ context.Context, gotURL string) (string, error) {
			called = true
			if gotURL != playlist {
				t.Fatalf("prefetch URL = %q, want %q", gotURL, playlist)
			}
			return "#EXTM3U\n#EXT-X-VERSION:3\n", nil
		},
	)
	if err != nil {
		t.Fatalf("valid playlist prefetch returned error: %v", err)
	}
	if !called {
		t.Fatal("playlist must be validated even when resource_urls is empty")
	}
	if info == nil || info.HLSURL != playlist {
		t.Fatalf("unexpected recovered stream info: %+v", info)
	}
}

func TestGetBrowserRecoveryCanBeReusedUntilExpiry(t *testing.T) {
	ResetBrowserRecoveryCache()
	t.Cleanup(ResetBrowserRecoveryCache)

	const playlist = "https://media-hls.doppiocdn.media/live/master.m3u8?playlistType=lowLatency"
	if err := SubmitBrowserRecovery(BrowserRecoveryPayload{
		Username:    "resume-demo",
		PlaylistURL: playlist,
	}); err != nil {
		t.Fatalf("SubmitBrowserRecovery: %v", err)
	}

	for attempt := 0; attempt < 3; attempt++ {
		hint, ok := GetBrowserRecovery("resume-demo")
		if !ok {
			t.Fatalf("recovery hint unavailable on reuse attempt %d", attempt+1)
		}
		if hint.PlaylistURL != playlist {
			t.Fatalf("playlist changed on reuse attempt %d: %q", attempt+1, hint.PlaylistURL)
		}
	}
}
