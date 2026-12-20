package channel

import (
	"context"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
)

func TestWithCancelHonorsPauseBeforeMonitorStarts(t *testing.T) {
	ch := &Channel{
		Config:      &entity.ChannelConfig{IsPaused: true},
		CancelFunc:  func() {},
		monitorRunning: true,
	}
	ctx, cancel := ch.WithCancel(context.Background())
	defer cancel()
	if ctx.Err() == nil {
		t.Fatal("monitor context must already be cancelled when the channel was paused before startup")
	}
}

type fakeChannelHost struct{}

func (fakeChannelHost) Publish(entity.Event, *entity.ChannelInfo) {}
func (fakeChannelHost) SaveConfig() error { return nil }
func (fakeChannelHost) ReportCFBlock(string) {}
func (fakeChannelHost) ResetCFBlock(string) {}
func (fakeChannelHost) Notify(string, string, string) {}
func (fakeChannelHost) ResetNotificationCooldown(string) {}

func TestNewUsesInjectedRuntimeConfigAndHost(t *testing.T) {
	global := &entity.Config{Domain: "https://example.test/", Debug: true}
	host := fakeChannelHost{}
	ch := New(&entity.ChannelConfig{Username: "sample", Site: "chaturbate"}, global, host)
	defer ch.stopPublisher()

	if ch.GlobalConfig != global {
		t.Fatal("channel did not retain the injected runtime config")
	}
	if ch.host != host {
		t.Fatal("channel did not retain the injected host")
	}
	if info := ch.ExportInfo(); info.GlobalConfig != global || info.SiteDomain != global.Domain {
		t.Fatalf("export did not use injected runtime config: %+v", info)
	}
}

func TestStopPreventsAQueuedResumeFromRestartingChannel(t *testing.T) {
	ch := New(&entity.ChannelConfig{Username: "stopped", Site: "chaturbate"}, &entity.Config{}, fakeChannelHost{})
	ch.Stop()
	if _, ok := ch.requestMonitorStart(); ok {
		t.Fatal("permanently stopped channel must not start another monitor")
	}
}

func TestPauseInvalidatesQueuedResumeGeneration(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	ch := New(&entity.ChannelConfig{Username: "queued", Site: "chaturbate"}, &entity.Config{}, fakeChannelHost{}, ctx)
	ch.Resume(60)
	ch.monitorMu.Lock()
	generation := ch.resumeGeneration
	ch.monitorMu.Unlock()

	ch.PauseAndWait()
	if _, ok := ch.requestMonitorStart(generation); ok {
		t.Fatal("a resume queued before Pause must not restart the channel")
	}
	cancel()
	ch.Stop()
}
