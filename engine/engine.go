package engine

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"

	"github.com/HeapOfChaos/goondvr/channel"
	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/internal"
	"github.com/HeapOfChaos/goondvr/stripchat"
)

const (
	apiVersion       = 1
	maxQueuedEvents  = 128
	maxDrainedEvents = 64
)

var (
	engineInstanceMu       sync.Mutex
	engineInstanceActive   bool
	errEngineAlreadyExists = errors.New("only one engine instance is allowed per process")
	errClosed              = errors.New("engine is closed")
	errNotStarted          = errors.New("engine has not been started")
)

type snapshotEnvelope struct {
	Version  int               `json:"version"`
	Channels []channelSnapshot `json:"channels"`
}

type completedFileEnvelope struct {
	Version int             `json:"version"`
	Files   []completedFile `json:"files"`
}

type completedFile struct {
	Name       string `json:"name"`
	Size       int64  `json:"size"`
	ModifiedAt int64  `json:"modified_at"`
}

type engineEvent struct {
	Version int              `json:"version"`
	Type    string           `json:"type"`
	Channel *channelSnapshot `json:"channel,omitempty"`
	Title   string           `json:"title,omitempty"`
	Message string           `json:"message,omitempty"`
}

type channelSnapshot struct {
	ID               string   `json:"id"`
	Site             string   `json:"site"`
	Username         string   `json:"username"`
	Status           string   `json:"status"`
	Online           bool     `json:"online"`
	Paused           bool     `json:"paused"`
	Finalizing       bool     `json:"finalizing"`
	MaxDuration      string   `json:"max_duration,omitempty"`
	MaxFilesize      string   `json:"max_filesize,omitempty"`
	RoomTitle        string   `json:"room_title,omitempty"`
	Gender           string   `json:"gender,omitempty"`
	Viewers          int      `json:"viewers"`
	StreamedAt       string   `json:"streamed_at,omitempty"`
	Duration         string   `json:"duration,omitempty"`
	FileSize         string   `json:"file_size,omitempty"`
	TotalDiskUsage   string   `json:"total_disk_usage,omitempty"`
	CurrentFile      string   `json:"current_file,omitempty"`
	SummaryCardImage string   `json:"summary_card_image,omitempty"`
	LiveThumbnailURL string   `json:"live_thumbnail_url,omitempty"`
	Logs             []string `json:"logs,omitempty"`
}

// Engine owns one isolated recording runtime. Android should create one instance
// per application process and persist channel configuration in its native store.
type engineConfig struct {
	RecordingRoot       string                                    `json:"recording_root"`
	Domain              string                                    `json:"domain"`
	Interval            int                                       `json:"interval"`
	Framerate           int                                       `json:"framerate"`
	Resolution          int                                       `json:"resolution"`
	Cookies             string                                    `json:"cookies"`
	UserAgent           string                                    `json:"user_agent"`
	ChaturbateCookies   string                                    `json:"chaturbate_cookies"`
	ChaturbateUserAgent string                                    `json:"chaturbate_user_agent"`
	StripchatCookies    string                                    `json:"stripchat_cookies"`
	StripchatUserAgent  string                                    `json:"stripchat_user_agent"`
	StripchatDomain     string                                    `json:"stripchat_domain"`
	Debug               bool                                      `json:"debug"`
	StripchatPDKey      string                                    `json:"stripchat_pd_key"`
	NotifyStreamOnline  bool                                      `json:"notify_stream_online"`
	BrowserSessions     map[string][]entity.BrowserCookieSnapshot `json:"browser_sessions,omitempty"`
}

type Engine struct {
	opMu     sync.Mutex
	mu       sync.RWMutex
	config   *entity.Config
	ctx      context.Context
	cancel   context.CancelFunc
	channels map[string]*channel.Channel
	events   chan engineEvent
	started  bool
	closed   bool
}

