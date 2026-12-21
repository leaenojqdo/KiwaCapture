package channel

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func writeTestFile(t *testing.T, path, content string) {
	t.Helper()
	if err := os.WriteFile(path, []byte(content), 0600); err != nil { t.Fatal(err) }
}

func readTestFile(t *testing.T, path string) string {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil { t.Fatal(err) }
	return string(b)
}

func TestReplaceFilePreservingOriginalReplacesExistingOutput(t *testing.T) {
	dir := t.TempDir()
	source := filepath.Join(dir, "recording.finalizing.mp4")
	target := filepath.Join(dir, "recording.mp4")
	writeTestFile(t, source, "processed media")
	writeTestFile(t, target, "original recording")
	if err := validateFinalizedOutput(source); err != nil { t.Fatal(err) }
	if err := replaceFilePreservingOriginal(source, target); err != nil { t.Fatal(err) }
	if got := readTestFile(t, target); got != "processed media" { t.Fatalf("target = %q", got) }
	if _, err := os.Stat(source); !errors.Is(err, os.ErrNotExist) { t.Fatalf("temporary output still exists: %v", err) }
}

func TestValidateFinalizedOutputRejectsEmptyFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "empty.mp4")
	writeTestFile(t, path, "")
	if err := validateFinalizedOutput(path); err == nil || !strings.Contains(err.Error(), "empty") { t.Fatalf("got %v", err) }
}

func TestReplaceFilePreservingOriginalRestoresOriginalOnInstallFailure(t *testing.T) {
	dir := t.TempDir()
	source := filepath.Join(dir, "recording.finalizing.mp4")
	target := filepath.Join(dir, "recording.mp4")
	writeTestFile(t, source, "processed media")
	writeTestFile(t, target, "original recording")
	calls := 0
	rename := func(oldPath, newPath string) error {
		calls++
		if calls == 2 { return errors.New("simulated install failure") }
		return os.Rename(oldPath, newPath)
	}
	err := replaceFilePreservingOriginalWithRename(source, target, rename)
	if err == nil || !strings.Contains(err.Error(), "restored") { t.Fatalf("got %v", err) }
	if got := readTestFile(t, target); got != "original recording" { t.Fatalf("original not restored: %q", got) }
	if _, err := os.Stat(source); !errors.Is(err, os.ErrNotExist) { t.Fatalf("temporary output still exists: %v", err) }
}

func TestInstallFinalizedOutputDoesNotOverwriteDifferentExistingFile(t *testing.T) {
	dir := t.TempDir()
	input := filepath.Join(dir, "recording.ts")
	temp := filepath.Join(dir, "recording.finalizing.mp4")
	target := filepath.Join(dir, "recording.mp4")
	writeTestFile(t, input, "original source")
	writeTestFile(t, temp, "new processed output")
	writeTestFile(t, target, "previous completed recording")

	err := installFinalizedOutput(temp, input, target)
	if err == nil || !strings.Contains(err.Error(), "already exists") {
		t.Fatalf("expected existing-destination error, got %v", err)
	}
	if got := readTestFile(t, target); got != "previous completed recording" {
		t.Fatalf("existing completed file was changed: %q", got)
	}
	if got := readTestFile(t, input); got != "original source" {
		t.Fatalf("source recording was changed: %q", got)
	}
}


func TestMoveRecordingToDirReturnsPathThatCanBeValidated(t *testing.T) {
	root := t.TempDir()
	completed := filepath.Join(root, "completed")
	source := filepath.Join(root, "recording.mp4")
	writeTestFile(t, source, "fragmented mp4 bytes")

	moved, err := moveRecordingToDir(source, root, completed)
	if err != nil {
		t.Fatalf("moveRecordingToDir: %v", err)
	}
	if moved != filepath.Join(completed, "recording.mp4") {
		t.Fatalf("moved path = %q", moved)
	}
	if err := validateFinalizedOutput(moved); err != nil {
		t.Fatalf("moved output should validate at its new path: %v", err)
	}
	if _, err := os.Stat(source); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("source should no longer exist after move: %v", err)
	}
}
