package internal

import (
	"context"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
)

type redirectScopeRoundTripper func(*http.Request) (*http.Response, error)

func (fn redirectScopeRoundTripper) RoundTrip(req *http.Request) (*http.Response, error) {
	return fn(req)
}

func redirectScopeResponse(req *http.Request, status int, location string) *http.Response {
	header := make(http.Header)
	if location != "" {
		header.Set("Location", location)
	}
	return &http.Response{
		StatusCode: status,
		Header:     header,
		Body:       io.NopCloser(strings.NewReader("ok")),
		Request:    req,
	}
}

func TestServiceRedirectRecomputesCookiePathScope(t *testing.T) {
	cfg := &entity.Config{
		StripchatDomain:  "https://stripchat.com/",
		StripchatCookies: "legacy=keep",
		BrowserSessions:  entity.NewBrowserSessionCookies(),
	}
	cfg.BrowserSessions.Replace("stripchat", []entity.BrowserCookieSnapshot{{
		SourceURL:     "https://stripchat.com/private/",
		SetCookieInfo: "scoped=only-private; Path=/private; Secure; HttpOnly",
	}})

	req := NewServiceReq("stripchat", cfg)
	var firstCookie, redirectedCookie string
	req.client.Transport = redirectScopeRoundTripper(func(r *http.Request) (*http.Response, error) {
		switch r.URL.Path {
		case "/private/start":
			firstCookie = r.Header.Get("Cookie")
			return redirectScopeResponse(r, http.StatusFound, "https://stripchat.com/public/landing"), nil
		case "/public/landing":
			redirectedCookie = r.Header.Get("Cookie")
			return redirectScopeResponse(r, http.StatusOK, ""), nil
		default:
			t.Fatalf("unexpected request path %q", r.URL.Path)
			return nil, nil
		}
	})

	if _, err := req.GetBytes(context.Background(), "https://stripchat.com/private/start"); err != nil {
		t.Fatal(err)
	}
	if firstCookie != "legacy=keep; scoped=only-private" {
		t.Fatalf("initial request cookies = %q", firstCookie)
	}
	if redirectedCookie != "legacy=keep" {
		t.Fatalf("path-scoped WebView cookie escaped on redirect: %q", redirectedCookie)
	}
}

func TestServiceRedirectDoesNotSendHostOnlyCookieToSiblingSubdomain(t *testing.T) {
	cfg := &entity.Config{
		StripchatDomain: "https://stripchat.com/",
		BrowserSessions: entity.NewBrowserSessionCookies(),
	}
	cfg.BrowserSessions.Replace("stripchat", []entity.BrowserCookieSnapshot{{
		SourceURL:     "https://stripchat.com/",
		SetCookieInfo: "host_only=secret; Path=/; Secure; HttpOnly",
	}})

	req := NewServiceReq("stripchat", cfg)
	var siblingCookie string
	req.client.Transport = redirectScopeRoundTripper(func(r *http.Request) (*http.Response, error) {
		if r.URL.Host == "stripchat.com" {
			return redirectScopeResponse(r, http.StatusFound, "https://www.stripchat.com/account"), nil
		}
		siblingCookie = r.Header.Get("Cookie")
		return redirectScopeResponse(r, http.StatusOK, ""), nil
	})

	if _, err := req.GetBytes(context.Background(), "https://stripchat.com/"); err != nil {
		t.Fatal(err)
	}
	if siblingCookie != "" {
		t.Fatalf("host-only cookie reached sibling subdomain: %q", siblingCookie)
	}
}

func TestServiceRedirectDoesNotSendCookiesAfterHTTPSDowngrade(t *testing.T) {
	cfg := &entity.Config{
		StripchatDomain:  "https://stripchat.com/",
		StripchatCookies: "legacy=secret",
	}
	req := NewServiceReq("stripchat", cfg)
	var downgradedCookie string
	req.client.Transport = redirectScopeRoundTripper(func(r *http.Request) (*http.Response, error) {
		if r.URL.Scheme == "https" {
			return redirectScopeResponse(r, http.StatusFound, "http://stripchat.com/insecure"), nil
		}
		downgradedCookie = r.Header.Get("Cookie")
		return redirectScopeResponse(r, http.StatusOK, ""), nil
	})

	if _, err := req.GetBytes(context.Background(), "https://stripchat.com/"); err != nil {
		t.Fatal(err)
	}
	if downgradedCookie != "" {
		t.Fatalf("cookie reached cleartext HTTP redirect: %q", downgradedCookie)
	}
}

func TestDebugHeaderRedactionRemovesSessionSecrets(t *testing.T) {
	headers := make(http.Header)
	headers.Set("Cookie", "session=secret")
	headers.Set("Set-Cookie", "session=secret; Secure")
	headers.Set("Authorization", "Bearer secret")
	headers.Set("X-Request-ID", "safe-id")

	redacted := redactDebugHeaders(headers)
	for _, name := range []string{"Cookie", "Set-Cookie", "Authorization"} {
		if got := redacted.Get(name); got != "" {
			t.Fatalf("%s was not redacted: %q", name, got)
		}
	}
	if got := redacted.Get("X-Request-ID"); got != "safe-id" {
		t.Fatalf("non-sensitive diagnostic header was removed: %q", got)
	}
	// Redaction must not mutate the original response header.
	if got := headers.Get("Set-Cookie"); got == "" {
		t.Fatal("source headers were unexpectedly modified")
	}
}

func TestDebugURLRemovesQueryAndUserInfo(t *testing.T) {
	got := sanitizeDebugURL("https://user:password@media.example/live.m3u8?pkey=secret&token=secret#fragment")
	if got != "https://media.example/live.m3u8" {
		t.Fatalf("debug URL retained credentials or query data: %q", got)
	}
}
