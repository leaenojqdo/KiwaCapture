package internal

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"os"
	"sort"
	"strings"
	"time"

	"github.com/HeapOfChaos/goondvr/entity"
)

// Req represents an HTTP client with customized settings and strict host isolation.
type Req struct {
	Config         *entity.Config
	client         *http.Client
	isMedia        bool   // when true, omits browser-spoofing headers and cookies for CDN requests
	referer        string // CDN Referer/Origin override; only used when isMedia is true
	service        string // optional service hint: "chaturbate", "stripchat", or "" (derived from host)
	mediaOrigin    string
	mediaUserAgent string
	stripchatMedia bool
}

func newHTTPClient() *http.Client {
	return &http.Client{
		Transport:     CreateTransport(),
		CheckRedirect: safeCheckRedirect,
	}
}

// safeCheckRedirect strips Cookie and Authorization headers whenever a redirect
// crosses hosts and caps redirect depth so session cookies never leak to third parties.
func safeCheckRedirect(req *http.Request, via []*http.Request) error {
	if len(via) >= 10 {
		return fmt.Errorf("too many redirects (%d): %w", len(via), ErrRedirectRejected)
	}
	// A manually supplied Cookie header has no cookie-jar scope metadata.
	// Never forward it blindly, even to another path or subdomain.
	req.Header.Del("Cookie")
	if len(via) > 0 && !sameHTTPOrigin(via[len(via)-1].URL, req.URL) {
		req.Header.Del("Authorization")
	}
	return nil
}

func sameHTTPOrigin(a, b *url.URL) bool {
	if a == nil || b == nil {
		return false
	}
	return strings.EqualFold(a.Scheme, b.Scheme) &&
		strings.EqualFold(a.Host, b.Host)
}

// checkRedirect rebuilds first-party cookies for every redirect destination.
// This preserves WebView cookie domain/path/expiry scope instead of forwarding
// the previous request's flattened Cookie header.
func (h *Req) checkRedirect(req *http.Request, via []*http.Request) error {
	if len(via) >= 10 {
		return fmt.Errorf("too many redirects (%d): %w", len(via), ErrRedirectRejected)
	}
	if len(via) > 0 && !sameHTTPOrigin(via[len(via)-1].URL, req.URL) {
		req.Header.Del("Authorization")
	}
	req.Header.Del("Cookie")
	if !h.isMedia {
		if cookies := h.resolveCookies(req.URL, h.config()); cookies != "" {
			if normalized := NormalizeCookieString(cookies); normalized != "" {
				req.Header.Set("Cookie", normalized)
			}
		}
	}
	return nil
}

func hostsShareSite(a, b string) bool {
	if a == b {
		return true
	}
	for _, root := range []string{"chaturbate.com", "stripchat.com"} {
		aMatch := a == root || strings.HasSuffix(a, "."+root)
		bMatch := b == root || strings.HasSuffix(b, "."+root)
		if aMatch && bMatch {
			return true
		}
	}
	return false
}

// NewReq creates a new HTTP client for page/API requests.
func NewReq(config ...*entity.Config) *Req {
	req := &Req{Config: runtimeConfig(config), client: newHTTPClient()}
	req.client.CheckRedirect = req.checkRedirect
	return req
}

// NewServiceReq creates an HTTP client bound to a specific site profile
// ("chaturbate" or "stripchat") for strict cookie and User-Agent isolation.
func NewServiceReq(service string, config ...*entity.Config) *Req {
	req := &Req{
		Config:  runtimeConfig(config),
		client:  newHTTPClient(),
		service: entity.NormalizeSite(service),
	}
	req.client.CheckRedirect = req.checkRedirect
	return req
}

// NewMediaReq creates a new HTTP client for CDN media requests (playlists, segments).
// It omits headers like X-Requested-With and never attaches session cookies.
func NewMediaReq(config ...*entity.Config) *Req {
	return &Req{
		Config:  runtimeConfig(config),
		client:  newHTTPClient(),
		isMedia: true,
	}
}

// NewMediaReqWithReferer creates a media HTTP client that sends the given URL as
// Referer and Origin instead of the Chaturbate defaults. Use this for non-Chaturbate CDNs.
func NewMediaReqWithReferer(referer string, config ...*entity.Config) *Req {
	return &Req{
		Config:  runtimeConfig(config),
		client:  newHTTPClient(),
		isMedia: true,
		referer: referer,
	}
}

