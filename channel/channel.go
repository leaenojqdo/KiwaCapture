package channel

import (
	"context"
	"fmt"
	"log"
	"os"
	"sync"
	"time"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
)

// Host provides the small set of callbacks the recording engine needs from its owner.
type Host interface {
	Publish(entity.Event, *entity.ChannelInfo)
	SaveConfig() error
	ReportCFBlock(username string)
	ResetCFBlock(username string)
	Notify(key, title, message string)
	ResetNotificationCooldown(key string)
}

// Channel represents a channel instance.
type Channel struct {
	CancelFunc context.CancelFunc
	LogCh      chan string
	UpdateCh   chan bool
	ThumbCh    chan bool
	done       chan struct{}

	IsOnline            bool
	StreamedAt          int64
	Duration            float64 // Seconds
	Filesize            int     // Bytes
	TotalDiskUsageBytes int64   // Total bytes across all recordings for this channel
	Sequence            int
	FileExt             string // ".ts" or ".mp4", set per-stream
	RoomTitle           string
	Gender              string
	NumViewers          int
	EdgeRegion          string
	SummaryCardImage    string
	LiveThumbURL        string
	CFBlockCount        int

	logsMu  sync.RWMutex
	stateMu sync.RWMutex
	Logs   []string

	fileMu                  sync.RWMutex
	finalizeMu              sync.Mutex
	finalizeWG              sync.WaitGroup
	backgroundWG            sync.WaitGroup
	finalizeCount           int
	monitorMu               sync.Mutex
	monitorRunning          bool
	stopped                 bool
	monitorRestartRequested bool
	monitorRunID            uint64
	resumeGeneration         uint64
	monitorDone             chan struct{}
	doneOnce                sync.Once

	File           *os.File
	mp4InitSegment []byte
	Config         *entity.ChannelConfig
	GlobalConfig   *entity.Config
	host           Host
	parentCtx      context.Context
}

// New creates a new channel instance with the given manager and configuration.
func New(conf *entity.ChannelConfig, globalConfig *entity.Config, host Host, parent ...context.Context) *Channel {
	if globalConfig == nil {
		globalConfig = &entity.Config{}
	}
	parentCtx := context.Background()
	if len(parent) > 0 && parent[0] != nil {
		parentCtx = parent[0]
	}
	ch := &Channel{
		LogCh:            make(chan string),
		UpdateCh:         make(chan bool),
		ThumbCh:          make(chan bool),
		done:             make(chan struct{}),
		Config:           conf,
		GlobalConfig:     globalConfig,
		host:             host,
		parentCtx:        parentCtx,
		CancelFunc:       func() {},
		RoomTitle:        conf.RoomTitle,
		Gender:           conf.Gender,
		SummaryCardImage: conf.SummaryCardImage,
		StreamedAt:       conf.StreamedAt,
	}
	go ch.Publisher()

	return ch
}

// Publisher listens for log messages and updates from the channel
// and publishes once received.
func (ch *Channel) Publisher() {
	for {
		select {
		case <-ch.done:
			return
		case v := <-ch.LogCh:
			// Append the log message to ch.Logs and keep only the last 100 rows
			ch.logsMu.Lock()
			ch.Logs = append(ch.Logs, v)
			if len(ch.Logs) > 100 {
				ch.Logs = ch.Logs[len(ch.Logs)-100:]
			}
			ch.logsMu.Unlock()
			ch.publish(entity.EventLog, ch.ExportInfo())

		case <-ch.UpdateCh:
			ch.publish(entity.EventUpdate, ch.ExportInfo())
		case <-ch.ThumbCh:
			ch.publish(entity.EventThumb, ch.ExportInfo())
		}
	}
}

// publish forwards an event to the owning engine/manager when one is attached.
func (ch *Channel) publish(event entity.Event, info *entity.ChannelInfo) {
	if ch.host != nil {
		ch.host.Publish(event, info)
	}
}

// WithCancel creates a new context with a cancel function,
// then stores the cancel function in the channel's CancelFunc field.
//
// This is used to cancel the context when the channel is stopped or paused.
func (ch *Channel) WithCancel(ctx context.Context) (context.Context, context.CancelFunc) {
	ctx, cancel := context.WithCancel(ctx)
	ch.monitorMu.Lock()
	shouldCancel := ch.Config.IsPaused || !ch.monitorRunning
	if !shouldCancel {
		ch.CancelFunc = cancel
	}
	ch.monitorMu.Unlock()
	if shouldCancel {
		cancel()
	}
	return ctx, cancel
}

// Info logs an informational message to both the browser log and stdout.
func (ch *Channel) Info(format string, a ...any) {
	msg := fmt.Sprintf(format, a...)
	ch.sendLog(fmt.Sprintf("%s [INFO] %s", time.Now().Format("15:04"), msg))
	log.Printf(" INFO [%s] %s", ch.Config.Username, msg)
}

