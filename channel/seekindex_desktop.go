//go:build !android

package channel

import "github.com/HeapOfChaos/goondvr/chaturbate"

// Desktop builds retain the custom fragmented-MP4 seek index when FFmpeg
// finalization is disabled.
func buildMP4SeekIndex(filename string) error {
	return chaturbate.BuildSeekIndex(filename)
}
