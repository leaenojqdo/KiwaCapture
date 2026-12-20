package internal

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
	"github.com/HeapOfChaos/goondvr/server"
)

func TestCreateTransportDoesNotDisableTLSVerification(t *testing.T) {
	transport := CreateTransport()
	defer transport.CloseIdleConnections()

	if transport.TLSClientConfig != nil && transport.TLSClientConfig.InsecureSkipVerify {
		t.Fatal("CreateTransport must not disable TLS certificate verification")
	}
}

func TestHTTP403IsNotClassifiedAsPrivateStream(t *testing.T) {
	previousConfig := server.Config
	server.Config = &entity.Config{}
	t.Cleanup(func() { server.Config = previousConfig })

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusForbidden)
		_, _ = w.Write([]byte("ordinary access denied"))
	}))
	defer srv.Close()

	req := &Req{client: srv.Client()}
	if _, err := req.GetBytes(context.Background(), srv.URL); !errors.Is(err, ErrHTTPForbidden) || errors.Is(err, ErrPrivateStream) {
		t.Fatalf("GetBytes HTTP 403 classification = %v", err)
	}

	httpReq, cancel, err := req.CreateRequest(context.Background(), srv.URL)
	if err != nil { t.Fatal(err) }
	defer cancel()
	if _, err := req.DoRequest(httpReq); !errors.Is(err, ErrHTTPForbidden) || errors.Is(err, ErrPrivateStream) {
		t.Fatalf("DoRequest HTTP 403 classification = %v", err)
	}
}
