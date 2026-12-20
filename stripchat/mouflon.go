package stripchat

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"fmt"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
)

const (
	defaultMouflonCacheLimit  = 64
	defaultMouflonPositiveTTL = 30 * time.Minute
	defaultMouflonNegativeTTL = 2 * time.Minute
	mouflonSHA256KeystreamLen = sha256.Size
	defaultStripchatFallbackUA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
)

func mouflonConfig(config []*entity.Config) *entity.Config {
	if len(config) > 0 && config[0] != nil {
		return config[0]
	}
	return &entity.Config{}
}

type mouflonCacheEntry struct {
	pkey          string
	verifiedPDKey string
	verifiedAt    time.Time
	verifiedMask  []byte
	maskPeriodic  bool
	maskLearnedAt time.Time
	rejectedKeys  map[string]time.Time
	lastUsed      time.Time
}

// MouflonCache holds concurrency-safe, bounded, TTL-expiring MOUFLON v2 key and
// derived keystream state isolated by stream/playlist/pkey scope.
type MouflonCache struct {
	mu          sync.RWMutex
	maxEntries  int
	positiveTTL time.Duration
	negativeTTL time.Duration
	now         func() time.Time

	entries map[string]*mouflonCacheEntry

	playerMediaPKey          string
	playerMediaPKeyAt        time.Time
	playerMediaPKeyFailedAt  time.Time
	playerCandidates         []string
	playerCandidatesAt       time.Time
	playerCandidatesFailedAt time.Time
}

// NewMouflonCache creates an isolated MOUFLON cache with bounded size and TTLs.
func NewMouflonCache(maxEntries int, positiveTTL, negativeTTL time.Duration) *MouflonCache {
	if maxEntries <= 0 {
		maxEntries = defaultMouflonCacheLimit
	}
	if positiveTTL <= 0 {
		positiveTTL = defaultMouflonPositiveTTL
	}
	if negativeTTL <= 0 {
		negativeTTL = defaultMouflonNegativeTTL
	}
	return &MouflonCache{
		maxEntries:  maxEntries,
		positiveTTL: positiveTTL,
		negativeTTL: negativeTTL,
		now:         time.Now,
		entries:     make(map[string]*mouflonCacheEntry),
	}
}

var defaultMouflonCache = NewMouflonCache(
	defaultMouflonCacheLimit,
	defaultMouflonPositiveTTL,
	defaultMouflonNegativeTTL,
)

func normalizeMouflonScope(scope, pkey string) string {
	scope = strings.TrimSpace(scope)
	if scope != "" {
		return scope
	}
	pkey = strings.TrimSpace(pkey)
	if pkey != "" {
		return "pkey:" + pkey
	}
	return "default"
}

// ScopeFromPlaylistURL builds a stable cache scope key isolated by CDN host and
// playlist path (excluding volatile query tokens like _HLS_msn).
func ScopeFromPlaylistURL(playlistURL, pkey string) string {
	u, err := url.Parse(strings.TrimSpace(playlistURL))
	if err == nil && u.Hostname() != "" {
		base := strings.ToLower(u.Hostname()) + u.Path
		if pkey != "" {
			return "pl:" + base + "|pkey:" + pkey
		}
		return "pl:" + base
	}
	return normalizeMouflonScope("", pkey)
}

func (c *MouflonCache) getOrCreateLocked(scope, pkey string, now time.Time) *mouflonCacheEntry {
	if existing, ok := c.entries[scope]; ok {
		existing.lastUsed = now
		if pkey != "" {
			existing.pkey = pkey
		}
		return existing
	}
	if len(c.entries) >= c.maxEntries {
		c.evictOldestLocked()
	}
	entry := &mouflonCacheEntry{
		pkey:         pkey,
		rejectedKeys: make(map[string]time.Time),
		lastUsed:     now,
	}
	c.entries[scope] = entry
	return entry
}

func (c *MouflonCache) evictOldestLocked() {
	var oldestKey string
	var oldestTime time.Time
	first := true
	for k, v := range c.entries {
		if first || v.lastUsed.Before(oldestTime) {
			oldestKey = k
			oldestTime = v.lastUsed
			first = false
		}
	}
	if oldestKey != "" {
		delete(c.entries, oldestKey)
	}
}