// NewStripchatMediaReq creates a per-stream media client using only browser
// cookie snapshots whose Set-Cookie attributes match the observed HTTPS URL.
// The jar is seeded once and ignores cookies returned by HTTP responses, so a
// Cloudflare response cannot silently establish a reusable session.
func NewStripchatMediaReq(requestContext StripchatMediaRequestContext, config ...*entity.Config) *Req {
	cfg := runtimeConfig(config)
	referer := strings.TrimSpace(requestContext.Referer)
	if !isAllowedStripchatPageURL(referer) {
		referer = "https://stripchat.com/"
	}
	refererURL, _ := url.Parse(referer)
	derivedOrigin := refererURL.Scheme + "://" + refererURL.Host
	origin := derivedOrigin
	if candidate := strings.TrimSpace(requestContext.Origin); isAllowedStripchatOrigin(candidate) {
		originURL, _ := url.Parse(candidate)
		if originURL != nil && strings.EqualFold(originURL.Scheme, refererURL.Scheme) && strings.EqualFold(originURL.Host, refererURL.Host) {
			origin = originURL.Scheme + "://" + originURL.Host
		}
	}
	topLevelURL := strings.TrimSpace(requestContext.TopLevelURL)
	if !isAllowedStripchatPageURL(topLevelURL) {
		topLevelURL = referer
	}
	jar := newStripchatCookieJar(topLevelURL, requestContext.AllowThirdPartyCookies)
	jar.seedSnapshots(requestContext.Cookies)
	userAgent := strings.TrimSpace(requestContext.UserAgent)
	if len(userAgent) > 512 || strings.ContainsAny(userAgent, "\r\n") {
		userAgent = ""
	}
	client := newHTTPClient()
	client.Jar = jar
	client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
		if len(via) >= 10 {
			return fmt.Errorf("too many redirects (%d): %w", len(via), ErrRedirectRejected)
		}
		// Remove the copied Cookie header; net/http will apply the scoped jar
		// after this callback for this redirect target.
		req.Header.Del("Cookie")
		if isAllowedStripchatMediaURL(req.URL) {
			applyStripchatMediaHeaders(req, referer, origin, userAgent, cfg.EffectiveStripchatUserAgent())
		} else {
			req.Header.Del("Referer")
			req.Header.Del("Origin")
			req.Header.Del("User-Agent")
			req.Header.Del("Authorization")
		}
		return nil
	}
	return &Req{
		Config:         cfg,
		client:         client,
		isMedia:        true,
		service:        "stripchat",
		referer:        referer,
		mediaOrigin:    origin,
		mediaUserAgent: userAgent,
		stripchatMedia: true,
	}
}

// runtimeConfig returns an explicitly supplied configuration or safe defaults.
// It never reads process-global desktop state.
func runtimeConfig(config []*entity.Config) *entity.Config {
	if len(config) > 0 && config[0] != nil {
		return config[0]
	}
	return &entity.Config{Domain: "https://chaturbate.com/"}
}

func (h *Req) config() *entity.Config {
	if h.Config != nil {
		return h.Config
	}
	return runtimeConfig(nil)
}

// CreateTransport initializes a custom HTTP transport.
func CreateTransport() *http.Transport {
	// The DefaultTransport allows user changes the proxy settings via environment variables
	// such as HTTP_PROXY, HTTPS_PROXY.
	defaultTransport := http.DefaultTransport.(*http.Transport)

	newTransport := defaultTransport.Clone()
	// Keep the cloned transport's default TLS configuration. Go verifies
	// certificates and hostnames unless verification is explicitly disabled.
	return newTransport
}

// ClassifyNetError maps common transport errors into distinct sentinel errors
// while keeping the underlying cause wrapped.
func ClassifyNetError(err error) error {
	if err == nil {
		return nil
	}
	if errors.Is(err, context.Canceled) {
		return err
	}
	if errors.Is(err, ErrRedirectRejected) {
		return err
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return fmt.Errorf("%w: %v", ErrTimeout, err)
	}
	var netErr net.Error
	if errors.As(err, &netErr) && netErr.Timeout() {
		return fmt.Errorf("%w: %v", ErrTimeout, err)
	}
	var dnsErr *net.DNSError
	if errors.As(err, &dnsErr) {
		return fmt.Errorf("%w: %v", ErrDNSError, err)
	}
	var unkAuth x509.UnknownAuthorityError
	var certInvalid x509.CertificateInvalidError
	var hostErr x509.HostnameError
	var recErr tls.RecordHeaderError
	if errors.As(err, &unkAuth) || errors.As(err, &certInvalid) || errors.As(err, &hostErr) || errors.As(err, &recErr) {
		return fmt.Errorf("%w: %v", ErrTLSError, err)
	}
	lower := strings.ToLower(err.Error())
	if strings.Contains(lower, "tls:") || strings.Contains(lower, "x509:") {
		return fmt.Errorf("%w: %v", ErrTLSError, err)
	}
	return err
}