func NewEngine(configJSON string) (*Engine, error) {
	var input engineConfig
	if strings.TrimSpace(configJSON) != "" {
		if err := json.Unmarshal([]byte(configJSON), &input); err != nil {
			return nil, fmt.Errorf("decode engine config: %w", err)
		}
	}
	cfg := entity.Config{
		RecordingRoot:       input.RecordingRoot,
		Domain:              input.Domain,
		Interval:            input.Interval,
		Framerate:           input.Framerate,
		Resolution:          input.Resolution,
		Cookies:             input.Cookies,
		UserAgent:           input.UserAgent,
		ChaturbateCookies:   input.ChaturbateCookies,
		ChaturbateUserAgent: input.ChaturbateUserAgent,
		StripchatCookies:    input.StripchatCookies,
		StripchatUserAgent:  input.StripchatUserAgent,
		StripchatDomain:     input.StripchatDomain,
		Debug:               input.Debug,
		StripchatPDKey:      input.StripchatPDKey,
		NotifyStreamOnline:  input.NotifyStreamOnline,
		BrowserSessions:     entity.NewBrowserSessionCookies(),
	}
	for site, snapshots := range input.BrowserSessions {
		if site == "chaturbate" || site == "stripchat" {
			cfg.BrowserSessions.Replace(site, snapshots)
		}
	}
	engineInstanceMu.Lock()
	if engineInstanceActive {
		engineInstanceMu.Unlock()
		return nil, errEngineAlreadyExists
	}
	engineInstanceActive = true
	engineInstanceMu.Unlock()
	initialized := false
	defer func() {
		if !initialized {
			engineInstanceMu.Lock()
			engineInstanceActive = false
			engineInstanceMu.Unlock()
		}
	}()

	root := strings.TrimSpace(cfg.RecordingRoot)
	if root == "" || !filepath.IsAbs(root) {
		return nil, fmt.Errorf("recording_root must be an absolute app-private staging directory")
	}
	root = filepath.Clean(root)
	if err := os.MkdirAll(root, 0700); err != nil {
		return nil, fmt.Errorf("create recording staging directory: %w", err)
	}
	completedDir := filepath.Join(root, "completed")
	recoveryDir := filepath.Join(root, "recovery")
	if err := os.MkdirAll(completedDir, 0700); err != nil {
		return nil, fmt.Errorf("create completed staging directory: %w", err)
	}
	if err := os.MkdirAll(recoveryDir, 0700); err != nil {
		return nil, fmt.Errorf("create recovery staging directory: %w", err)
	}
	if err := recoverStaleFiles(root, recoveryDir); err != nil {
		return nil, fmt.Errorf("recover interrupted recordings: %w", err)
	}
	if cfg.Domain == "" {
		cfg.Domain = "https://chaturbate.com/"
	}
	if !strings.HasSuffix(cfg.Domain, "/") {
		cfg.Domain += "/"
	}
	if cfg.Interval <= 0 {
		cfg.Interval = 1
	}
	if cfg.Framerate <= 0 {
		cfg.Framerate = 30
	}
	if cfg.Resolution <= 0 {
		cfg.Resolution = 720
	}
	cfg.BrowserMode = "off"
	cfg.BrowserPath = ""
	cfg.BrowserProfileDir = ""
	cfg.BrowserHelperURL = ""
	cfg.BrowserHelperToken = ""
	cfg.BrowserHelperServer = false
	cfg.FinalizeMode = "none"
	cfg.CompletedDir = completedDir
	cfg.Pattern = filepath.Join(root, "{{.Username}}_{{.Year}}-{{.Month}}-{{.Day}}_{{.Hour}}-{{.Minute}}-{{.Second}}{{if .Sequence}}_{{.Sequence}}{{end}}")

	if strings.TrimSpace(cfg.StripchatDomain) == "" {
		cfg.StripchatDomain = "https://stripchat.com/"
	} else if !strings.HasSuffix(cfg.StripchatDomain, "/") {
		cfg.StripchatDomain += "/"
	}
	ctx, cancel := context.WithCancel(context.Background())
	stripchat.ResetPDKeyCache()
	stripchat.ResetBrowserRecoveryCache()
	e := &Engine{
		config:   &cfg,
		ctx:      ctx,
		cancel:   cancel,
		channels: make(map[string]*channel.Channel),
		events:   make(chan engineEvent, maxQueuedEvents),
	}
	initialized = true
	return e, nil
}

// UpdateBrowserSessionCookiesJSON replaces transient WebView cookie snapshots.
// Data remains in memory and is applied only to matching first-party requests.
func (e *Engine) UpdateBrowserSessionCookiesJSON(raw string) error {
	if len(raw) > 4<<20 {
		return errors.New("browser session cookie update exceeds size limit")
	}
	var input map[string][]entity.BrowserCookieSnapshot
	if err := json.Unmarshal([]byte(raw), &input); err != nil {
		return fmt.Errorf("decode browser session cookies: %w", err)
	}
	e.mu.RLock()
	if e.closed {
		e.mu.RUnlock()
		return errClosed
	}
	store := e.config.BrowserSessions
	e.mu.RUnlock()
	for _, site := range []string{"chaturbate", "stripchat"} {
		store.Replace(site, input[site])
	}
	return nil
}

