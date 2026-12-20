package internal

import "testing"

func TestCreateTransportDoesNotDisableTLSVerification(t *testing.T) {
	transport := CreateTransport()
	defer transport.CloseIdleConnections()

	if transport.TLSClientConfig != nil && transport.TLSClientConfig.InsecureSkipVerify {
		t.Fatal("CreateTransport must not disable TLS certificate verification")
	}
}