func (c *MouflonCache) isFresh(ts, now time.Time, ttl time.Duration) bool {
	return !ts.IsZero() && now.Sub(ts) < ttl
}

// ResolveMediaPKey returns the player-derived playlist pkey using TTL caching
// and short negative backoff so transient failures can recover automatically.
func (c *MouflonCache) ResolveMediaPKey(ctx context.Context, pkey string, cfg *entity.Config) string {
	if pkey == "" {
		return ""
	}
	if cfg == nil {
		cfg = &entity.Config{}
	}
	now := c.now()

	c.mu.RLock()
	if c.playerMediaPKey != "" && c.isFresh(c.playerMediaPKeyAt, now, c.positiveTTL) {
		key := c.playerMediaPKey
		c.mu.RUnlock()
		return key
	}
	if c.isFresh(c.playerMediaPKeyFailedAt, now, c.negativeTTL) {
		c.mu.RUnlock()
		return pkey
	}
	c.mu.RUnlock()

	key, err := fetchMediaPKeyFromPlayer(ctx, cfg)
	now = c.now()

	c.mu.Lock()
	defer c.mu.Unlock()
	if err != nil || key == "" {
		c.playerMediaPKeyFailedAt = now
		if err != nil {
			fmt.Printf("[stripchat] WARNING: auto-extract MOUFLON pkey failed: %v\n", err)
		}
		return pkey
	}
	c.playerMediaPKey = key
	c.playerMediaPKeyAt = now
	c.playerMediaPKeyFailedAt = time.Time{}
	if cfg.Debug {
		fmt.Printf("[DEBUG] mouflon: player pkey resolved (%d chars)\n", len(key))
	}
	return key
}

// ResolvePDKey returns a manual override, a fresh scoped verified key, "derived"
// if a fresh scoped mask exists, "pending" if player candidates are available,
// or "" when no key source is currently available.
func (c *MouflonCache) ResolvePDKey(ctx context.Context, scope, pkey string, cfg *entity.Config) string {
	if cfg == nil {
		cfg = &entity.Config{}
	}
	if cfg.StripchatPDKey != "" {
		return cfg.StripchatPDKey
	}

	scope = normalizeMouflonScope(scope, pkey)
	now := c.now()

	c.mu.Lock()
	if entry, ok := c.entries[scope]; ok {
		entry.lastUsed = now
		if entry.verifiedPDKey != "" && c.isFresh(entry.verifiedAt, now, c.positiveTTL) {
			key := entry.verifiedPDKey
			c.mu.Unlock()
			return key
		}
		if len(entry.verifiedMask) > 0 && c.isFresh(entry.maskLearnedAt, now, c.positiveTTL) {
			c.mu.Unlock()
			return "derived"
		}
	}

	needFetch := len(c.playerCandidates) == 0 || !c.isFresh(c.playerCandidatesAt, now, c.positiveTTL)
	inBackoff := c.isFresh(c.playerCandidatesFailedAt, now, c.negativeTTL)
	hasCandidates := len(c.playerCandidates) > 0 && c.isFresh(c.playerCandidatesAt, now, c.positiveTTL)
	c.mu.Unlock()

	if needFetch && !inBackoff {
		candidates, err := fetchCandidateKeysFromPlayer(ctx, cfg)
		now = c.now()
		c.mu.Lock()
		if err != nil || len(candidates) == 0 {
			c.playerCandidatesFailedAt = now
			if err != nil {
				fmt.Printf("[stripchat] WARNING: auto-extract MOUFLON keys failed: %v\n", err)
			}
		} else {
			c.playerCandidates = candidates
			c.playerCandidatesAt = now
			c.playerCandidatesFailedAt = time.Time{}
			hasCandidates = true
			if cfg.Debug {
				fmt.Printf("[DEBUG] mouflon: extracted %d candidate keys from player JS\n", len(candidates))
			}
		}
		c.mu.Unlock()
	}

	if hasCandidates {
		return "pending"
	}
	return ""
}

