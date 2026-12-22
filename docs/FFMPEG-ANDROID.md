# FFmpeg Android integration

KiwaCapture uses the LGPL `dev.ffmpegkit-maintained:ffmpeg-kit-min:8.1.7` Android package.

- The `min` variant avoids optional external codec bundles and GPL encoders.
- Release APKs are ARM64-only, matching the supported Android engine ABI.
- Completed `.mp4` (fragmented MP4) and `.ts` recordings are remuxed to `.mkv` during export.
- Audio and video streams are copied (`-c copy`); this is not a transcode and does not reduce quality or require a software video encoder.
- FFprobe must confirm a positive duration and at least one video stream before the MKV is exported.
- The original staging file is kept if remuxing, probing, copying, or SHA-256 verification fails.
- Remuxing uses a temporary file and checks free space first; allow roughly one extra recording-sized file plus 64 MB while exporting.
- Existing MKV files are exported unchanged.

The native FFmpeg dependency is supplied by Maven Central and carries its LGPL-3.0 license and third-party notices. No GPL variant is used.