// ClassifyHTTPResponse maps blocking or non-success HTTP responses to typed errors.
func ClassifyHTTPResponse(resp *http.Response, body []byte) error {
	if resp == nil {
		return nil
	}
	if isCloudflareBlockedResponse(resp, body) {
		return ErrCloudflareBlocked
	}
	if strings.Contains(string(body), "Verify your age") {
		return ErrAgeVerification
	}
	switch resp.StatusCode {
	case http.StatusUnauthorized:
		return fmt.Errorf("HTTP %d unauthorized: %w", resp.StatusCode, ErrHTTPUnauthorized)
	case http.StatusForbidden:
		return fmt.Errorf("HTTP 403 access denied (not enough information to classify the room as private): %w", ErrHTTPForbidden)
	case http.StatusNotFound:
		return ErrNotFound
	case http.StatusTooManyRequests:
		return fmt.Errorf("HTTP %d rate limited: %w", resp.StatusCode, ErrHTTPRateLimited)
	}
	if resp.StatusCode >= 500 && resp.StatusCode <= 599 {
		return fmt.Errorf("HTTP %d server error: %w", resp.StatusCode, ErrHTTPServerError)
	}
	if resp.StatusCode >= 400 {
		return fmt.Errorf("HTTP %d: %w", resp.StatusCode, ErrHTTPBadStatus)
	}
	return nil
}

// Get sends an HTTP GET request and returns the response as a string.
func (h *Req) Get(ctx context.Context, url string) (string, error) {
	resp, err := h.GetBytes(ctx, url)
	if err != nil {
		return "", fmt.Errorf("get bytes: %w", err)
	}
	return string(resp), nil
}

// GetBytes sends an HTTP GET request and returns the response as a byte slice.
func (h *Req) GetBytes(ctx context.Context, url string) ([]byte, error) {
	req, cancel, err := h.CreateRequest(ctx, url)
	if err != nil {
		return nil, fmt.Errorf("new request: %w", err)
	}
	defer cancel()

	resp, err := h.client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("client do: %w", ClassifyNetError(err))
	}
	defer resp.Body.Close()

	if h.config().Debug && resp.StatusCode >= 400 {
		fmt.Printf("[DEBUG] HTTP %d: %s\n", resp.StatusCode, req.URL)
	}

	if resp.StatusCode == http.StatusNotFound {
		return nil, ErrNotFound
	}

	b, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("read body: %w", ClassifyNetError(err))
	}

	if h.config().Debug && shouldDumpDebugResponse(resp, b) {
		dumpDebugResponse(req.URL.String(), resp, b)
	}

	if err := ClassifyHTTPResponse(resp, b); err != nil {
		return nil, err
	}

	return b, nil
}

// CreateRequest constructs an HTTP GET request with necessary headers.
func (h *Req) CreateRequest(ctx context.Context, url string) (*http.Request, context.CancelFunc, error) {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second) // timed out after 10 seconds

	req, err := http.NewRequestWithContext(ctx, "GET", url, nil)
	if err != nil {
		return nil, cancel, err
	}
	h.SetRequestHeaders(req)
	if h.config().Debug {
		dumpDebugRequest(req)
	}
	return req, cancel, nil
}

// DoRequest executes an already-constructed *http.Request and returns the
// response body as a string. This allows callers to set extra headers on the
// request before executing it (e.g. site-specific Referer or X-Requested-With).
func (h *Req) DoRequest(req *http.Request) (string, error) {
	if h.config().Debug {
		dumpDebugRequest(req)
	}

	resp, err := h.client.Do(req)
	if err != nil {
		return "", fmt.Errorf("client do: %w", ClassifyNetError(err))
	}
	defer resp.Body.Close()

	b, err := io.ReadAll(resp.Body)
	if err != nil {
		return "", fmt.Errorf("read body: %w", ClassifyNetError(err))
	}

	if h.config().Debug && shouldDumpDebugResponse(resp, b) {
		dumpDebugResponse(req.URL.String(), resp, b)
	}

	if err := ClassifyHTTPResponse(resp, b); err != nil {
		return "", err
	}

	return string(b), nil
}

