package chaturbate

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
	"github.com/HeapOfChaos/goondvr/site"
	"github.com/HeapOfChaos/goondvr/stripchat"
	"github.com/avast/retry-go/v4"
	"github.com/grafov/m3u8"
	"github.com/samber/lo"
)

// requestConfig returns a non-nil per-request configuration without consulting
// desktop package globals. Callers that need browser settings must pass them
// explicitly through the request configuration.
func requestConfig(req *internal.Req) *entity.Config {
	if req != nil && req.Config != nil {
		return req.Config
	}
	return &entity.Config{Domain: "https://chaturbate.com/"}
}

func configForPlaylist(config []*entity.Config) *entity.Config {
	if len(config) > 0 && config[0] != nil {
		return config[0]
	}
	return &entity.Config{Domain: "https://chaturbate.com/"}
}

func debugEnabled(debug []bool) bool {
	return len(debug) > 0 && debug[0]
}

// Chaturbate implements site.Site for the Chaturbate platform.
type Chaturbate struct{}

// New returns a new Chaturbate site implementation.
func New() *Chaturbate {
	return &Chaturbate{}
}

// FetchStream implements site.Site. It returns *site.StreamInfo if online, nil if offline.
func (cb *Chaturbate) FetchStream(ctx context.Context, req *internal.Req, username string) (*site.StreamInfo, error) {
	stream, err := FetchStream(ctx, req, username)
	if err != nil {
		info := &site.StreamInfo{}
		if stream != nil {
			info.RoomTitle = stream.RoomTitle
			info.Gender = stream.Gender
			info.NumViewers = stream.NumViewers
			info.SummaryCardImage = stream.SummaryCardImage
		}

		// Preserve metadata on offline/private/hidden responses so the UI can
		// still show room title/profile imagery for channels that aren't live.
		if errors.Is(err, internal.ErrChannelOffline) ||
			errors.Is(err, internal.ErrPrivateStream) ||
			errors.Is(err, internal.ErrHiddenStream) {
			return info, err
		}
		return info, err
	}
	if stream == nil || stream.HLSSource == "" {
		return nil, nil
	}
	return &site.StreamInfo{
		HLSURL:           stream.HLSSource,
		RoomTitle:        stream.RoomTitle,
		Gender:           stream.Gender,
		NumViewers:       stream.NumViewers,
		SummaryCardImage: stream.SummaryCardImage,
	}, nil
}

// FetchLastBroadcast implements site.Site.
func (cb *Chaturbate) FetchLastBroadcast(ctx context.Context, req *internal.Req, username string) (int64, error) {
	return FetchLastBroadcast(ctx, req, username)
}

type Client struct {
	Req *internal.Req
}

func NewClient(config ...*entity.Config) *Client {
	return &Client{Req: internal.NewReq(config...)}
}

func (c *Client) GetStream(ctx context.Context, username string) (*Stream, error) {
	return FetchStream(ctx, c.Req, username)
}

type apiResponse struct {
	RoomStatus       string `json:"room_status"`
	HLSSource        string `json:"hls_source"`
	Code             string `json:"code"`
	RoomTitle        string `json:"room_title"`
	Gender           string `json:"broadcaster_gender"`
	NumViewers       int    `json:"num_viewers"`
	EdgeRegion       string `json:"edge_region"`
	SummaryCardImage string `json:"summary_card_image"`
}

func FetchStream(ctx context.Context, client *internal.Req, username string) (*Stream, error) {
	cfg := requestConfig(client)
	apiURL := fmt.Sprintf("%sapi/chatvideocontext/%s/", cfg.Domain, username)
	body, err := client.Get(ctx, apiURL)
	if err != nil {
		if errors.Is(err, internal.ErrCloudflareBlocked) {
			if body, berr := internal.BrowserAPIGet(ctx, cfg.Domain, apiURL); berr == nil {
				if stream, perr := parseAPIStream(username, body, cfg.Debug); perr == nil ||
					errors.Is(perr, internal.ErrChannelOffline) ||
					errors.Is(perr, internal.ErrPrivateStream) ||
					errors.Is(perr, internal.ErrHiddenStream) ||
					errors.Is(perr, internal.ErrRoomPasswordRequired) {
					return stream, perr
				} else if cfg.Debug {
					fmt.Printf("[DEBUG] browser API parse failed for %s stream fetch: %v\n", username, perr)
				}
			} else if cfg.Debug {
				fmt.Printf("[DEBUG] browser API fallback failed for %s (error type %T)\n", username, berr)
			}
			if stream, berr := fetchStreamFromBrowserPage(ctx, username, cfg); berr == nil || errors.Is(berr, internal.ErrChannelOffline) || errors.Is(berr, internal.ErrPrivateStream) || errors.Is(berr, internal.ErrHiddenStream) || errors.Is(berr, internal.ErrRoomPasswordRequired) {
				return stream, berr
			} else if cfg.Debug {
				fmt.Printf("[DEBUG] browser fallback failed for %s (error type %T)\n", username, berr)
			}
			return nil, fmt.Errorf("failed to get stream info: %w (browser fallback failed)", err)
		}
		return nil, fmt.Errorf("failed to get stream info: %w", err)
	}

	return parseAPIStream(username, body)
}

// bioResponse is the subset of fields we care about from the biocontext API.
type bioResponse struct {
	LastBroadcast string `json:"last_broadcast"`
}

// FetchLastBroadcast calls the biocontext API and returns the last_broadcast
// time as a Unix timestamp, or 0 if unavailable.
func FetchLastBroadcast(ctx context.Context, req *internal.Req, username string) (int64, error) {
	cfg := requestConfig(req)
	apiURL := fmt.Sprintf("%sapi/biocontext/%s/", cfg.Domain, username)
	body, err := req.Get(ctx, apiURL)
	if err != nil {
		if errors.Is(err, internal.ErrCloudflareBlocked) {
			if body, berr := internal.BrowserAPIGet(ctx, cfg.Domain, apiURL); berr == nil {
				if ts, perr := parseAPILastBroadcast(body); perr == nil {
					return ts, nil
				} else if cfg.Debug {
					fmt.Printf("[DEBUG] browser API parse failed for %s biocontext fetch: %v\n", username, perr)
				}
			} else if cfg.Debug {
				fmt.Printf("[DEBUG] browser API fallback failed for %s (error type %T)\n", username, berr)
			}
			if ts, berr := fetchLastBroadcastFromBrowserPage(ctx, username, cfg); berr == nil {
				return ts, nil
			} else if cfg.Debug {
				fmt.Printf("[DEBUG] browser fallback failed for %s (error type %T)\n", username, berr)
			}
			return 0, fmt.Errorf("fetch biocontext: %w (browser fallback failed)", err)
		}
		return 0, fmt.Errorf("fetch biocontext: %w", err)
	}
	return parseAPILastBroadcast(body)
}