// TryFindWorkingKey validates candidate keys (or an existing scoped key/mask)
// against sampleURI and caches the verified result solely under scope.
func (c *MouflonCache) TryFindWorkingKey(scope, sampleURI string, cfg *entity.Config) string {
	if cfg == nil {
		cfg = &entity.Config{}
	}
	scope = normalizeMouflonScope(scope, "")
	now := c.now()

	c.mu.Lock()
	defer c.mu.Unlock()

	if cfg.StripchatPDKey != "" {
		return cfg.StripchatPDKey
	}

	entry := c.getOrCreateLocked(scope, "", now)
	if entry.verifiedPDKey != "" && c.isFresh(entry.verifiedAt, now, c.positiveTTL) {
		return entry.verifiedPDKey
	}
	if len(entry.verifiedMask) > 0 && c.isFresh(entry.maskLearnedAt, now, c.positiveTTL) {
		return "derived"
	}

	if cfg.Debug {
		fmt.Printf("[DEBUG] mouflon: testing %d candidate keys for scope %s\n", len(c.playerCandidates), safeScopeLabel(scope))
	}

	for _, key := range c.playerCandidates {
		if rejectedAt, bad := entry.rejectedKeys[key]; bad && c.isFresh(rejectedAt, now, c.negativeTTL) {
			continue
		}
		result, err := decryptTokenWithBytes(sampleURI, sha256KeyBytes(key), true)
		if err != nil {
			continue
		}
		if isValidMouflonToken(result) {
			entry.verifiedPDKey = key
			entry.verifiedAt = now
			delete(entry.rejectedKeys, key)
			fmt.Printf("[stripchat] MOUFLON: found working pdkey (%d chars) for scope %s\n", len(key), safeScopeLabel(scope))
			return key
		}
		entry.rejectedKeys[key] = now
	}

	if len(c.playerCandidates) > 0 {
		fmt.Printf("[stripchat] WARNING: none of %d candidate keys produced valid decryption for scope %s\n", len(c.playerCandidates), safeScopeLabel(scope))
	}
	return ""
}

// MarkKeyRejected invalidates a previously verified key for scope (e.g. on key
// rotation or segment 404/decryption failure) so a replacement can be resolved.
func (c *MouflonCache) MarkKeyRejected(scope, key string) {
	scope = normalizeMouflonScope(scope, "")
	now := c.now()
	c.mu.Lock()
	defer c.mu.Unlock()
	entry, ok := c.entries[scope]
	if !ok {
		return
	}
	if key == "derived" {
		entry.verifiedMask = nil
		entry.maskPeriodic = false
		entry.maskLearnedAt = time.Time{}
		return
	}
	if key != "" && entry.verifiedPDKey == key {
		entry.verifiedPDKey = ""
		entry.verifiedAt = time.Time{}
		entry.rejectedKeys[key] = now
	}
}

// InvalidateScope removes cached state for a single channel/playlist scope.
func (c *MouflonCache) InvalidateScope(scope string) {
	scope = normalizeMouflonScope(scope, "")
	c.mu.Lock()
	defer c.mu.Unlock()
	delete(c.entries, scope)
}

