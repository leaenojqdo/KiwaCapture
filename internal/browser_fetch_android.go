//go:build android

package internal

import (
	"context"
	"fmt"
)

// Desktop Chromium and remote browser-helper integrations are intentionally
// excluded from Android builds. Android callers must use direct HTTP requests
// or provide a platform-specific implementation at a higher layer.
func GetWithBrowserFallback(ctx context.Context, req *Req, targetURL string) (string, error) {
	return req.Get(ctx, targetURL)
}

func BrowserFetch(context.Context, string) (string, error) {
	return "", ErrBrowserUnavailable
}

func BrowserAPIGet(context.Context, string, string) (string, error) {
	return "", ErrBrowserUnavailable
}

func BrowserResourceURLs(context.Context, string) ([]string, error) {
	return nil, ErrBrowserUnavailable
}

func RunBrowserHelper(string) error {
	return fmt.Errorf("run browser helper: %w", ErrBrowserUnavailable)
}

func LaunchBrowserBootstrap(string) error {
	return fmt.Errorf("launch browser bootstrap: %w", ErrBrowserUnavailable)
}
