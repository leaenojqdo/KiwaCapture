package internal

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(req *http.Request) (*http.Response, error) { return f(req) }

func TestCreateTransportDoesNotDisableTLSVerification(t *testing.T) {
	transport := CreateTransport()
	defer transport.CloseIdleConnections()

	if transport.TLSClientConfig != nil && transport.TLSClientConfig.InsecureSkipVerify {
		t.Fatal("CreateTransport must not disable TLS certificate verification")
	}
}

func TestHTTP403IsNotClassifiedAsPrivateStream(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusForbidden)
		_, _ = w.Write([]byte("ordinary access denied"))
	}))
	defer srv.Close()

	req := &Req{client: srv.Client()}
	if _, err := req.GetBytes(context.Background(), srv.URL); !errors.Is(err, ErrHTTPForbidden) || errors.Is(err, ErrPrivateStream) {
		t.Fatalf("GetBytes HTTP 403 classification = %v", err)
	}

	httpReq, cancel, err := req.CreateRequest(context.Background(), srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	defer cancel()
	if _, err := req.DoRequest(httpReq); !errors.Is(err, ErrHTTPForbidden) || errors.Is(err, ErrPrivateStream) {
		t.Fatalf("DoRequest HTTP 403 classification = %v", err)
	}
}

func TestReqUsesInjectedConfigWithoutGlobalConfig(t *testing.T) {
	cfg := &entity.Config{
		Domain:    "https://example.test/",
		Cookies:   "session=secret-value",
		UserAgent: "KiwaCapture-Test",
	}
	req := NewReq(cfg)
	httpReq, cancel, err := req.CreateRequest(context.Background(), "https://example.test/api/chatvideocontext/sample/")
	if err != nil {
		t.Fatal(err)
	}
	defer cancel()

	if got := httpReq.Header.Get("User-Agent"); got != cfg.UserAgent {
		t.Fatalf("User-Agent = %q, want %q", got, cfg.UserAgent)
	}
	if got := httpReq.Header.Get("Cookie"); got != cfg.Cookies {
		t.Fatalf("Cookie = %q, want configured cookie", got)
	}
	if got := httpReq.Header.Get("Referer"); got != "https://example.test/sample/" {
		t.Fatalf("Referer = %q, want derived channel referer", got)
	}
}

func TestPerServiceCookieAndUserAgentIsolation(t *testing.T) {
	cfg := &entity.Config{
		Domain:              "https://chaturbate.com/",
		Cookies:             "cb_legacy=legacy-secret",
		UserAgent:           "CB-Legacy-UA",
		ChaturbateCookies:   "cb_session=cb-secret",
		ChaturbateUserAgent: "CB-UA",
		StripchatCookies:    "sc_session=sc-secret",
		StripchatUserAgent:  "SC-UA",
		StripchatDomain:     "https://stripchat.com/",
	}

	// Chaturbate request gets only Chaturbate cookie and UA.
	cbReq := NewServiceReq("chaturbate", cfg)
	r1, c1, err := cbReq.CreateRequest(context.Background(), "https://chaturbate.com/api/chatvideocontext/demo/")
	if err != nil {
		t.Fatal(err)
	}
	defer c1()
	if got := r1.Header.Get("Cookie"); got != "cb_session=cb-secret" {
		t.Fatalf("CB Cookie = %q, want cb_session=cb-secret", got)
	}
	if got := r1.Header.Get("User-Agent"); got != "CB-UA" {
		t.Fatalf("CB UA = %q, want CB-UA", got)
	}

	// Stripchat request gets only Stripchat cookie and UA (never Chaturbate cookies).
	scReq := NewServiceReq("stripchat", cfg)
	r2, c2, err := scReq.CreateRequest(context.Background(), "https://stripchat.com/api/front/v2/models/username/demo/cam")
	if err != nil {
		t.Fatal(err)
	}
	defer c2()
	if got := r2.Header.Get("Cookie"); got != "sc_session=sc-secret" {
		t.Fatalf("SC Cookie = %q, want sc_session=sc-secret", got)
	}
	if got := r2.Header.Get("User-Agent"); got != "SC-UA" {
		t.Fatalf("SC UA = %q, want SC-UA", got)
	}

	// Chaturbate client must NOT send Chaturbate cookies to Stripchat even if URL targets stripchat.com.
	r3, c3, err := cbReq.CreateRequest(context.Background(), "https://stripchat.com/api/front/v2/models/username/demo/cam")
	if err != nil {
		t.Fatal(err)
	}
	defer c3()
	if got := r3.Header.Get("Cookie"); got != "" {
		t.Fatalf("cross-site Cookie leak to stripchat.com: %q", got)
	}

	// Stripchat client must NOT send Stripchat cookies to Chaturbate.
	r4, c4, err := scReq.CreateRequest(context.Background(), "https://chaturbate.com/api/chatvideocontext/demo/")
	if err != nil {
		t.Fatal(err)
	}
	defer c4()
	if got := r4.Header.Get("Cookie"); got != "" {
		t.Fatalf("cross-site Cookie leak to chaturbate.com: %q", got)
	}

	// Media CDN requests must NEVER carry session cookies.
	mediaReq := NewMediaReqWithReferer("https://stripchat.com/", cfg)
	r5, c5, err := mediaReq.CreateRequest(context.Background(), "https://edge-hls.doppiocdn.net/hls/123/master.m3u8")
	if err != nil {
		t.Fatal(err)
	}
	defer c5()
	if got := r5.Header.Get("Cookie"); got != "" {
		t.Fatalf("CDN request leaked Cookie: %q", got)
	}
	if got := r5.Header.Get("User-Agent"); got != "SC-UA" {
		t.Fatalf("SC media UA = %q, want SC-UA", got)
	}
}