// SetRequestHeaders applies necessary headers to the request with strict
// per-service isolation for cookies, User-Agent, and Referer/Origin.
func (h *Req) SetRequestHeaders(req *http.Request) {
	cfg := h.config()
	if h.stripchatMedia {
		applyStripchatMediaHeaders(req, h.referer, h.mediaOrigin, h.mediaUserAgent, cfg.EffectiveStripchatUserAgent())
		return
	}
	if h.isMedia {
		ref := h.referer
		if ref == "" {
			if h.service == "stripchat" {
				ref = cfg.EffectiveStripchatDomain()
			} else {
				ref = cfg.EffectiveChaturbateDomain()
			}
		}
		req.Header.Set("Referer", ref)
		origin := h.mediaOrigin
		if origin == "" {
			if u, err := url.Parse(ref); err == nil && u.Scheme != "" && u.Host != "" {
				origin = u.Scheme + "://" + u.Host
			} else {
				origin = strings.TrimRight(ref, "/")
			}
		}
		req.Header.Set("Origin", origin)
	} else {
		domain := cfg.EffectiveChaturbateDomain()
		if h.isStripchatTarget(req.URL) {
			domain = cfg.EffectiveStripchatDomain()
		}
		req.Header.Set("Accept", "*/*")
		req.Header.Set("Accept-Language", "en-US,en;q=0.9")
		req.Header.Set("Cache-Control", "no-cache")
		req.Header.Set("Pragma", "no-cache")
		req.Header.Set("Priority", "u=0")
		req.Header.Set("Sec-Fetch-Dest", "empty")
		req.Header.Set("Sec-Fetch-Mode", "cors")
		req.Header.Set("Sec-Fetch-Site", "same-origin")
		req.Header.Set("Referer", deriveBrowserReferer(req.URL, domain))

		// X-Requested-With helps bypass Cloudflare on chaturbate.com page fetches.
		// Do NOT send it to CDN media hosts (mmcdn.com / doppiocdn) as it may cause rejection.
		req.Header.Set("X-Requested-With", "XMLHttpRequest")
	}
	ua := h.mediaUserAgent
	if ua == "" {
		ua = h.resolveUserAgent(req.URL, cfg)
	}
	if ua != "" {
		req.Header.Set("User-Agent", ua)
	}
	if cookies := h.resolveCookies(req.URL, cfg); cookies != "" {
		if cookieHeader := NormalizeCookieString(cookies); cookieHeader != "" {
			req.Header.Set("Cookie", cookieHeader)
		}
	} else {
		req.Header.Del("Cookie")
	}
}

func applyStripchatMediaHeaders(req *http.Request, referer, origin, browserUA, fallbackUA string) {
	if !isAllowedStripchatMediaURL(req.URL) {
		req.Header.Del("Referer")
		req.Header.Del("Origin")
		req.Header.Del("User-Agent")
		return
	}
	req.Header.Set("Referer", referer)
	req.Header.Set("Origin", origin)
	ua := browserUA
	if ua == "" {
		ua = fallbackUA
	}
	if ua == "" {
		req.Header.Del("User-Agent")
	} else {
		req.Header.Set("User-Agent", ua)
	}
}

func (h *Req) isStripchatTarget(target *url.URL) bool {
	if h.service == "stripchat" {
		return true
	}
	if target != nil && hostMatchesDomain(strings.ToLower(target.Hostname()), configuredHost(h.config().EffectiveStripchatDomain()), "stripchat.com") {
		return true
	}
	if h.referer != "" {
		if u, err := url.Parse(h.referer); err == nil {
			if hostMatchesDomain(strings.ToLower(u.Hostname()), configuredHost(h.config().EffectiveStripchatDomain()), "stripchat.com") {
				return true
			}
		}
	}
	return false
}

func (h *Req) resolveUserAgent(target *url.URL, cfg *entity.Config) string {
	if h.isStripchatTarget(target) {
		return cfg.EffectiveStripchatUserAgent()
	}
	if target != nil && strings.Contains(strings.ToLower(target.Hostname()), "doppiocdn") {
		return cfg.EffectiveStripchatUserAgent()
	}
	return cfg.EffectiveChaturbateUserAgent()
}

