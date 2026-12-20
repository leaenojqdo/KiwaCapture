//go:build android

package internal

import (
	"context"
	"errors"
	"testing"
)

func TestAndroidBrowserIntegrationIsExplicitlyUnavailable(t *testing.T) {
	if _, err := BrowserFetch(context.Background(), "https://example.invalid"); !errors.Is(err, ErrBrowserUnavailable) {
		t.Fatalf("BrowserFetch error = %v, want ErrBrowserUnavailable", err)
	}
	if _, err := BrowserAPIGet(context.Background(), "https://example.invalid", "https://example.invalid/api"); !errors.Is(err, ErrBrowserUnavailable) {
		t.Fatalf("BrowserAPIGet error = %v, want ErrBrowserUnavailable", err)
	}
	if _, err := BrowserResourceURLs(context.Background(), "https://example.invalid"); !errors.Is(err, ErrBrowserUnavailable) {
		t.Fatalf("BrowserResourceURLs error = %v, want ErrBrowserUnavailable", err)
	}
}
