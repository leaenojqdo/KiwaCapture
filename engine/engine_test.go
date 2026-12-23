package engine

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/HeapOfChaos/goondvr/stripchat"
)

func TestNewEngineRequiresAbsolutePrivateStagingRoot(t *testing.T) {
	if _, err := NewEngine(`{}`); err == nil {
		t.Fatal("expected missing recording_root error")
	}
	if _, err := NewEngine(`{"recording_root":"relative/path"}`); err == nil {
		t.Fatal("expected absolute path error")
	}
}

func TestEngineChannelLifecycleAndSecretFreeSnapshots(t *testing.T) {
	root := t.TempDir()
	configJSON := `{"recording_root":"` + root + `","cookies":"private-cookie","stripchat_pd_key":"private-key"}`
	e, err := NewEngine(configJSON)
	if err != nil {
		t.Fatal(err)
	}
	if err := e.AddChannel(`{"username":"demo","site":"chaturbate","is_paused":true}`); err != nil {
		t.Fatal(err)
	}
	if err := e.Start(); err != nil {
		t.Fatal(err)
	}
	snapshot := e.GetSnapshotJSON()
	for _, secret := range []string{"private-cookie", "private-key", "private-password"} {
		if strings.Contains(snapshot, secret) {
			t.Fatalf("snapshot leaked secret %q", secret)
		}
	}
	if err := e.SetChannelEnabled("chaturbate__demo", false); err != nil {
		t.Fatal(err)
	}
	if err := e.RemoveChannel("chaturbate__demo"); err != nil {
		t.Fatal(err)
	}
	if err := e.Close(); err != nil {
		t.Fatal(err)
	}
	if err := e.Start(); !errors.Is(err, errClosed) {
		t.Fatalf("Start after Close = %v", err)
	}
	if got := e.GetSnapshotJSON(); !strings.Contains(got, `"channels":[]`) {
		t.Fatalf("snapshot after Close = %s", got)
	}
}

func TestEngineEventQueueIsBoundedAndDrainable(t *testing.T) {
	root := t.TempDir()
	configJSON := `{"recording_root":"` + root + `"}`
	e, err := NewEngine(configJSON)
	if err != nil {
		t.Fatal(err)
	}
	defer e.Close()
	for i := 0; i < maxQueuedEvents+10; i++ {
		(&engineHost{engine: e}).Notify("test", "title", "message")
	}
	if len(e.events) != maxQueuedEvents {
		t.Fatalf("queue length = %d, want %d", len(e.events), maxQueuedEvents)
	}
	items := e.DrainEventsJSON()
	var events []engineEvent
	if err := json.Unmarshal([]byte(items), &events); err != nil {
		t.Fatal(err)
	}
	if len(events) != maxDrainedEvents {
		t.Fatalf("drained %d events, want %d", len(events), maxDrainedEvents)
	}
}

func TestCompletedFilesCanOnlyBeDeletedBySafeBasename(t *testing.T) {
	root := t.TempDir()
	e, err := NewEngine(`{"recording_root":"` + root + `"}`)
	if err != nil {
		t.Fatal(err)
	}
	defer e.Close()

	completedDir := filepath.Join(root, "completed")
	if err := os.MkdirAll(completedDir, 0700); err != nil {
		t.Fatal(err)
	}
	filePath := filepath.Join(completedDir, "segment-001.mp4")
	if err := os.WriteFile(filePath, []byte("completed"), 0600); err != nil {
		t.Fatal(err)
	}

	var files completedFileEnvelope
	if err := json.Unmarshal([]byte(e.GetCompletedFilesJSON()), &files); err != nil {
		t.Fatal(err)
	}
	if files.Version != apiVersion || len(files.Files) != 1 || files.Files[0].Name != "segment-001.mp4" || files.Files[0].Size != int64(len("completed")) {
		t.Fatalf("unexpected completed file list: %+v", files)
	}
	if err := e.DeleteCompletedFile("../outside", files.Files[0].Size, files.Files[0].ModifiedAt); err == nil {
		t.Fatal("expected path traversal rejection")
	}
	if err := e.DeleteCompletedFile("segment-001.mp4", files.Files[0].Size, files.Files[0].ModifiedAt); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filePath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("completed file still exists: %v", err)
	}
}

func TestChannelConfigUsesTwentyMinuteDefaultButAllowsExplicitDisable(t *testing.T) {
	defaulted, err := decodeChannelConfig(`{"username":"default"}`, 20)
	if err != nil {
		t.Fatal(err)
	}
	if defaulted.MaxDuration != 20 {
		t.Fatalf("default max duration = %d, want 20", defaulted.MaxDuration)
	}

	disabled, err := decodeChannelConfig(`{"username":"disabled","max_duration":0}`, 20)
	if err != nil {
		t.Fatal(err)
	}
	if disabled.MaxDuration != 0 {
		t.Fatalf("explicit zero max duration = %d, want 0", disabled.MaxDuration)
	}

	if _, err := decodeChannelConfig(`{"username":"invalid","max_duration":-1}`, 20); err == nil {
		t.Fatal("expected negative segment duration to be rejected")
	}
}

