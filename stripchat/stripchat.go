package stripchat

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"path"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
	"github.com/HeapOfChaos/goondvr/site"
)

const (
	maxCDNFailoverEntries  = 64
	cdnFailoverTTL         = 30 * time.Minute
	maxRecoveryHintEntries = 32
	recoveryHintTTL        = 15 * time.Minute
	maxRecoveryURLs        = 64
)

func stripchatConfig(req *internal.Req) *entity.Config {
	if req != nil && req.Config != nil {
		return req.Config
	}
	return &entity.Config{}
}

// Stripchat implements site.Site for the Stripchat platform.
type Stripchat struct{}

// New returns a new Stripchat site implementation.
func New() *Stripchat {
	return &Stripchat{}
}

// camResponse is the relevant subset of the Stripchat cam API response.
type camResponse struct {
	Cam struct {
		StreamName        string            `json:"streamName"`
		IsCamActive       bool              `json:"isCamActive"`
		ViewServers       map[string]string `json:"viewServers"`
		BroadcastSettings struct {
			BroadcastType string `json:"broadcastType"`
		} `json:"broadcastSettings"`
		Topic string `json:"topic"`
	} `json:"cam"`
	User struct {
		User struct {
			ID                 int64  `json:"id"`
			Username           string `json:"username"`
			IsOnline           bool   `json:"isOnline"`
			IsLive             bool   `json:"isLive"`
			Status             string `json:"status"`
			BroadcastGender    string `json:"broadcastGender"`
			PreviewUrlThumbBig string `json:"previewUrlThumbBig"`
			BroadcastServer    string `json:"broadcastServer"`
			SnapshotTimestamp  int64  `json:"snapshotTimestamp"`
		} `json:"user"`
	} `json:"user"`
}

// BrowserRecoveryPayload is submitted on-demand by the Android WebView recovery
// bridge (or desktop browser fallback) for a single Stripchat channel.
type BrowserRecoveryPayload struct {
	Username       string                                `json:"username"`
	PlaylistURL    string                                `json:"playlist_url"`
	ResourceURLs   []string                              `json:"resource_urls,omitempty"`
	PageTitle      string                                `json:"page_title,omitempty"`
	RequestContext internal.StripchatMediaRequestContext `json:"request_context,omitempty"`
}

type recoveryHint struct {
	payload   BrowserRecoveryPayload
	createdAt time.Time
}

type cdnHostRecord struct {
	host     string
	savedAt  time.Time
	lastUsed time.Time
}

var (
	reStripchatMetaImage = regexp.MustCompile(`property="og:image"\s+content="([^"]+)"`)
	reStripchatMetaDesc  = regexp.MustCompile(`property="og:description"\s+content="([^"]+)"`)
	reStripchatTitle     = regexp.MustCompile(`<title>([^<]+)</title>`)
	reStripchatRootM3U8  = regexp.MustCompile(`^\d+\.m3u8$`)
	reStripchatModelID   = regexp.MustCompile(`/(\d{6,})/`)

	cdnCacheMu sync.RWMutex
	cdnCache   = make(map[string]cdnHostRecord)

	recoveryMu    sync.RWMutex
	recoveryHints = make(map[string]recoveryHint)
)