func TestStripchatDoesNotInheritLegacyChaturbateCookies(t *testing.T) {
	cfg := &entity.Config{
		Domain:  "https://chaturbate.com/",
		Cookies: "cb_legacy=only-for-cb",
	}
	scReq := NewServiceReq("stripchat", cfg)
	r, c, err := scReq.CreateRequest(context.Background(), "https://stripchat.com/api/front/v2/models/username/demo/cam")
	if err != nil {
		t.Fatal(err)
	}
	defer c()
	if got := r.Header.Get("Cookie"); got != "" {
		t.Fatalf("Stripchat inherited legacy Chaturbate cookie: %q", got)
	}
}

func TestStripchatMediaCookieScopeAppliesToFutureMatchingPathsOnly(t *testing.T) {
	requestContext := StripchatMediaRequestContext{
		TopLevelURL:            "https://stripchat.com/demo",
		Referer:                "https://stripchat.com/demo",
		AllowThirdPartyCookies: true,
		Cookies: []StripchatMediaCookieSnapshot{{
			SourceURL:     "https://media-hls.doppiocdn.net/hls/demo/master.m3u8",
			SetCookieInfo: "media_session=test-value; Domain=.doppiocdn.net; Path=/hls/demo; Secure; SameSite=None",
		}},
	}
	req := NewStripchatMediaReq(requestContext)
	gotCookies := map[string]string{}
	req.client.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		gotCookies[r.URL.Host+r.URL.Path] = r.Header.Get("Cookie")
		return &http.Response{
			StatusCode: http.StatusOK,
			Header:     make(http.Header),
			Body:       http.NoBody,
			Request:    r,
		}, nil
	})

	for _, target := range []string{
		"https://media-hls.doppiocdn.net/hls/demo/master.m3u8",
		"https://edge-hls.doppiocdn.net/hls/demo/segment-900.ts",
		"https://media-hls.doppiocdn.net/private/segment.ts",
		"https://attacker.example/hls/demo/segment.ts",
	} {
		if _, err := req.GetBytes(context.Background(), target); err != nil {
			t.Fatalf("GET %s: %v", target, err)
		}
	}
	if got := gotCookies["media-hls.doppiocdn.net/hls/demo/master.m3u8"]; got != "media_session=test-value" {
		t.Fatalf("playlist cookie = %q", got)
	}
	if got := gotCookies["edge-hls.doppiocdn.net/hls/demo/segment-900.ts"]; got != "media_session=test-value" {
		t.Fatalf("future matching segment cookie = %q", got)
	}
	if got := gotCookies["media-hls.doppiocdn.net/private/segment.ts"]; got != "" {
		t.Fatalf("cookie escaped Path scope: %q", got)
	}
	if got := gotCookies["attacker.example/hls/demo/segment.ts"]; got != "" {
		t.Fatalf("cookie reached unauthorized host: %q", got)
	}
}