// LearnMaskFromPair performs known-plaintext XOR keystream recovery from an
// encrypted playlist URI and its browser-observed resolved segment URI.
// If the recovered keystream is longer than SHA-256 (32 bytes), periodicity is
// checked before marking the mask safe for cyclic reuse.
func (c *MouflonCache) LearnMaskFromPair(scope, encryptedURI, resolvedURI string, cfg *entity.Config) bool {
	if cfg == nil {
		cfg = &entity.Config{}
	}
	encryptedMatch := reToken.FindStringSubmatch(encryptedURI)
	resolvedMatch := reToken.FindStringSubmatch(resolvedURI)
	if encryptedMatch == nil || resolvedMatch == nil {
		return false
	}
	// Ensure both URIs refer to the exact same segment numeric coordinates.
	if encryptedMatch[1] != resolvedMatch[1] || encryptedMatch[3] != resolvedMatch[3] {
		return false
	}

	decoded, err := decodeEncryptedToken(encryptedMatch[2])
	if err != nil {
		return false
	}
	plain := []byte(resolvedMatch[2])
	if len(decoded) == 0 || len(decoded) != len(plain) || !isValidMouflonToken(plain) {
		return false
	}

	mask := make([]byte, len(decoded))
	nonZero := false
	for i := range decoded {
		mask[i] = decoded[i] ^ plain[i]
		if mask[i] != 0 {
			nonZero = true
		}
	}
	if !nonZero {
		return false
	}

	periodic := false
	if len(mask) > mouflonSHA256KeystreamLen {
		if isPeriodicMask(mask, mouflonSHA256KeystreamLen) {
			mask = append([]byte(nil), mask[:mouflonSHA256KeystreamLen]...)
			periodic = true
		}
	} else if len(mask) == mouflonSHA256KeystreamLen {
		periodic = true
	}

	scope = normalizeMouflonScope(scope, "")
	now := c.now()

	c.mu.Lock()
	entry := c.getOrCreateLocked(scope, "", now)
	entry.verifiedMask = mask
	entry.maskPeriodic = periodic
	entry.maskLearnedAt = now
	c.mu.Unlock()

	if cfg.Debug {
		fmt.Printf("[DEBUG] mouflon: derived mask stored for scope %s (%d bytes, periodic=%v)\n", safeScopeLabel(scope), len(mask), periodic)
	}
	return true
}

func isPeriodicMask(mask []byte, period int) bool {
	if period <= 0 || len(mask) <= period {
		return false
	}
	for i := period; i < len(mask); i++ {
		if mask[i] != mask[i%period] {
			return false
		}
	}
	return true
}

// DecryptURI decrypts a MOUFLON v2 URI token using either pdkey or a scoped
// derived mask. Errors wrap internal.ErrMouflonDecrypt for clean classification.
func (c *MouflonCache) DecryptURI(scope, uri, pdkey string, cfg *entity.Config) (string, error) {
	if cfg == nil {
		cfg = &entity.Config{}
	}
	m := reToken.FindStringSubmatch(uri)
	if m == nil {
		return uri, nil
	}
	encryptedPart := m[2]

	var (
		keyBytes []byte
		cyclic   = true
	)
	if pdkey == "derived" {
		scope = normalizeMouflonScope(scope, "")
		now := c.now()
		c.mu.RLock()
		entry := c.entries[scope]
		if entry != nil && len(entry.verifiedMask) > 0 && c.isFresh(entry.maskLearnedAt, now, c.positiveTTL) {
			keyBytes = append([]byte(nil), entry.verifiedMask...)
			cyclic = entry.maskPeriodic
		}
		c.mu.RUnlock()
		if len(keyBytes) == 0 {
			return "", fmt.Errorf("derived browser mask unavailable for scope %s: %w", safeScopeLabel(scope), internal.ErrMouflonDecrypt)
		}
	} else if pdkey == "" {
		return "", fmt.Errorf("empty MOUFLON pdkey: %w", internal.ErrMouflonDecrypt)
	} else {
		keyBytes = sha256KeyBytes(pdkey)
	}

	result, err := decryptTokenWithBytes(uri, keyBytes, cyclic)
	if err != nil {
		return "", fmt.Errorf("%w: %v", internal.ErrMouflonDecrypt, err)
	}
	if !isValidMouflonToken(result) {
		return "", fmt.Errorf("decryption produced invalid token bytes (len=%d): %w", len(result), internal.ErrMouflonDecrypt)
	}

	decryptedPart := string(result)
	if cfg.Debug {
		fmt.Printf("[DEBUG] mouflon decrypt succeeded for scope %s (token len=%d)\n", safeScopeLabel(scope), len(decryptedPart))
	}
	return strings.Replace(uri, encryptedPart, decryptedPart, 1), nil
}

// Reset clears all cached keys, masks, and player JS extraction timestamps.
func (c *MouflonCache) Reset() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.entries = make(map[string]*mouflonCacheEntry)
	c.playerMediaPKey = ""
	c.playerMediaPKeyAt = time.Time{}
	c.playerMediaPKeyFailedAt = time.Time{}
	c.playerCandidates = nil
	c.playerCandidatesAt = time.Time{}
	c.playerCandidatesFailedAt = time.Time{}
}