// SubmitBrowserRecovery validates and stores a bounded, TTL-expiring recovery
// hint for a single Stripchat channel. Only HTTPS Stripchat/doppiocdn/strpst
// ecosystem hosts, including the HAR-observed doppiocdn.media CDN suffix,
// URLs are accepted.
func SubmitBrowserRecovery(payload BrowserRecoveryPayload) error {
	username := strings.ToLower(strings.TrimSpace(payload.Username))
	if username == "" {
		return fmt.Errorf("stripchat recovery: username is required")
	}

	filteredResources := make([]string, 0, len(payload.ResourceURLs))
	for _, raw := range payload.ResourceURLs {
		raw = strings.TrimSpace(raw)
		if raw == "" || !IsAllowedRecoveryURL(raw) {
			continue
		}
		filteredResources = append(filteredResources, raw)
		if len(filteredResources) >= maxRecoveryURLs {
			break
		}
	}

	playlistURL := strings.TrimSpace(payload.PlaylistURL)
	if playlistURL != "" {
		if !IsAllowedRecoveryURL(playlistURL) || !isDoppioCDNHost(playlistURL) {
			return fmt.Errorf("stripchat recovery: playlist_url host is not allowed")
		}
		playlistURL = stripVolatileHLSReloadParams(playlistURL)
	} else {
		playlistURL = selectBrowserPlaylistURL(filteredResources)
		playlistURL = stripVolatileHLSReloadParams(playlistURL)
	}
	if playlistURL == "" {
		return fmt.Errorf("stripchat recovery: no valid doppiocdn HLS playlist URL provided")
	}

	clean := BrowserRecoveryPayload{
		Username:       username,
		PlaylistURL:    playlistURL,
		ResourceURLs:   filteredResources,
		PageTitle:      strings.TrimSpace(payload.PageTitle),
		RequestContext: payload.RequestContext,
	}

	now := time.Now()
	recoveryMu.Lock()
	defer recoveryMu.Unlock()
	if len(recoveryHints) >= maxRecoveryHintEntries {
		var oldestKey string
		var oldestTime time.Time
		first := true
		for k, v := range recoveryHints {
			if first || v.createdAt.Before(oldestTime) {
				oldestKey = k
				oldestTime = v.createdAt
				first = false
			}
		}
		if oldestKey != "" {
			delete(recoveryHints, oldestKey)
		}
	}
	recoveryHints[username] = recoveryHint{payload: clean, createdAt: now}
	return nil
}

// stripVolatileHLSReloadParams removes LL-HLS blocking-reload coordinates from
// a recovered playlist URL. They describe one moment in the live window and
// must not be replayed by the recorder on every poll (or after pause/resume).
// Other query components, including MOUFLON pkey and CDN authorization data,
// are preserved byte-for-byte.
func stripVolatileHLSReloadParams(rawURL string) string {
	u, err := url.Parse(rawURL)
	if err != nil || u.RawQuery == "" {
		return rawURL
	}
	parts := strings.Split(u.RawQuery, "&")
	kept := parts[:0]
	for _, part := range parts {
		key := part
		if i := strings.IndexByte(key, '='); i >= 0 {
			key = key[:i]
		}
		if decoded, err := url.QueryUnescape(key); err == nil {
			key = decoded
		}
		switch strings.ToLower(key) {
		case "_hls_msn", "_hls_part", "_hls_skip":
			continue
		default:
			kept = append(kept, part)
		}
	}
	u.RawQuery = strings.Join(kept, "&")
	return u.String()
}

// GetBrowserRecovery returns a fresh (unexpired) recovery hint for username without removing it.
func GetBrowserRecovery(username string) (BrowserRecoveryPayload, bool) {
	key := strings.ToLower(strings.TrimSpace(username))
	if key == "" {
		return BrowserRecoveryPayload{}, false
	}
	now := time.Now()
	recoveryMu.RLock()
	hint, ok := recoveryHints[key]
	recoveryMu.RUnlock()
	if !ok || now.Sub(hint.createdAt) >= recoveryHintTTL {
		return BrowserRecoveryPayload{}, false
	}
	return hint.payload, true
}

// ConsumeBrowserRecovery returns and deletes a fresh recovery hint for username.
func ConsumeBrowserRecovery(username string) (BrowserRecoveryPayload, bool) {
	key := strings.ToLower(strings.TrimSpace(username))
	if key == "" {
		return BrowserRecoveryPayload{}, false
	}
	now := time.Now()
	recoveryMu.Lock()
	defer recoveryMu.Unlock()
	hint, ok := recoveryHints[key]
	if !ok {
		return BrowserRecoveryPayload{}, false
	}
	delete(recoveryHints, key)
	if now.Sub(hint.createdAt) >= recoveryHintTTL {
		return BrowserRecoveryPayload{}, false
	}
	return hint.payload, true
}

// ResetBrowserRecoveryCache clears all stored browser recovery hints and CDN host records.
func ResetBrowserRecoveryCache() {
	recoveryMu.Lock()
	recoveryHints = make(map[string]recoveryHint)
	recoveryMu.Unlock()
	cdnCacheMu.Lock()
	cdnCache = make(map[string]cdnHostRecord)
	cdnCacheMu.Unlock()
}