func TestStripchatMediaAllowsHARObservedDoppiocdnMediaHost(t *testing.T) {
	media := NewStripchatMediaReq(StripchatMediaRequestContext{
		TopLevelURL:            "https://stripchat.com/demo",
		Referer:                "https://stripchat.com/demo",
		Origin:                 "https://stripchat.com",
		UserAgent:              "Observed-WebView-UA",
		AllowThirdPartyCookies: true,
		Cookies: []StripchatMediaCookieSnapshot{{
			SourceURL:     "https://media-hls.doppiocdn.media/hls/demo/master.m3u8",
			SetCookieInfo: "media_session=test-value; Domain=.doppiocdn.media; Path=/hls/demo; Secure; SameSite=None",
		}},
	})
	seen := map[string]http.Header{}
	media.client.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		seen[r.URL.Host+r.URL.Path] = r.Header.Clone()
		return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: http.NoBody, Request: r}, nil
	})
	for _, target := range []string{
		"https://media-hls.doppiocdn.media/hls/demo/master.m3u8",
		"https://media-hls.doppiocdn.media/hls/demo/segment.mp4",
		"https://doppiocdn.media.attacker.example/hls/demo/segment.mp4",
	} {
		if _, err := media.GetBytes(context.Background(), target); err != nil {
			t.Fatalf("GET %s: %v", target, err)
		}
	}
	for _, key := range []string{
		"media-hls.doppiocdn.media/hls/demo/master.m3u8",
		"media-hls.doppiocdn.media/hls/demo/segment.mp4",
	} {
		h := seen[key]
		if h.Get("Origin") != "https://stripchat.com" || h.Get("Referer") != "https://stripchat.com/demo" || h.Get("User-Agent") != "Observed-WebView-UA" || h.Get("Cookie") != "media_session=test-value" {
			t.Fatalf("observed .media CDN request missing scoped context: origin=%q referer=%q ua=%q cookie=%q", h.Get("Origin"), h.Get("Referer"), h.Get("User-Agent"), h.Get("Cookie"))
		}
	}
	for _, name := range []string{"Origin", "Referer", "User-Agent", "Cookie"} {
		if got := seen["doppiocdn.media.attacker.example/hls/demo/segment.mp4"].Get(name); got != "" {
			t.Fatalf("spoofed .media host received %s: %q", name, got)
		}
	}
}

func TestStripchatMediaRedirectDoesNotLeakCookieAcrossDomains(t *testing.T) {
	requestContext := StripchatMediaRequestContext{
		TopLevelURL:            "https://stripchat.com/demo",
		Referer:                "https://stripchat.com/demo",
		AllowThirdPartyCookies: true,
		Cookies: []StripchatMediaCookieSnapshot{{
			SourceURL:     "https://media-hls.doppiocdn.net/hls/demo/master.m3u8",
			SetCookieInfo: "media_session=test-value; Domain=.doppiocdn.net; Path=/hls/demo; Secure; SameSite=None",
		}},
	}
	req := NewStripchatMediaReq(requestContext)
	var initialCookie, redirectedCookie string
	req.client.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		if r.URL.Host == "media-hls.doppiocdn.net" {
			initialCookie = r.Header.Get("Cookie")
			return &http.Response{
				StatusCode: http.StatusFound,
				Header:     http.Header{"Location": []string{"https://attacker.example/next"}},
				Body:       http.NoBody,
				Request:    r,
			}, nil
		}
		redirectedCookie = r.Header.Get("Cookie")
		return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: http.NoBody, Request: r}, nil
	})
	if _, err := req.GetBytes(context.Background(), "https://media-hls.doppiocdn.net/hls/demo/master.m3u8"); err != nil {
		t.Fatal(err)
	}
	if initialCookie != "media_session=test-value" {
		t.Fatalf("initial request cookie = %q", initialCookie)
	}
	if redirectedCookie != "" {
		t.Fatalf("redirected request leaked cookie: %q", redirectedCookie)
	}
}

