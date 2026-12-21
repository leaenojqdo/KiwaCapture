package channel

import (
	"context"
	"errors"
	"fmt"
	"math/rand"
	"time"

	"github.com/HeapOfChaos/goondvr/chaturbate"
	"github.com/HeapOfChaos/goondvr/internal"
	"github.com/HeapOfChaos/goondvr/site"
	"github.com/HeapOfChaos/goondvr/stripchat"
	"github.com/avast/retry-go/v4"
)

// resolveSite returns the site.Site implementation for the given site name.
// An empty or unrecognised name defaults to Chaturbate.
func resolveSite(siteName string) site.Site {
	switch siteName {
	case "stripchat":
		return stripchat.New()
	default:
		return chaturbate.New()
	}
}

// Monitor starts monitoring the channel for live streams and records them.
func (ch *Channel) Monitor(runID uint64) {
	defer ch.finishMonitor()

	ctx, cancel := ch.WithCancel(ch.parentCtx)
	defer cancel()
	if ctx.Err() != nil {
		return
	}

	s := resolveSite(ch.Config.Site)
	req := internal.NewServiceReq(ch.Config.Site, ch.GlobalConfig)
	ch.Info("starting to record `%s`", ch.Config.Username)

	// Seed total disk usage in the background so the UI shows it immediately.
	ch.backgroundWG.Add(1)
	go func() {
		defer ch.backgroundWG.Done()
		ch.ScanTotalDiskUsage()
	}()

	// Seed StreamedAt from the site API if we haven't seen this channel stream yet.
	ch.stateMu.RLock()
	streamedAt := ch.StreamedAt
	ch.stateMu.RUnlock()
	if streamedAt == 0 {
		if ts, err := s.FetchLastBroadcast(ctx, req, ch.Config.Username); err == nil && ts > 0 {
			ch.stateMu.Lock()
			ch.StreamedAt = ts
			ch.Config.StreamedAt = ts
			ch.stateMu.Unlock()
			_ = ch.host.SaveConfig()
			ch.Update()
		}
	}

	var err error
	for {
		if err = ctx.Err(); err != nil {
			break
		}

		pipeline := func() error {
			return ch.RecordStream(ctx, runID, s, req)
		}
		// isExpectedOffline returns true for errors where the full interval delay is appropriate.
		// Transient errors (5xx, 429, decode errors, network hiccups) use bounded progressive backoff.
		isExpectedOffline := func(err error) bool {
			return errors.Is(err, internal.ErrChannelOffline) ||
				errors.Is(err, internal.ErrPrivateStream) ||
				errors.Is(err, internal.ErrGroupShow) ||
				errors.Is(err, internal.ErrHiddenStream) ||
				errors.Is(err, internal.ErrAgeVerification) ||
				errors.Is(err, internal.ErrCloudflareBlocked) ||
				errors.Is(err, internal.ErrRoomPasswordRequired) ||
				errors.Is(err, internal.ErrHTTPForbidden) ||
				errors.Is(err, internal.ErrHTTPUnauthorized)
		}
		transientBackoff := func(attempt uint) time.Duration {
			delay := 10 * time.Second
			for i := uint(0); i < attempt && delay < 120*time.Second; i++ {
				delay *= 2
			}
			if delay > 120*time.Second {
				delay = 120 * time.Second
			}
			return delay
		}
		onRetry := func(attempt uint, err error) {
			ch.UpdateOnlineStatus(false)

			// Reset CF block count whenever a non-CF response is received.
			if !errors.Is(err, internal.ErrCloudflareBlocked) && ch.CFBlockCount > 0 {
				ch.CFBlockCount = 0
				ch.host.ResetCFBlock(ch.Config.Username)
				ch.host.ResetNotificationCooldown(fmt.Sprintf("cf_channel:%s", ch.Config.Username))
			}

			nextDelay := transientBackoff(attempt)
			if errors.Is(err, internal.ErrChannelOffline) {
				ch.Info("channel is offline, try again in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrPrivateStream) {
				ch.Info("channel is in a private show, try again in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrGroupShow) {
				ch.Info("channel is in a group/ticket show, try again in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrHiddenStream) {
				ch.Info("channel is hidden, try again in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrCloudflareBlocked) {
				ch.CFBlockCount++
				cfThresh := ch.GlobalConfig.CFChannelThreshold
				if cfThresh <= 0 {
					cfThresh = 5
				}
				if ch.CFBlockCount >= cfThresh {
					ch.host.Notify(fmt.Sprintf("cf_channel:%s", ch.Config.Username), "⚠️ Cloudflare Block", fmt.Sprintf("`%s` has been blocked by Cloudflare %d times consecutively", ch.Config.Username, ch.CFBlockCount))
				}
				ch.host.ReportCFBlock(ch.Config.Username)
				ch.Info("channel was blocked by Cloudflare; refresh site cookies/User-Agent or use on-demand recovery; retrying in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrAgeVerification) {
				ch.Info("age verification required; configure site cookies to authenticate, try again in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrRoomPasswordRequired) {
				ch.Info("room requires a password, try again in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrHTTPUnauthorized) {
				ch.Info("server returned HTTP 401 unauthorized; check site session cookies; retrying in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrHTTPForbidden) {
				ch.Info("server or CDN returned HTTP 403; this does not establish that the room is private; retrying in %d min(s)", ch.GlobalConfig.Interval)
			} else if errors.Is(err, internal.ErrHTTPRateLimited) {
				ch.Info("server returned HTTP 429 rate limit; retrying in %s", nextDelay)
			} else if errors.Is(err, internal.ErrHTTPServerError) {
				ch.Info("server returned HTTP 5xx error; retrying in %s", nextDelay)
			} else if errors.Is(err, internal.ErrDNSError) {
				ch.Error("DNS resolution failed: retrying in %s", nextDelay)
			} else if errors.Is(err, internal.ErrTLSError) {
				ch.Error("TLS verification failed (never disabled): retrying in %s", nextDelay)
			} else if errors.Is(err, internal.ErrTimeout) {
				ch.Info("request timed out: retrying in %s", nextDelay)
			} else if errors.Is(err, internal.ErrMouflonDecrypt) {
				ch.Error("MOUFLON decryption failed (update PD key or run browser recovery): retrying in %s", nextDelay)
			} else if errors.Is(err, internal.ErrCDNError) {
				ch.Error("CDN request failed after bounded failover: retrying in %s", nextDelay)
			} else if errors.Is(err, context.Canceled) {
				// ...
			} else {
				ch.Error("on retry: %s: retrying in %s", err.Error(), nextDelay)
			}
		}
		delayFn := func(attempt uint, err error, _ *retry.Config) time.Duration {
			if isExpectedOffline(err) {
				base := time.Duration(ch.GlobalConfig.Interval) * time.Minute
				jitter := time.Duration(rand.Int63n(int64(base/5))) - base/10 // ±10% of interval
				return base + jitter
			}
			return transientBackoff(attempt)
		}
		if err = retry.Do(
			pipeline,
			retry.Context(ctx),
			retry.Attempts(0),
			retry.DelayType(delayFn),
			retry.OnRetry(onRetry),
		); err != nil {
			break
		}
	}

	// Always cleanup when monitor exits, regardless of error
	if err := ch.Cleanup(); err != nil {
		ch.Error("cleanup on monitor exit: %s", err.Error())
	}

	// Log error if it's not a context cancellation
	if err != nil && !errors.Is(err, context.Canceled) {
		ch.Error("record stream: %s", err.Error())
	}
}

// Update sends an update signal to the channel's update channel.
// This notifies the Server-sent Event to boradcast the channel information to the client.
func (ch *Channel) Update() {
	select {
	case <-ch.done:
		return
	case ch.UpdateCh <- true:
	}
}

// RecordStream records the stream of the channel using the provided site and HTTP client.
// It retrieves the stream information and starts watching the segments.
func (ch *Channel) RecordStream(ctx context.Context, runID uint64, s site.Site, req *internal.Req) error {
	ch.fileMu.Lock()
	ch.mp4InitSegment = nil
	ch.fileMu.Unlock()

	streamInfo, err := s.FetchStream(ctx, req, ch.Config.Username)

	// Update static metadata whenever the site API returns it, even if the room
	// is currently offline/private/hidden.
	changed := false
	thumbChanged := false
	if streamInfo != nil {
		ch.stateMu.Lock()
		if streamInfo.RoomTitle != "" && streamInfo.RoomTitle != ch.RoomTitle {
			ch.RoomTitle = streamInfo.RoomTitle
			ch.Config.RoomTitle = streamInfo.RoomTitle
			changed = true
		}
		if streamInfo.Gender != "" && streamInfo.Gender != ch.Gender {
			ch.Gender = streamInfo.Gender
			ch.Config.Gender = streamInfo.Gender
			changed = true
		}
		if streamInfo.SummaryCardImage != "" && streamInfo.SummaryCardImage != ch.SummaryCardImage {
			ch.SummaryCardImage = streamInfo.SummaryCardImage
			ch.Config.SummaryCardImage = streamInfo.SummaryCardImage
			changed = true
			thumbChanged = true
		}
		ch.stateMu.Unlock()
		if changed {
			_ = ch.host.SaveConfig()
			if thumbChanged {
				ch.UpdateThumb()
			}
			ch.Update()
		}
	}

	if err != nil {
		if ch.Config.Site == "stripchat" {
			return fmt.Errorf("Stripchat stage channel-info: %w", err)
		}
		return fmt.Errorf("get stream: %w", err)
	}
	if streamInfo == nil {
		// Site returned nil, nil — channel is offline.
		return fmt.Errorf("get stream: %w", internal.ErrChannelOffline)
	}
	if ch.Config.Site == "stripchat" {
		for _, warning := range streamInfo.RecoveryWarnings {
			ch.Info("Stripchat recovery stage: %s", warning)
		}
	}

	ch.stateMu.Lock()
	ch.StreamedAt = time.Now().Unix()
	ch.Config.StreamedAt = ch.StreamedAt
	ch.NumViewers = streamInfo.NumViewers
	thumbChanged = ch.LiveThumbURL != streamInfo.LiveThumbURL
	ch.LiveThumbURL = streamInfo.LiveThumbURL
	ch.stateMu.Unlock()
	_ = ch.host.SaveConfig()
	ch.Sequence = 0
	if thumbChanged {
		ch.UpdateThumb()
	}

	var playlist *chaturbate.Playlist
	if streamInfo.MediaClient != nil {
		playlist, err = chaturbate.FetchPlaylistWithClient(
			ctx,
			streamInfo.HLSURL,
			ch.Config.Resolution,
			ch.Config.Framerate,
			streamInfo.MouflonPDKey,
			streamInfo.MediaClient,
			ch.GlobalConfig,
		)
	} else {
		playlist, err = chaturbate.FetchPlaylist(
			ctx,
			streamInfo.HLSURL,
			ch.Config.Resolution,
			ch.Config.Framerate,
			streamInfo.CDNReferer,
			streamInfo.MouflonPDKey,
			ch.GlobalConfig,
		)
	}
	if err != nil {
		if ch.Config.Site == "stripchat" {
			return fmt.Errorf("Stripchat stage main-playlist-fetch-or-parse: %w", err)
		}
		return fmt.Errorf("get playlist: %w", err)
	}

	ch.FileExt = playlist.FileExt
	if err := ch.NextFile(playlist.FileExt); err != nil {
		return fmt.Errorf("next file: %w", err)
	}

	// Ensure file is cleaned up when this function exits in any case
	defer func() {
		if err := ch.Cleanup(); err != nil {
			ch.Error("cleanup on record stream exit: %s", err.Error())
		}
	}()

	ch.UpdateOnlineStatus(true) // Update online status after playlist is OK

	// Reset CF state on successful stream start.
	ch.CFBlockCount = 0
	ch.host.ResetNotificationCooldown(fmt.Sprintf("cf_channel:%s", ch.Config.Username))
	ch.host.ResetNotificationCooldown(fmt.Sprintf("stream_online:%s", ch.Config.Username))
	ch.host.ResetCFBlock(ch.Config.Username)
	// Notify stream online if enabled.
	if ch.GlobalConfig.NotifyStreamOnline {
		title := fmt.Sprintf("📡 %s is live!", ch.Config.Username)
		body := ch.RoomTitle
		if body == "" {
			body = ch.Config.Username
		}
		ch.host.Notify(fmt.Sprintf("stream_online:%s", ch.Config.Username), title, body)
	}

	streamType := "HLS"
	if playlist.FileExt == ".mp4" {
		if playlist.AudioPlaylistURL != "" {
			streamType = "LL-HLS (video+audio)"
		} else if playlist.MouflonPDKey != "" {
			streamType = "HLS (fMP4)"
		} else {
			streamType = "LL-HLS (video only)"
		}
	}
	ch.Info("stream type: %s, resolution %dp (target: %dp), framerate %dfps (target: %dfps)", streamType, playlist.Resolution, ch.Config.Resolution, playlist.Framerate, ch.Config.Framerate)

	if ch.Config.Site == "stripchat" {
		ch.Info("Stripchat stage main-playlist-parsed; segment capture started")
	}
	watchErr := playlist.WatchSegments(ctx, func(b []byte, duration float64) error {
		return ch.handleSegmentForMonitor(runID, b, duration)
	})
	if watchErr != nil && ch.Config.Site == "stripchat" {
		return fmt.Errorf("Stripchat stage secondary-playlist-key-or-segment: %w", watchErr)
	}
	return watchErr
}

// handleSegmentForMonitor processes and writes segment data for a specific
// monitor run, ignoring stale late-arriving segments from older runs.
func (ch *Channel) handleSegmentForMonitor(runID uint64, b []byte, duration float64) error {
	ch.fileMu.Lock()
	ch.monitorMu.Lock()
	isPaused := ch.Config.IsPaused
	isCurrentRun := ch.monitorRunID == runID
	ch.monitorMu.Unlock()

	if isPaused || !isCurrentRun {
		ch.fileMu.Unlock()
		return retry.Unrecoverable(internal.ErrPaused)
	}

	if ch.File == nil {
		ch.fileMu.Unlock()
		return fmt.Errorf("write file: no active file")
	}

	if isMP4InitSegment(b) {
		if normalized, err := chaturbate.NormalizeFragmentedInitForRecording(b); err == nil {
			b = normalized
		} else if ch.GlobalConfig.Debug {
			ch.Verbose("mp4 init normalization skipped: %v", err)
		}
		ch.mp4InitSegment = append(ch.mp4InitSegment[:0], b...)
		ch.fileMu.Unlock()
		return nil
	}
	if ch.Config.Site == "stripchat" && ch.FileExt == ".mp4" {
		if err := chaturbate.ValidateFragmentedMP4MediaSegment(b); err != nil {
			ch.fileMu.Unlock()
			return fmt.Errorf("reject invalid Stripchat fMP4 segment: %w", err)
		}
	}
	if ch.FileExt == ".mp4" && ch.Filesize == 0 && !isMP4InitSegment(b) && len(ch.mp4InitSegment) > 0 {
		n, err := ch.File.Write(ch.mp4InitSegment)
		if err != nil {
			ch.fileMu.Unlock()
			return fmt.Errorf("write mp4 init segment: %w", err)
		}
		ch.Filesize += n
	}

	firstStripchatMediaWrite := ch.Config.Site == "stripchat" && ch.Duration == 0 && duration > 0 && len(b) > 0
	n, err := ch.File.Write(b)
	if err != nil {
		ch.fileMu.Unlock()
		return fmt.Errorf("write file: %w", err)
	}

	ch.Filesize += n
	ch.Duration += duration
	formattedDuration := internal.FormatDuration(ch.Duration)
	formattedFilesize := internal.FormatFilesize(ch.Filesize)
	shouldSwitch := ch.shouldSwitchFileLocked()

	var newFilename string
	if shouldSwitch {
		if err := ch.cleanupLocked(); err != nil {
			ch.fileMu.Unlock()
			return fmt.Errorf("next file: %w", err)
		}
		filename, err := ch.generateFilenameLocked()
		if err != nil {
			ch.fileMu.Unlock()
			return err
		}
		if err := ch.createNewFileLocked(filename, ch.FileExt); err != nil {
			ch.fileMu.Unlock()
			return fmt.Errorf("next file: %w", err)
		}
		ch.Sequence++
		newFilename = ch.File.Name()
	}
	ch.fileMu.Unlock()
	if firstStripchatMediaWrite && n > 0 {
		ch.Info("Stripchat stage first-segment-written; recording has non-empty media data")
	}

	ch.Verbose("duration: %s, filesize: %s", formattedDuration, formattedFilesize)

	// Send an SSE update to update the view
	ch.Update()

	if newFilename != "" {
		ch.Info("max filesize or duration exceeded, new file created: %s", newFilename)
		return nil
	}
	return nil
}