// IsAllowedRecoveryURL enforces HTTPS and an explicit Stripchat ecosystem host allowlist.
func IsAllowedRecoveryURL(rawURL string) bool {
	u, err := url.Parse(rawURL)
	if err != nil || !strings.EqualFold(u.Scheme, "https") {
		return false
	}
	host := strings.ToLower(u.Hostname())
	if host == "" {
		return false
	}
	return isAllowedSuffix(host, "stripchat.com") ||
		isAllowedSuffix(host, "doppiocdn.com") ||
		isAllowedSuffix(host, "doppiocdn.net") ||
		isAllowedSuffix(host, "doppiocdn.media") ||
		isAllowedSuffix(host, "strpst.com")
}

func isDoppioCDNHost(rawURL string) bool {
	u, err := url.Parse(rawURL)
	if err != nil {
		return false
	}
	host := strings.ToLower(u.Hostname())
	return isAllowedSuffix(host, "doppiocdn.com") || isAllowedSuffix(host, "doppiocdn.net") || isAllowedSuffix(host, "doppiocdn.media")
}

func isAllowedSuffix(host, suffix string) bool {
	return host == suffix || strings.HasSuffix(host, "."+suffix)
}

// RecordWorkingCDNHost remembers the last working doppiocdn host for a stream key.
func RecordWorkingCDNHost(streamKey, rawURL string) {
	u, err := url.Parse(rawURL)
	if err != nil {
		return
	}
	host := strings.ToLower(u.Hostname())
	if !isAllowedSuffix(host, "doppiocdn.com") && !isAllowedSuffix(host, "doppiocdn.net") {
		return
	}
	if streamKey == "" {
		streamKey = u.Path
	}
	now := time.Now()
	cdnCacheMu.Lock()
	defer cdnCacheMu.Unlock()
	if len(cdnCache) >= maxCDNFailoverEntries {
		var oldestKey string
		var oldestTime time.Time
		first := true
		for k, v := range cdnCache {
			if first || v.lastUsed.Before(oldestTime) {
				oldestKey = k
				oldestTime = v.lastUsed
				first = false
			}
		}
		if oldestKey != "" {
			delete(cdnCache, oldestKey)
		}
	}
	cdnCache[streamKey] = cdnHostRecord{host: host, savedAt: now, lastUsed: now}
}

// CandidateCDNURLs returns bounded alternate doppiocdn URLs for failover,
// prioritizing the last known working host for streamKey when still fresh.
// Non-doppiocdn URLs (such as Chaturbate mmcdn.com) are returned untouched.
func CandidateCDNURLs(primaryURL, streamKey string) []string {
	u, err := url.Parse(primaryURL)
	if err != nil || u.Hostname() == "" {
		return []string{primaryURL}
	}
	host := strings.ToLower(u.Hostname())
	if !isAllowedSuffix(host, "doppiocdn.com") && !isAllowedSuffix(host, "doppiocdn.net") {
		return []string{primaryURL}
	}
	if streamKey == "" {
		streamKey = u.Path
	}

	var preferredHost string
	cdnCacheMu.RLock()
	if rec, ok := cdnCache[streamKey]; ok && time.Since(rec.savedAt) < cdnFailoverTTL {
		preferredHost = rec.host
	}
	cdnCacheMu.RUnlock()

	seen := make(map[string]bool)
	out := make([]string, 0, 4)
	addHost := func(h string) {
		if h == "" {
			return
		}
		clone := *u
		clone.Host = h
		s := clone.String()
		if !seen[s] {
			seen[s] = true
			out = append(out, s)
		}
	}

	if preferredHost != "" {
		addHost(preferredHost)
	}
	addHost(host)

	// Toggle between .com and .net mirror on the same doppiocdn subdomain.
	if strings.HasSuffix(host, ".doppiocdn.com") {
		addHost(strings.TrimSuffix(host, ".doppiocdn.com") + ".doppiocdn.net")
	} else if strings.HasSuffix(host, ".doppiocdn.net") {
		addHost(strings.TrimSuffix(host, ".doppiocdn.net") + ".doppiocdn.com")
	}

	// Keep failover bounded (at most 3 candidates).
	if len(out) > 3 {
		out = out[:3]
	}
	return out
}

// mapGender converts Stripchat gender strings to the single-letter codes used
// throughout the app ("f", "m", "c", "t").
func mapGender(g string) string {
	switch g {
	case "female":
		return "f"
	case "male":
		return "m"
	case "couple", "malefemale", "group":
		return "c"
	case "trans", "tranny":
		return "t"
	default:
		return g
	}
}

