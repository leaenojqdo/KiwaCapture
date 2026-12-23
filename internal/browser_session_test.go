package internal

import (
	"net/url"
	"testing"
	"time"

	"github.com/HeapOfChaos/goondvr/entity"
)

func TestBrowserSessionCookieHeaderHonorsScopeAndExpiry(t *testing.T) {
	cfg := &entity.Config{BrowserSessions: entity.NewBrowserSessionCookies()}
	cfg.BrowserSessions.Replace("chaturbate", []entity.BrowserCookieSnapshot{
		{
			SourceURL:     "https://chaturbate.com/",
			SetCookieInfo: "root=ok; Path=/; Secure; SameSite=Lax",
		},
		{
			SourceURL:     "https://chaturbate.com/private/",
			SetCookieInfo: "path=ok; Path=/private; Secure",
		},
		{
			SourceURL:     "https://chaturbate.com/api/chatvideocontext/",
			SetCookieInfo: "api=ok; Path=/api/chatvideocontext; Secure",
		},
		{
			SourceURL:     "https://chaturbate.com/",
			SetCookieInfo: "expired=no; Path=/; Secure; Max-Age=0",
		},
		{
			SourceURL:     "https://stripchat.com/",
			SetCookieInfo: "wrong=no; Path=/; Secure",
		},
		{
			SourceURL:     "https://chaturbate.com/",
			SetCookieInfo: "partitioned=no; Path=/; Secure; Partitioned",
		},
	})

	target, _ := url.Parse("https://chaturbate.com/api/chatvideocontext/demo/")
	got := browserSessionCookieHeader(target, cfg, "chaturbate")
	if got != "api=ok; root=ok" {
		t.Fatalf("unexpected scoped cookies: %q", got)
	}
	if got := browserSessionCookieHeader(target, cfg, "stripchat"); got != "" {
		t.Fatalf("cross-site cookies leaked: %q", got)
	}
	cdn, _ := url.Parse("https://edge.stream.example/private/live")
	if got := browserSessionCookieHeader(cdn, cfg, "chaturbate"); got != "" {
		t.Fatalf("cookies were sent to unrelated host: %q", got)
	}
}

func TestBrowserSessionCookieHeaderExpiresCookies(t *testing.T) {
	cfg := &entity.Config{BrowserSessions: entity.NewBrowserSessionCookies()}
	expiredAt := time.Now().Add(-time.Hour).UTC().Format(time.RFC1123)
	cfg.BrowserSessions.Replace("stripchat", []entity.BrowserCookieSnapshot{{
		SourceURL:     "https://stripchat.com/",
		SetCookieInfo: "expired=no; Path=/; Secure; Expires=" + expiredAt,
	}})
	target, _ := url.Parse("https://stripchat.com/api/front/")
	if got := browserSessionCookieHeader(target, cfg, "stripchat"); got != "" {
		t.Fatalf("expired cookie was used: %q", got)
	}
}

func TestBrowserSessionCookiesMergeWithoutDroppingLegacyEntries(t *testing.T) {
	got := mergeCookieHeaders("legacy=keep; overlap=old", "browser=new; overlap=current")
	if got != "legacy=keep; browser=new; overlap=current" {
		t.Fatalf("legacy cookie fallback was not preserved: %q", got)
	}
}

func TestBrowserSessionCookiesPreserveSameNameAcrossPaths(t *testing.T) {
	cfg := &entity.Config{BrowserSessions: entity.NewBrowserSessionCookies()}
	cfg.BrowserSessions.Replace("stripchat", []entity.BrowserCookieSnapshot{
		{SourceURL: "https://stripchat.com/", SetCookieInfo: "sid=root; Path=/; Secure"},
		{SourceURL: "https://stripchat.com/api/", SetCookieInfo: "sid=api; Path=/api; Secure"},
	})
	target, _ := url.Parse("https://stripchat.com/api/front/v2/models/demo/cam")
	browser := browserSessionCookieHeader(target, cfg, "stripchat")
	got := mergeCookieHeaders("legacy=keep; sid=legacy", browser)
	if got != "legacy=keep; sid=api; sid=root" {
		t.Fatalf("same-name cookies with distinct paths were collapsed: %q", got)
	}
}
