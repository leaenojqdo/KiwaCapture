package stripchat

import (
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
)

func encryptMouflonTestToken(plain, pdkey string) string {
	hash := sha256.Sum256([]byte(pdkey))
	xored := make([]byte, len(plain))
	for i := 0; i < len(plain); i++ {
		xored[i] = plain[i] ^ hash[i%len(hash)]
	}
	b64 := strings.TrimRight(base64.StdEncoding.EncodeToString(xored), "=")
	runes := []rune(b64)
	for i, j := 0, len(runes)-1; i < j; i, j = i+1, j-1 {
		runes[i], runes[j] = runes[j], runes[i]
	}
	return string(runes)
}

func TestBrowserRecoveryLearnsScopedMaskFromMatchingSegment(t *testing.T) {
	ResetPDKeyCache()
	t.Cleanup(ResetPDKeyCache)

	const (
		scope = "pl:media-hls.doppiocdn.media/b-hls-17/115716302/115716302_480p.m3u8|pkey:recovery-pkey"
		plain = "mediafiletokenABC"
		key   = "simulated-player-pdkey"
	)
	encryptedToken := encryptMouflonTestToken(plain, key)
	encryptedURI := "https://media-hls.doppiocdn.media/b-hls-17/115716302/115716302_480p_h264_628_" +
		encryptedToken + "_1797835699_part0.mp4"
	resolvedURI := "https://media-hls.doppiocdn.media/b-hls-17/115716302/115716302_480p_h264_628_" +
		plain + "_1797835699_part0.mp4"
	playlistBody := "#EXTM3U\n#EXT-X-MOUFLON:URI:" + encryptedURI + "\n" +
		"https://media-hls.doppiocdn.media/media.mp4\n"

	if !learnBrowserDecryptMaskScoped(scope, playlistBody, []string{resolvedURI}, &entity.Config{}) {
		t.Fatal("expected browser playlist/segment pair to produce a scoped MOUFLON mask")
	}
	got, err := DecryptMouflonURIScoped(scope, encryptedURI, "derived")
	if err != nil {
		t.Fatalf("decrypt with browser-derived scoped mask: %v", err)
	}
	if got != resolvedURI {
		t.Fatalf("decrypted URI = %q, want %q", got, resolvedURI)
	}
}

func TestBrowserRecoveryLearnsScopedMaskFromRelativeSegmentURI(t *testing.T) {
	ResetPDKeyCache()
	t.Cleanup(ResetPDKeyCache)

	const (
		playlistURL = "https://media-hls.doppiocdn.media/b-hls-17/115716302/115716302_480p.m3u8?playlistType=lowLatency&pkey=recovery-pkey"
		scope       = "pl:media-hls.doppiocdn.media/b-hls-17/115716302/115716302_480p.m3u8|pkey:recovery-pkey"
		plain       = "relativeSegmentToken"
		key         = "simulated-player-pdkey"
	)
	encryptedToken := encryptMouflonTestToken(plain, key)
	segmentName := "115716302_480p_h264_628_" + encryptedToken + "_1797835699_part0.mp4"
	resolvedName := "115716302_480p_h264_628_" + plain + "_1797835699_part0.mp4"
	resolvedURI := "https://media-hls.doppiocdn.media/b-hls-17/115716302/" + resolvedName
	playlistBody := "#EXTM3U\n#EXT-X-MOUFLON:URI:" + segmentName + "\n"

	if !learnBrowserDecryptMaskScopedWithBase(scope, playlistURL, playlistBody, []string{resolvedURI}, &entity.Config{}) {
		t.Fatal("expected relative playlist URI to match the absolute WebView segment URL")
	}
	encryptedURI := "https://media-hls.doppiocdn.media/b-hls-17/115716302/" + segmentName
	got, err := DecryptMouflonURIScoped(scope, encryptedURI, "derived")
	if err != nil {
		t.Fatalf("decrypt with browser-derived scoped mask: %v", err)
	}
	if got != resolvedURI {
		t.Fatalf("decrypted URI = %q, want %q", got, resolvedURI)
	}
}

