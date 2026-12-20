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