// FetchStream implements site.Site. Returns StreamInfo when online, nil when offline.
func (s *Stripchat) FetchStream(ctx context.Context, req *internal.Req, username string) (*site.StreamInfo, error) {
	cfg := stripchatConfig(req)
	info, err := fetchStreamViaLegacyAPI(ctx, req, username)
	if err == nil ||
		errors.Is(err, internal.ErrChannelOffline) ||
		errors.Is(err, internal.ErrPrivateStream) ||
		errors.Is(err, internal.ErrGroupShow) ||
		errors.Is(err, internal.ErrHiddenStream) {
		return info, err
	}

	// Check if the user supplied an on-demand browser recovery hint (e.g. from Android WebView).
	// Keep the validated hint available until its short TTL expires. A monitor
	// may call FetchStream again after pause/resume; consuming the hint here made
	// the first recovery work but left the resumed capture without browser context.
	if hint, ok := GetBrowserRecovery(username); ok {
		recoveredInfo, recErr := buildStreamInfoFromRecoveryHint(ctx, hint, cfg)
		if recErr == nil && recoveredInfo != nil {
			recoveredInfo.RecoveryWarnings = append(recoveredInfo.RecoveryWarnings,
				"channel-info API failed; using the submitted browser recovery playlist")
			if cfg.Debug {
				fmt.Printf("[DEBUG] stripchat: using browser recovery hint for %s\n", username)
			}
			return recoveredInfo, nil
		}
	}

	if cfg.BrowserMode == "off" {
		return nil, err
	}

	browserInfo, browserErr := fetchStreamFromBrowserResources(ctx, username, req)
	if browserErr == nil || errors.Is(browserErr, internal.ErrChannelOffline) {
		return browserInfo, browserErr
	}
	if cfg.Debug {
		fmt.Printf("[DEBUG] stripchat browser fallback failed for %s (error type %T)\n", username, browserErr)
	}
	return nil, fmt.Errorf("Stripchat channel-info request failed: %w", err)
}

func buildStreamInfoFromRecoveryHint(ctx context.Context, hint BrowserRecoveryPayload, cfg *entity.Config) (*site.StreamInfo, error) {
	return buildStreamInfoFromRecoveryHintWithFetcher(ctx, hint, cfg, func(ctx context.Context, playlistURL string) (string, error) {
		client := internal.NewStripchatMediaReq(hint.RequestContext, cfg)
		return client.Get(ctx, playlistURL)
	})
}

// buildStreamInfoFromRecoveryHintWithFetcher keeps playlist validation testable
// without requiring live Stripchat/CDN requests.
func buildStreamInfoFromRecoveryHintWithFetcher(
	ctx context.Context,
	hint BrowserRecoveryPayload,
	cfg *entity.Config,
	fetchPlaylist func(context.Context, string) (string, error),
) (*site.StreamInfo, error) {
	baseDomain := cfg.EffectiveStripchatDomain()
	info := &site.StreamInfo{
		HLSURL:       hint.PlaylistURL,
		CDNReferer:   baseDomain,
		MouflonPDKey: "auto",
		RoomTitle:    hint.PageTitle,
		MediaClient:  internal.NewStripchatMediaReq(hint.RequestContext, cfg),
	}
	populateBrowserMetadataFromResources(info, hint.ResourceURLs)
	if !hint.RequestContext.CookieInfoSupported {
		info.RecoveryWarnings = append(info.RecoveryWarnings, "WebView cookie attributes unavailable; media request sent without browser cookies")
	} else if len(hint.RequestContext.Cookies) == 0 {
		info.RecoveryWarnings = append(info.RecoveryWarnings, "WebView returned no scoped cookies for observed recovery resources")
	}
	if cfg.StripchatPDKey != "" {
		info.MouflonPDKey = cfg.StripchatPDKey
		return info, nil
	}

	// A browser hint is not a usable stream until its playlist can actually be
	// fetched. Validate it even when the WebView supplied no additional resources;
	// otherwise an unverified URL is reported as online and retried for 15 minutes.
	playlistBody, err := fetchPlaylist(ctx, hint.PlaylistURL)
	if err != nil {
		info.RecoveryWarnings = append(info.RecoveryWarnings, "browser recovery playlist prefetch failed")
		if cfg.Debug {
			fmt.Printf("[DEBUG] stripchat recovery playlist prefetch failed for %s (%T)\n", hint.Username, err)
		}
		return nil, fmt.Errorf("stripchat: browser recovery playlist could not be validated: %w", err)
	}

	// Keep existing MOUFLON handling unchanged; only attempt its existing
	// metadata analysis when the WebView supplied observed media resources.
	if len(hint.ResourceURLs) > 0 {
		pkey := ParsePKeyFromURL(hint.PlaylistURL)
		if pkey == "" {
			pkey = ParsePKeyFromMaster(playlistBody)
		}
		scope := ScopeFromPlaylistURL(hint.PlaylistURL, pkey)
		if learnBrowserDecryptMaskScopedWithBase(scope, hint.PlaylistURL, playlistBody, hint.ResourceURLs, cfg) {
			info.MouflonPDKey = "derived"
		}
	}
	return info, nil
}

