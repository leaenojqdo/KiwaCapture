package internal

import (
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"strings"
)

// StripchatMediaCookieSnapshot is one CookieManagerCompat result tied to the
// HTTPS URL for which Android reported it. SetCookieInfo contains attributes,
// not a request Cookie header.
type StripchatMediaCookieSnapshot struct {
	SourceURL     string `json:"source_url"`
	SetCookieInfo string `json:"set_cookie_info"`
}

// StripchatMediaRequestContext is transient state from one Stripchat WebView
// recovery. Its cookie data is never written to Config or persisted to disk.
type StripchatMediaRequestContext struct {
	TopLevelURL            string                         `json:"top_level_url,omitempty"`
	Referer                string                         `json:"referer,omitempty"`
	Origin                 string                         `json:"origin,omitempty"`
	UserAgent              string                         `json:"user_agent,omitempty"`
	AllowThirdPartyCookies bool                           `json:"allow_third_party_cookies,omitempty"`
	CookieInfoSupported    bool                           `json:"cookie_info_supported,omitempty"`
	Cookies                []StripchatMediaCookieSnapshot `json:"cookies,omitempty"`
}

type stripchatCookieJar struct {
	jar                    *cookiejar.Jar
	topLevelURL            *url.URL
	allowThirdPartyCookies bool
}

func newStripchatCookieJar(topLevel string, allowThirdPartyCookies bool) *stripchatCookieJar {
	jar, _ := cookiejar.New(nil)
	parsedTopLevel, _ := url.Parse(topLevel)
	return &stripchatCookieJar{
		jar:                    jar,
		topLevelURL:            parsedTopLevel,
		allowThirdPartyCookies: allowThirdPartyCookies,
	}
}

// SetCookies intentionally ignores response cookies. Only cookie attributes
// explicitly supplied by the WebView can seed this recovery's jar.
func (j *stripchatCookieJar) SetCookies(_ *url.URL, _ []*http.Cookie) {}

func (j *stripchatCookieJar) Cookies(u *url.URL) []*http.Cookie {
	if !isAllowedStripchatMediaURL(u) {
		return nil
	}
	if j.topLevelURL != nil && !sameStripchatSite(j.topLevelURL.Hostname(), u.Hostname()) && !j.allowThirdPartyCookies {
		return nil
	}
	return j.jar.Cookies(u)
}

func (j *stripchatCookieJar) seedSnapshots(snapshots []StripchatMediaCookieSnapshot) {
	for i, snapshot := range snapshots {
		if i >= 128 || len(snapshot.SourceURL) > 2048 || len(snapshot.SetCookieInfo) > 4096 {
			break
		}
		source, err := url.Parse(strings.TrimSpace(snapshot.SourceURL))
		if err != nil || !isAllowedStripchatMediaURL(source) {
			continue
		}
		cookie, err := http.ParseSetCookie(strings.TrimSpace(snapshot.SetCookieInfo))
		if err != nil || cookie == nil || cookie.Name == "" || isPartitionedCookie(snapshot.SetCookieInfo) {
			continue
		}
		if cookie.Domain != "" {
			domain := strings.TrimPrefix(strings.ToLower(cookie.Domain), ".")
			if !isAllowedStripchatMediaHost(domain) || !hostMatchesDomain(strings.ToLower(source.Hostname()), domain, "") {
				continue
			}
		}
		if j.topLevelURL != nil && !sameStripchatSite(j.topLevelURL.Hostname(), source.Hostname()) {
			// Cross-site cookies are accepted only when Android says third-party
			// cookies are enabled and the cookie explicitly opts into SameSite=None.
			if !j.allowThirdPartyCookies || cookie.SameSite != http.SameSiteNoneMode || !cookie.Secure {
				continue
			}
		}
		j.jar.SetCookies(source, []*http.Cookie{cookie})
	}
}

func isPartitionedCookie(raw string) bool {
	for _, attr := range strings.Split(raw, ";") {
		if strings.EqualFold(strings.TrimSpace(attr), "partitioned") {
			return true
		}
	}
	return false
}

func sameStripchatSite(a, b string) bool {
	return mediaSiteRoot(a) != "" && mediaSiteRoot(a) == mediaSiteRoot(b)
}

func mediaSiteRoot(host string) string {
	host = strings.ToLower(strings.TrimSuffix(host, "."))
	for _, root := range []string{"stripchat.com", "doppiocdn.com", "doppiocdn.net", "doppiocdn.media", "strpst.com"} {
		if host == root || strings.HasSuffix(host, "."+root) {
			return root
		}
	}
	return ""
}

func isAllowedStripchatMediaHost(host string) bool {
	return mediaSiteRoot(host) != ""
}

func isAllowedStripchatMediaURL(u *url.URL) bool {
	return u != nil && strings.EqualFold(u.Scheme, "https") && u.User == nil &&
		(u.Port() == "" || u.Port() == "443") && isAllowedStripchatMediaHost(u.Hostname())
}

func isAllowedStripchatPageURL(raw string) bool {
	u, err := url.Parse(strings.TrimSpace(raw))
	return err == nil && strings.EqualFold(u.Scheme, "https") && u.User == nil &&
		(u.Port() == "" || u.Port() == "443") && isAllowedStripchatPageHost(u.Hostname())
}

func isAllowedStripchatOrigin(raw string) bool {
	u, err := url.Parse(strings.TrimSpace(raw))
	return err == nil && strings.EqualFold(u.Scheme, "https") && u.User == nil &&
		(u.Port() == "" || u.Port() == "443") && isAllowedStripchatPageHost(u.Hostname()) &&
		(u.Path == "" || u.Path == "/") && u.RawQuery == "" && u.Fragment == ""
}

func isAllowedStripchatPageHost(host string) bool {
	host = strings.ToLower(strings.TrimSuffix(host, "."))
	return host == "stripchat.com" || strings.HasSuffix(host, ".stripchat.com")
}