func TestResolveStripchatPlaylistReferenceRejectsUntrustedHosts(t *testing.T) {
	const base = "https://media-hls.doppiocdn.media/live/playlist.m3u8"
	if got := resolveStripchatPlaylistReference(base, "//attacker.example/segment.mp4"); got != "" {
		t.Fatalf("untrusted absolute-path reference resolved to %q", got)
	}
	if got := resolveStripchatPlaylistReference(base, "https://attacker.example/segment.mp4"); got != "" {
		t.Fatalf("untrusted absolute URL resolved to %q", got)
	}
	if got := resolveStripchatPlaylistReference(base, "https://user@media-hls.doppiocdn.media/segment.mp4"); got != "" {
		t.Fatalf("URL with userinfo resolved to %q", got)
	}
	if got := resolveStripchatPlaylistReference(base, "https://media-hls.doppiocdn.media:8443/segment.mp4"); got != "" {
		t.Fatalf("nonstandard port resolved to %q", got)
	}
}

func TestExtractMediaPKey(t *testing.T) {
	js := `a.uwghn(a[n(777)](a[o(322)](20280[n(t)](36)[n(748)+"e"]()+function(){function e(e,t,r,i){return n(i- -1336)}var t={tAGnw:function(e,t){return a[yt(336)](e,t)},aqzdy:function(e,t){return a[yt(441)](e,t)},dyyQq:function(e,t){return a[yt(380)](e,t)}};function r(e,t,r,i){return o(r- -274)}function i(e,t,r,i){return o(e- -898)}var s=Array.prototype[i(-562)][e(0,0,0,-476)](arguments),l=s[i(-657)]();return s[e(0,0,0,-546)]()[i(-613)](function(e,i){function n(e,t,i,n){return r(0,0,i-1166)}return String[n(0,0,1208)+"de"](t.tAGnw(t[r(0,0,-22)](t[n(0,0,1108)](e,l),25),i))})[e(0,0,0,-510)]("")}(8,143),50708358[s(0,0,-309)](36)[n(748)+"e"]())+13..toString(36)[s(0,0,-404)+"e"]()[s(0,0,-282)]("")[s(0,0,-351)](function(e){return String.fromCharCode(a.tQORo(e[n(802)](),-13))}).join(""),26[s(0,0,-309)](36)[o(232)+"e"]()),function(){function e(e,t,r,i){return s(0,0,t-1638)}function t(e,t,r,i){return n(i- -319)}var r=Array[o(0,530,0,535)][o(0,579,0,517)][e(0,1346)](arguments),i=r[o(0,484,0,503)]();function o(e,t,r,i){return s(0,0,t-879)}return r[e(0,1276)]()[t(0,0,0,482)](function(r,n){function s(e,r,i,n){return t(0,0,0,e-180)}return String.fromCharCode(a[s(675)](a[s(622)](a[e(0,1322)](r,i),58),n))})[o(0,553)]("")}(16,134,184,152,143,189)))`

	key, ok := extractMediaPKey(js)
	if !ok {
		t.Fatalf("expected pkey expression to be extracted: start=%d mid=%d end=%d",
			len(reNativePKeyStart.FindStringSubmatch(js)),
			len(reNativePKeyMid.FindStringSubmatch(js)),
			len(reNativePKeyEnd.FindStringSubmatch(js)))
	}
	if key != "fncnu6utiWqsDLk8" {
		t.Fatalf("unexpected pkey: %q", key)
	}
}

func TestMouflonDecryptAndKeyRotation(t *testing.T) {
	cache := NewMouflonCache(8, 10*time.Minute, 1*time.Minute)
	scope := "pl:media-hls.doppiocdn.net/hls/100/100.m3u8|pkey:pkeyA"
	keyOld := "OldKey1234567890"
	keyNew := "NewKey0987654321"
	plain := "abcDEF1234567890"

	encOld := fmt.Sprintf("https://media-hls.doppiocdn.net/b-hls-01/100_12_%s_34.mp4", encryptMouflonTestToken(plain, keyOld))
	encNew := fmt.Sprintf("https://media-hls.doppiocdn.net/b-hls-01/100_13_%s_35.mp4", encryptMouflonTestToken(plain, keyNew))

	got, err := cache.DecryptURI(scope, encOld, keyOld, &entity.Config{})
	if err != nil {
		t.Fatalf("DecryptURI old key failed: %v", err)
	}
	if !strings.Contains(got, plain) {
		t.Fatalf("DecryptURI old key = %q, expected %q", got, plain)
	}

	// Simulate key rotation: old key must fail cleanly with ErrMouflonDecrypt.
	if _, err := cache.DecryptURI(scope, encNew, keyOld, &entity.Config{}); !errors.Is(err, internal.ErrMouflonDecrypt) {
		t.Fatalf("expected ErrMouflonDecrypt on rotated key, got %v", err)
	}

	cache.playerCandidates = []string{keyOld, keyNew}
	cache.playerCandidatesAt = time.Now()
	found := cache.TryFindWorkingKey(scope, encNew, &entity.Config{})
	if found != keyNew {
		t.Fatalf("TryFindWorkingKey after rotation = %q, want %q", found, keyNew)
	}
}

