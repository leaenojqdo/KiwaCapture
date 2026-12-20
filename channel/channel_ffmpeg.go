//go:build !android

package channel

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

func (ch *Channel) runFFmpegFinalizer(filename string) (string, error) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		return "", fmt.Errorf("ffmpeg not found in PATH")
	}

	outExt := finalOutputExt(ch, filename)
	finalPath := finalOutputPath(ch, filename)
	tempOutput := strings.TrimSuffix(filename, filepath.Ext(filename)) + ".finalizing" + outExt
	_ = os.Remove(tempOutput)

	args := []string{"-nostdin", "-y", "-i", filename}
	switch ch.GlobalConfig.FinalizeMode {
	case "remux":
		args = append(args, "-c", "copy")
		if outExt == ".mp4" {
			args = append(args, "-movflags", "+faststart")
		}
	case "transcode":
		encoder := strings.TrimSpace(ch.GlobalConfig.FFmpegEncoder)
		if encoder == "" {
			encoder = "libx264"
		}
		args = append(args, "-c:v", encoder)
		args = append(args, qualityArgsForEncoder(encoder, ch.GlobalConfig.FFmpegQuality)...)
		if preset := strings.TrimSpace(ch.GlobalConfig.FFmpegPreset); preset != "" {
			args = append(args, "-preset", preset)
		}
		args = append(args, "-c:a", "copy")
		if outExt == ".mp4" {
			args = append(args, "-movflags", "+faststart")
		}
	default:
		return "", fmt.Errorf("unsupported finalization mode %q", ch.GlobalConfig.FinalizeMode)
	}
	args = append(args, tempOutput)

	ch.Info("running ffmpeg %s for `%s`", ch.GlobalConfig.FinalizeMode, filepath.Base(filename))
	cmd := exec.Command("ffmpeg", args...)
	outputBytes, err := cmd.CombinedOutput()
	if err != nil {
		_ = os.Remove(tempOutput)
		msg := strings.TrimSpace(string(outputBytes))
		if msg == "" {
			msg = err.Error()
		}
		return "", fmt.Errorf("%s", msg)
	}
	if err := installFinalizedOutput(tempOutput, filename, finalPath); err != nil {
		_ = os.Remove(tempOutput)
		return "", fmt.Errorf("install finalized output: %w", err)
	}
	return finalPath, nil
}

func qualityArgsForEncoder(encoder string, quality int) []string {
	if quality <= 0 {
		quality = 23
	}
	lower := strings.ToLower(strings.TrimSpace(encoder))
	switch {
	case strings.Contains(lower, "nvenc"):
		return []string{"-cq", fmt.Sprintf("%d", quality)}
	case strings.Contains(lower, "qsv"), strings.Contains(lower, "vaapi"), strings.Contains(lower, "amf"):
		return []string{"-global_quality", fmt.Sprintf("%d", quality)}
	default:
		return []string{"-crf", fmt.Sprintf("%d", quality)}
	}
}
