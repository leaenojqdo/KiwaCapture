package internal

import "errors"

var (
	ErrChannelExists     = errors.New("channel exists")
	ErrChannelNotFound   = errors.New("channel not found")
	ErrCloudflareBlocked = errors.New("blocked by Cloudflare; try with `-cookies` and `-user-agent`")
	ErrAgeVerification   = errors.New("age verification required; try with `-cookies` and `-user-agent`")
	ErrChannelOffline        = errors.New("channel offline")
	ErrPrivateStream         = errors.New("channel is in a private show")
	ErrHTTPForbidden         = errors.New("HTTP 403 access denied; stream privacy is unknown")
	ErrBrowserUnavailable    = errors.New("desktop browser integration is unavailable on Android")
	ErrHiddenStream          = errors.New("channel is hidden")
	ErrRoomPasswordRequired  = errors.New("room requires a password")
	ErrPaused            = errors.New("channel paused")
	ErrStopped           = errors.New("channel stopped")
	ErrNotFound          = errors.New("segment not found (404)")
)