func TestMouflonCacheIsolationAndConcurrency(t *testing.T) {
	cache := NewMouflonCache(4, 5*time.Minute, 1*time.Minute)
	keyA := "ChannelAKey12345"
	keyB := "ChannelBKey67890"
	plainA := "segmentTokenAAAA"
	plainB := "segmentTokenBBBB"

	scopeA := "pl:media-hls.doppiocdn.net/a/a.m3u8|pkey:pA"
	scopeB := "pl:media-hls.doppiocdn.net/b/b.m3u8|pkey:pB"

	encA := fmt.Sprintf("https://media-hls.doppiocdn.net/a/_10_%s_20.mp4", encryptMouflonTestToken(plainA, keyA))
	resA := fmt.Sprintf("https://media-hls.doppiocdn.net/a/_10_%s_20.mp4", plainA)
	encB := fmt.Sprintf("https://media-hls.doppiocdn.net/b/_11_%s_21.mp4", encryptMouflonTestToken(plainB, keyB))
	resB := fmt.Sprintf("https://media-hls.doppiocdn.net/b/_11_%s_21.mp4", plainB)

	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		if !cache.LearnMaskFromPair(scopeA, encA, resA, &entity.Config{}) {
			t.Errorf("failed to learn mask for scopeA")
		}
	}()
	go func() {
		defer wg.Done()
		if !cache.LearnMaskFromPair(scopeB, encB, resB, &entity.Config{}) {
			t.Errorf("failed to learn mask for scopeB")
		}
	}()
	wg.Wait()

	gotA, err := cache.DecryptURI(scopeA, encA, "derived", &entity.Config{})
	if err != nil || !strings.Contains(gotA, plainA) {
		t.Fatalf("scopeA derived decrypt = (%q, %v), want %q", gotA, err, plainA)
	}
	gotB, err := cache.DecryptURI(scopeB, encB, "derived", &entity.Config{})
	if err != nil || !strings.Contains(gotB, plainB) {
		t.Fatalf("scopeB derived decrypt = (%q, %v), want %q", gotB, err, plainB)
	}

	// Cross-scope pair with mismatched segment coordinates must be rejected.
	if cache.LearnMaskFromPair(scopeA, encA, resB, &entity.Config{}) {
		t.Fatal("expected mismatched segment coordinates to be rejected")
	}
}

func TestMouflonCacheTTLExpiryAndEviction(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	cache := NewMouflonCache(2, 10*time.Minute, 2*time.Minute)
	cache.now = func() time.Time { return now }

	plain := "validToken123456"
	key := "ValidKey12345678"
	enc := fmt.Sprintf("https://media-hls.doppiocdn.net/x/_1_%s_2.mp4", encryptMouflonTestToken(plain, key))
	res := fmt.Sprintf("https://media-hls.doppiocdn.net/x/_1_%s_2.mp4", plain)

	cache.LearnMaskFromPair("s1", enc, res, &entity.Config{})
	now = now.Add(time.Minute)
	cache.LearnMaskFromPair("s2", enc, res, &entity.Config{})
	now = now.Add(time.Minute)
	cache.LearnMaskFromPair("s3", enc, res, &entity.Config{})

	if cache.EntryCount() != 2 {
		t.Fatalf("EntryCount = %d, want bounded limit 2", cache.EntryCount())
	}

	// Advance past positive TTL: derived mask must expire cleanly.
	now = now.Add(15 * time.Minute)
	if _, err := cache.DecryptURI("s3", enc, "derived", &entity.Config{}); !errors.Is(err, internal.ErrMouflonDecrypt) {
		t.Fatalf("expected expired mask to return ErrMouflonDecrypt, got %v", err)
	}
}