func parseAPIStream(username, body string, debug ...bool) (*Stream, error) {
	var resp apiResponse
	if err := json.Unmarshal([]byte(body), &resp); err != nil {
		if debugEnabled(debug) {
			fmt.Printf("[DEBUG] API parse fallback for %s: %v\n", username, err)
		}
		return parseLooseAPIStream(body)
	}

	if resp.Code == "unauthorized" {
		return nil, internal.ErrRoomPasswordRequired
	}

	if debugEnabled(debug) {
		fmt.Printf("[DEBUG] API response for %s: room_status=%s hls_source=%v\n", username, resp.RoomStatus, resp.HLSSource != "")
	}

	meta := &Stream{
		RoomTitle:        resp.RoomTitle,
		Gender:           resp.Gender,
		EdgeRegion:       resp.EdgeRegion,
		SummaryCardImage: resp.SummaryCardImage,
	}

	if resp.HLSSource != "" {
		meta.HLSSource = resp.HLSSource
		meta.NumViewers = resp.NumViewers
		return meta, nil
	}

	switch resp.RoomStatus {
	case "private":
		return meta, internal.ErrPrivateStream
	case "hidden":
		return meta, internal.ErrHiddenStream
	default:
		return meta, internal.ErrChannelOffline
	}
}

func parseAPILastBroadcast(body string) (int64, error) {
	var bio bioResponse
	if err := json.Unmarshal([]byte(body), &bio); err != nil {
		if ts := extractJSONString(body, "last_broadcast"); ts != "" {
			t, terr := time.Parse("2006-01-02T15:04:05.999", ts)
			if terr == nil {
				return t.Unix(), nil
			}
		}
		if looksLikeHTMLDocument(body) {
			return 0, nil
		}
		return 0, fmt.Errorf("parse biocontext: %w", err)
	}
	if bio.LastBroadcast == "" {
		return 0, nil
	}
	t, err := time.Parse("2006-01-02T15:04:05.999", bio.LastBroadcast)
	if err != nil {
		return 0, fmt.Errorf("parse last_broadcast: %w", err)
	}
	return t.Unix(), nil
}

func parseLooseAPIStream(body string) (*Stream, error) {
	stream := &Stream{
		HLSSource:        extractJSONString(body, "hls_source"),
		RoomTitle:        extractJSONString(body, "room_title"),
		Gender:           extractJSONString(body, "broadcaster_gender"),
		SummaryCardImage: extractJSONString(body, "summary_card_image"),
		NumViewers:       extractJSONInt(body, "num_viewers"),
		EdgeRegion:       extractJSONString(body, "edge_region"),
	}

	roomStatus := extractJSONString(body, "room_status")
	code := extractJSONString(body, "code")
	if code == "unauthorized" {
		return nil, internal.ErrRoomPasswordRequired
	}
	if stream.HLSSource != "" {
		return stream, nil
	}
	switch roomStatus {
	case "private":
		return stream, internal.ErrPrivateStream
	case "hidden":
		return stream, internal.ErrHiddenStream
	case "offline":
		return stream, internal.ErrChannelOffline
	}
	if isGenericLobbyPage(body) || looksLikeHTMLDocument(body) || isRoomPageHTML(body) {
		return stream, internal.ErrChannelOffline
	}
	return nil, fmt.Errorf("stream info body was not parseable")
}

func fetchStreamFromBrowserPage(ctx context.Context, username string, cfg *entity.Config) (*Stream, error) {
	pageURL := fmt.Sprintf("%s%s/", cfg.Domain, username)
	body, err := internal.BrowserFetch(ctx, pageURL)
	if err != nil {
		return nil, fmt.Errorf("browser fetch room page: %w", err)
	}

	stream := &Stream{
		HLSSource:        extractJSONString(body, "hls_source"),
		RoomTitle:        extractJSONString(body, "room_title"),
		Gender:           extractJSONString(body, "broadcaster_gender"),
		SummaryCardImage: extractJSONString(body, "summary_card_image"),
		NumViewers:       extractJSONInt(body, "num_viewers"),
		EdgeRegion:       extractJSONString(body, "edge_region"),
	}

	roomStatus := extractJSONString(body, "room_status")
	code := extractJSONString(body, "code")
	if cfg.Debug {
		fmt.Printf("[DEBUG] browser page parse for %s: room_status=%q code=%q hls_source=%v\n", username, roomStatus, code, stream.HLSSource != "")
	}
	if code == "unauthorized" {
		return nil, internal.ErrRoomPasswordRequired
	}
	if stream.HLSSource != "" {
		return stream, nil
	}
	switch roomStatus {
	case "private":
		return stream, internal.ErrPrivateStream
	case "hidden":
		return stream, internal.ErrHiddenStream
	case "offline":
		return stream, internal.ErrChannelOffline
	}
	if isGenericLobbyPage(body) {
		return stream, internal.ErrChannelOffline
	}
	return nil, fmt.Errorf("browser page did not contain stream info")
}

func fetchLastBroadcastFromBrowserPage(ctx context.Context, username string, cfg *entity.Config) (int64, error) {
	pageURL := fmt.Sprintf("%s%s/", cfg.Domain, username)
	body, err := internal.BrowserFetch(ctx, pageURL)
	if err != nil {
		return 0, fmt.Errorf("browser fetch room page: %w", err)
	}

	lastBroadcast := extractJSONString(body, "last_broadcast")
	if lastBroadcast == "" {
		return 0, nil
	}
	t, err := time.Parse("2006-01-02T15:04:05.999", lastBroadcast)
	if err != nil {
		return 0, fmt.Errorf("parse last_broadcast: %w", err)
	}
	return t.Unix(), nil
}

var (
	jsonStringFieldPattern = regexp.MustCompile(`"([a-zA-Z0-9_]+)"\s*:\s*"((?:\\.|[^"])*)"`)
	jsonNumberFieldPattern = regexp.MustCompile(`"([a-zA-Z0-9_]+)"\s*:\s*([0-9]+)`)
)

func extractJSONString(body, field string) string {
	matches := jsonStringFieldPattern.FindAllStringSubmatch(body, -1)
	for _, match := range matches {
		if len(match) != 3 || match[1] != field {
			continue
		}
		value, err := strconv.Unquote(`"` + match[2] + `"`)
		if err != nil {
			return match[2]
		}
		return value
	}
	return ""
}

func extractJSONInt(body, field string) int {
	matches := jsonNumberFieldPattern.FindAllStringSubmatch(body, -1)
	for _, match := range matches {
		if len(match) != 3 || match[1] != field {
			continue
		}
		v, err := strconv.Atoi(match[2])
		if err != nil {
			return 0
		}
		return v
	}
	return 0
}

func isGenericLobbyPage(body string) bool {
	return strings.Contains(body, "<title>Chaturbate - 100% Free Chat &amp; Webcams</title>") ||
		strings.Contains(body, "<title>Chaturbate - 100% Free Chat & Webcams</title>")
}

func looksLikeHTMLDocument(body string) bool {
	trimmed := strings.TrimSpace(body)
	return strings.HasPrefix(trimmed, "<!DOCTYPE html") ||
		strings.HasPrefix(trimmed, "<html") ||
		strings.Contains(trimmed, "<head") ||
		strings.Contains(trimmed, "<body")
}

func isRoomPageHTML(body string) bool {
	return strings.Contains(body, "'s Room @ Chaturbate") ||
		strings.Contains(body, "Room @ Chaturbate - Chat in a Live Adult Video Chat Room Now")
}

type Stream struct {
	HLSSource        string
	RoomTitle        string
	Gender           string
	NumViewers       int
	EdgeRegion       string
	SummaryCardImage string
}

func (s *Stream) GetPlaylist(ctx context.Context, resolution, framerate int) (*Playlist, error) {
	return FetchPlaylist(ctx, s.HLSSource, resolution, framerate, "", "")
}