func fetchStreamViaLegacyAPI(ctx context.Context, req *internal.Req, username string) (*site.StreamInfo, error) {
	cfg := stripchatConfig(req)
	baseDomain := strings.TrimRight(cfg.EffectiveStripchatDomain(), "/")
	apiURL := fmt.Sprintf("%s/api/front/v2/models/username/%s/cam", baseDomain, url.PathEscape(username))

	httpReq, cancel, err := req.CreateRequest(ctx, apiURL)
	if err != nil {
		return nil, fmt.Errorf("stripchat: create request: %w", err)
	}
	defer cancel()

	httpReq.Header.Set("Accept", "application/json, text/plain, */*")
	httpReq.Header.Set("Origin", baseDomain)
	httpReq.Header.Set("Referer", fmt.Sprintf("%s/%s", baseDomain, url.PathEscape(username)))
	httpReq.Header.Set("Sec-Fetch-Dest", "empty")
	httpReq.Header.Set("Sec-Fetch-Mode", "cors")
	httpReq.Header.Set("Sec-Fetch-Site", "same-origin")
	httpReq.Header.Set("X-Requested-With", "XMLHttpRequest")

	body, err := req.DoRequest(httpReq)
	if err != nil {
		return nil, fmt.Errorf("stripchat: fetch cam: %w", err)
	}
	trimmed := strings.TrimSpace(body)
	if trimmed == "" {
		internal.DumpParseFailure("stripchat cam response", body, cfg)
		return nil, fmt.Errorf("stripchat: empty cam response: %w", internal.ErrHTTPBadStatus)
	}

	var resp camResponse
	if err := json.Unmarshal([]byte(trimmed), &resp); err != nil {
		internal.DumpParseFailure("stripchat cam response", body, cfg)
		lower := strings.ToLower(trimmed)
		if strings.Contains(lower, "cf-browser-verification") || strings.Contains(lower, "just a moment") || strings.Contains(lower, "challenge-platform") {
			return nil, fmt.Errorf("stripchat: Cloudflare challenge in cam response: %w", internal.ErrCloudflareBlocked)
		}
		return nil, fmt.Errorf("stripchat: parse cam response: %w", err)
	}
	return streamInfoFromCamResponseWithDomain(resp, cfg.EffectiveStripchatDomain())
}

func streamInfoFromCamResponse(resp camResponse) (*site.StreamInfo, error) {
	return streamInfoFromCamResponseWithDomain(resp, "https://stripchat.com/")
}

