//go:build android

package channel

import "fmt"

// Android recording output remains usable without a bundled FFmpeg executable.
// Optional desktop post-processing is deliberately unavailable in this build.
func (ch *Channel) runFFmpegFinalizer(string) (string, error) {
	return "", fmt.Errorf("FFmpeg finalization is not supported on Android")
}
