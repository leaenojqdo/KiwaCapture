package chaturbate

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/binary"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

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
	var receivedCookie string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		receivedCookie = r.Header.Get("Cookie")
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
		&entity.Config{
			Domain: "https://chaturbate.com/", ChaturbateCookies: "cb_session=private", StripchatCookies: "sc_session=private",
		},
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
	if receivedCookie != "" {
		t.Fatalf("Chaturbate media request unexpectedly sent cookies")
	}
}

func TestFetchPlaylistWithClientDecryptsSimulatedAES128Segments(t *testing.T) {
	var playlistHeaders, segmentHeaders []http.Header
	var keyHeaders []http.Header
	key := []byte("0123456789abcdef")
	iv := make([]byte, aes.BlockSize)
	iv[aes.BlockSize-1] = 1
	plain := []byte("simulated HLS segment")
	pad := aes.BlockSize - len(plain)%aes.BlockSize
	for i := 0; i < pad; i++ {
		plain = append(plain, byte(pad))
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		t.Fatal(err)
	}
	encrypted := make([]byte, len(plain))
	cipher.NewCBCEncrypter(block, iv).CryptBlocks(encrypted, plain)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/media.m3u8":
			playlistHeaders = append(playlistHeaders, r.Header.Clone())
			_, _ = fmt.Fprint(w, "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:1\n#EXT-X-TARGETDURATION:1\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x00000000000000000000000000000001\n#EXTINF:1.0,\nsegment-001.ts\n")
		case "/key.bin":
			keyHeaders = append(keyHeaders, r.Header.Clone())
			_, _ = w.Write(key)
		case "/segment-001.ts":
			segmentHeaders = append(segmentHeaders, r.Header.Clone())
			_, _ = w.Write(encrypted)
		default:
			http.NotFound(w, r)
		}
	}))
	defer server.Close()

	mediaClient := internal.NewStripchatMediaReq(internal.StripchatMediaRequestContext{
		TopLevelURL: "https://stripchat.com/demo",
		Referer:     "https://stripchat.com/demo",
		Origin:      "https://stripchat.com",
		UserAgent:   "WebView-Stripchat-Test",
	})
	playlist, err := FetchPlaylistWithClient(
		context.Background(), server.URL+"/media.m3u8", 720, 30, "", mediaClient,
		&entity.Config{StripchatDomain: "https://stripchat.com/"},
	)
	if err != nil {
		t.Fatalf("FetchPlaylistWithClient failed: %v", err)
	}
	stop := errors.New("stop after first simulated segment")
	watchErr := playlist.WatchSegments(context.Background(), func(segment []byte, _ float64) error {
		if string(segment) != "simulated HLS segment" {
			t.Fatalf("decrypted segment = %q", segment)
		}
		return stop
	})
	if !errors.Is(watchErr, stop) {
		t.Fatalf("WatchSegments error = %v, want simulated stop", watchErr)
	}
	if len(playlistHeaders) < 2 || len(keyHeaders) != 1 || len(segmentHeaders) != 1 {
		t.Fatalf("playlist requests=%d key requests=%d segment requests=%d", len(playlistHeaders), len(keyHeaders), len(segmentHeaders))
	}
	for _, headers := range []http.Header{playlistHeaders[0], playlistHeaders[1], keyHeaders[0], segmentHeaders[0]} {
		if got := headers.Get("Cookie"); got != "" {
			t.Fatalf("local simulated resource received unexpected cookie")
		}
	}
	if !strings.Contains(playlist.PlaylistURL, "media.m3u8") {
		t.Fatalf("unexpected playlist URL %q", playlist.PlaylistURL)
	}
}

func TestMouflonPlaylistWithoutKeyReturnsExplicitError(t *testing.T) {
	body := "#EXTM3U\n#EXT-X-MOUFLON:URI:https://media-hls.doppiocdn.net/b-hls-01/1_2_abc_3.mp4\nhttps://media-hls.doppiocdn.net/media.mp4\n"
	if _, err := decodeMouflonScoped("pl:test", body, "", &entity.Config{}); !errors.Is(err, internal.ErrMouflonDecrypt) {
		t.Fatalf("expected ErrMouflonDecrypt, got %v", err)
	}
}