func streamInfoFromCamResponseWithDomain(resp camResponse, baseDomain string) (*site.StreamInfo, error) {
	if strings.TrimSpace(baseDomain) == "" {
		baseDomain = "https://stripchat.com/"
	}
	if !strings.HasSuffix(baseDomain, "/") {
		baseDomain += "/"
	}

	u := resp.User.User
	info := &site.StreamInfo{
		RoomTitle:        resp.Cam.Topic,
		Gender:           mapGender(u.BroadcastGender),
		NumViewers:       0,
		SummaryCardImage: u.PreviewUrlThumbBig,
		CDNReferer:       baseDomain,
		MouflonPDKey:     "auto",
	}

	if u.SnapshotTimestamp > 0 && resp.Cam.StreamName != "" {
		info.LiveThumbURL = fmt.Sprintf(
			"https://img.doppiocdn.net/thumbs/%d/%s",
			u.SnapshotTimestamp, resp.Cam.StreamName,
		)
	}

	// Distinguish explicit room visibility states instead of collapsing everything to offline.
	status := strings.ToLower(strings.TrimSpace(u.Status))
	switch status {
	case "private", "p2p", "virtualprivate", "cam2cam":
		return info, internal.ErrPrivateStream
	case "groupshow", "ticketshow":
		return info, internal.ErrGroupShow
	case "hidden", "banned":
		return info, internal.ErrHiddenStream
	case "offline", "off":
		return info, internal.ErrChannelOffline
	}

	// Stripchat can report isOnline=false for rooms that are still publicly live.
	if (!u.IsOnline && !u.IsLive) || status != "public" {
		return info, internal.ErrChannelOffline
	}
	if !resp.Cam.IsCamActive {
		return info, internal.ErrChannelOffline
	}

	streamName := resp.Cam.StreamName
	if streamName == "" {
		return info, fmt.Errorf("stripchat: empty stream name in cam response: %w", internal.ErrPlaylistError)
	}

	if server, ok := resp.Cam.ViewServers["flashphoner-hls"]; ok && server != "" {
		info.HLSURL = fmt.Sprintf(
			"https://b-%s.doppiocdn.com/hls/%s/master_%s.m3u8",
			server, streamName, streamName,
		)
	} else {
		info.HLSURL = fmt.Sprintf(
			"https://edge-hls.doppiocdn.net/hls/%s/master/%s_auto.m3u8?playlistType=lowLatency",
			streamName, streamName,
		)
	}
	return info, nil
}

func fetchStreamFromBrowserResources(ctx context.Context, username string, req *internal.Req) (*site.StreamInfo, error) {
	cfg := stripchatConfig(req)
	baseDomain := cfg.EffectiveStripchatDomain()
	pageURL := fmt.Sprintf("%s%s", baseDomain, username)
	resourceURLs, err := internal.BrowserResourceURLs(ctx, pageURL)
	if err != nil {
		return nil, fmt.Errorf("stripchat: browser resource scan: %w", err)
	}

	info := &site.StreamInfo{
		CDNReferer:   baseDomain,
		MouflonPDKey: "auto",
	}
	populateBrowserMetadataFromResources(info, resourceURLs)
	if body, err := internal.BrowserFetch(ctx, pageURL); err == nil {
		populateBrowserMetadata(info, body)
	} else if cfg.Debug {
		fmt.Printf("[DEBUG] stripchat browser metadata fetch failed for %s (error type %T)\n", username, err)
	}

	playlistURL := selectBrowserPlaylistURL(resourceURLs)
	if playlistURL == "" {
		return info, internal.ErrChannelOffline
	}

	info.HLSURL = playlistURL

	if playlistBody, err := internal.NewMediaReqWithReferer(baseDomain, cfg).Get(ctx, playlistURL); err == nil {
		pkey := ParsePKeyFromURL(playlistURL)
		if pkey == "" {
			pkey = ParsePKeyFromMaster(playlistBody)
		}
		scope := ScopeFromPlaylistURL(playlistURL, pkey)
		if learnBrowserDecryptMaskScopedWithBase(scope, playlistURL, playlistBody, resourceURLs, cfg) {
			info.MouflonPDKey = "derived"
		}
	} else if cfg.Debug {
		fmt.Printf("[DEBUG] stripchat browser playlist prefetch failed for %s (error type %T)\n", username, err)
	}

	return info, nil
}

func selectBrowserPlaylistURL(resourceURLs []string) string {
	bestScore := -1
	bestURL := ""
	for _, rawURL := range resourceURLs {
		score := scoreBrowserPlaylistURL(rawURL)
		if score > bestScore {
			bestScore = score
			bestURL = rawURL
		}
	}
	return bestURL
}