func FetchPlaylist(ctx context.Context, hlsSource string, resolution, framerate int, cdnReferer, mouflonPDKey string, config ...*entity.Config) (*Playlist, error) {
	cfg := configForPlaylist(config)
	if hlsSource == "" {
		// The page loaded but the stream is not active — treat as offline.
		return nil, internal.ErrChannelOffline
	}

	var client *internal.Req
	if cdnReferer != "" {
		client = internal.NewMediaReqWithReferer(cdnReferer, cfg)
	} else {
		client = internal.NewMediaReq(cfg)
	}
	return fetchPlaylistWithClient(ctx, hlsSource, resolution, framerate, mouflonPDKey, client, false, cfg)
}

// FetchPlaylistWithClient runs the same HLS parser and segment pipeline with
// an explicitly selected per-stream client. The default FetchPlaylist path
// above remains unchanged for Chaturbate and existing callers.
func FetchPlaylistWithClient(ctx context.Context, hlsSource string, resolution, framerate int, mouflonPDKey string, client *internal.Req, config ...*entity.Config) (*Playlist, error) {
	return fetchPlaylistWithClient(ctx, hlsSource, resolution, framerate, mouflonPDKey, client, true, config...)
}

func fetchPlaylistWithClient(ctx context.Context, hlsSource string, resolution, framerate int, mouflonPDKey string, client *internal.Req, fetchHLSKeys bool, config ...*entity.Config) (*Playlist, error) {
	cfg := configForPlaylist(config)
	if hlsSource == "" {
		return nil, internal.ErrChannelOffline
	}
	if client == nil {
		client = internal.NewMediaReq(cfg)
	}
	var (
		resp        string
		err         error
		resolvedHLS = hlsSource
	)
	candidates := stripchat.CandidateCDNURLs(hlsSource, "")
	for i, candidate := range candidates {
		resp, err = client.Get(ctx, candidate)
		if err == nil {
			resolvedHLS = candidate
			if len(candidates) > 1 {
				stripchat.RecordWorkingCDNHost("", candidate)
			}
			break
		}
		if i == len(candidates)-1 || errors.Is(err, context.Canceled) || errors.Is(err, internal.ErrCloudflareBlocked) || errors.Is(err, internal.ErrHTTPUnauthorized) || errors.Is(err, internal.ErrTLSError) {
			break
		}
	}
	if err != nil {
		if fetchHLSKeys {
			return nil, fmt.Errorf("download main HLS playlist: %w", err)
		}
		if len(candidates) > 1 {
			return nil, fmt.Errorf("failed to fetch HLS source: %w: %v", internal.ErrCDNError, err)
		}
		return nil, fmt.Errorf("failed to fetch HLS source: %w", err)
	}

	if cfg.Debug {
		fmt.Printf("[DEBUG] master playlist response for %s (body omitted; %d bytes)\n", internal.SanitizeDebugURL(resolvedHLS), len(resp))
	}

	// Extract Stripchat's custom MOUFLON tag which carries the CDN pkey.
	// Format: #EXT-X-MOUFLON:PSCH:v2:{pkey}
	// The variant URLs in the master omit the pkey; it must be appended when fetching.
	var (
		mouflonSuffix string
		mouflonScope  string
	)
	pkey := stripchat.ParsePKeyFromURL(resolvedHLS)
	if pkey == "" {
		pkey = stripchat.ParsePKeyFromMaster(resp)
	}
	if pkey != "" {
		resolvedPKey := stripchat.ResolveMediaPKey(ctx, pkey, cfg)
		if resolvedPKey != "" {
			pkey = resolvedPKey
		}

		// Build the query suffix needed for variant playlist URLs.
		mouflonSuffix = fmt.Sprintf("&psch=v2&pkey=%s", pkey)
		mouflonScope = stripchat.ScopeFromPlaylistURL(resolvedHLS, pkey)

		// Resolve the actual decryption key (pdkey) scoped to this playlist.
		if mouflonPDKey == "auto" {
			mouflonPDKey = stripchat.ResolvePDKeyScoped(ctx, mouflonScope, pkey, cfg)
			if mouflonPDKey == "pending" {
				if cfg.Debug {
					fmt.Println("[DEBUG] mouflon: candidate keys extracted; will test against first encrypted segment")
				}
			} else if mouflonPDKey != "" {
				if cfg.Debug {
					fmt.Printf("[DEBUG] mouflon: pdkey resolved for scoped playlist (%d chars)\n", len(mouflonPDKey))
				}
			} else {
				fmt.Println("[WARN] mouflon: no pdkey resolved for playlist; segments may fail until key or browser recovery is supplied.")
			}
		}
	}

	playlist, err := ParsePlaylist(resp, resolvedHLS, resolution, framerate, cfg.Debug)
	if err != nil {
		if fetchHLSKeys {
			return nil, fmt.Errorf("interpret main HLS playlist: %w", err)
		}
		return nil, err
	}
	if mouflonSuffix != "" {
		if stripchat.ParsePKeyFromURL(playlist.PlaylistURL) == "" {
			playlist.PlaylistURL += mouflonSuffix
		}
		if playlist.AudioPlaylistURL != "" && stripchat.ParsePKeyFromURL(playlist.AudioPlaylistURL) == "" {
			playlist.AudioPlaylistURL += mouflonSuffix
		}
	}
	playlist.Client = client
	playlist.MouflonPDKey = mouflonPDKey
	playlist.MouflonScope = mouflonScope
	playlist.Config = cfg
	playlist.Debug = cfg.Debug
	playlist.fetchHLSKeys = fetchHLSKeys
	return playlist, nil
}

func ParsePlaylist(resp, hlsSource string, resolution, framerate int, debug ...bool) (*Playlist, error) {
	normalized := normalizeM3U8(resp)
	p, _, err := safeDecodeFrom(strings.NewReader(normalized))
	if err != nil {
		if debugEnabled(debug) {
			fmt.Printf("[DEBUG] master playlist parse failed: %v\n", err)
			fmt.Printf("[DEBUG]   HLS source URL: %s\n", internal.SanitizeDebugURL(hlsSource))
			fmt.Printf("[DEBUG]   Response body omitted (%d bytes)\n", len(resp))
		}
		return nil, fmt.Errorf("failed to decode m3u8 playlist: %w", err)
	}

	if masterPlaylist, ok := p.(*m3u8.MasterPlaylist); ok {
		return PickPlaylist(masterPlaylist, hlsSource, resolution, framerate, debug...)
	}

	if mediaPlaylist, ok := p.(*m3u8.MediaPlaylist); ok {
		return directMediaPlaylist(mediaPlaylist, hlsSource, resolution, framerate), nil
	}

	return nil, errors.New("invalid playlist format")
}

func directMediaPlaylist(pl *m3u8.MediaPlaylist, hlsSource string, resolution, framerate int) *Playlist {
	fileExt := ".ts"
	if strings.Contains(hlsSource, "doppiocdn") || pl.Map != nil {
		fileExt = ".mp4"
	}

	rootURL := strings.SplitN(hlsSource, "?", 2)[0]
	return &Playlist{
		PlaylistURL: hlsSource,
		RootURL:     rootURL,
		Resolution:  resolution,
		Framerate:   framerate,
		FileExt:     fileExt,
	}
}

// Playlist represents an HLS playlist containing variant streams.
type Playlist struct {
	PlaylistURL      string
	AudioPlaylistURL string // LL-HLS audio rendition URL; empty for legacy streams
	RootURL          string // base for resolving video segment URIs
	Resolution       int
	Framerate        int
	FileExt          string        // ".ts" for legacy HLS, ".mp4" for LL-HLS fMP4
	Client           *internal.Req // reuse the same client that fetched the master playlist
	MouflonPDKey     string        // Stripchat MOUFLON v2 decryption key; empty for Chaturbate
	MouflonScope     string        // scoped cache key for concurrent Stripchat channels
	Config           *entity.Config
	Debug            bool
	fetchHLSKeys     bool
}