func TestStripchatMediaHeadersAndCookiesStayWithinAuthorizedHosts(t *testing.T) {
	requestContext := StripchatMediaRequestContext{
		TopLevelURL:            "https://stripchat.com/demo",
		Referer:                "https://stripchat.com/demo",
		Origin:                 "https://stripchat.com",
		UserAgent:              "WebView-Stripchat-Test-UA",
		AllowThirdPartyCookies: true,
		Cookies: []StripchatMediaCookieSnapshot{{
			SourceURL:     "https://media-hls.doppiocdn.net/hls/demo/master.m3u8",
			SetCookieInfo: "media_session=test-value; Domain=.doppiocdn.net; Path=/hls/demo; Secure; SameSite=None",
		}},
	}
	req := NewStripchatMediaReq(requestContext)
	seen := map[string]http.Header{}
	req.client.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		seen[r.URL.Host+r.URL.Path] = r.Header.Clone()
		return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: http.NoBody, Request: r}, nil
	})
	for _, target := range []string{
		"https://media-hls.doppiocdn.net/hls/demo/master.m3u8",
		"https://attacker.example/hls/demo/segment.ts",
	} {
		if _, err := req.GetBytes(context.Background(), target); err != nil {
			t.Fatalf("GET %s: %v", target, err)
		}
	}
	authorized := seen["media-hls.doppiocdn.net/hls/demo/master.m3u8"]
	if authorized.Get("Referer") != "https://stripchat.com/demo" || authorized.Get("Origin") != "https://stripchat.com" || authorized.Get("User-Agent") != "WebView-Stripchat-Test-UA" || authorized.Get("Cookie") != "media_session=test-value" {
		t.Fatalf("authorized CDN headers/cookie missing or changed: referer=%q origin=%q ua=%q cookie=%q", authorized.Get("Referer"), authorized.Get("Origin"), authorized.Get("User-Agent"), authorized.Get("Cookie"))
	}
	for _, name := range []string{"Referer", "Origin", "User-Agent", "Cookie"} {
		if got := seen["attacker.example/hls/demo/segment.ts"].Get(name); got != "" {
			t.Fatalf("external destination received %s: %q", name, got)
		}
	}
}

func TestStripchatMediaRedirectReappliesHeadersOnlyForAuthorizedCDN(t *testing.T) {
	requestContext := StripchatMediaRequestContext{
		TopLevelURL:            "https://stripchat.com/demo",
		Referer:                "https://stripchat.com/demo",
		Origin:                 "https://stripchat.com",
		UserAgent:              "WebView-Stripchat-Test-UA",
		AllowThirdPartyCookies: true,
		Cookies: []StripchatMediaCookieSnapshot{{
			SourceURL:     "https://media-hls.doppiocdn.net/hls/demo/master.m3u8",
			SetCookieInfo: "media_session=test-value; Domain=.doppiocdn.net; Path=/hls/demo; Secure; SameSite=None",
		}},
	}
	for _, target := range []string{
		"https://edge-hls.doppiocdn.net/hls/demo/segment.ts",
		"https://attacker.example/hls/demo/segment.ts",
	} {
		t.Run(target, func(t *testing.T) {
			req := NewStripchatMediaReq(requestContext)
			var seen []http.Header
			req.client.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
				seen = append(seen, r.Header.Clone())
				if len(seen) == 1 {
					return &http.Response{StatusCode: http.StatusFound, Header: http.Header{"Location": []string{target}}, Body: http.NoBody, Request: r}, nil
				}
				return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: http.NoBody, Request: r}, nil
			})
			if _, err := req.GetBytes(context.Background(), "https://media-hls.doppiocdn.net/hls/demo/master.m3u8"); err != nil {
				t.Fatal(err)
			}
			if len(seen) != 2 {
				t.Fatalf("redirect request count = %d, want 2", len(seen))
			}
			destination := seen[1]
			if strings.Contains(target, ".doppiocdn.net/") {
				if destination.Get("Referer") != requestContext.Referer || destination.Get("Origin") != requestContext.Origin || destination.Get("User-Agent") != requestContext.UserAgent || destination.Get("Cookie") != "media_session=test-value" {
					t.Fatalf("authorized CDN redirect lost scoped headers/cookie: referer=%q origin=%q ua=%q cookie=%q", destination.Get("Referer"), destination.Get("Origin"), destination.Get("User-Agent"), destination.Get("Cookie"))
				}
				return
			}
			for _, name := range []string{"Referer", "Origin", "User-Agent", "Cookie"} {
				if got := destination.Get(name); got != "" {
					t.Fatalf("external redirect received %s: %q", name, got)
				}
			}
		})
	}
}