func (h *Req) resolveCookies(target *url.URL, cfg *entity.Config) string {
	// Legacy cookie headers have no per-cookie Secure metadata, so never send
	// them over cleartext HTTP. Browser snapshots are HTTPS-only as well.
	if h.isMedia || target == nil || !strings.EqualFold(target.Scheme, "https") {
		return ""
	}
	host := strings.ToLower(target.Hostname())
	if host == "" {
		return ""
	}

	scHost := configuredHost(cfg.EffectiveStripchatDomain())
	cbHost := configuredHost(cfg.EffectiveChaturbateDomain())

	// Never send Chaturbate cookies to Stripchat or Stripchat cookies to Chaturbate.
	if hostMatchesDomain(host, scHost, "stripchat.com") {
		if h.service == "chaturbate" {
			return ""
		}
		return mergeCookieHeaders(cfg.EffectiveStripchatCookies(),
			browserSessionCookieHeader(target, cfg, "stripchat"))
	}
	if hostMatchesDomain(host, cbHost, "chaturbate.com") {
		if h.service == "stripchat" {
			return ""
		}
		return mergeCookieHeaders(cfg.EffectiveChaturbateCookies(),
			browserSessionCookieHeader(target, cfg, "chaturbate"))
	}
	// Never send session cookies to CDNs or unrelated third-party hosts.
	return ""
}

func mergeCookieHeaders(legacy, browser string) string {
	browserEntries := parseCookieEntries(browser)
	if len(browserEntries) == 0 {
		return serializeCookieEntries(parseCookieEntries(legacy))
	}

	// A cookie name is not a unique identity: RFC 6265 permits same-name
	// cookies at different paths. Preserve every scoped WebView pair and only
	// suppress legacy pairs with names supplied by the browser snapshot.
	browserNames := make(map[string]struct{}, len(browserEntries))
	for _, entry := range browserEntries {
		browserNames[entry.name] = struct{}{}
	}

	entries := make([]cookieEntry, 0, len(parseCookieEntries(legacy))+len(browserEntries))
	for _, entry := range parseCookieEntries(legacy) {
		if _, replaced := browserNames[entry.name]; !replaced {
			entries = append(entries, entry)
		}
	}
	entries = append(entries, browserEntries...)
	return serializeCookieEntries(entries)
}

// browserSessionCookieHeader applies only WebView snapshots whose source URL
// and cookie attributes are valid for this first-party target. It deliberately
// never considers CDN or unrelated hosts.
func browserSessionCookieHeader(target *url.URL, cfg *entity.Config, site string) string {
	if target == nil || cfg == nil || cfg.BrowserSessions == nil ||
		!strings.EqualFold(target.Scheme, "https") {
		return ""
	}
	root := "chaturbate.com"
	if site == "stripchat" {
		root = "stripchat.com"
	}
	jar, _ := cookiejar.New(nil)
	for i, snapshot := range cfg.BrowserSessions.Snapshot(site) {
		if i >= 128 || len(snapshot.SourceURL) > 2048 || len(snapshot.SetCookieInfo) > 4096 {
			break
		}
		source, err := url.Parse(strings.TrimSpace(snapshot.SourceURL))
		if err != nil || !strings.EqualFold(source.Scheme, "https") ||
			!hostMatchesDomain(strings.ToLower(source.Hostname()), root, root) {
			continue
		}
		raw := strings.TrimSpace(snapshot.SetCookieInfo)
		if hasCookieAttribute(raw, "partitioned") {
			continue
		}
		cookie, err := http.ParseSetCookie(raw)
		if err != nil || cookie == nil || cookie.Name == "" {
			continue
		}
		if cookie.Domain != "" &&
			!hostMatchesDomain(strings.ToLower(strings.TrimPrefix(cookie.Domain, ".")), root, root) {
			continue
		}
		jar.SetCookies(source, []*http.Cookie{cookie})
	}
	cookies := jar.Cookies(target)
	if len(cookies) == 0 {
		return ""
	}
	pairs := make([]string, 0, len(cookies))
	for _, cookie := range cookies {
		pairs = append(pairs, cookie.Name+"="+cookie.Value)
	}
	return strings.Join(pairs, "; ")
}

func hasCookieAttribute(raw, wanted string) bool {
	for _, part := range strings.Split(raw, ";")[1:] {
		if strings.EqualFold(strings.TrimSpace(strings.SplitN(part, "=", 2)[0]), wanted) {
			return true
		}
	}
	return false
}

func shouldSendConfiguredCookies(target *url.URL, cfg *entity.Config) bool {
	if target == nil {
		return false
	}
	host := strings.ToLower(target.Hostname())
	if host == "" {
		return false
	}
	cbHost := configuredCookieHost(cfg)
	scHost := ""
	if cfg != nil {
		scHost = configuredHost(cfg.EffectiveStripchatDomain())
	}
	return hostMatchesDomain(host, cbHost, "chaturbate.com") ||
		hostMatchesDomain(host, scHost, "stripchat.com")
}