// Verbose logs a message to the browser log always, and to stdout only when --debug is enabled.
// Use this for high-frequency events (e.g. per-segment updates) that would clutter the console.
func (ch *Channel) Verbose(format string, a ...any) {
	msg := fmt.Sprintf(format, a...)
	ch.sendLog(fmt.Sprintf("%s [INFO] %s", time.Now().Format("15:04"), msg))
	if ch.GlobalConfig.Debug {
		log.Printf(" INFO [%s] %s", ch.Config.Username, msg)
	}
}

// Error logs an error message to both the browser log and stdout.
func (ch *Channel) Error(format string, a ...any) {
	msg := fmt.Sprintf(format, a...)
	ch.sendLog(fmt.Sprintf("%s [ERROR] %s", time.Now().Format("15:04"), msg))
	log.Printf("ERROR [%s] %s", ch.Config.Username, msg)
}

// ExportInfo exports the channel information as a ChannelInfo struct.
func (ch *Channel) ExportInfo() *entity.ChannelInfo {
	var filename string
	ch.fileMu.RLock()
	if ch.File != nil {
		filename = ch.File.Name()
	}
	duration := ch.Duration
	filesize := ch.Filesize
	totalDiskUsageBytes := ch.TotalDiskUsageBytes
	ch.fileMu.RUnlock()
	ch.stateMu.RLock()
	isOnline := ch.IsOnline
	streamedAtValue := ch.StreamedAt
	roomTitle := ch.RoomTitle
	gender := ch.Gender
	numViewers := ch.NumViewers
	edgeRegion := ch.EdgeRegion
	summaryCardImage := ch.SummaryCardImage
	liveThumbURL := ch.LiveThumbURL
	ch.stateMu.RUnlock()
	var streamedAt string
	if streamedAtValue != 0 {
		streamedAt = time.Unix(streamedAtValue, 0).Format("2006-01-02 15:04 AM")
	}
	ch.monitorMu.Lock()
	isPaused := ch.Config.IsPaused
	ch.monitorMu.Unlock()
	ch.logsMu.RLock()
	logs := make([]string, len(ch.Logs))
	copy(logs, ch.Logs)
	ch.logsMu.RUnlock()
	ch.finalizeMu.Lock()
	finalizing := ch.finalizeCount > 0
	ch.finalizeMu.Unlock()

	siteDomain := ch.GlobalConfig.Domain // default to Chaturbate domain
	if ch.Config.Site == "stripchat" {
		siteDomain = "https://stripchat.com/"
	}

	site := ch.Config.Site
	if site == "" {
		site = "chaturbate"
	}

	return &entity.ChannelInfo{
		ChannelID:        entity.ChannelID(ch.Config.Site, ch.Config.Username),
		IsOnline:         isOnline,
		IsPaused:         isPaused,
		Finalizing:       finalizing,
		Username:         ch.Config.Username,
		MaxDuration:      internal.FormatDuration(float64(ch.Config.MaxDuration * 60)), // MaxDuration from config is in minutes
		MaxFilesize:      internal.FormatFilesize(ch.Config.MaxFilesize * 1024 * 1024), // MaxFilesize from config is in MB
		StreamedAt:       streamedAt,
		CreatedAt:        ch.Config.CreatedAt,
		Duration:         internal.FormatDuration(duration),
		Filesize:         internal.FormatFilesize(filesize),
		TotalDiskUsage:   internal.FormatFilesize(int(totalDiskUsageBytes)),
		Filename:         filename,
		Logs:             logs,
		GlobalConfig:     ch.GlobalConfig,
		RoomTitle:        roomTitle,
		Gender:           gender,
		NumViewers:       numViewers,
		EdgeRegion:       edgeRegion,
		SummaryCardImage: summaryCardImage,
		LiveThumbURL:     liveThumbURL,
		Site:             site,
		SiteDomain:       siteDomain,
	}
}

// Pause pauses the channel and cancels the context.
func (ch *Channel) Pause() {
	// Stop the monitoring loop, this also updates `ch.IsOnline` to false
	// `context.Canceled` → `ch.Monitor()` → `onRetry` → `ch.UpdateOnlineStatus(false)`.
	ch.monitorMu.Lock()
	ch.monitorRestartRequested = false
	ch.resumeGeneration++
	ch.Config.IsPaused = true
	cancel := ch.CancelFunc
	ch.monitorMu.Unlock()
	cancel()

	ch.Update()
	ch.Info("channel paused")
}

// PauseAndWait pauses the monitor and waits until the active segment has been
// finalized and moved into the completed staging directory.
func (ch *Channel) PauseAndWait() {
	ch.Pause()
	ch.waitForMonitorStop()
	ch.backgroundWG.Wait()
	ch.waitForFinalizations()
}

// IsPaused returns the pause state under the monitor lifecycle lock.
func (ch *Channel) IsPaused() bool {
	ch.monitorMu.Lock()
	defer ch.monitorMu.Unlock()
	return ch.Config.IsPaused
}

// SetPausedForPersistence restores the pre-shutdown pause state after Stop has
// permanently stopped this in-memory channel instance.
func (ch *Channel) SetPausedForPersistence(paused bool) {
	ch.monitorMu.Lock()
	ch.Config.IsPaused = paused
	ch.monitorMu.Unlock()
}