// EntryCount returns the number of currently tracked scopes.
func (c *MouflonCache) EntryCount() int {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return len(c.entries)
}

func safeScopeLabel(scope string) string {
	// Never emit raw pkey material in user-facing logs.
	if idx := strings.Index(scope, "|pkey:"); idx >= 0 {
		return scope[:idx]
	}
	if strings.HasPrefix(scope, "pkey:") {
		return "pkey(redacted)"
	}
	return scope
}

func sha256KeyBytes(pdkey string) []byte {
	hash := sha256.Sum256([]byte(pdkey))
	return hash[:]
}

// ResolveMediaPKey delegates to the default scoped cache.
func ResolveMediaPKey(ctx context.Context, pkey string, config ...*entity.Config) string {
	return defaultMouflonCache.ResolveMediaPKey(ctx, pkey, mouflonConfig(config))
}

// ResolvePDKey delegates to the default scoped cache using pkey as scope.
func ResolvePDKey(ctx context.Context, pkey string, config ...*entity.Config) string {
	return defaultMouflonCache.ResolvePDKey(ctx, normalizeMouflonScope("", pkey), pkey, mouflonConfig(config))
}

// ResolvePDKeyScoped resolves the MOUFLON key bound to a specific playlist scope.
func ResolvePDKeyScoped(ctx context.Context, scope, pkey string, config ...*entity.Config) string {
	return defaultMouflonCache.ResolvePDKey(ctx, scope, pkey, mouflonConfig(config))
}

// TryFindWorkingKey delegates to the default scoped cache.
func TryFindWorkingKey(sampleURI string, config ...*entity.Config) string {
	return defaultMouflonCache.TryFindWorkingKey("default", sampleURI, mouflonConfig(config))
}

// TryFindWorkingKeyScoped tests candidates and caches the working key under scope.
func TryFindWorkingKeyScoped(scope, sampleURI string, config ...*entity.Config) string {
	return defaultMouflonCache.TryFindWorkingKey(scope, sampleURI, mouflonConfig(config))
}

// MarkMouflonKeyRejected invalidates a key that stopped working for a scope.
func MarkMouflonKeyRejected(scope, key string) {
	defaultMouflonCache.MarkKeyRejected(scope, key)
}

// ResetPDKeyCache clears all cached keys and masks so extraction can re-run.
func ResetPDKeyCache() {
	defaultMouflonCache.Reset()
}

// ParsePKeyFromMaster extracts the pkey from a master playlist's
// #EXT-X-MOUFLON:PSCH:v2:{pkey} line. Returns empty string if not found.
func ParsePKeyFromMaster(masterBody string) string {
	for _, line := range strings.Split(masterBody, "\n") {
		line = strings.TrimRight(line, "\r\n ")
		if strings.HasPrefix(line, "#EXT-X-MOUFLON:PSCH:") {
			parts := strings.SplitN(line, ":", 4)
			if len(parts) == 4 {
				return parts[3]
			}
		}
	}
	return ""
}

// ParsePKeyFromURL extracts a pkey query parameter from a Stripchat playlist URL.
func ParsePKeyFromURL(rawURL string) string {
	u, err := url.Parse(rawURL)
	if err != nil {
		return ""
	}
	return u.Query().Get("pkey")
}

// reToken matches _NUMBER_TOKEN_NUMBER patterns in segment URIs.
var reToken = regexp.MustCompile(`_(\d+)_([^_]+)_(\d+)`)

// DecryptMouflonURI decrypts the token in a MOUFLON v2 segment URI using the default scope.
func DecryptMouflonURI(uri, pdkey string, config ...*entity.Config) (string, error) {
	return defaultMouflonCache.DecryptURI("default", uri, pdkey, mouflonConfig(config))
}

// DecryptMouflonURIScoped decrypts the token using a playlist/channel-scoped cache entry.
func DecryptMouflonURIScoped(scope, uri, pdkey string, config ...*entity.Config) (string, error) {
	return defaultMouflonCache.DecryptURI(scope, uri, pdkey, mouflonConfig(config))
}