func TestWatchVideoOnlySegmentsRetriesTransientDownloadFailure(t *testing.T) {
	segmentRequests := 0
	playlistBody := "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:1\n#EXT-X-TARGETDURATION:1\n#EXTINF:1.0,\nsegment-001.ts\n"
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/media.m3u8":
			_, _ = fmt.Fprint(w, playlistBody)
		case "/segment-001.ts":
			segmentRequests++
			if segmentRequests <= 3 {
				http.Error(w, "temporary CDN failure", http.StatusServiceUnavailable)
				return
			}
			_, _ = w.Write([]byte("recovered segment"))
		default:
			http.NotFound(w, r)
		}
	}))
	defer server.Close()

	playlist, err := FetchPlaylist(
		context.Background(), server.URL+"/media.m3u8", 720, 30, "", "", &entity.Config{},
	)
	if err != nil {
		t.Fatalf("FetchPlaylist failed: %v", err)
	}

	stop := errors.New("stop after recovered segment")
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	err = playlist.WatchSegments(ctx, func(segment []byte, _ float64) error {
		if string(segment) != "recovered segment" {
			t.Fatalf("segment = %q, want recovered segment", segment)
		}
		return stop
	})
	if !errors.Is(err, stop) {
		t.Fatalf("WatchSegments error = %v, want stop after retry", err)
	}
	if segmentRequests != 4 {
		t.Fatalf("segment requests = %d, want 4 (three failed attempts and one later successful poll)", segmentRequests)
	}
}