func (e *Engine) Start() error {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.closed {
		return errClosed
	}
	if e.started {
		return nil
	}
	e.started = true
	for _, ch := range e.channels {
		if !ch.IsPaused() {
			ch.Resume(0)
		}
	}
	return nil
}

func decodeChannelConfig(channelJSON string, defaultDuration int) (*entity.ChannelConfig, error) {
	var conf entity.ChannelConfig
	if err := json.Unmarshal([]byte(channelJSON), &conf); err != nil {
		return nil, fmt.Errorf("decode channel config: %w", err)
	}
	var presence struct {
		MaxDuration *int `json:"max_duration"`
	}
	if err := json.Unmarshal([]byte(channelJSON), &presence); err != nil {
		return nil, fmt.Errorf("decode channel duration setting: %w", err)
	}
	if presence.MaxDuration == nil {
		conf.MaxDuration = defaultDuration
	}
	if conf.MaxDuration < 0 || conf.MaxFilesize < 0 {
		return nil, fmt.Errorf("segment duration and maximum file size cannot be negative")
	}
	conf.Sanitize()
	if conf.Username == "" {
		return nil, fmt.Errorf("channel username is required")
	}
	return &conf, nil
}

func (e *Engine) AddChannel(channelJSON string) error {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	confPtr, err := decodeChannelConfig(channelJSON, 20)
	if err != nil {
		return err
	}
	conf := *confPtr
	if conf.Site == "" {
		conf.Site = "chaturbate"
	}
	if conf.Framerate <= 0 {
		conf.Framerate = e.config.Framerate
	}
	if conf.Resolution <= 0 {
		conf.Resolution = e.config.Resolution
	}

	conf.Pattern = e.config.Pattern
	id := entity.ChannelID(conf.Site, conf.Username)

	e.mu.Lock()
	defer e.mu.Unlock()
	if e.closed {
		return errClosed
	}
	if _, exists := e.channels[id]; exists {
		return fmt.Errorf("channel already exists: %s", id)
	}
	ch := channel.New(&conf, e.config, &engineHost{engine: e}, e.ctx)
	e.channels[id] = ch
	if e.started && !conf.IsPaused {
		ch.Resume(0)
	}
	e.publishSnapshotLocked("channel_added", ch)
	return nil
}

func (e *Engine) UpdateChannel(channelJSON string) error {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	confPtr, err := decodeChannelConfig(channelJSON, 20)
	if err != nil {
		return err
	}
	conf := *confPtr
	conf.Pattern = e.config.Pattern
	id := entity.ChannelID(conf.Site, conf.Username)

	e.mu.Lock()
	if e.closed {
		e.mu.Unlock()
		return errClosed
	}
	old := e.channels[id]
	if old == nil {
		e.mu.Unlock()
		return fmt.Errorf("channel not found: %s", id)
	}
	delete(e.channels, id)
	e.mu.Unlock()

	old.Stop()
	if conf.Framerate <= 0 {
		conf.Framerate = e.config.Framerate
	}
	if conf.Resolution <= 0 {
		conf.Resolution = e.config.Resolution
	}

	ch := channel.New(&conf, e.config, &engineHost{engine: e}, e.ctx)

	e.mu.Lock()
	if e.closed {
		e.mu.Unlock()
		ch.Stop()
		return errClosed
	}
	e.channels[id] = ch
	started := e.started
	e.publishSnapshotLocked("channel_updated", ch)
	e.mu.Unlock()
	if started && !conf.IsPaused {
		ch.Resume(0)
	}
	return nil
}

func (e *Engine) SetChannelEnabled(channelID string, enabled bool) error {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	e.mu.RLock()
	if e.closed {
		e.mu.RUnlock()
		return errClosed
	}
	ch := e.channels[channelID]
	e.mu.RUnlock()
	if ch == nil {
		return fmt.Errorf("channel not found: %s", channelID)
	}
	if enabled {
		ch.Resume(0)
	} else {
		ch.PauseAndWait()
	}
	e.publishSnapshot("channel_state", ch)
	return nil
}

func (e *Engine) StartRecording(channelID string) error {
	return e.SetChannelEnabled(channelID, true)
}