// LearnDecryptMaskFromPair derives and stores a XOR mask under the default scope.
func LearnDecryptMaskFromPair(encryptedURI, resolvedURI string, config ...*entity.Config) bool {
	return defaultMouflonCache.LearnMaskFromPair("default", encryptedURI, resolvedURI, mouflonConfig(config))
}

// LearnDecryptMaskFromPairScoped derives and stores a XOR mask isolated to scope.
func LearnDecryptMaskFromPairScoped(scope, encryptedURI, resolvedURI string, config ...*entity.Config) bool {
	return defaultMouflonCache.LearnMaskFromPair(scope, encryptedURI, resolvedURI, mouflonConfig(config))
}

func decryptTokenWithBytes(uri string, keyBytes []byte, cyclic bool) ([]byte, error) {
	m := reToken.FindStringSubmatch(uri)
	if m == nil {
		return nil, fmt.Errorf("no encrypted token found in URI")
	}
	if len(keyBytes) == 0 {
		return nil, fmt.Errorf("empty decryption key material")
	}
	decoded, err := decodeEncryptedToken(m[2])
	if err != nil {
		return nil, err
	}
	if !cyclic && len(decoded) > len(keyBytes) {
		return nil, fmt.Errorf("non-periodic derived mask (%d bytes) shorter than token (%d bytes)", len(keyBytes), len(decoded))
	}

	result := make([]byte, len(decoded))
	for i, b := range decoded {
		result[i] = b ^ keyBytes[i%len(keyBytes)]
	}
	return result, nil
}

func decodeEncryptedToken(encryptedPart string) ([]byte, error) {
	runes := []rune(encryptedPart)
	for i, j := 0, len(runes)-1; i < j; i, j = i+1, j-1 {
		runes[i], runes[j] = runes[j], runes[i]
	}
	reversed := string(runes)

	decoded, err := base64.StdEncoding.DecodeString(padBase64(reversed))
	if err != nil {
		decoded, err = base64.URLEncoding.DecodeString(padBase64(reversed))
		if err != nil {
			return nil, fmt.Errorf("base64 decode failed: %w", err)
		}
	}
	return decoded, nil
}

// isPrintableASCII returns true if all bytes are printable ASCII (space through tilde).
func isPrintableASCII(b []byte) bool {
	if len(b) == 0 {
		return false
	}
	for _, c := range b {
		if c < 0x20 || c > 0x7E {
			return false
		}
	}
	return true
}

// isValidMouflonToken checks that decrypted segment token bytes contain only
// non-whitespace URL-safe filename ASCII characters to reject decoy keys.
func isValidMouflonToken(b []byte) bool {
	if len(b) == 0 {
		return false
	}
	for _, c := range b {
		if c <= 0x20 || c > 0x7E {
			return false
		}
		switch c {
		case '<', '>', '"', '\\', '`', '{', '}', '|', '^':
			return false
		}
	}
	return true
}

func padBase64(s string) string {
	switch len(s) % 4 {
	case 2:
		return s + "=="
	case 3:
		return s + "="
	default:
		return s
	}
}

func fetchCandidateKeysFromPlayer(ctx context.Context, config ...*entity.Config) ([]string, error) {
	cfg := mouflonConfig(config)
	mainJS, err := fetchMMPMainJS(ctx, cfg)
	if err != nil {
		return nil, err
	}
	candidates := extractCandidateStrings(mainJS)
	if len(candidates) > 0 {
		return candidates, nil
	}
	return nil, fmt.Errorf("no candidate keys extracted from player JS")
}

func fetchMediaPKeyFromPlayer(ctx context.Context, config ...*entity.Config) (string, error) {
	cfg := mouflonConfig(config)
	mainJS, err := fetchMMPMainJS(ctx, cfg)
	if err != nil {
		return "", err
	}
	if key, ok := extractMediaPKey(mainJS); ok {
		return key, nil
	}
	return "", fmt.Errorf("could not extract player pkey from mmp main.js")
}