// VideoResolution represents a video resolution and its corresponding framerate URLs.
type VideoResolution struct {
	Framerate map[int]string // [framerate]url
	Width     int
}

// Resolution is a type alias kept for compatibility.
type Resolution = VideoResolution

func resolveHLSURL(base, ref string) string {
	baseClean := strings.SplitN(base, "?", 2)[0]
	baseURL, err := url.Parse(baseClean)
	if err != nil {
		return base + ref
	}
	refURL, err := url.Parse(ref)
	if err != nil {
		return base + ref
	}
	return baseURL.ResolveReference(refURL).String()
}

func PickPlaylist(masterPlaylist *m3u8.MasterPlaylist, baseURL string, resolution, framerate int, debug ...bool) (*Playlist, error) {
	resolutions := map[int]*VideoResolution{}

	for _, v := range masterPlaylist.Variants {
		parts := strings.Split(v.Resolution, "x")
		if len(parts) != 2 {
			continue
		}
		width, err := strconv.Atoi(parts[1])
		if err != nil {
			return nil, fmt.Errorf("parse resolution: %w", err)
		}
		framerateVal := 30
		if strings.Contains(v.Name, "FPS:60.0") {
			framerateVal = 60
		}
		if _, exists := resolutions[width]; !exists {
			resolutions[width] = &VideoResolution{Framerate: map[int]string{}, Width: width}
		}
		resolutions[width].Framerate[framerateVal] = v.URI
	}

	variant, exists := resolutions[resolution]
	if !exists {
		candidates := lo.Filter(lo.Values(resolutions), func(r *VideoResolution, _ int) bool {
			return r.Width < resolution
		})
		variant = lo.MaxBy(candidates, func(a, b *VideoResolution) bool {
			return a.Width > b.Width
		})
	}
	if variant == nil {
		return nil, fmt.Errorf("resolution not found")
	}

	var (
		finalResolution = variant.Width
		finalFramerate  = framerate
	)
	playlistURL, exists := variant.Framerate[framerate]
	if !exists {
		for fr, u := range variant.Framerate {
			playlistURL = u
			finalFramerate = fr
			break
		}
	}

	fileExt := ".ts"
	if strings.Contains(playlistURL, "llhls") || strings.HasSuffix(strings.SplitN(playlistURL, "?", 2)[0], ".m4s") {
		fileExt = ".mp4"
	}

	// Stripchat uses fMP4 segments (.mp4) even though the playlist URL
	// doesn't contain "llhls" or end in ".m4s". Detect by checking the
	// master playlist for EXT-X-MAP (init segment indicator) in any variant.
	if fileExt == ".ts" && strings.Contains(baseURL, "doppiocdn") {
		fileExt = ".mp4"
	}

	// For LL-HLS streams, find the audio rendition from the selected variant's EXT-X-MEDIA alternatives.
	var audioPlaylistURL string
	if fileExt == ".mp4" {
		for _, v := range masterPlaylist.Variants {
			if v.URI == playlistURL {
				for _, alt := range v.Alternatives {
					if alt != nil && alt.Type == "AUDIO" && alt.URI != "" {
						audioPlaylistURL = resolveHLSURL(baseURL, alt.URI)
						break
					}
				}
				break
			}
		}
		if debugEnabled(debug) {
			if audioPlaylistURL != "" {
				fmt.Printf("[DEBUG] LL-HLS audio rendition: %s\n", internal.SanitizeDebugURL(audioPlaylistURL))
			} else {
				fmt.Printf("[DEBUG] LL-HLS stream has no separate audio rendition\n")
			}
		}
	}

	resolvedPlaylist := resolveHLSURL(baseURL, playlistURL)
	return &Playlist{
		PlaylistURL:      resolvedPlaylist,
		AudioPlaylistURL: audioPlaylistURL,
		RootURL:          strings.SplitN(resolvedPlaylist, "?", 2)[0],
		Resolution:       finalResolution,
		Framerate:        finalFramerate,
		FileExt:          fileExt,
		Debug:            debugEnabled(debug),
	}, nil
}

// WatchHandler is a function type that processes video segments.
type WatchHandler func(b []byte, duration float64) error

// WatchSegments continuously fetches and processes video segments.
// For LL-HLS streams with a separate audio rendition it automatically muxes
// audio and video into a single fragmented MP4 output stream.
func (p *Playlist) WatchSegments(ctx context.Context, handler WatchHandler) error {
	if p.AudioPlaylistURL != "" {
		return p.watchMuxedSegments(ctx, handler)
	}
	return p.watchVideoOnlySegments(ctx, handler)
}

// safeDecodeFrom wraps m3u8.DecodeFrom with a recover so that library panics
// (e.g. nil-pointer on unknown LL-HLS tags) are returned as errors instead of
// crashing the process.
func safeDecodeFrom(r io.Reader) (pl m3u8.Playlist, listType m3u8.ListType, err error) {
	defer func() {
		if rec := recover(); rec != nil {
			err = fmt.Errorf("m3u8 decode panic: %v", rec)
		}
	}()
	return m3u8.DecodeFrom(r, true)
}

// decodeMouflon rewrites a Stripchat media playlist that uses the proprietary
// #EXT-X-MOUFLON:URI: tag to hide real segment URLs behind a generic placeholder
// (e.g. https://.../media.mp4). Each MOUFLON URI tag is consumed and its real
// URL replaces the following non-comment placeholder line.
//
// When pdkey is non-empty, the encrypted token in each URI is decrypted using
// the MOUFLON v2 algorithm (reverse -> base64-decode -> XOR SHA256(pdkey)).
// If pdkey is "pending", the first encrypted URI is used to brute-force the
// correct key from candidate strings extracted from the player JS.
func decodeMouflon(resp, pdkey string, config ...*entity.Config) string {
	decoded, _ := decodeMouflonScoped("default", resp, pdkey, config...)
	return decoded
}

func decodeMouflonScoped(scope, resp, pdkey string, config ...*entity.Config) (string, error) {
	cfg := configForPlaylist(config)
	if !strings.Contains(resp, "#EXT-X-MOUFLON:URI:") {
		return resp, nil
	}

	// If pdkey is "pending", try to find the working key from candidates
	// using the first MOUFLON URI as a test sample.
	if pdkey == "pending" {
		for _, line := range strings.Split(resp, "\n") {
			trimmed := strings.TrimRight(line, "\r")
			if strings.HasPrefix(trimmed, "#EXT-X-MOUFLON:URI:") {
				sampleURI := strings.TrimPrefix(trimmed, "#EXT-X-MOUFLON:URI:")
				found := stripchat.TryFindWorkingKeyScoped(scope, sampleURI, config...)
				if found != "" {
					pdkey = found
				} else {
					pdkey = "" // no working key found
				}
				break
			}
		}
	}

	lines := strings.Split(resp, "\n")
	out := make([]string, 0, len(lines))
	var pendingURI string
	var decryptErr error
	for _, line := range lines {
		trimmed := strings.TrimRight(line, "\r")
		if strings.HasPrefix(trimmed, "#EXT-X-MOUFLON:URI:") {
			uri := strings.TrimPrefix(trimmed, "#EXT-X-MOUFLON:URI:")
			if pdkey != "" {
				decrypted, err := stripchat.DecryptMouflonURIScoped(scope, uri, pdkey, config...)
				if err != nil {
					decryptErr = err
					if cfg.Debug {
						fmt.Printf("[DEBUG] mouflon decrypt failed (error type %T)\n", err)
					}
				} else {
					uri = decrypted
				}
			} else if decryptErr == nil {
				decryptErr = fmt.Errorf("missing working MOUFLON pdkey: %w", internal.ErrMouflonDecrypt)
			}
			pendingURI = uri
			continue // drop the MOUFLON tag line entirely
		}
		if pendingURI != "" && !strings.HasPrefix(trimmed, "#") && trimmed != "" {
			out = append(out, pendingURI) // real URI replaces placeholder
			pendingURI = ""
			continue // drop the placeholder line
		}
		out = append(out, trimmed)
	}
	return strings.Join(out, "\n"), decryptErr
}