func (e *Engine) StopRecording(channelID string) error {
	return e.SetChannelEnabled(channelID, false)
}

func (e *Engine) RemoveChannel(channelID string) error {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	e.mu.Lock()
	if e.closed {
		e.mu.Unlock()
		return errClosed
	}
	ch := e.channels[channelID]
	if ch == nil {
		e.mu.Unlock()
		return fmt.Errorf("channel not found: %s", channelID)
	}
	delete(e.channels, channelID)
	e.mu.Unlock()
	ch.Stop()
	e.emit(engineEvent{Version: apiVersion, Type: "channel_removed", Channel: &channelSnapshot{ID: channelID}})
	return nil
}

// SubmitBrowserRecoveryJSON accepts an on-demand Stripchat browser recovery
// payload from the Android WebView bridge. Only validated HTTPS Stripchat /
// doppiocdn / strpst URLs are stored, and Chaturbate channels are untouched.
func (e *Engine) SubmitBrowserRecoveryJSON(recoveryJSON string) error {
	e.mu.RLock()
	closed := e.closed
	e.mu.RUnlock()
	if closed {
		return errClosed
	}

	var payload struct {
		ChannelID      string                                `json:"channel_id"`
		Site           string                                `json:"site"`
		Username       string                                `json:"username"`
		PlaylistURL    string                                `json:"playlist_url"`
		ResourceURLs   []string                              `json:"resource_urls"`
		PageTitle      string                                `json:"page_title"`
		RequestContext internal.StripchatMediaRequestContext `json:"request_context"`
	}
	if err := json.Unmarshal([]byte(recoveryJSON), &payload); err != nil {
		return fmt.Errorf("decode browser recovery payload: %w", err)
	}
	site := entity.NormalizeSite(payload.Site)
	if site != "stripchat" {
		return fmt.Errorf("browser recovery is only supported for stripchat channels")
	}
	username := strings.TrimSpace(payload.Username)
	if username == "" && strings.HasPrefix(payload.ChannelID, "stripchat__") {
		username = strings.TrimPrefix(payload.ChannelID, "stripchat__")
	}
	if err := stripchat.SubmitBrowserRecovery(stripchat.BrowserRecoveryPayload{
		Username:       username,
		PlaylistURL:    payload.PlaylistURL,
		ResourceURLs:   payload.ResourceURLs,
		PageTitle:      payload.PageTitle,
		RequestContext: payload.RequestContext,
	}); err != nil {
		return err
	}
	e.mu.RLock()
	ch := e.channels[entity.ChannelID("stripchat", username)]
	e.mu.RUnlock()
	if ch != nil {
		ch.Info("received validated Stripchat browser recovery hint")
	}
	return nil
}

func (e *Engine) GetSnapshotJSON() string {
	e.mu.RLock()
	if e.closed {
		e.mu.RUnlock()
		return `{"version":1,"channels":[]}`
	}
	channels := make([]*channel.Channel, 0, len(e.channels))
	for _, ch := range e.channels {
		channels = append(channels, ch)
	}
	e.mu.RUnlock()

	snapshots := make([]channelSnapshot, 0, len(channels))
	for _, ch := range channels {
		snapshots = append(snapshots, snapshotFromInfo(ch.ExportInfo()))
	}
	sort.Slice(snapshots, func(i, j int) bool {
		if snapshots[i].Online != snapshots[j].Online {
			return snapshots[i].Online
		}
		if strings.ToLower(snapshots[i].Username) != strings.ToLower(snapshots[j].Username) {
			return strings.ToLower(snapshots[i].Username) < strings.ToLower(snapshots[j].Username)
		}
		return snapshots[i].Site < snapshots[j].Site
	})
	b, err := json.Marshal(snapshotEnvelope{Version: apiVersion, Channels: snapshots})
	if err != nil {
		return `{"version":1,"channels":[]}`
	}
	return string(b)
}

func (e *Engine) DrainEventsJSON() string {
	items := make([]engineEvent, 0, maxDrainedEvents)
	for len(items) < maxDrainedEvents {
		select {
		case event := <-e.events:
			items = append(items, event)
		default:
			b, err := json.Marshal(items)
			if err != nil {
				return "[]"
			}
			return string(b)
		}
	}
	b, err := json.Marshal(items)
	if err != nil {
		return "[]"
	}
	return string(b)
}