func TestEngineAllowsOnlyOneLiveInstanceAndRecoversInterruptedFiles(t *testing.T) {
	root := t.TempDir()
	active := filepath.Join(root, "interrupted.ts")
	if err := os.WriteFile(active, []byte("partial-segment"), 0600); err != nil {
		t.Fatal(err)
	}

	e, err := NewEngine(`{"recording_root":"` + root + `"}`)
	if err != nil {
		t.Fatal(err)
	}
	defer e.Close()

	var recovered completedFileEnvelope
	if err := json.Unmarshal([]byte(e.GetRecoveryFilesJSON()), &recovered); err != nil {
		t.Fatal(err)
	}
	if recovered.Version != apiVersion || len(recovered.Files) != 1 || recovered.Files[0].Name != "interrupted.ts" {
		t.Fatalf("unexpected recovery listing: %+v", recovered)
	}
	if _, err := os.Stat(active); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("stale file was not moved: %v", err)
	}

	secondRoot := t.TempDir()
	if _, err := NewEngine(`{"recording_root":"` + secondRoot + `"}`); !errors.Is(err, errEngineAlreadyExists) {
		t.Fatalf("second engine creation error = %v, want errEngineAlreadyExists", err)
	}
	if err := e.DeleteRecoveryFile(recovered.Files[0].Name, recovered.Files[0].Size, recovered.Files[0].ModifiedAt); err != nil {
		t.Fatal(err)
	}
}

func TestEngineIsolatedServiceProfilesAndRecoveryBridge(t *testing.T) {
	root := t.TempDir()
	configJSON := `{
		"recording_root":"` + root + `",
		"chaturbate_cookies":"cb_cookie=supersecretcb",
		"chaturbate_user_agent":"CB-Agent/1.0",
		"stripchat_cookies":"sc_cookie=supersecretsc",
		"stripchat_user_agent":"SC-Agent/2.0",
		"stripchat_domain":"https://stripchat.com/"
	}`
	e, err := NewEngine(configJSON)
	if err != nil {
		t.Fatal(err)
	}
	defer e.Close()

	if e.config.EffectiveChaturbateCookies() != "cb_cookie=supersecretcb" {
		t.Fatal("Chaturbate cookies missing")
	}
	if e.config.EffectiveStripchatCookies() != "sc_cookie=supersecretsc" {
		t.Fatal("Stripchat cookies missing")
	}
	if e.config.EffectiveStripchatUserAgent() != "SC-Agent/2.0" {
		t.Fatal("Stripchat UA missing")
	}
	sessionJSON := `{"stripchat":[{"source_url":"https://stripchat.com/","set_cookie_info":"sid=transient-test; Path=/; Secure; HttpOnly"}],"chaturbate":[]}`
	if err := e.UpdateBrowserSessionCookiesJSON(sessionJSON); err != nil {
		t.Fatalf("browser session update failed: %v", err)
	}
	if snapshots := e.config.BrowserSessions.Snapshot("stripchat"); len(snapshots) != 1 {
		t.Fatal("browser session snapshot was not retained in memory")
	}
	if snapshots := e.config.BrowserSessions.Snapshot("chaturbate"); len(snapshots) != 0 {
		t.Fatal("empty Chaturbate session update was not applied")
	}
	if err := e.UpdateBrowserSessionCookiesJSON(`{}`); err != nil {
		t.Fatalf("clearing browser session snapshots failed: %v", err)
	}
	if snapshots := e.config.BrowserSessions.Snapshot("stripchat"); len(snapshots) != 0 {
		t.Fatal("empty update did not clear stale Stripchat snapshots")
	}

	if err := e.AddChannel(`{"username":"scdemo","site":"stripchat","is_paused":true}`); err != nil {
		t.Fatal(err)
	}
	snapshot := e.GetSnapshotJSON()
	for _, secret := range []string{"supersecretcb", "supersecretsc"} {
		if strings.Contains(snapshot, secret) {
			t.Fatalf("snapshot leaked %q", secret)
		}
	}

	// Reject Chaturbate browser recovery submissions.
	if err := e.SubmitBrowserRecoveryJSON(`{"site":"chaturbate","username":"demo","playlist_url":"https://media-hls.doppiocdn.net/x.m3u8"}`); err == nil {
		t.Fatal("expected Chaturbate recovery submission to be rejected")
	}
	// Accept valid Stripchat browser recovery submission.
	if err := e.SubmitBrowserRecoveryJSON(`{"site":"stripchat","username":"scdemo","playlist_url":"https://media-hls.doppiocdn.net/b-hls-01/1/1.m3u8?playlistType=lowLatency","request_context":{"top_level_url":"https://stripchat.com/scdemo","referer":"https://stripchat.com/scdemo","user_agent":"SC-WebView-Test","allow_third_party_cookies":true,"cookies":[{"source_url":"https://media-hls.doppiocdn.net/b-hls-01/1/1.m3u8","set_cookie_info":"media_session=private; Domain=.doppiocdn.net; Path=/b-hls-01/1; Secure; SameSite=None"}]}}`); err != nil {
		t.Fatalf("SubmitBrowserRecoveryJSON failed: %v", err)
	}
	if hint, ok := stripchat.GetBrowserRecovery("scdemo"); !ok || hint.RequestContext.UserAgent != "SC-WebView-Test" || len(hint.RequestContext.Cookies) != 1 {
		t.Fatalf("browser recovery request context did not traverse the existing bridge")
	}
}
