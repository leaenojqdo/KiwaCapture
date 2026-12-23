package entity

import "sync"

// BrowserCookieSnapshot is transient WebView cookie metadata. SetCookieInfo is
// intentionally kept in memory only and is never included in channel snapshots.
type BrowserCookieSnapshot struct {
	SourceURL     string `json:"source_url"`
	SetCookieInfo string `json:"set_cookie_info"`
}

// BrowserSessionCookies safely publishes a replaceable snapshot for each site.
type BrowserSessionCookies struct {
	mu        sync.RWMutex
	snapshots map[string][]BrowserCookieSnapshot
}

func NewBrowserSessionCookies() *BrowserSessionCookies {
	return &BrowserSessionCookies{snapshots: make(map[string][]BrowserCookieSnapshot)}
}

func (s *BrowserSessionCookies) Replace(site string, snapshots []BrowserCookieSnapshot) {
	if s == nil {
		return
	}
	site = NormalizeSite(site)
	copied := append([]BrowserCookieSnapshot(nil), snapshots...)
	s.mu.Lock()
	s.snapshots[site] = copied
	s.mu.Unlock()
}

func (s *BrowserSessionCookies) Snapshot(site string) []BrowserCookieSnapshot {
	if s == nil {
		return nil
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	return append([]BrowserCookieSnapshot(nil), s.snapshots[NormalizeSite(site)]...)
}