// GetCompletedFilesJSON lists only closed recordings that have been moved into
// the engine's completed staging directory. Android should copy and verify each
// item through MediaStore/SAF before asking the engine to delete the staging copy.
func listStagedFilesJSON(dir string) string {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return `{"version":1,"files":[]}`
	}
	files := make([]completedFile, 0, len(entries))
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		info, err := entry.Info()
		if err != nil || !info.Mode().IsRegular() {
			continue
		}
		files = append(files, completedFile{Name: entry.Name(), Size: info.Size(), ModifiedAt: info.ModTime().UnixNano()})
	}
	sort.Slice(files, func(i, j int) bool {
		if files[i].ModifiedAt != files[j].ModifiedAt {
			return files[i].ModifiedAt < files[j].ModifiedAt
		}
		return files[i].Name < files[j].Name
	})
	b, err := json.Marshal(completedFileEnvelope{Version: apiVersion, Files: files})
	if err != nil {
		return `{"version":1,"files":[]}`
	}
	return string(b)
}

func deleteStagedFile(dir, name string, expectedSize, expectedModifiedAt int64, label string) error {
	name = strings.TrimSpace(name)
	if name == "" || name != filepath.Base(name) || name == "." || name == ".." {
		return fmt.Errorf("invalid %s filename", label)
	}
	if expectedSize < 0 || expectedModifiedAt <= 0 {
		return fmt.Errorf("expected %s size and modification time are required", label)
	}
	path := filepath.Join(dir, name)
	info, err := os.Lstat(path)
	if err != nil {
		return fmt.Errorf("inspect %s file: %w", label, err)
	}
	if !info.Mode().IsRegular() {
		return fmt.Errorf("%s item is not a regular file", label)
	}
	if info.Size() != expectedSize || info.ModTime().UnixNano() != expectedModifiedAt {
		return fmt.Errorf("%s file changed after it was listed; refusing to delete", label)
	}
	if err := os.Remove(path); err != nil {
		return fmt.Errorf("delete %s file: %w", label, err)
	}
	return nil
}

func (e *Engine) GetCompletedFilesJSON() string {
	e.mu.RLock()
	dir := e.config.CompletedDir
	e.mu.RUnlock()
	return listStagedFilesJSON(dir)
}

// DeleteCompletedFile deletes only the exact completed file version previously
// listed by GetCompletedFilesJSON, after the Android exporter has verified its copy.
func (e *Engine) DeleteCompletedFile(name string, expectedSize, expectedModifiedAt int64) error {
	e.mu.RLock()
	dir := e.config.CompletedDir
	e.mu.RUnlock()
	return deleteStagedFile(dir, name, expectedSize, expectedModifiedAt, "completed")
}

func (e *Engine) GetRecoveryFilesJSON() string {
	e.mu.RLock()
	dir := filepath.Join(e.config.RecordingRoot, "recovery")
	e.mu.RUnlock()
	return listStagedFilesJSON(dir)
}

// DeleteRecoveryFile removes a recovered interrupted recording only after the
// Android layer has exported and verified it, or after explicit user discard.
func (e *Engine) DeleteRecoveryFile(name string, expectedSize, expectedModifiedAt int64) error {
	e.mu.RLock()
	dir := filepath.Join(e.config.RecordingRoot, "recovery")
	e.mu.RUnlock()
	return deleteStagedFile(dir, name, expectedSize, expectedModifiedAt, "recovery")
}

func recoverStaleFiles(root, recoveryDir string) error {
	entries, err := os.ReadDir(root)
	if err != nil {
		return err
	}
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		info, err := entry.Info()
		if err != nil {
			return fmt.Errorf("inspect %s: %w", entry.Name(), err)
		}
		if !info.Mode().IsRegular() {
			continue
		}
		source := filepath.Join(root, entry.Name())
		target, err := uniqueRecoveryPath(recoveryDir, entry.Name())
		if err != nil {
			return err
		}
		if err := os.Rename(source, target); err != nil {
			return fmt.Errorf("move interrupted recording %s to recovery: %w", entry.Name(), err)
		}
	}
	return nil
}

func uniqueRecoveryPath(dir, name string) (string, error) {
	candidate := filepath.Join(dir, name)
	if _, err := os.Lstat(candidate); errors.Is(err, os.ErrNotExist) {
		return candidate, nil
	} else if err != nil {
		return "", err
	}
	ext := filepath.Ext(name)
	base := strings.TrimSuffix(name, ext)
	for i := 1; i < 10000; i++ {
		candidate = filepath.Join(dir, fmt.Sprintf("%s.recovered-%d%s", base, i, ext))
		if _, err := os.Lstat(candidate); errors.Is(err, os.ErrNotExist) {
			return candidate, nil
		} else if err != nil {
			return "", err
		}
	}
	return "", fmt.Errorf("cannot choose a unique recovery filename for %s", name)
}

