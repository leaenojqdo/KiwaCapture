# KiwaCapture

**KiwaCapture is an Android-focused livestream recording project built from the GoondVR codebase.**

The goal is to turn the existing recording engine into a native Android application with a compact interface, reliable background operation, safe storage handling, and a clear path for maintaining the platform integrations as upstream changes.

> [!WARNING]
> **Work in progress — not ready for everyday use.** The current repository still contains the inherited GoondVR desktop/server implementation. The Android application, native bridge, Android storage integration, and background recording service are not yet complete. There is no stable Android APK release at this stage.

## Project direction

KiwaCapture is being developed around two cooperating layers:

- **Go recording engine:** platform detection, stream metadata, playlist handling, segment downloading, recording lifecycle, retries, and media finalization.
- **Native Android application:** Kotlin UI, channel management, Android permissions, foreground service, notifications, storage access, and secure settings.

The preferred approach is to preserve and isolate the reusable Go engine behind a small, stable API. The Android app will communicate with that API through a native bridge if the compatibility and lifecycle tests prove reliable. The bridge technology is still being evaluated; no decision to use `gomobile bind` is final until a real Android build and device test succeed.

## Planned Android targets

| Area | Direction |
| --- | --- |
| Minimum Android version | Android 11 (API 30) |
| Primary ABI | ARM64 (`arm64-v8a`) |
| Application language | Kotlin |
| UI | Native Android UI, designed for phones |
| Recording engine | Existing Go code, subject to refactoring and compatibility testing |
| Recording modes | Automatic monitoring and manual recording |
| Channels | Add, edit, pause, resume, disable, and remove |
| Storage | User-selected folder through Android Storage Access Framework |
| Default folder | `Movies/KiwaCapture/` |
| Background operation | User-started foreground service with persistent notification |
| Reliability | Bounded concurrency, retry backoff, recovery, and incomplete-file handling |

These are project goals, not claims about features already implemented.

## Planned features

### Channel management

- Manage multiple channels and supported platforms.
- Enable or disable individual channels without deleting their configuration.
- Start and stop recordings manually.
- Monitor enabled channels automatically.
- Configure polling intervals and recording limits.
- Show useful states such as offline, live, recording, retrying, paused, and error.

### Recording and files

- Save recordings to a folder selected by the user.
- Use `Movies/KiwaCapture/` as the initial default location when available.
- Support user-selected storage, including removable storage exposed by Android's document picker.
- Split long recordings after a configurable duration or file-size limit.
- Distinguish completed recordings from active or incomplete files.
- Preserve original files if finalization or a move fails.

### Background reliability

- Keep monitoring and recording independent of the visible activity.
- Use an Android foreground service and a persistent notification while recording.
- Provide controls to pause or stop the service.
- Recover gracefully from transient network errors and interrupted recording sessions.
- Limit simultaneous work to avoid excessive memory, CPU, battery, and network use.

Android controls background execution. Battery-optimization exemptions and foreground services improve reliability, but no Android application can promise uninterrupted operation under every device, system, or vendor power-management policy.

### Security and privacy

- Store authentication material using Android Keystore-backed encryption.
- Avoid exposing cookies, tokens, and sensitive request data in logs.
- Validate TLS certificates and use secure network defaults.
- Validate output paths and storage destinations.
- Keep the Android interface separate from the inherited web server and CLI.
- Avoid unnecessary network polling and unbounded retries.

### Optional cloud workflow

A future integration with **KiwaSync** may allow users to:

1. Select completed recordings for upload.
2. Transfer them to a configured remote.
3. Verify the remote copy.
4. Remove the local copy only after verification succeeds.

KiwaCapture is intended to remain fully usable without KiwaSync.

## Current repository status

This repository currently starts from the GoondVR 4.0.1 source tree. Its inherited desktop/server components are being reviewed before they are separated or changed.

The current Go code includes:

- Chaturbate and Stripchat platform integrations.
- Channel monitoring and recording lifecycle management.
- HLS and low-latency HLS playlist/segment handling.
- Recording segmentation by duration and file size.
- Optional FFmpeg-based finalization.
- A Gin web interface, CLI entry point, and browser-helper functionality inherited from the upstream project.

Those inherited components are not equivalent to a finished Android implementation. Some platform and media-delivery behavior may change independently of KiwaCapture, so compatibility must be tested rather than assumed.

## Development roadmap

- [ ] Audit the inherited source, dependencies, license notices, and upstream changes.
- [ ] Reproduce and fix known recording and platform-integration failures.
- [ ] Separate the recording engine from the web UI, CLI, and desktop browser helper.
- [ ] Define a small, testable Go-to-Android API.
- [ ] Build a proof-of-concept Android library and verify it on ARM64.
- [ ] Implement the native Android application and channel management.
- [ ] Add Android storage access, foreground recording, notifications, and recovery.
- [ ] Add configurable recording segmentation and completed-file states.
- [ ] Add automated tests and repeatable release builds.
- [ ] Evaluate optional KiwaSync integration.

## Upstream project and attribution

KiwaCapture is derived from [GoondVR](https://github.com/HeapOfChaos/goondvr), which in turn includes work from the archived [TeaCat/chaturbate-dvr](https://github.com/teacat/chaturbate-dvr) project.

The inherited source is distributed under the MIT License. The original copyright and license notices are retained in [LICENSE](LICENSE). Please review the license and attribution requirements before redistributing modified source or binaries.

## Disclaimer

KiwaCapture is an independent, community-developed project and is not affiliated with, endorsed by, or sponsored by Chaturbate, Stripchat, or the upstream GoondVR maintainers.

Users are responsible for complying with the applicable laws, platform terms, and content rights in their jurisdiction. Use the application only for content you are authorized to access and record.
