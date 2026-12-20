package manager

import (
	"context"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/server"
)

func TestManagerShutdownStopsBackgroundLoopsAndIsIdempotent(t *testing.T) {
	previousConfig := server.Config
	server.Config = &entity.Config{Username: "manager-shutdown-test"}
	t.Cleanup(func() { server.Config = previousConfig })

	m, err := New()
	if err != nil { t.Fatal(err) }
	m.Shutdown()
	if m.ctx == nil || m.ctx.Err() != context.Canceled {
		t.Fatalf("manager context was not cancelled: %v", m.ctx)
	}
	m.Shutdown()
	m.backgroundWG.Wait()
}
