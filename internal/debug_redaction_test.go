package internal

import (
	"io"
	"os"
	"strings"
	"testing"

	"github.com/HeapOfChaos/goondvr/entity"
)

func captureParseFailureOutput(t *testing.T, fn func()) string {
	t.Helper()
	original := os.Stdout
	reader, writer, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	os.Stdout = writer
	fn()
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	os.Stdout = original
	output, err := io.ReadAll(reader)
	_ = reader.Close()
	if err != nil {
		t.Fatal(err)
	}
	return string(output)
}

func TestSanitizeDebugURLRemovesCredentialsAndQuery(t *testing.T) {
	got := SanitizeDebugURL("https://user:pass@media.example/live.m3u8?pkey=secret&token=secret#fragment")
	if strings.Contains(got, "user") || strings.Contains(got, "pass") ||
		strings.Contains(got, "pkey") || strings.Contains(got, "token") ||
		strings.Contains(got, "secret") || strings.Contains(got, "fragment") {
		t.Fatalf("debug URL retained sensitive components: %q", got)
	}
	if got != "https://media.example/live.m3u8" {
		t.Fatalf("unexpected sanitized URL: %q", got)
	}
}

func TestDumpParseFailureNeverPrintsResponseBody(t *testing.T) {
	const secret = "account-session-secret-marker"
	output := captureParseFailureOutput(t, func() {
		DumpParseFailure("test response", "response prefix "+secret, &entity.Config{Debug: true})
	})
	if strings.Contains(output, secret) || strings.Contains(output, "response prefix") {
		t.Fatalf("parse diagnostics exposed response content: %q", output)
	}
	if !strings.Contains(output, "body_len=") || !strings.Contains(output, "omitted") {
		t.Fatalf("parse diagnostics missing safe metadata: %q", output)
	}
}

func TestDumpParseFailureRemainsSilentWithoutDebug(t *testing.T) {
	output := captureParseFailureOutput(t, func() {
		DumpParseFailure("test response", "private response", &entity.Config{Debug: false})
	})
	if output != "" {
		t.Fatalf("debug-disabled parse diagnostics wrote output: %q", output)
	}
}
