# FFmpeg Android integration

KiwaCapture uses the LGPL `dev.ffmpegkit-maintained:ffmpeg-kit-min:8.1.9` Android package.

## Pinned binary provenance

- FFmpegKit Maintained 8.1 line, package version 8.1.9.
- The published `min` AAR is built from repository revision `469e560` and pins upstream FFmpeg `n8.1.3`.
- Published ARM64 + x86_64 AAR size: 17,140,030 bytes (the APK packages only the app configured ARM64 ABI).
- Android NDK: `27.2.12479018` (r27c).
- The project publishes the corresponding source revision and build metadata; the AAR can be inspected for `assets/ffmpeg-kit-build.properties`.
- This is a third-party continuation of FFmpegKit, not an official binary distribution by the FFmpeg project.

The 8.1.9 release updates the FFmpeg source from n8.1.2 (used by 8.1.7) to n8.1.3. This is a targeted maintenance/security update; it does not require a newer Android OS. KiwaCapture minimum Android version remains unchanged.

## Usage in KiwaCapture

- The `min` variant avoids optional external codec bundles and GPL encoders.
- Release APKs are ARM64-only, matching the supported Android engine ABI.
- Completed `.mp4` (fragmented MP4) and `.ts` recordings are remuxed to `.mkv` during export.
- Audio and video streams are copied (`-c copy`); this is not a transcode and does not reduce quality or require a software video encoder.
- FFprobe must confirm a positive duration and at least one video stream before the MKV is exported.
- The original staging file is kept if remuxing, probing, copying, or SHA-256 verification fails.
- Remuxing uses a temporary file and checks free space first; allow roughly one extra recording-sized file plus 64 MB while exporting.
- Existing MKV files are exported unchanged.

The native FFmpeg dependency is supplied by Maven Central and carries its LGPL-3.0 license and third-party notices. No GPL variant is used.

## References

- [FFmpegKit Maintained repository](https://github.com/ffmpegkit-maintained/ffmpeg)
- [Corresponding source and published AAR provenance](https://github.com/ffmpegkit-maintained/ffmpeg/blob/main/docs/CORRESPONDING-SOURCE.md)
- [Patch notes and security fixes](https://github.com/ffmpegkit-maintained/ffmpeg/blob/main/docs/PATCH-NOTES.md)