func fetchMMPMainJS(ctx context.Context, config ...*entity.Config) (string, error) {
	cfg := mouflonConfig(config)
	baseDomain := cfg.EffectiveStripchatDomain()
	ctx2, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()

	pageBody, err := fetchStripchatPlayerPage(ctx2, baseDomain, cfg)
	if err != nil {
		return "", fmt.Errorf("fetch stripchat homepage: %w", err)
	}

	var baseURL string
	reBase := regexp.MustCompile(`https://mmp\.doppiocdn\.com/player/mmp/v[0-9.]+/`)
	if m := reBase.FindString(pageBody); m != "" {
		baseURL = m
	}
	reOrigin := regexp.MustCompile(`(?:mmp|doppio)PlayerExternalSourceOrigin['":\s]+"(https://[^"]+)"`)
	if m := reOrigin.FindStringSubmatch(pageBody); len(m) > 1 {
		baseURL = strings.TrimRight(m[1], "/") + "/"
	}
	if baseURL == "" {
		baseURL = mmpBaseURLFromConfig(pageBody)
	}
	if baseURL == "" {
		return "", fmt.Errorf("could not find mmp player base URL in Stripchat page")
	}

	if cfg.Debug {
		fmt.Printf("[DEBUG] mouflon: player base URL: %s\n", baseURL)
	}

	req := internal.NewMediaReqWithReferer(baseDomain, cfg)
	ctxMain, cancelMain := context.WithTimeout(ctx, 15*time.Second)
	mainJS, err := req.Get(ctxMain, baseURL+"main.js")
	cancelMain()
	if err == nil {
		if cfg.Debug {
			fmt.Printf("[DEBUG] mouflon: fetched main.js (%d bytes)\n", len(mainJS))
		}
		return mainJS, nil
	} else if cfg.Debug {
		fmt.Printf("[DEBUG] mouflon: fetch main.js failed: %v\n", err)
	}

	reChunk := regexp.MustCompile(`(?:chunk-)?[0-9a-f]{5,}\.[0-9a-f]{8,}\.js|chunk-[0-9a-f]{16,}\.js`)
	chunkNames := reChunk.FindAllString(pageBody, -1)
	seen := map[string]bool{}
	var uniqueChunks []string
	for _, c := range chunkNames {
		if !seen[c] {
			seen[c] = true
			uniqueChunks = append(uniqueChunks, c)
		}
	}

	for _, chunkName := range uniqueChunks {
		chunkURL := baseURL + chunkName
		ctx3, cancel2 := context.WithTimeout(ctx, 15*time.Second)
		jsBody, err := req.Get(ctx3, chunkURL)
		cancel2()
		if err != nil {
			continue
		}
		if strings.Contains(jsBody, "MOUFLON") {
			return jsBody, nil
		}
	}

	return "", fmt.Errorf("no MOUFLON chunk found")
}

func mmpBaseURLFromConfig(pageBody string) string {
	origin := firstConfigValue(pageBody, "MMPExternalUnitedSourceOrigin")
	if origin == "" {
		origin = firstConfigValue(pageBody, "MMPExternalSourceOrigin")
	}
	version := firstConfigValue(pageBody, "mmpVersion")
	if origin == "" || version == "" {
		return ""
	}
	return strings.TrimRight(unescapeConfigString(origin), "/") + "/" + strings.TrimLeft(unescapeConfigString(version), "/") + "/"
}

func firstConfigValue(body, key string) string {
	re := regexp.MustCompile(`"` + regexp.QuoteMeta(key) + `":"([^"]+)"`)
	if m := re.FindStringSubmatch(body); len(m) > 1 {
		return m[1]
	}
	return ""
}

func unescapeConfigString(s string) string {
	s = strings.ReplaceAll(s, `\u002F`, "/")
	s = strings.ReplaceAll(s, `\/`, "/")
	return s
}

func fetchStripchatPlayerPage(ctx context.Context, pageURL string, config ...*entity.Config) (string, error) {
	cfg := mouflonConfig(config)
	client := internal.NewServiceReq("stripchat", cfg)
	req, cancel, err := client.CreateRequest(ctx, pageURL)
	if err != nil {
		return "", err
	}
	defer cancel()
	setStripchatBrowserHeaders(req, cfg)
	return client.DoRequest(req)
}

