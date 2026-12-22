//go:build android

package channel

// Android exports completed recordings through FFmpeg remuxing to MKV.
// Do not mutate the source fMP4 with a custom MP4 seek index first.
func buildMP4SeekIndex(string) error {
	return nil
}