// normalizeM3U8 fixes non-standard #EXTINF lines that lack a trailing comma,
// and strips LL-HLS extension tags that cause the m3u8 library to panic.
// Some CDNs (e.g. Stripchat) emit "#EXTINF:2.000" instead of "#EXTINF:2.000,".
func normalizeM3U8(resp string) string {
	// LL-HLS tags the grafov/m3u8 library cannot handle without panicking.
	stripPrefixes := []string{
		"#EXT-X-PART:",
		"#EXT-X-PART-INF:",
		"#EXT-X-PRELOAD-HINT:",
		"#EXT-X-SERVER-CONTROL:",
		"#EXT-X-RENDITION-REPORT:",
		"#EXT-X-MOUFLON:",
	}
	lines := strings.Split(resp, "\n")
	out := lines[:0]
	for _, line := range lines {
		trimmed := strings.TrimRight(line, "\r")
		skip := false
		for _, pfx := range stripPrefixes {
			if strings.HasPrefix(trimmed, pfx) {
				skip = true
				break
			}
		}
		if skip {
			continue
		}
		if strings.HasPrefix(trimmed, "#EXTINF:") && !strings.Contains(trimmed, ",") {
			trimmed = trimmed + ","
		}
		out = append(out, trimmed)
	}
	return strings.Join(out, "\n")
}

// watchVideoOnlySegments is the original single-track segment loop.
func (p *Playlist) watchVideoOnlySegments(ctx context.Context, handler WatchHandler) error {
	client := p.Client
	if client == nil {
		client = internal.NewMediaReq()
	}
	lastSeq := -1
	lastSegURI := ""
	lastMapURI := ""
	consecutiveErrors := 0

	// For fMP4 streams, normalise tfdt timestamps so the recording starts
	// at 0:00 instead of the CDN's absolute stream uptime. Always attempt
	// this — extractAllTrackBaseTimes returns nil on non-fMP4 (.ts) data.
	var trackBaseTimes map[uint32]uint64
	keyCache := make(map[string][]byte)
	markSegmentProcessed := func(seq int, uri string) {
		if seq != -1 {
			lastSeq = seq
		} else {
			lastSegURI = uri
		}
	}

	for {
		resp, err := client.Get(ctx, p.PlaylistURL)
		if err != nil {
			if consecutiveErrors++; consecutiveErrors >= 5 {
				return fmt.Errorf("get playlist: %w", err)
			}
			<-time.After(2 * time.Second)
			continue
		}
		decodedBody, mouflonErr := decodeMouflonScoped(p.MouflonScope, resp, p.MouflonPDKey, p.Config)
		if mouflonErr != nil {
			if p.MouflonPDKey != "" && p.MouflonPDKey != "pending" {
				stripchat.MarkMouflonKeyRejected(p.MouflonScope, p.MouflonPDKey)
			}
			return fmt.Errorf("decode mouflon playlist: %w", mouflonErr)
		}
		pl, _, err := safeDecodeFrom(strings.NewReader(normalizeM3U8(decodedBody)))
		if err != nil {
			if p.Debug {
				fmt.Printf("[DEBUG] variant playlist parse failed: %v\n", err)
				fmt.Printf("[DEBUG]   Playlist URL: %s\n", internal.SanitizeDebugURL(p.PlaylistURL))
				fmt.Printf("[DEBUG]   Response body omitted (%d bytes)\n", len(resp))
			}
			if consecutiveErrors++; consecutiveErrors >= 5 {
				return fmt.Errorf("decode from: %w", err)
			}
			<-time.After(2 * time.Second)
			continue
		}
		playlist, ok := pl.(*m3u8.MediaPlaylist)
		if !ok {
			return fmt.Errorf("cast to media playlist")
		}
		consecutiveErrors = 0
		// grafov/m3u8 may leave nil slots in Segments after LL-HLS PART
		// tags have been removed. len(Segments) is therefore not a reliable
		// indication that a complete media segment is available.
		completeSegments := 0
		for _, segment := range playlist.Segments {
			if segment != nil {
				completeSegments++
			}
		}
		if completeSegments == 0 && strings.Contains(decodedBody, "#EXT-X-PART:") {
			return fmt.Errorf("LL-HLS playlist contains partial segments only; partial-segment capture is not implemented")
		}

		if p.Debug {
			var count int
			for _, v := range playlist.Segments {
				if v != nil {
					count++
				}
			}
			fmt.Printf("[DEBUG] playlist poll: mediaSeq=%d segments=%d lastSeq=%d url=%s\n",
				playlist.SeqNo, count, lastSeq, internal.SanitizeDebugURL(p.PlaylistURL))
		}

		for _, v := range playlist.Segments {
			if v == nil {
				continue
			}
			seq := internal.SegmentSeq(v.URI)
			// Fall back to the HLS media sequence number (v.SeqId) when the URI
			// doesn't contain a parseable sequence (e.g. Stripchat .mp4 segments).
			if seq == -1 && v.SeqId > 0 {
				seq = int(v.SeqId)
			}
			if p.Debug && lastSeq == -1 && lastSegURI == "" {
				fmt.Printf("[DEBUG] first segment URI: %s (seq=%d)\n", internal.SanitizeDebugURL(v.URI), seq)
			}
			if seq != -1 {
				if seq <= lastSeq {
					continue
				}
			} else {
				if v.URI == lastSegURI {
					continue
				}
			}
			if v.Map != nil && v.Map.URI != lastMapURI {
				mapURL := resolveHLSURL(p.RootURL, v.Map.URI)
				initBytes, err := client.GetBytes(ctx, mapURL)
				if err != nil {
					return fmt.Errorf("get init segment: %w", err)
				}
				if err := handler(initBytes, 0); err != nil {
					return fmt.Errorf("handler init segment: %w", err)
				}
				lastMapURI = v.Map.URI
			}

			pipeline := func() ([]byte, error) {
				return client.GetBytes(ctx, resolveHLSURL(p.RootURL, v.URI))
			}
			resp, err := retry.DoWithData(
				pipeline,
				retry.Context(ctx),
				retry.Attempts(3),
				retry.Delay(600*time.Millisecond),
				retry.DelayType(retry.FixedDelay),
				retry.RetryIf(func(err error) bool {
					return !errors.Is(err, internal.ErrNotFound)
				}),
			)
			if err != nil {
				if errors.Is(err, internal.ErrNotFound) {
					if p.Debug {
						fmt.Printf("[DEBUG] segment 404 (skipping): seq=%d %s\n", seq, internal.SanitizeDebugURL(resolveHLSURL(p.RootURL, v.URI)))
					}
					markSegmentProcessed(seq, v.URI)
					continue // segment expired on CDN; move on to next
				}
				if p.Debug {
					fmt.Printf("[DEBUG] segment error (breaking inner loop): seq=%d err_type=%T\n", seq, err)
				}
				break
			}
			if p.fetchHLSKeys {
				resp, err = p.decryptHLSKeySegment(ctx, client, v.Key, p.RootURL, v.SeqId, resp, keyCache)
				if err != nil {
					return fmt.Errorf("download/decrypt HLS key or segment: %w", err)
				}
			}
			// Normalise fMP4 tfdt so playback starts at 0:00 (all tracks).
			if trackBaseTimes == nil {
				trackBaseTimes = extractAllTrackBaseTimes(resp)
			}
			if trackBaseTimes != nil {
				resp = shiftSegmentAllTracks(resp, trackBaseTimes)
			}
			if err := handler(resp, v.Duration); err != nil {
				return fmt.Errorf("handler: %w", err)
			}
			// Advance only after the writer accepted the bytes. Transient
			// download failures remain eligible on the next playlist poll.
			markSegmentProcessed(seq, v.URI)
		}

		<-time.After(1 * time.Second)
	}
}