func setStripchatBrowserHeaders(req *http.Request, cfg *entity.Config) {
	ua := cfg.EffectiveStripchatUserAgent()
	if ua == "" {
		ua = defaultStripchatFallbackUA
	}
	req.Header.Set("User-Agent", ua)
	req.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
	req.Header.Set("Accept-Language", "en-US,en;q=0.9")
	req.Header.Set("Referer", cfg.EffectiveStripchatDomain())
	req.Header.Set("Upgrade-Insecure-Requests", "1")
	req.Header.Set("Sec-Fetch-Dest", "document")
	req.Header.Set("Sec-Fetch-Mode", "navigate")
	req.Header.Set("Sec-Fetch-Site", "none")
	req.Header.Del("X-Requested-With")
}

var re16Alphanum = regexp.MustCompile(`"([a-zA-Z0-9]{16})"`)

func extractCandidateStrings(js string) []string {
	matches := re16Alphanum.FindAllStringSubmatch(js, -1)
	seen := map[string]bool{}
	var candidates []string
	for _, m := range matches {
		s := m[1]
		if seen[s] {
			continue
		}
		seen[s] = true
		if isHexOnly(s) {
			continue
		}
		candidates = append(candidates, s)
	}
	return candidates
}

func isHexOnly(s string) bool {
	for _, c := range s {
		if !((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) {
			return false
		}
	}
	return true
}

var (
	reNativePKeyStart = regexp.MustCompile(`a\.uwghn\(a\[n\(777\)\]\(a\[o\(322\)\]\((\d+)\[n\(t\)\]\(36\)`)
	reNativePKeyMid   = regexp.MustCompile(`(?s)\}\((\d+),(\d+)\),(\d+)\[s\(0,0,-309\)\]\(36\).*?\+(\d+)\.\.toString\(36\).*?,(\d+)\[s\(0,0,-309\)\]\(36\)`)
	reNativePKeyEnd   = regexp.MustCompile(`(?s)\}\((\d+),(\d+),(\d+),(\d+),(\d+),(\d+)\)\)\)`)
	rePlain16Alphanum = regexp.MustCompile(`^[a-zA-Z0-9]{16}$`)
)

func extractMediaPKey(js string) (string, bool) {
	start := reNativePKeyStart.FindStringSubmatchIndex(js)
	if len(start) == 0 {
		return "", false
	}
	body := js[start[0]:]

	startMatch := reNativePKeyStart.FindStringSubmatch(body)
	midMatch := reNativePKeyMid.FindStringSubmatch(body)
	endMatch := reNativePKeyEnd.FindStringSubmatch(body)
	if len(startMatch) != 2 || len(midMatch) != 6 || len(endMatch) != 7 {
		return "", false
	}

	rawNums := append([]string{}, startMatch[1])
	rawNums = append(rawNums, midMatch[1:]...)
	rawNums = append(rawNums, endMatch[1:]...)

	nums := make([]int64, 0, len(rawNums))
	for _, raw := range rawNums {
		n, err := strconv.ParseInt(raw, 10, 64)
		if err != nil {
			return "", false
		}
		nums = append(nums, n)
	}

	key := strings.ToLower(strconv.FormatInt(nums[0], 36)) +
		decodeSubtractTuple(nums[1:3], 25) +
		strings.ToLower(strconv.FormatInt(nums[3], 36)) +
		shiftBase36(nums[4], -13) +
		strings.ToLower(strconv.FormatInt(nums[5], 36)) +
		decodeSubtractTuple(nums[6:12], 58)

	if len(key) != 16 || !rePlain16Alphanum.MatchString(key) {
		return "", false
	}
	return key, true
}

func decodeSubtractTuple(nums []int64, extra int64) string {
	if len(nums) < 2 {
		return ""
	}
	seed := nums[0]
	var b strings.Builder
	for i := len(nums) - 1; i >= 1; i-- {
		idx := int64(len(nums) - 1 - i)
		b.WriteByte(byte(nums[i] - seed - extra - idx))
	}
	return b.String()
}

func shiftBase36(n, delta int64) string {
	s := strings.ToLower(strconv.FormatInt(n, 36))
	var b strings.Builder
	for _, c := range s {
		b.WriteRune(c + rune(delta))
	}
	return b.String()
}