func TestWatchVideoOnlySegmentsReportsPartialOnlyLLHLSPlaylist(t *testing.T) {
	playlistBody := "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXT-X-PART:DURATION=0.5,URI=\"part-001.m4s\"\n"
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = fmt.Fprint(w, playlistBody)
	}))
	defer server.Close()

	playlist, err := FetchPlaylist(
		context.Background(), server.URL+"/media.m3u8", 540, 30, "", "", &entity.Config{},
	)
	if err != nil {
		t.Fatalf("FetchPlaylist failed: %v", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	err = playlist.WatchSegments(ctx, func([]byte, float64) error {
		t.Fatal("partial-only playlist must not be silently treated as a captured recording")
		return nil
	})
	if err == nil || !strings.Contains(err.Error(), "partial-segment capture is not implemented") {
		t.Fatalf("WatchSegments error = %v, want explicit LL-HLS partial-only diagnostic", err)
	}
}



func TestParseMP4BoxesSupportsExtendedAndToEndSizes(t *testing.T) {
	payload := []byte("extended payload")
	extended := make([]byte, 16+len(payload))
	binary.BigEndian.PutUint32(extended[:4], 1)
	copy(extended[4:8], "free")
	binary.BigEndian.PutUint64(extended[8:16], uint64(len(extended)))
	copy(extended[16:], payload)

	boxes, err := parseMP4Boxes(extended)
	if err != nil {
		t.Fatalf("parse extended-size box: %v", err)
	}
	if len(boxes) != 1 || boxes[0].typ != "free" || string(boxes[0].data[8:]) != string(payload) {
		t.Fatalf("unexpected normalized extended box: %#v", boxes)
	}

	toEnd := make([]byte, 8+len(payload))
	binary.BigEndian.PutUint32(toEnd[:4], 0)
	copy(toEnd[4:8], "free")
	copy(toEnd[8:], payload)
	boxes, err = parseMP4Boxes(toEnd)
	if err != nil {
		t.Fatalf("parse size-to-end box: %v", err)
	}
	if len(boxes) != 1 || string(boxes[0].data[8:]) != string(payload) {
		t.Fatalf("unexpected normalized size-to-end box: %#v", boxes)
	}
}

func TestParseMP4BoxesRejectsTrailingAndTruncatedHeaders(t *testing.T) {
	valid := makeMP4Box("free", []byte("payload"))
	for _, data := range [][]byte{append(append([]byte(nil), valid...), 1, 2, 3), []byte{0, 0, 0, 1, 'f', 'r', 'e', 'e', 0, 0, 0}} {
		if _, err := parseMP4Boxes(data); err == nil {
			t.Fatalf("expected malformed box sequence to be rejected: %x", data)
		}
	}
}

func TestValidateTRUNBoxRejectsEmptyAndTruncatedSampleTables(t *testing.T) {
	zeroSamples := makeMP4Box("trun", []byte{0, 0, 0, 0, 0, 0, 0, 0})
	if err := validateTRUNBox(zeroSamples); err == nil {
		t.Fatal("expected zero-sample trun to be rejected")
	}
	// One sample with sample_size present, but no corresponding 4-byte value.
	truncated := makeMP4Box("trun", []byte{0, 0, 2, 0, 0, 0, 0, 1})
	if err := validateTRUNBox(truncated); err == nil {
		t.Fatal("expected truncated trun sample table to be rejected")
	}
	valid := makeMP4Box("trun", []byte{0, 0, 2, 0, 0, 0, 0, 1, 0, 0, 0, 10})
	if err := validateTRUNBox(valid); err != nil {
		t.Fatalf("valid trun rejected: %v", err)
	}
}

// TestBuildSeekIndexNormalizesFragmentDecodeTimes builds a tiny fragmented MP4
// with a non-zero decode-time origin and verifies the output starts at zero.
func TestBuildSeekIndexNormalizesFragmentDecodeTimes(t *testing.T) {
	makeTrack := func(trackID, timescale uint32) []byte {
		tkhdPayload := make([]byte, 24)
		binary.BigEndian.PutUint32(tkhdPayload[12:16], trackID)
		tkhd := makeMP4Box("tkhd", tkhdPayload)

		mdhdPayload := make([]byte, 24)
		binary.BigEndian.PutUint32(mdhdPayload[12:16], timescale)
		mdhd := makeMP4Box("mdhd", mdhdPayload)
		mdia := makeMP4Box("mdia", mdhd)
		return makeMP4Box("trak", append(tkhd, mdia...))
	}
	makeFragment := func(trackID uint32, decodeTime uint32) []byte {
		tfhdPayload := make([]byte, 8)
		binary.BigEndian.PutUint32(tfhdPayload[4:8], trackID)
		tfhd := makeMP4Box("tfhd", tfhdPayload)

		tfdtPayload := make([]byte, 8)
		binary.BigEndian.PutUint32(tfdtPayload[4:8], decodeTime)
		tfdt := makeMP4Box("tfdt", tfdtPayload)
		trun := makeMP4Box("trun", []byte{0, 0, 0, 0, 0, 0, 0, 1})
		trafContent := append(tfhd, tfdt...)
		trafContent = append(trafContent, trun...)
		traf := makeMP4Box("traf", trafContent)
		return makeMP4Box("moof", traf)
	}

	init := makeMP4Box("ftyp", []byte("isom"))
	init = append(init, makeMP4Box("moov", makeTrack(1, 1000))...)
	makeSidx := func(earliest uint32) []byte {
		payload := make([]byte, 24)
		binary.BigEndian.PutUint32(payload[4:8], 1) // reference_ID
		binary.BigEndian.PutUint32(payload[8:12], 1000)
		binary.BigEndian.PutUint32(payload[12:16], earliest)
		return makeMP4Box("sidx", payload)
	}
	data := append([]byte(nil), init...)
	data = append(data, makeSidx(90000)...)
	data = append(data, makeFragment(1, 90000)...)
	data = append(data, makeMP4Box("mdat", []byte("one"))...)
	data = append(data, makeSidx(91000)...)
	data = append(data, makeFragment(1, 91000)...)
	data = append(data, makeMP4Box("mdat", []byte("two"))...)

	path := filepath.Join(t.TempDir(), "recording.mp4")
	if err := os.WriteFile(path, data, 0600); err != nil {
		t.Fatalf("write fixture: %v", err)
	}
	if err := BuildSeekIndex(path); err != nil {
		t.Fatalf("BuildSeekIndex: %v", err)
	}

	got, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read indexed file: %v", err)
	}
	first := extractAllTrackBaseTimes(findTestTopLevelBox(t, got, "moof"))
	if first[1] != 0 {
		t.Fatalf("first fragment decode time = %d, want 0", first[1])
	}
	secondMoof := findTestTopLevelBoxAfter(t, got, "moof", 1)
	second := extractAllTrackBaseTimes(secondMoof)
	if second[1] != 1000 {
		t.Fatalf("second fragment decode time = %d, want 1000", second[1])
	}
	firstSidx := findTestTopLevelBox(t, got, "sidx")
	if got := binary.BigEndian.Uint32(firstSidx[20:24]); got != 0 {
		t.Fatalf("first sidx earliest_presentation_time = %d, want 0", got)
	}
	secondSidx := findTestTopLevelBoxAfter(t, got, "sidx", 1)
	if got := binary.BigEndian.Uint32(secondSidx[20:24]); got != 1000 {
		t.Fatalf("second sidx earliest_presentation_time = %d, want 1000", got)
	}
	if !hasTestTopLevelBox(got, "mfra") {
		t.Fatal("BuildSeekIndex did not append mfra")
	}
	if err := ValidateFragmentedMP4Recording(path); err != nil {
		t.Fatalf("ValidateFragmentedMP4Recording rejected valid fixture: %v", err)
	}
	validMediaSegment := append(makeFragment(1, 1234), makeMP4Box("mdat", []byte("sample"))...)
	if err := ValidateFragmentedMP4MediaSegment(validMediaSegment); err != nil {
		t.Fatalf("ValidateFragmentedMP4MediaSegment rejected valid fragment: %v", err)
	}
	if err := ValidateFragmentedMP4MediaSegment([]byte("not an mp4 fragment")); err == nil {
		t.Fatal("expected malformed media segment to be rejected")
	}
	if err := ValidateFragmentedMP4Recording(path + ".missing"); err == nil {
		t.Fatal("expected missing recording to be rejected")
	}
	truncated := filepath.Join(t.TempDir(), "truncated.mp4")
	if err := os.WriteFile(truncated, append(append([]byte(nil), init...), 0, 0, 0, 32, 'm', 'o', 'o', 'f'), 0600); err != nil {
		t.Fatalf("write truncated fixture: %v", err)
	}
	if err := ValidateFragmentedMP4Recording(truncated); err == nil {
		t.Fatal("expected truncated top-level box to be rejected")
	}
}