func hostMatchesDomain(host, configured, fallback string) bool {
	if host == "" {
		return false
	}
	if configured != "" && (host == configured || strings.HasSuffix(host, "."+configured)) {
		return true
	}
	if fallback != "" && (host == fallback || strings.HasSuffix(host, "."+fallback)) {
		return true
	}
	return false
}

func configuredCookieHost(cfg *entity.Config) string {
	if cfg == nil {
		return ""
	}
	return configuredHost(cfg.Domain)
}

func configuredHost(domain string) string {
	domain = strings.TrimSpace(domain)
	if domain == "" {
		return ""
	}
	u, err := url.Parse(domain)
	if err != nil {
		return ""
	}
	return strings.ToLower(u.Hostname())
}

func DumpParseFailure(label, body string, config ...*entity.Config) {
	debug := false
	if len(config) > 0 && config[0] != nil {
		debug = config[0].Debug
	}
	if !debug {
		return
	}
	// Parse failures can contain authenticated account data, tokens, or other
	// session material. Diagnostics retain only the size, never response bytes.
	fmt.Printf("[DEBUG] %s parse failure (response body omitted; body_len=%d bytes)\n", label, len(body))
}

func NormalizeCookieString(cookieStr string) string {
	cookieStr = strings.TrimSpace(cookieStr)
	if cookieStr == "" {
		return ""
	}

	lines := strings.FieldsFunc(cookieStr, func(r rune) bool {
		return r == '\n' || r == '\r'
	})
	parts := make([]string, 0, len(lines))
	for i, line := range lines {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if i == 0 && strings.HasPrefix(strings.ToLower(line), "cookie:") {
			line = strings.TrimSpace(line[len("cookie:"):])
		}
		if line != "" {
			parts = append(parts, line)
		}
	}
	return strings.Join(parts, "; ")
}

func SanitizeCookieString(cookieStr string) string {
	return serializeCookieEntries(filterImportedCookieEntries(parseCookieEntries(cookieStr)))
}

type cookieEntry struct {
	name  string
	value string
}

func parseCookieEntries(cookieStr string) []cookieEntry {
	cookieStr = NormalizeCookieString(cookieStr)
	if cookieStr == "" {
		return nil
	}

	pairs := strings.Split(cookieStr, ";")
	entries := make([]cookieEntry, 0, len(pairs))
	for _, pair := range pairs {
		parts := strings.SplitN(strings.TrimSpace(pair), "=", 2)
		if len(parts) != 2 {
			continue
		}
		name := strings.TrimSpace(parts[0])
		value := strings.TrimSpace(parts[1])
		if name == "" {
			continue
		}
		entries = append(entries, cookieEntry{name: name, value: value})
	}
	return entries
}

func filterImportedCookieEntries(entries []cookieEntry) []cookieEntry {
	if len(entries) == 0 {
		return nil
	}

	filtered := make([]cookieEntry, 0, len(entries))
	for _, entry := range entries {
		if shouldIgnoreImportedCookie(entry.name) {
			continue
		}
		filtered = append(filtered, entry)
	}
	return filtered
}

func shouldIgnoreImportedCookie(name string) bool {
	name = strings.TrimSpace(strings.ToLower(name))
	return strings.HasPrefix(name, "tbu_")
}

func serializeCookieEntries(entries []cookieEntry) string {
	if len(entries) == 0 {
		return ""
	}

	parts := make([]string, 0, len(entries))
	for _, entry := range entries {
		parts = append(parts, fmt.Sprintf("%s=%s", entry.name, entry.value))
	}
	return strings.Join(parts, "; ")
}

// MergeCookieUpdate preserves the existing cookie jar when the user only pastes
// a replacement cf_clearance value from the browser. Any fuller cookie input
// replaces the stored cookie string as-is.
func MergeCookieUpdate(existing, incoming string) string {
	incoming = SanitizeCookieString(incoming)
	if incoming == "" {
		return ""
	}

	incomingEntries := parseCookieEntries(incoming)
	if len(incomingEntries) != 1 || incomingEntries[0].name != "cf_clearance" {
		return incoming
	}

	existingEntries := parseCookieEntries(SanitizeCookieString(existing))
	if len(existingEntries) == 0 {
		return incoming
	}

	updated := false
	for i := range existingEntries {
		if existingEntries[i].name == "cf_clearance" {
			existingEntries[i].value = incomingEntries[0].value
			updated = true
			break
		}
	}
	if !updated {
		existingEntries = append(existingEntries, incomingEntries[0])
	}

	return serializeCookieEntries(filterImportedCookieEntries(existingEntries))
}