func (p *Playlist) decryptHLSKeySegment(ctx context.Context, client *internal.Req, key *m3u8.Key, playlistURL string, sequence uint64, segment []byte, keyCache map[string][]byte) ([]byte, error) {
	if key == nil || strings.EqualFold(key.Method, "NONE") {
		return segment, nil
	}
	if !strings.EqualFold(key.Method, "AES-128") {
		return nil, fmt.Errorf("unsupported HLS key method %q", key.Method)
	}
	if key.Keyformat != "" && !strings.EqualFold(key.Keyformat, "identity") {
		return nil, fmt.Errorf("unsupported HLS key format %q", key.Keyformat)
	}
	keyURL := resolveHLSURL(playlistURL, key.URI)
	if keyURL == "" {
		return nil, errors.New("HLS AES-128 key URI is empty")
	}
	keyBytes, ok := keyCache[keyURL]
	if !ok {
		var err error
		keyBytes, err = client.GetBytes(ctx, keyURL)
		if err != nil {
			return nil, fmt.Errorf("download HLS AES-128 key: %w", err)
		}
		if len(keyBytes) != aes.BlockSize {
			return nil, fmt.Errorf("invalid HLS AES-128 key length %d", len(keyBytes))
		}
		keyCache[keyURL] = append([]byte(nil), keyBytes...)
	}
	if len(segment) == 0 || len(segment)%aes.BlockSize != 0 {
		return nil, fmt.Errorf("invalid AES-128 segment length %d", len(segment))
	}
	block, err := aes.NewCipher(keyBytes)
	if err != nil {
		return nil, err
	}
	iv, err := parseHLSIV(key.IV, sequence)
	if err != nil {
		return nil, err
	}
	plain := make([]byte, len(segment))
	cipher.NewCBCDecrypter(block, iv).CryptBlocks(plain, segment)
	if len(plain) == 0 {
		return nil, errors.New("empty decrypted HLS segment")
	}
	padding := int(plain[len(plain)-1])
	if padding < 1 || padding > aes.BlockSize || padding > len(plain) {
		return nil, errors.New("invalid AES-128 segment padding")
	}
	for _, value := range plain[len(plain)-padding:] {
		if int(value) != padding {
			return nil, errors.New("invalid AES-128 segment padding")
		}
	}
	return plain[:len(plain)-padding], nil
}

func parseHLSIV(raw string, sequence uint64) ([]byte, error) {
	iv := make([]byte, aes.BlockSize)
	if strings.TrimSpace(raw) == "" {
		for i := 0; i < 8; i++ {
			iv[aes.BlockSize-1-i] = byte(sequence >> (8 * i))
		}
		return iv, nil
	}
	clean := strings.TrimPrefix(strings.TrimPrefix(strings.TrimSpace(raw), "0x"), "0X")
	if len(clean)%2 != 0 || len(clean) > aes.BlockSize*2 {
		return nil, errors.New("invalid HLS AES-128 IV")
	}
	decoded, err := hex.DecodeString(clean)
	if err != nil {
		return nil, errors.New("invalid HLS AES-128 IV")
	}
	copy(iv[len(iv)-len(decoded):], decoded)
	return iv, nil
}