func (e *Engine) Close() error {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	e.mu.Lock()
	if e.closed {
		e.mu.Unlock()
		return nil
	}
	e.closed = true
	e.cancel()
	channels := make([]*channel.Channel, 0, len(e.channels))
	for _, ch := range e.channels {
		channels = append(channels, ch)
	}
	e.channels = make(map[string]*channel.Channel)
	e.mu.Unlock()
	for _, ch := range channels {
		ch.Stop()
	}
	stripchat.ResetPDKeyCache()
	stripchat.ResetBrowserRecoveryCache()
	engineInstanceMu.Lock()
	engineInstanceActive = false
	engineInstanceMu.Unlock()
	return nil
}

type engineHost struct{ engine *Engine }

func (h *engineHost) Publish(event entity.Event, info *entity.ChannelInfo) {
	if info == nil {
		return
	}
	h.engine.publish(engineEvent{Version: apiVersion, Type: string(event), Channel: ptrSnapshot(snapshotFromInfo(info))})
}
func (h *engineHost) SaveConfig() error                { return nil }
func (h *engineHost) ReportCFBlock(string)             {}
func (h *engineHost) ResetCFBlock(string)              {}
func (h *engineHost) ResetNotificationCooldown(string) {}
func (h *engineHost) Notify(_ string, title, message string) {
	h.engine.notify(title, message)
}

func (e *Engine) publish(event engineEvent) {
	e.mu.RLock()
	closed := e.closed
	e.mu.RUnlock()
	if !closed {
		e.emit(event)
	}
}

func (e *Engine) notify(title, message string) {
	e.mu.RLock()
	closed := e.closed
	e.mu.RUnlock()
	if !closed {
		e.emit(engineEvent{Version: apiVersion, Type: "notification", Title: title, Message: message})
	}
}

func (e *Engine) publishSnapshot(channelType string, ch *channel.Channel) {
	e.mu.RLock()
	closed := e.closed
	e.mu.RUnlock()
	if !closed {
		e.emit(engineEvent{Version: apiVersion, Type: channelType, Channel: ptrSnapshot(snapshotFromInfo(ch.ExportInfo()))})
	}
}

func (e *Engine) publishSnapshotLocked(channelType string, ch *channel.Channel) {
	if !e.closed {
		e.emit(engineEvent{Version: apiVersion, Type: channelType, Channel: ptrSnapshot(snapshotFromInfo(ch.ExportInfo()))})
	}
}

func (e *Engine) emit(event engineEvent) {
	select {
	case e.events <- event:
	default:
		// The event queue is intentionally bounded. The caller can always
		// recover current state through GetSnapshotJSON instead of blocking
		// the recording pipeline when the UI is not polling.
	}
}

func snapshotFromInfo(info *entity.ChannelInfo) channelSnapshot {
	if info == nil {
		return channelSnapshot{}
	}
	siteName := info.Site
	if siteName == "" {
		siteName = "chaturbate"
	}
	status := "offline"
	if info.IsPaused {
		status = "paused"
	} else if info.Finalizing {
		status = "finalizing"
	} else if info.IsOnline {
		status = "recording"
	}
	logs := append([]string(nil), info.Logs...)
	return channelSnapshot{
		ID: info.ChannelID, Site: siteName, Username: info.Username,
		Status: status, Online: info.IsOnline, Paused: info.IsPaused, Finalizing: info.Finalizing,
		MaxDuration: info.MaxDuration, MaxFilesize: info.MaxFilesize,
		RoomTitle: info.RoomTitle, Gender: info.Gender, Viewers: info.NumViewers,
		StreamedAt: info.StreamedAt, Duration: info.Duration, FileSize: info.Filesize,
		TotalDiskUsage: info.TotalDiskUsage, CurrentFile: info.Filename,
		SummaryCardImage: info.SummaryCardImage, LiveThumbnailURL: info.LiveThumbURL,
		Logs: logs,
	}
}

func ptrSnapshot(s channelSnapshot) *channelSnapshot { return &s }

var _ channel.Host = (*engineHost)(nil)