func findTestTopLevelBox(t *testing.T, data []byte, typ string) []byte {
	t.Helper()
	return findTestTopLevelBoxAfter(t, data, typ, 0)
}

func findTestTopLevelBoxAfter(t *testing.T, data []byte, typ string, occurrence int) []byte {
	t.Helper()
	pos := 0
	seen := 0
	for pos+8 <= len(data) {
		size := int(binary.BigEndian.Uint32(data[pos:]))
		if size < 8 || pos+size > len(data) {
			t.Fatalf("invalid fixture box at %d", pos)
		}
		if string(data[pos+4:pos+8]) == typ {
			if seen == occurrence {
				return data[pos : pos+size]
			}
			seen++
		}
		pos += size
	}
	t.Fatalf("top-level box %q occurrence %d not found", typ, occurrence)
	return nil
}

func hasTestTopLevelBox(data []byte, typ string) bool {
	pos := 0
	for pos+8 <= len(data) {
		size := int(binary.BigEndian.Uint32(data[pos:]))
		if size < 8 || pos+size > len(data) {
			return false
		}
		if string(data[pos+4:pos+8]) == typ {
			return true
		}
		pos += size
	}
	return false
}


func makeExtendedTestMP4Box(typ string, content []byte) []byte {
	box := make([]byte, 16+len(content))
	binary.BigEndian.PutUint32(box[:4], 1)
	copy(box[4:8], typ)
	binary.BigEndian.PutUint64(box[8:16], uint64(len(box)))
	copy(box[16:], content)
	return box
}