// watchMuxedSegments polls both video and audio LL-HLS playlists, combines their
// init segments into a single fMP4 init, then writes interleaved video and
// audio moof+mdat fragments. Audio track_id is renumbered to 2.
// tfdt decode times are normalised to start from zero so players display the
// correct recording position rather than the CDN stream uptime offset.
func (p *Playlist) watchMuxedSegments(ctx context.Context, handler WatchHandler) error {
	client := p.Client
	if client == nil {
		client = internal.NewMediaReq()
	}

	lastVideoSeq := -1
	lastAudioSeq := -1
	lastVideoURI := ""
	lastAudioURI := ""
	lastVideoMapURI := ""
	lastAudioMapURI := ""
	var videoInitBytes []byte
	var audioInitBytes []byte
	initWritten := false
	consecutiveErrors := 0
	keyCache := make(map[string][]byte)
	videoTimescale := uint32(0)
	audioTimescale := uint32(0)

	// Per-track tfdt base times and timescales captured from init/first segments.
	// videoShift/audioShift align both tracks to the same presentation origin.
	var videoTimeBase uint64
	var audioTimeBase uint64
	videoBaseSet := false
	audioBaseSet := false
	syncBaseComputed := false
	var videoShift uint64
	var audioShift uint64

	type pairedChunk struct {
		rawVideo []byte
		rawAudio []byte
		duration float64
	}
	type pendingSeg struct {
		track    string
		time     uint64
		duration float64
		data     []byte
	}
	var pendingPaired []pairedChunk
	var pendingStripchat []pendingSeg

	computeSyncShifts := func() {
		if videoTimescale > 0 && audioTimescale > 0 {
			videoStart := float64(videoTimeBase) / float64(videoTimescale)
			audioStart := float64(audioTimeBase) / float64(audioTimescale)
			minStart := videoStart
			if audioStart < minStart {
				minStart = audioStart
			}
			videoShift = videoTimeBase - uint64(math.Round(minStart*float64(videoTimescale)))
			audioShift = audioTimeBase - uint64(math.Round(minStart*float64(audioTimescale)))
		} else {
			videoShift = videoTimeBase
			audioShift = audioTimeBase
		}
		syncBaseComputed = true
	}

	writeMuxedChunk := func(rawVideo, rawAudio []byte, duration float64) error {
		var chunk []byte
		if rawVideo != nil {
			chunk = append(chunk, shiftSegmentTfdt(rawVideo, 1, videoShift)...)
		}
		if rawAudio != nil {
			audio := rewriteAudioMoofTrackID(rawAudio)
			audio = shiftSegmentTfdt(audio, 2, audioShift)
			chunk = append(chunk, audio...)
		}
		if len(chunk) == 0 {
			return nil
		}
		return handler(chunk, duration)
	}

	for {
		// Fetch video playlist
		videoResp, err := client.Get(ctx, p.PlaylistURL)
		if err != nil {
			if consecutiveErrors++; consecutiveErrors >= 5 {
				return fmt.Errorf("get video playlist: %w", err)
			}
			<-time.After(2 * time.Second)
			continue
		}
		decodedVideo, mouflonErr := decodeMouflonScoped(p.MouflonScope, videoResp, p.MouflonPDKey, p.Config)
		if mouflonErr != nil {
			if p.MouflonPDKey != "" && p.MouflonPDKey != "pending" {
				stripchat.MarkMouflonKeyRejected(p.MouflonScope, p.MouflonPDKey)
			}
			return fmt.Errorf("decode mouflon video playlist: %w", mouflonErr)
		}
		vpl, _, err := safeDecodeFrom(strings.NewReader(normalizeM3U8(decodedVideo)))
		if err != nil {
			if p.Debug {
				fmt.Printf("[DEBUG] muxed: video playlist parse failed: %v\n", err)
			}
			if consecutiveErrors++; consecutiveErrors >= 5 {
				return fmt.Errorf("decode video playlist: %w", err)
			}
			<-time.After(2 * time.Second)
			continue
		}
		videoPlaylist, ok := vpl.(*m3u8.MediaPlaylist)
		if !ok {
			return fmt.Errorf("cast video playlist to media playlist")
		}

		// Fetch audio playlist
		audioResp, err := client.Get(ctx, p.AudioPlaylistURL)
		if err != nil {
			if consecutiveErrors++; consecutiveErrors >= 5 {
				return fmt.Errorf("get audio playlist: %w", err)
			}
			<-time.After(2 * time.Second)
			continue
		}
		decodedAudio, mouflonErr := decodeMouflonScoped(p.MouflonScope, audioResp, p.MouflonPDKey, p.Config)
		if mouflonErr != nil {
			if p.MouflonPDKey != "" && p.MouflonPDKey != "pending" {
				stripchat.MarkMouflonKeyRejected(p.MouflonScope, p.MouflonPDKey)
			}
			return fmt.Errorf("decode mouflon audio playlist: %w", mouflonErr)
		}
		apl, _, err := safeDecodeFrom(strings.NewReader(normalizeM3U8(decodedAudio)))
		if err != nil {
			if p.Debug {
				fmt.Printf("[DEBUG] muxed: audio playlist parse failed: %v\n", err)
			}
			if consecutiveErrors++; consecutiveErrors >= 5 {
				return fmt.Errorf("decode audio playlist: %w", err)
			}
			<-time.After(2 * time.Second)
			continue
		}
		audioPlaylist, ok := apl.(*m3u8.MediaPlaylist)
		if !ok {
			return fmt.Errorf("cast audio playlist to media playlist")
		}
		consecutiveErrors = 0

		// Collect video init segment (EXT-X-MAP)
		for _, v := range videoPlaylist.Segments {
			if v == nil {
				continue
			}
			if v.Map != nil && v.Map.URI != lastVideoMapURI {
				mapURL := resolveHLSURL(p.RootURL, v.Map.URI)
				b, err := client.GetBytes(ctx, mapURL)
				if err != nil {
					return fmt.Errorf("get video init segment: %w", err)
				}
				videoInitBytes = b
				videoTimescale = 0
				if ts, ok := extractInitTrackTimescale(b); ok && ts > 0 {
					videoTimescale = ts
				}
				lastVideoMapURI = v.Map.URI
				initWritten = false
				syncBaseComputed = false
				videoBaseSet = false
				audioBaseSet = false
				pendingPaired = nil
				pendingStripchat = nil
			}
			break
		}

		// Collect audio init segment (EXT-X-MAP)
		for _, v := range audioPlaylist.Segments {
			if v == nil {
				continue
			}
			if v.Map != nil && v.Map.URI != lastAudioMapURI {
				mapURL := resolveHLSURL(p.AudioPlaylistURL, v.Map.URI)
				b, err := client.GetBytes(ctx, mapURL)
				if err != nil {
					return fmt.Errorf("get audio init segment: %w", err)
				}
				audioInitBytes = b
				audioTimescale = 0
				if ts, ok := extractInitTrackTimescale(b); ok && ts > 0 {
					audioTimescale = ts
				}
				lastAudioMapURI = v.Map.URI
				initWritten = false
				syncBaseComputed = false
				videoBaseSet = false
				audioBaseSet = false
				pendingPaired = nil
				pendingStripchat = nil
			}
			break
		}

		// Write combined init once we have both init segments
		if !initWritten && videoInitBytes != nil && audioInitBytes != nil {
			combined, err := buildCombinedInit(videoInitBytes, audioInitBytes)
			if err != nil {
				return fmt.Errorf("build combined init: %w", err)
			}
			if err := handler(combined, 0); err != nil {
				return fmt.Errorf("handler combined init: %w", err)
			}
			initWritten = true
		}
		if !initWritten {
			<-time.After(1 * time.Second)
			continue
		}

		// Collect new segment URLs. Pre-resolve URLs to avoid closure capture
		// issues, and fall back to URI-string dedup when seq is unavailable.
		type segInfo struct {
			url      string
			duration float64
			key      *m3u8.Key
			sequence uint64
			rootURL  string
		}
		var newVideoSegs []segInfo
		for _, v := range videoPlaylist.Segments {
			if v == nil {
				continue
			}
			seq := internal.SegmentSeq(v.URI)
			if p.Debug && lastVideoSeq == -1 && lastVideoURI == "" {
				fmt.Printf("[DEBUG] muxed: first video segment URI: %s (seq=%d)\n", internal.SanitizeDebugURL(v.URI), seq)
			}
			if seq != -1 {
				if seq <= lastVideoSeq {
					continue
				}
				lastVideoSeq = seq
			} else {
				if v.URI == lastVideoURI {
					continue
				}
			}
			lastVideoURI = v.URI
			newVideoSegs = append(newVideoSegs, segInfo{
				url:      resolveHLSURL(p.RootURL, v.URI),
				duration: v.Duration,
				key:      v.Key,
				sequence: v.SeqId,
				rootURL:  p.RootURL,
			})
		}
		var newAudioSegs []segInfo
		for _, v := range audioPlaylist.Segments {
			if v == nil {
				continue
			}
			seq := internal.SegmentSeq(v.URI)
			if p.Debug && lastAudioSeq == -1 && lastAudioURI == "" {
				fmt.Printf("[DEBUG] muxed: first audio segment URI: %s (seq=%d)\n", internal.SanitizeDebugURL(v.URI), seq)
			}
			if seq != -1 {
				if seq <= lastAudioSeq {
					continue
				}
				lastAudioSeq = seq
			} else {
				if v.URI == lastAudioURI {
					continue
				}
			}
			lastAudioURI = v.URI
			newAudioSegs = append(newAudioSegs, segInfo{
				url:      resolveHLSURL(p.AudioPlaylistURL, v.URI),
				duration: v.Duration,
				key:      v.Key,
				sequence: v.SeqId,
				rootURL:  p.AudioPlaylistURL,
			})
		}

		if p.Debug {
			fmt.Printf("[DEBUG] muxed: cycle video=%d audio=%d\n", len(newVideoSegs), len(newAudioSegs))
		}

		isStripchatMux := strings.Contains(p.PlaylistURL, "doppiocdn") || strings.Contains(p.AudioPlaylistURL, "doppiocdn")

		// Stripchat can expose video/audio playlists with different cadence,
		// and index-based pairing can produce files that begin with a long
		// video-only run after a split. Keep Chaturbate on the original paired
		// write order because it was already behaving correctly there.
		if !isStripchatMux {
			maxLen := len(newVideoSegs)
			if len(newAudioSegs) > maxLen {
				maxLen = len(newAudioSegs)
			}
			for i := 0; i < maxLen; i++ {
				var rawVideo []byte
				var rawAudio []byte
				var chunkDuration float64

				if i < len(newVideoSegs) {
					vseg := newVideoSegs[i]
					vsegURL := vseg.url
					segBytes, err := retry.DoWithData(
						func() ([]byte, error) { return client.GetBytes(ctx, vsegURL) },
						retry.Context(ctx),
						retry.Attempts(3),
						retry.Delay(600*time.Millisecond),
						retry.DelayType(retry.FixedDelay),
					)
					if err == nil {
						if p.fetchHLSKeys {
							segBytes, err = p.decryptHLSKeySegment(ctx, client, vseg.key, vseg.rootURL, vseg.sequence, segBytes, keyCache)
						}
						if err != nil {
							return fmt.Errorf("decrypt video HLS key/segment: %w", err)
						}
						rawVideo = segBytes
						chunkDuration = vseg.duration
						if !videoBaseSet {
							if t, ok := extractMoofFirstTfdt(segBytes); ok {
								videoTimeBase = t
								videoBaseSet = true
							}
						}
					}
				}
				if i < len(newAudioSegs) {
					aseg := newAudioSegs[i]
					asegURL := aseg.url
					segBytes, err := retry.DoWithData(
						func() ([]byte, error) { return client.GetBytes(ctx, asegURL) },
						retry.Context(ctx),
						retry.Attempts(3),
						retry.Delay(600*time.Millisecond),
						retry.DelayType(retry.FixedDelay),
					)
					if err != nil {
						fmt.Printf("[WARN] audio seg download failed (error type %T)\n", err)
					} else {
						if p.fetchHLSKeys {
							segBytes, err = p.decryptHLSKeySegment(ctx, client, aseg.key, aseg.rootURL, aseg.sequence, segBytes, keyCache)
						}
						if err != nil {
							return fmt.Errorf("decrypt audio HLS key/segment: %w", err)
						}
						rawAudio = segBytes
						if !audioBaseSet {
							if t, ok := extractMoofFirstTfdt(segBytes); ok {
								audioTimeBase = t
								audioBaseSet = true
							}
						}
					}
				}

				if rawVideo == nil && rawAudio == nil {
					continue
				}
				if !syncBaseComputed && videoBaseSet && audioBaseSet {
					computeSyncShifts()
				}
				if !syncBaseComputed {
					pendingPaired = append(pendingPaired, pairedChunk{
						rawVideo: rawVideo,
						rawAudio: rawAudio,
						duration: chunkDuration,
					})
					continue
				}

				if len(pendingPaired) > 0 {
					for _, pending := range pendingPaired {
						if err := writeMuxedChunk(pending.rawVideo, pending.rawAudio, pending.duration); err != nil {
							return fmt.Errorf("handler buffered muxed segment: %w", err)
						}
					}
					pendingPaired = nil
				}

				if err := writeMuxedChunk(rawVideo, rawAudio, chunkDuration); err != nil {
					return fmt.Errorf("handler muxed segment group: %w", err)
				}
			}

			<-time.After(1 * time.Second)
			continue
		}

		// Merge Stripchat by actual fragment presentation time rather than playlist index.
		var cyclePending []pendingSeg

		for _, vseg := range newVideoSegs {
			vsegURL := vseg.url
			segBytes, err := retry.DoWithData(
				func() ([]byte, error) { return client.GetBytes(ctx, vsegURL) },
				retry.Context(ctx),
				retry.Attempts(3),
				retry.Delay(600*time.Millisecond),
				retry.DelayType(retry.FixedDelay),
			)
			if err != nil {
				fmt.Printf("[WARN] video seg download failed (error type %T)\n", err)
				continue
			}
			if p.fetchHLSKeys {
				segBytes, err = p.decryptHLSKeySegment(ctx, client, vseg.key, vseg.rootURL, vseg.sequence, segBytes, keyCache)
				if err != nil {
					return fmt.Errorf("decrypt video HLS key/segment: %w", err)
				}
			}

			rawTfdt, ok := extractMoofFirstTfdt(segBytes)
			if !videoBaseSet && ok {
				videoTimeBase = rawTfdt
				videoBaseSet = true
			}
			cyclePending = append(cyclePending, pendingSeg{
				track:    "video",
				time:     rawTfdt,
				duration: vseg.duration,
				data:     segBytes,
			})
		}

		for _, aseg := range newAudioSegs {
			asegURL := aseg.url
			segBytes, err := retry.DoWithData(
				func() ([]byte, error) { return client.GetBytes(ctx, asegURL) },
				retry.Context(ctx),
				retry.Attempts(3),
				retry.Delay(600*time.Millisecond),
				retry.DelayType(retry.FixedDelay),
			)
			if err != nil {
				fmt.Printf("[WARN] audio seg download failed (error type %T)\n", err)
				continue
			}
			if p.fetchHLSKeys {
				segBytes, err = p.decryptHLSKeySegment(ctx, client, aseg.key, aseg.rootURL, aseg.sequence, segBytes, keyCache)
				if err != nil {
					return fmt.Errorf("decrypt audio HLS key/segment: %w", err)
				}
			}

			rawTfdt, ok := extractMoofFirstTfdt(segBytes)
			if !audioBaseSet && ok {
				audioTimeBase = rawTfdt
				audioBaseSet = true
			}
			cyclePending = append(cyclePending, pendingSeg{
				track:    "audio",
				time:     rawTfdt,
				duration: 0,
				data:     rewriteAudioMoofTrackID(segBytes),
			})
		}

		if !syncBaseComputed && videoBaseSet && audioBaseSet {
			computeSyncShifts()
		}
		if !syncBaseComputed {
			pendingStripchat = append(pendingStripchat, cyclePending...)
			<-time.After(1 * time.Second)
			continue
		}

		pendingStripchat = append(pendingStripchat, cyclePending...)
		trackTimescale := func(track string) uint32 {
			if track == "video" {
				return videoTimescale
			}
			return audioTimescale
		}
		for i := range pendingStripchat {
			if pendingStripchat[i].track == "video" {
				if pendingStripchat[i].time >= videoShift {
					pendingStripchat[i].time -= videoShift
				} else {
					pendingStripchat[i].time = 0
				}
				pendingStripchat[i].data = shiftSegmentTfdt(pendingStripchat[i].data, 1, videoShift)
			} else {
				if pendingStripchat[i].time >= audioShift {
					pendingStripchat[i].time -= audioShift
				} else {
					pendingStripchat[i].time = 0
				}
				pendingStripchat[i].data = shiftSegmentTfdt(pendingStripchat[i].data, 2, audioShift)
			}
		}

		sort.SliceStable(pendingStripchat, func(i, j int) bool {
			timeI := scaleTrackTime(pendingStripchat[i].time, trackTimescale(pendingStripchat[i].track))
			timeJ := scaleTrackTime(pendingStripchat[j].time, trackTimescale(pendingStripchat[j].track))
			if timeI != timeJ {
				return timeI < timeJ
			}
			return pendingStripchat[i].track < pendingStripchat[j].track
		})

		for _, seg := range pendingStripchat {
			if err := handler(seg.data, seg.duration); err != nil {
				return fmt.Errorf("handler muxed segment: %w", err)
			}
		}
		pendingStripchat = nil

		<-time.After(1 * time.Second)
	}
}