// ExtractBrowserImport parses a browser-exported request blob, such as Firefox
// "Copy as cURL", and extracts the Cookie and User-Agent headers when present.
func ExtractBrowserImport(raw string) (cookieHeader, userAgent string) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "", ""
	}

	headerLines := extractHeaderLines(raw)
	for _, headerLine := range headerLines {
		name, value, ok := strings.Cut(headerLine, ":")
		if !ok {
			continue
		}

		switch strings.ToLower(strings.TrimSpace(name)) {
		case "cookie":
			cookieHeader = serializeCookieEntries(filterImportedCookieEntries(parseCookieEntries(value)))
		case "user-agent":
			userAgent = strings.TrimSpace(value)
		}
	}

	return cookieHeader, userAgent
}

func extractHeaderLines(raw string) []string {
	normalized := strings.ReplaceAll(raw, "\\\r\n", " ")
	normalized = strings.ReplaceAll(normalized, "\\n", " ")

	var headers []string
	segments := strings.Split(normalized, "-H ")
	if len(segments) > 1 {
		for _, segment := range segments[1:] {
			segment = strings.TrimSpace(segment)
			if segment == "" {
				continue
			}

			headerLine, ok := parseQuotedSegment(segment)
			if ok {
				headers = append(headers, headerLine)
			}
		}
		if len(headers) > 0 {
			return headers
		}
	}

	for _, line := range strings.FieldsFunc(raw, func(r rune) bool { return r == '\n' || r == '\r' }) {
		line = strings.TrimSpace(line)
		if strings.HasPrefix(strings.ToLower(line), "cookie:") || strings.HasPrefix(strings.ToLower(line), "user-agent:") {
			headers = append(headers, line)
		}
	}
	return headers
}

func parseQuotedSegment(segment string) (string, bool) {
	if segment == "" {
		return "", false
	}

	quote := segment[0]
	if quote != '\'' && quote != '"' {
		return "", false
	}

	end := strings.IndexByte(segment[1:], quote)
	if end < 0 {
		return "", false
	}

	return segment[1 : 1+end], true
}

func cookieDebugInfo(cookieStr string) []string {
	cookieStr = NormalizeCookieString(cookieStr)
	if cookieStr == "" {
		return nil
	}

	pairs := strings.Split(cookieStr, ";")
	info := make([]string, 0, len(pairs))
	for _, pair := range pairs {
		parts := strings.SplitN(strings.TrimSpace(pair), "=", 2)
		if len(parts) != 2 {
			continue
		}
		name := strings.TrimSpace(parts[0])
		value := strings.TrimSpace(parts[1])
		if name == "" {
			continue
		}
		info = append(info, fmt.Sprintf("%s(len=%d)", name, len(value)))
	}
	sort.Strings(info)
	return info
}

func shouldDumpDebugResponse(resp *http.Response, body []byte) bool {
	return resp.StatusCode >= 400 || looksLikeHTMLResponse(resp, body) || isCloudflareBlockPage(resp, body)
}

func looksLikeHTMLResponse(resp *http.Response, body []byte) bool {
	contentType := strings.ToLower(resp.Header.Get("Content-Type"))
	if strings.Contains(contentType, "text/html") {
		return true
	}

	bodyStart := strings.ToLower(strings.TrimSpace(string(body[:min(len(body), 512)])))
	return strings.HasPrefix(bodyStart, "<!doctype html") ||
		strings.HasPrefix(bodyStart, "<html") ||
		strings.Contains(bodyStart, "<head") ||
		strings.Contains(bodyStart, "<body")
}

func isCloudflareBlockPage(resp *http.Response, body []byte) bool {
	content := strings.ToLower(string(body))
	return strings.Contains(content, "<title>just a moment...</title>") ||
		strings.Contains(content, "cf-browser-verification") ||
		strings.Contains(content, "cf_chl_") ||
		strings.Contains(content, "challenge-platform") ||
		(strings.Contains(content, "cloudflare") && looksLikeHTMLResponse(resp, body))
}