func scoreBrowserPlaylistURL(rawURL string) int {
	u, err := url.Parse(rawURL)
	if err != nil {
		return -1
	}
	host := strings.ToLower(u.Hostname())
	if !strings.Contains(host, "doppiocdn") {
		return -1
	}
	if !strings.HasSuffix(strings.ToLower(u.Path), ".m3u8") {
		return -1
	}
	if !strings.Contains(strings.ToLower(u.RawQuery), "playlisttype=lowlatency") {
		return -1
	}

	base := path.Base(u.Path)
	score := 10
	if strings.Contains(host, "media-hls.") {
		score += 200
	}
	if strings.Contains(host, "edge-hls.") {
		score -= 25
	}
	if reStripchatRootM3U8.MatchString(base) {
		score += 100
	}
	if strings.Contains(base, "_init_") {
		return -1
	}
	if strings.Contains(base, "_240p.") || strings.Contains(base, "_480p.") || strings.Contains(base, "_720p.") || strings.Contains(base, "_1080p.") {
		score += 25
	}
	if strings.Contains(strings.ToLower(u.RawQuery), "psch=v2") {
		score += 10
	}
	if strings.Contains(strings.ToLower(u.RawQuery), "pkey=") {
		score += 100
	}
	if strings.Contains(strings.ToLower(u.RawQuery), "_hls_msn=") {
		score += 10
	}
	return score
}

func learnBrowserDecryptMask(playlistBody string, resourceURLs []string, config ...*entity.Config) bool {
	return learnBrowserDecryptMaskScoped("default", playlistBody, resourceURLs, mouflonConfig(config))
}

func learnBrowserDecryptMaskScoped(scope, playlistBody string, resourceURLs []string, cfg *entity.Config) bool {
	return learnBrowserDecryptMaskScopedWithBase(scope, "", playlistBody, resourceURLs, cfg)
}

// learnBrowserDecryptMaskScopedWithBase resolves relative MOUFLON URI entries
// against the exact playlist URL before comparing them with absolute URLs
// observed by WebView. HLS playlists commonly use relative segment references.
func learnBrowserDecryptMaskScopedWithBase(scope, playlistURL, playlistBody string, resourceURLs []string, cfg *entity.Config) bool {
	for _, line := range strings.Split(playlistBody, "\n") {
		line = strings.TrimSpace(line)
		if !strings.HasPrefix(line, "#EXT-X-MOUFLON:URI:") {
			continue
		}
		encryptedRef := strings.TrimSpace(strings.TrimPrefix(line, "#EXT-X-MOUFLON:URI:"))
		encryptedURI := resolveStripchatPlaylistReference(playlistURL, encryptedRef)
		if encryptedURI == "" {
			continue
		}
		resolvedURI := findMatchingBrowserSegmentURL(encryptedURI, resourceURLs)
		if resolvedURI == "" {
			continue
		}
		if LearnDecryptMaskFromPairScoped(scope, encryptedURI, resolvedURI, cfg) {
			return true
		}
	}
	return false
}

// resolveStripchatPlaylistReference accepts absolute or relative HTTPS media
// references, but never lets a playlist reference escape the Stripchat/CDN
// host allowlist used by browser recovery.
func resolveStripchatPlaylistReference(playlistURL, reference string) string {
	ref, err := url.Parse(strings.TrimSpace(reference))
	if err != nil || reference == "" {
		return ""
	}
	var resolved *url.URL
	if ref.IsAbs() {
		resolved = ref
	} else {
		base, baseErr := url.Parse(strings.TrimSpace(playlistURL))
		if baseErr != nil || base == nil || !base.IsAbs() ||
			base.User != nil || (base.Port() != "" && base.Port() != "443") ||
			!IsAllowedRecoveryURL(base.String()) {
			return ""
		}
		resolved = base.ResolveReference(ref)
	}
	if resolved == nil || resolved.User != nil ||
		(resolved.Port() != "" && resolved.Port() != "443") ||
		!IsAllowedRecoveryURL(resolved.String()) {
		return ""
	}
	return resolved.String()
}

func findMatchingBrowserSegmentURL(encryptedURI string, resourceURLs []string) string {
	idx := reToken.FindStringSubmatchIndex(encryptedURI)
	if idx == nil || len(idx) < 6 {
		return ""
	}

	tokenStart := idx[4]
	tokenEnd := idx[5]
	prefix := encryptedURI[:tokenStart]
	suffix := encryptedURI[tokenEnd:]

	for _, candidate := range resourceURLs {
		if candidate == encryptedURI {
			continue
		}
		if strings.HasPrefix(candidate, prefix) && strings.HasSuffix(candidate, suffix) {
			return candidate
		}
	}
	return ""
}