func TestStripchatMediaUsesOnlyMatchingAuthorizedOrigin(t *testing.T) {
	for _, tc := range []struct {
		name   string
		origin string
		want   string
	}{
		{name: "matching origin", origin: "https://www.stripchat.com", want: "https://www.stripchat.com"},
		{name: "external origin", origin: "https://attacker.example", want: "https://www.stripchat.com"},
		{name: "mismatched authorized origin", origin: "https://stripchat.com", want: "https://www.stripchat.com"},
		{name: "origin with path", origin: "https://www.stripchat.com/other", want: "https://www.stripchat.com"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			req := NewStripchatMediaReq(StripchatMediaRequestContext{
				TopLevelURL: "https://www.stripchat.com/demo",
				Referer:     "https://www.stripchat.com/demo",
				Origin:      tc.origin,
			})
			httpReq, cancel, err := req.CreateRequest(context.Background(), "https://media-hls.doppiocdn.net/hls/demo/master.m3u8")
			if err != nil {
				t.Fatal(err)
			}
			defer cancel()
			if got := httpReq.Header.Get("Origin"); got != tc.want {
				t.Fatalf("Origin = %q, want %q", got, tc.want)
			}
		})
	}
}

func TestStripchatMediaRejectsSameSiteAndPartitionedCrossSiteCookies(t *testing.T) {
	for _, cookieInfo := range []string{
		"lax=value; Domain=.doppiocdn.net; Path=/; Secure; SameSite=Lax",
		"partitioned=value; Domain=.doppiocdn.net; Path=/; Secure; SameSite=None; Partitioned",
	} {
		t.Run(cookieInfo, func(t *testing.T) {
			media := NewStripchatMediaReq(StripchatMediaRequestContext{
				TopLevelURL:            "https://stripchat.com/demo",
				Referer:                "https://stripchat.com/demo",
				AllowThirdPartyCookies: true,
				Cookies: []StripchatMediaCookieSnapshot{{
					SourceURL:     "https://media-hls.doppiocdn.net/hls/demo/master.m3u8",
					SetCookieInfo: cookieInfo,
				}},
			})
			u, _ := url.Parse("https://media-hls.doppiocdn.net/hls/demo/master.m3u8")
			if got := media.client.Jar.Cookies(u); len(got) != 0 {
				t.Fatalf("unexpected cross-site cookie count %d", len(got))
			}
		})
	}
}

func TestHTTPStatusClassification(t *testing.T) {
	cases := []struct {
		name   string
		status int
		body   string
		want   error
	}{
		{"unauthorized", http.StatusUnauthorized, "login required", ErrHTTPUnauthorized},
		{"forbidden", http.StatusForbidden, "denied", ErrHTTPForbidden},
		{"not found", http.StatusNotFound, "missing", ErrNotFound},
		{"rate limited", http.StatusTooManyRequests, "slow down", ErrHTTPRateLimited},
		{"server error", http.StatusBadGateway, "bad gateway", ErrHTTPServerError},
		{"cloudflare challenge", http.StatusForbidden, "<html><title>Just a moment...</title></html>", ErrCloudflareBlocked},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
				w.WriteHeader(tc.status)
				_, _ = w.Write([]byte(tc.body))
			}))
			defer srv.Close()

			req := &Req{client: srv.Client()}
			if _, err := req.GetBytes(context.Background(), srv.URL); !errors.Is(err, tc.want) {
				t.Fatalf("status %d err = %v, want %v", tc.status, err, tc.want)
			}
		})
	}
}

func TestClassifyNetError(t *testing.T) {
	if !errors.Is(ClassifyNetError(context.DeadlineExceeded), ErrTimeout) {
		t.Fatal("expected DeadlineExceeded to classify as ErrTimeout")
	}
	if !errors.Is(ClassifyNetError(errors.New("x509: certificate signed by unknown authority")), ErrTLSError) {
		t.Fatal("expected x509 error to classify as ErrTLSError")
	}
	if !errors.Is(ClassifyNetError(context.Canceled), context.Canceled) {
		t.Fatal("expected context.Canceled to stay unwrapped")
	}
}

func TestSafeCheckRedirectStripsCookiesAcrossHosts(t *testing.T) {
	prev, err := http.NewRequest(http.MethodGet, "https://stripchat.com/api/test", nil)
	if err != nil {
		t.Fatal(err)
	}
	next, err := http.NewRequest(http.MethodGet, "https://other.example.net/login", nil)
	if err != nil {
		t.Fatal(err)
	}
	next.Header.Set("Cookie", "sc_session=secret")
	next.Header.Set("Authorization", "Bearer secret")

	if err := safeCheckRedirect(next, []*http.Request{prev}); err != nil {
		t.Fatalf("unexpected redirect error: %v", err)
	}
	if got := next.Header.Get("Cookie"); got != "" {
		t.Fatalf("redirect leaked Cookie: %q", got)
	}
	if got := next.Header.Get("Authorization"); got != "" {
		t.Fatalf("redirect leaked Authorization: %q", got)
	}
}