func isCloudflareBlockedResponse(resp *http.Response, body []byte) bool {
	if resp == nil {
		return false
	}
	if isCloudflareBlockPage(resp, body) {
		return true
	}
	if resp.StatusCode == http.StatusTeapot {
		serverHeader := strings.ToLower(resp.Header.Get("Server"))
		if strings.Contains(serverHeader, "cloudflare") {
			return true
		}
		for _, cookie := range resp.Header.Values("Set-Cookie") {
			lower := strings.ToLower(cookie)
			if strings.Contains(lower, "__cf_bm=") || strings.Contains(lower, "_cfuvid=") {
				return true
			}
		}
	}
	return false
}

func dumpDebugResponse(url string, resp *http.Response, body []byte) {
	fmt.Printf("[DEBUG] HTTP response for %s (status %d)\n", sanitizeDebugURL(url), resp.StatusCode)
	tmpFile, err := os.CreateTemp("", "chaturbate-debug-response-*.http")
	if err != nil {
		fmt.Printf("[DEBUG]   Failed to create temp file: %v\n", err)
		return
	}
	defer tmpFile.Close()

	if _, err := fmt.Fprintf(tmpFile, "URL: %s\nStatus: %s\n", sanitizeDebugURL(url), resp.Status); err != nil {
		fmt.Printf("[DEBUG]   Failed to write temp file: %v\n", err)
		return
	}
	if err := redactDebugHeaders(resp.Header).Write(tmpFile); err != nil {
		fmt.Printf("[DEBUG]   Failed to write headers: %v\n", err)
		return
	}
	// Response bodies may contain account details or tokens. Keep diagnostic
	// metadata, but never persist authenticated HTML/JSON into a temp file.
	if _, err := fmt.Fprintf(tmpFile, "\nBody omitted (length=%d bytes; may contain session data).\n", len(body)); err != nil {
		fmt.Printf("[DEBUG]   Failed to write body metadata: %v\n", err)
		return
	}

	fmt.Printf("[DEBUG]   Full response written to: %s\n", tmpFile.Name())
}

func min(a, b int) int {
	if a < b {
		return a
	}
	return b
}

func deriveBrowserReferer(target *url.URL, domain string) string {
	base := strings.TrimRight(domain, "/")
	if base == "" {
		base = "https://chaturbate.com"
	}
	if target == nil {
		return base + "/"
	}

	trimmedPath := strings.Trim(target.Path, "/")
	parts := strings.Split(trimmedPath, "/")
	if len(parts) >= 3 && parts[0] == "api" {
		username := parts[2]
		if username != "" {
			return fmt.Sprintf("%s/%s/", base, username)
		}
	}

	return base + "/"
}

func dumpDebugRequest(req *http.Request) {
	fmt.Printf("[DEBUG] HTTP request %s %s\n", req.Method, sanitizeDebugURL(req.URL.String()))

	headerNames := make([]string, 0, len(req.Header))
	for name := range req.Header {
		headerNames = append(headerNames, name)
	}
	sort.Strings(headerNames)

	for _, name := range headerNames {
		if isSensitiveDebugHeader(name) {
			continue
		}
		fmt.Printf("[DEBUG]   %s: %s\n", name, strings.Join(req.Header.Values(name), ", "))
	}
	if req.Header.Get("Cookie") != "" {
		fmt.Println("[DEBUG]   Cookies: present (values redacted)")
	} else {
		fmt.Println("[DEBUG]   Cookies: none")
	}
}

// sanitizeDebugURL removes query parameters and userinfo from diagnostics;
// live-media URLs can carry pkeys, signatures, or short-lived authorization data.
// SanitizeDebugURL removes query parameters, fragments, and userinfo before a URL
// is included in platform-level diagnostics.
func SanitizeDebugURL(raw string) string {
	return sanitizeDebugURL(raw)
}

func sanitizeDebugURL(raw string) string {
	parsed, err := url.Parse(raw)
	if err != nil {
		return "<invalid-url>"
	}
	parsed.User = nil
	parsed.RawQuery = ""
	parsed.ForceQuery = false
	parsed.Fragment = ""
	return parsed.String()
}

func isSensitiveDebugHeader(name string) bool {
	switch strings.ToLower(name) {
	case "cookie", "set-cookie", "set-cookie2", "authorization", "proxy-authorization":
		return true
	default:
		return false
	}
}

func redactDebugHeaders(headers http.Header) http.Header {
	redacted := headers.Clone()
	for name := range redacted {
		if isSensitiveDebugHeader(name) {
			redacted.Del(name)
		}
	}
	return redacted
}