func TestTopLevelExtendedBoxesValidateAndBuildSeekIndex(t *testing.T) {
	makeTrack := func(trackID, timescale uint32) []byte {
		tkhdPayload := make([]byte, 24)
		binary.BigEndian.PutUint32(tkhdPayload[12:16], trackID)
		mdhdPayload := make([]byte, 24)
		binary.BigEndian.PutUint32(mdhdPayload[12:16], timescale)
		return makeMP4Box("trak", append(makeMP4Box("tkhd", tkhdPayload), makeMP4Box("mdia", makeMP4Box("mdhd", mdhdPayload))...))
	}
	tfhdPayload := make([]byte, 8)
	binary.BigEndian.PutUint32(tfhdPayload[4:8], 1)
	tfdtPayload := make([]byte, 8)
	binary.BigEndian.PutUint32(tfdtPayload[4:8], 90000)
	traf := makeMP4Box("traf", append(append(makeMP4Box("tfhd", tfhdPayload), makeMP4Box("tfdt", tfdtPayload)...), makeMP4Box("trun", []byte{0,0,0,0,0,0,0,1})...))
	moof := makeExtendedTestMP4Box("moof", traf)
	moov := makeExtendedTestMP4Box("moov", makeTrack(1, 1000))
	ftyp := makeExtendedTestMP4Box("ftyp", []byte("isom"))
	sidxPayload := make([]byte, 24)
	binary.BigEndian.PutUint32(sidxPayload[4:8], 1)
	binary.BigEndian.PutUint32(sidxPayload[8:12], 1000)
	binary.BigEndian.PutUint32(sidxPayload[12:16], 90000)
	sidx := makeExtendedTestMP4Box("sidx", sidxPayload)
	data := append(ftyp, moov...)
	data = append(data, sidx...)
	data = append(data, moof...)
	data = append(data, makeExtendedTestMP4Box("mdat", []byte("sample"))...)
	path := filepath.Join(t.TempDir(), "extended-top-level.mp4")
	if err := os.WriteFile(path, data, 0600); err != nil { t.Fatal(err) }
	if err := ValidateFragmentedMP4Recording(path); err != nil { t.Fatalf("validator rejected extended top-level boxes: %v", err) }
	if err := BuildSeekIndex(path); err != nil { t.Fatalf("BuildSeekIndex rejected extended top-level boxes: %v", err) }

	got, err := os.ReadFile(path)
	if err != nil { t.Fatal(err) }
	pos := 0
	var normalizedMoof []byte
	for pos < len(got) {
		size, header, typ, ok := boxHeaderInBytes(got, pos)
		if !ok { t.Fatalf("invalid top-level box at %d", pos) }
		if typ == "moof" {
			boxes, err := parseMP4Boxes(got[pos:pos+size])
			if err != nil || len(boxes) != 1 { t.Fatalf("parse extended moof: boxes=%d err=%v", len(boxes), err) }
			normalizedMoof = boxes[0].data
			break
		}
		pos += size
		_ = header
	}
	if normalizedMoof == nil { t.Fatal("extended moof disappeared") }
	if times := extractAllTrackBaseTimes(normalizedMoof); times[1] != 0 {
		t.Fatalf("extended moof tfdt = %d, want normalized zero", times[1])
	}
}

func TestTopLevelSizeToEndBoxIsAcceptedOnlyAtEnd(t *testing.T) {
	makeTrack := func() []byte {
		tkhd := makeMP4Box("tkhd", make([]byte, 24))
		mdhd := makeMP4Box("mdhd", make([]byte, 24))
		return makeMP4Box("trak", append(tkhd, makeMP4Box("mdia", mdhd)...))
	}
	tfhd := makeMP4Box("tfhd", []byte{0,0,0,0,0,0,0,1})
	tfdt := makeMP4Box("tfdt", []byte{0,0,0,0,0,0,0,1})
	trun := makeMP4Box("trun", []byte{0,0,0,0,0,0,0,1})
	moof := makeMP4Box("moof", makeMP4Box("traf", append(append(tfhd, tfdt...), trun...)))
	data := append(makeMP4Box("ftyp", []byte("isom")), makeMP4Box("moov", makeTrack())...)
	data = append(data, moof...)
	mdat := makeMP4Box("mdat", []byte("sample"))
	binary.BigEndian.PutUint32(mdat[:4], 0)
	data = append(data, mdat...)
	path := filepath.Join(t.TempDir(), "size-to-end.mp4")
	if err := os.WriteFile(path, data, 0600); err != nil { t.Fatal(err) }
	if err := ValidateFragmentedMP4Recording(path); err != nil { t.Fatalf("validator rejected final size-to-end mdat: %v", err) }
	if err := BuildSeekIndex(path); err != nil { t.Fatalf("BuildSeekIndex rejected final size-to-end mdat: %v", err) }
}