func populateBrowserMetadata(info *site.StreamInfo, body string) {
	if info == nil || body == "" {
		return
	}

	if info.SummaryCardImage == "" {
		if match := reStripchatMetaImage.FindStringSubmatch(body); len(match) > 1 {
			info.SummaryCardImage = htmlUnescape(match[1])
		}
	}
	if info.RoomTitle == "" {
		if match := reStripchatMetaDesc.FindStringSubmatch(body); len(match) > 1 {
			info.RoomTitle = strings.TrimSpace(htmlUnescape(match[1]))
		} else if match := reStripchatTitle.FindStringSubmatch(body); len(match) > 1 {
			info.RoomTitle = strings.TrimSpace(htmlUnescape(match[1]))
		}
	}
}

func populateBrowserMetadataFromResources(info *site.StreamInfo, resourceURLs []string) {
	if info == nil {
		return
	}

	if info.SummaryCardImage == "" {
		if card := selectSummaryCardURL(resourceURLs); card != "" {
			info.SummaryCardImage = card
		}
	}
	if info.LiveThumbURL == "" {
		if live := selectLiveThumbURL(resourceURLs); live != "" {
			info.LiveThumbURL = live
		}
	}
}

func selectSummaryCardURL(resourceURLs []string) string {
	bestScore := -1
	bestURL := ""
	for _, rawURL := range resourceURLs {
		score := scoreSummaryCardURL(rawURL)
		if score > bestScore {
			bestScore = score
			bestURL = rawURL
		}
	}
	return bestURL
}

func scoreSummaryCardURL(rawURL string) int {
	u, err := url.Parse(rawURL)
	if err != nil {
		return -1
	}
	host := strings.ToLower(u.Hostname())
	pathLower := strings.ToLower(u.Path)
	if !strings.Contains(host, "strpst.com") && !strings.Contains(host, "highwebmedia.com") {
		return -1
	}

	score := -1
	switch {
	case strings.Contains(pathLower, "/previews/"):
		score = 100
	case strings.Contains(pathLower, "/avatars/"):
		score = 80
	case strings.Contains(pathLower, "/photos/"):
		score = 60
	default:
		return -1
	}

	if strings.Contains(pathLower, "-thumb-big") {
		score += 20
	}
	if strings.Contains(pathLower, "-full") {
		score += 10
	}
	if strings.HasSuffix(pathLower, ".jpg") || strings.HasSuffix(pathLower, ".jpeg") || strings.HasSuffix(pathLower, ".webp") || strings.HasSuffix(pathLower, ".png") {
		score += 5
	}
	return score
}

func selectLiveThumbURL(resourceURLs []string) string {
	bestScore := -1
	bestURL := ""
	for _, rawURL := range resourceURLs {
		score := scoreLiveThumbURL(rawURL)
		if score > bestScore {
			bestScore = score
			bestURL = rawURL
		}
	}
	return bestURL
}

func scoreLiveThumbURL(rawURL string) int {
	u, err := url.Parse(rawURL)
	if err != nil {
		return -1
	}
	host := strings.ToLower(u.Hostname())
	pathLower := strings.ToLower(u.Path)
	if !strings.Contains(host, "doppiocdn") && !strings.Contains(host, "strpst.com") {
		return -1
	}

	switch {
	case strings.Contains(host, "img.doppiocdn.net") && strings.Contains(pathLower, "/thumbs/"):
		score := 100
		if reStripchatModelID.MatchString(pathLower) {
			score += 10
		}
		return score
	case strings.Contains(pathLower, "/previews/") && strings.Contains(pathLower, "-thumb-big"):
		return 40
	case strings.Contains(pathLower, "/previews/"):
		return 30
	default:
		return -1
	}
}

func htmlUnescape(s string) string {
	replacer := strings.NewReplacer(
		"&amp;", "&",
		"&#39;", "'",
		"&quot;", `"`,
		"&lt;", "<",
		"&gt;", ">",
	)
	return replacer.Replace(s)
}

// FetchLastBroadcast implements site.Site. Stripchat has no equivalent endpoint.
func (s *Stripchat) FetchLastBroadcast(_ context.Context, _ *internal.Req, _ string) (int64, error) {
	return 0, nil
}

// ensure Stripchat implements site.Site at compile time.
var _ site.Site = (*Stripchat)(nil)
