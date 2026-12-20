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

func TestReqUsesInjectedConfigWithoutGlobalConfig(t *testing.T) {
	previousConfig := server.Config
	server.Config = nil
	t.Cleanup(func() { server.Config = previousConfig })

	cfg := &entity.Config{
		Domain:   "https://example.test/",
		Cookies:  "session=secret-value",
		UserAgent: "KiwaCapture-Test",
	}
	req := NewReq(cfg)
	httpReq, cancel, err := req.CreateRequest(context.Background(), "https://example.test/api/chatvideocontext/sample/")
	if err != nil { t.Fatal(err) }
	defer cancel()

	if got := httpReq.Header.Get("User-Agent"); got != cfg.UserAgent {
		t.Fatalf("User-Agent = %q, want %q", got, cfg.UserAgent)
	}
	if got := httpReq.Header.Get("Cookie"); got != cfg.Cookies {
		t.Fatalf("Cookie = %q, want configured cookie", got)
	}
	if got := httpReq.Header.Get("Referer"); got != "https://example.test/sample/" {
		t.Fatalf("Referer = %q, want derived channel referer", got)
	}
}