// Stop stops the channel and cancels the context.
func (ch *Channel) Stop() {
	// Stop the monitoring loop
	ch.monitorMu.Lock()
	ch.monitorRestartRequested = false
	ch.resumeGeneration++
	ch.stopped = true
	ch.Config.IsPaused = true
	cancel := ch.CancelFunc
	ch.monitorMu.Unlock()
	cancel()
	ch.waitForMonitorStop()
	ch.backgroundWG.Wait()
	ch.waitForFinalizations()

	ch.Info("channel stopped")
	ch.stopPublisher()
}

// Resume resumes the channel monitoring.
//
// `startSeq` is used to prevent all channels from starting at the same time, preventing TooManyRequests errors.
// It's only be used when program starting and trying to resume all channels at once.
func (ch *Channel) Resume(startSeq int) {
	ch.monitorMu.Lock()
	if ch.stopped {
		ch.monitorMu.Unlock()
		return
	}
	ch.resumeGeneration++
	generation := ch.resumeGeneration
	ch.monitorMu.Unlock()

	go func() {
		timer := time.NewTimer(time.Duration(startSeq) * time.Second)
		defer timer.Stop()
		select {
		case <-ch.parentCtx.Done():
			return
		case <-timer.C:
		}
		runID, ok := ch.requestMonitorStart(generation)
		if !ok {
			return
		}
		ch.Update()
		ch.Info("channel resumed")
		ch.Monitor(runID)
	}()
}

// UpdateOnlineStatus updates the online status of the channel.
func (ch *Channel) UpdateOnlineStatus(isOnline bool) {
	ch.stateMu.Lock()
	ch.IsOnline = isOnline
	if !isOnline {
		ch.NumViewers = 0
	}
	ch.stateMu.Unlock()
	ch.UpdateThumb()
	ch.Update()
}

// UpdateThumb sends a thumbnail-only update signal to the publisher.
func (ch *Channel) UpdateThumb() {
	select {
	case <-ch.done:
		return
	case ch.ThumbCh <- true:
	}
}

// requestMonitorStart starts a monitor immediately when possible, or records
// a pending restart if a previous monitor is still shutting down.
func (ch *Channel) requestMonitorStart(generation ...uint64) (uint64, bool) {
	ch.monitorMu.Lock()
	defer ch.monitorMu.Unlock()

	if ch.stopped || (len(generation) > 0 && generation[0] != ch.resumeGeneration) {
		return 0, false
	}
	if ch.monitorRunning {
		if ch.Config.IsPaused {
			ch.monitorRestartRequested = true
		}
		return 0, false
	}

	return ch.startMonitorLocked(), true
}

// finishMonitor clears the running flag when a monitor loop exits.
func (ch *Channel) finishMonitor() {
	ch.monitorMu.Lock()
	done := ch.monitorDone
	shouldRestart := ch.monitorRestartRequested
	ch.monitorRunning = false
	ch.monitorRestartRequested = false
	var runID uint64
	if shouldRestart {
		runID = ch.startMonitorLocked()
	} else {
		ch.monitorDone = nil
	}
	ch.monitorMu.Unlock()

	if done != nil {
		close(done)
	}

	if shouldRestart {
		ch.Update()
		ch.Info("channel resumed")
		go ch.Monitor(runID)
	}
}

// startMonitorLocked marks a monitor as active and allocates a new run ID.
// monitorMu must already be held by the caller.
func (ch *Channel) startMonitorLocked() uint64 {
	ch.Config.IsPaused = false
	ch.monitorRunning = true
	ch.monitorRestartRequested = false
	ch.monitorDone = make(chan struct{})
	ch.monitorRunID++
	return ch.monitorRunID
}

// stopPublisher signals the publisher goroutine to exit. It is only used when
// a channel is being permanently stopped and removed, not for pause/resume.
func (ch *Channel) stopPublisher() {
	ch.doneOnce.Do(func() {
		close(ch.done)
	})
}

// sendLog forwards a log line to the publisher unless the channel has been
// permanently shut down.
func (ch *Channel) sendLog(msg string) {
	select {
	case <-ch.done:
		return
	case ch.LogCh <- msg:
	}
}

// waitForMonitorStop blocks until the current monitor run has finished cleanup.
func (ch *Channel) waitForMonitorStop() {
	ch.monitorMu.Lock()
	done := ch.monitorDone
	ch.monitorMu.Unlock()

	if done != nil {
		<-done
	}
}

func (ch *Channel) startFinalization() {
	ch.finalizeMu.Lock()
	ch.finalizeCount++
	ch.finalizeWG.Add(1)
	ch.finalizeMu.Unlock()
}

func (ch *Channel) finishFinalization() {
	ch.finalizeMu.Lock()
	ch.finalizeCount--
	ch.finalizeMu.Unlock()
	ch.finalizeWG.Done()
}

func (ch *Channel) waitForFinalizations() int {
	ch.finalizeMu.Lock()
	pending := ch.finalizeCount
	ch.finalizeMu.Unlock()

	if pending > 0 {
		ch.Info("waiting for %d recording finalization task(s)", pending)
		ch.finalizeWG.Wait()
	}
	return pending
}
