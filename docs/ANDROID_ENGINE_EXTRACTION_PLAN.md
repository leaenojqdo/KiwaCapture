# KiwaCapture — engine extraction audit and implementation plan

Status: architecture audit in progress. This document describes the inspected GoondVR-derived source and the intended Android engine boundary. It is not a claim that an Android engine or APK already exists.

## Product decision

KiwaCapture is a **local Android recorder**, distributed only as APKs through this GitHub repository. It is not a phone remote-control client for a GoondVR server running on a PC, and it is not intended for Google Play distribution.

The Android application will own the user experience, channel configuration, background execution, notifications, permissions, secure settings, and Android storage. The Go layer should own platform integration and the media acquisition/recording pipeline where it proves compatible with Android.

Target device baseline: Android 11 / API 30, ARM64 first. The application must also be designed so that Android 12+ background-start restrictions and Android 14+ foreground-service requirements are respected. GitHub-only distribution does not remove Android OS restrictions.

## Inspected repository shape

The current source tree is still a Go CLI + web server application. It has no Android Gradle application, no Android service, no gomobile-generated AAR, and no mobile bridge.

Current high-level packages:

- `channel/`: channel state, monitor lifecycle, recording loop, file writing, segmentation, finalization.
- `chaturbate/`: Chaturbate stream discovery and HLS/LL-HLS parsing/muxing helpers.
- `stripchat/`: Stripchat stream discovery and MOUFLON handling.
- `site/`: common platform interface and stream metadata.
- `internal/`: HTTP client, request headers, response classification, browser-assisted fetch helper, formatting and debug helpers.
- `entity/`: channel/global config and view-oriented channel information.
- `manager/`: channel collection, persistence, SSE/web publishing, disk monitoring, notifications and lifecycle coordination.
- `server/`: package-global `Config` and `Manager` variables/interfaces.
- `router/`, `router/view/`: Gin routes, HTML templates, HTMX/SSE web UI.
- `main.go`, `config/`: urfave/cli entry point and CLI flag conversion.
- `notifier/`: ntfy/Discord notifications tied to global server config.

The Go module path is still `github.com/HeapOfChaos/goondvr`. Do not rename it until all internal imports have been migrated together.

## What must be preserved as engine functionality

1. Platform adapters and their stream metadata contract.
2. Chaturbate and Stripchat discovery logic, subject to independent regression tests.
3. HLS and LL-HLS playlist parsing, segment ordering, retries and media muxing.
4. Recording lifecycle: offline/live transitions, cancellation, pause/resume, stop, retry/backoff.
5. Safe segment writing and duration/size-based rotation.
6. A reliable distinction between active, closed, finalizing, completed and failed/incomplete files.
7. Bounded logs/events and a snapshot of each channel's state.
8. Configurable, conservative polling and concurrency limits.
9. Cookie and user-agent configuration where supported, with strict secret handling and TLS verification.
10. Deterministic shutdown that cancels all goroutines and waits for open files/finalization jobs.

Do not discard the current platform parsers or muxer merely because they are difficult to test. Their behavior is the valuable part of the inherited code.

## Desktop-only functionality to remove from the Android product

The following should not be dependencies of the final Android engine/application:

- CLI entry point and urfave/cli flags.
- Gin HTTP server, HTML templates, HTMX and SSE browser dashboard.
- Remote browser-helper HTTP server.
- Local Chromium automation, Chromium profile management and browser bootstrap. The desktop implementation is excluded from Android builds; Android exposes explicit unsupported-browser errors instead of trying to execute Chromium.
- Docker image and Docker Compose setup.
- Desktop-only disk reporting and desktop notification backends (replace with Android-native notification/event interfaces).
- FFmpeg subprocess invocation as a mandatory runtime dependency.

Keep the original license and attribution. Deleting these components from the Android branch does not authorize removing upstream copyright notices.

## Critical coupling discovered

### 1. Package-global configuration and manager

`server.Config` and `server.Manager` are package globals used by channel, Chaturbate, Stripchat, notifier and manager code. This prevents clean engine instances and makes unit tests depend on shared mutable process state.

The engine refactor must replace these globals with explicit dependencies/configuration. Do not solve this by exposing Go package globals directly to Kotlin.

### 2. Channel publishing is HTML/SSE-specific

`channel.Channel.Publisher` currently calls `server.Manager.Publish`. `manager.Manager.Publish` renders HTML templates in three display modes and publishes SSE events. Android needs structured, versioned JSON events/snapshots, not HTML fragments.

Introduce a small event sink interface and an Android-facing bounded event queue. Keep the web publisher only in a desktop adapter until it is removed from the Android product.

### 3. Manager has no complete lifecycle

`manager.New` starts a disk-monitor goroutine and an SSE heartbeat goroutine. The heartbeat loop is a `for range ticker.C` with no cancellation path. A reusable engine needs a root context, cancellation, wait groups, idempotent `Close`, and deterministic shutdown.

Channel monitor work also performs `FetchLastBroadcast(context.Background(), ...)` before using its cancellable monitor context. That request can outlive a stop request until its timeout. All monitor work must descend from the engine root context.

### 4. Persistence assumes desktop working-directory paths

The manager hardcodes `./conf/settings.json` and `./conf/channels.json`. Android must not depend on the current working directory or use those files as the source of truth. Kotlin/Android should own durable channel preferences (Room or another transactional store) and pass validated configuration to the engine. Go should not persist Android SAF `content://` URIs as filesystem paths.

### 5. Recording output assumes ordinary filesystem paths

`channel/channel_file.go` uses `os.MkdirAll`, `os.OpenFile`, `os.Stat`, `os.Rename` and `os.Remove`. SAF document URIs are not normal paths. The Android integration needs a private app-specific staging directory or a deliberate file-descriptor/output-sink abstraction. The first safe implementation should write closed segments to private staging, then let Kotlin copy them to MediaStore/SAF, verify the destination, and only then remove staging data.

Default user-visible destination: `Movies/KiwaCapture/`. The user must be able to choose another document-tree folder, including removable storage where Android exposes it.

### 6. Browser helper is not an Android fallback

`internal/browser_fetch.go` and the browser helper require desktop Chromium/remote-helper infrastructure. They must be excluded from the Android runtime. Direct HTTP platform adapters should report unsupported/challenged responses honestly; do not silently invoke a desktop browser dependency or promise that DNS changes bypass a platform/CDN HTTP 403.

### 7. Android browser boundary

The desktop browser helper is now guarded by the `!android` build constraint. Android builds use a small stub that reports browser integration as unavailable; direct HTTP requests remain available. This prevents the Android engine dependency graph from compiling desktop Chromium process-management code. It does not solve platform challenges or claim to bypass access controls. The Chaturbate/Stripchat adapters still need their global configuration dependencies removed, and the Android-native WebView/HTTP strategy must be decided by the application layer.

### 8. FFmpeg finalization can destroy the original

The current `runFFmpegFinalizer` creates a temporary output, but when the computed final path equals the input path it removes the original before renaming the temporary output into place. If the rename fails, the original recording is lost. It also accepts a zero-length output after a nominally successful FFmpeg exit without checking it.

Before Android extraction, repair finalization so it validates the output and preserves the original until replacement is safely committed. Add tests for successful replacement, missing/empty output, FFmpeg failure, and replacement failure. Android should not require an FFmpeg executable: raw/fragmented output must remain usable, and any optional remux strategy must be explicitly supported and tested on-device.

### 9. Generic HTTP 403 is mislabeled as a private stream

Both `Req.GetBytes` and `Req.DoRequest` currently convert every HTTP 403 into `ErrPrivateStream`. A CDN or API denial does not prove that a room is private. This creates false status messages and obscures real platform/network failures.

Introduce a distinct access-denied/HTTP-status error. Only platform response data that positively identifies a private/hidden/password-protected state should map to those domain errors. Add tests for private-room payloads, generic 403, CDN 403, Cloudflare challenge and 404. A 403 fix must not be described as a way to bypass platform restrictions.

### 10. Concurrency/state safety needs tests

Several channel fields are read and written outside one consistent lock (for example online state, viewers, room metadata, stream timestamp and configuration flags). A race-oriented pass is required before running multiple monitors in a long-lived Android service. Add tests for pause/resume/stop races, monitor restart, stale segment callbacks, simultaneous finalization, and event delivery after close.

## Proposed engine boundary

Prefer a small Go package with a deliberately boring gomobile-compatible surface. Do not expose internal structs, maps, channels, callbacks, filesystem handles, or platform-specific types.

Candidate API (names can change after the implementation is validated):

- `NewEngine(configJSON string) (*Engine, error)`
- `(e *Engine) Start() error`
- `(e *Engine) AddChannel(channelJSON string) error`
- `(e *Engine) UpdateChannel(channelJSON string) error`
- `(e *Engine) SetChannelEnabled(channelID string, enabled bool) error`
- `(e *Engine) StartRecording(channelID string) error`
- `(e *Engine) StopRecording(channelID string) error`
- `(e *Engine) RemoveChannel(channelID string) error`
- `(e *Engine) GetSnapshotJSON() string`
- `(e *Engine) DrainEventsJSON() string`
- `(e *Engine) Close() error`

The facade should accept and return JSON strings plus primitive values/errors only. JSON schemas must be versioned. Event polling must be bounded and low-frequency; events should coalesce state updates rather than enqueue every media segment.

The engine must have one explicit owner for lifecycle and must reject calls after `Close`. The first Android integration may use exactly one engine instance per application process. This is preferable to pretending the existing global-based code supports multiple independent engine instances.

## Gomobile decision

Do not rewrite the entire Go engine in Kotlin as the first move. The platform adapters and HLS/LL-HLS media code are complex and retaining them reduces maintenance drift.

Prototype in this order:

1. Remove global dependencies and desktop-only dependencies from the engine dependency graph.
2. Add a small facade that uses only gomobile-supported types.
3. Run Go unit tests and race tests.
4. Build an AAR for Android ARM64 and inspect the generated Java API.
5. Add a minimal Kotlin instrumentation/smoke test that starts, snapshots, adds/removes a test channel and closes the engine.
6. Verify on a physical Android 11 ARM64 device, including cancellation and sustained memory behavior.
7. If gomobile fails because of a specific unsupported API or build constraint, simplify the facade. If the engine compiles but gomobile binding itself remains unsuitable, test a JNI/shared-library bridge before considering a Kotlin rewrite.

Gomobile is a proof-of-concept decision, not a guaranteed solution. Keep the facade small and replaceable.

## Android application responsibilities

- Native Kotlin application, designed for phones, minimum Android 11 / API 30, ARM64 first.
- Native channel list and per-channel detail/log screens.
- Add/edit/enable/disable/remove channels.
- Automatic monitoring and explicit manual recording controls.
- Clear states: offline, online, recording, paused, retrying, finalizing, completed, failed/incomplete.
- Background recording owned by a user-started foreground service with a persistent notification and explicit stop action.
- Explain battery optimization and offer the system settings shortcut, but never claim that unrestricted battery mode overrides Android's foreground-service limits.
- Android 13+ notification permission handling.
- Android 14+ foreground-service type/permission handling and Android 15+ time limits where applicable. Choose the service type from the actual work and target SDK; do not label it `specialUse` as a shortcut.
- Private staging storage and verified export to `Movies/KiwaCapture/` or a SAF folder chosen by the user.
- Configurable segment duration (example default: 20 minutes) and optional size cap. A segment becomes completed only after the writer closes it and any supported finalization/verification finishes.
- Recover incomplete segments after process death without presenting them as completed.
- Bounded concurrency, low-frequency polling with jitter/backoff, bounded logs, thumbnail caching, and no tight UI polling.
- Secrets such as cookies/tokens encrypted using Android Keystore-backed storage; never log them.
- Optional DNS resolver setting only as a connectivity preference, not a method to evade HTTP/CDN access controls.
- No mandatory cloud account, analytics, tracking SDK, ads, or remote control of a PC.
- Optional future KiwaSync integration: upload only completed recordings, verify remote size/hash, then delete local copy only after verification. KiwaCapture must remain fully usable without KiwaSync.

## Definition of done for the engine before handing off to AI Studio

- [ ] The engine no longer imports Gin, router/view, urfave/cli, or browser-helper code.
- [ ] The Android engine dependency graph contains no Chromium dependency and no required FFmpeg executable.
- [ ] No engine package relies on `server.Config` or `server.Manager` globals.
- [ ] Engine start/stop/close is context-aware, idempotent and leak-free.
- [ ] Chaturbate and Stripchat adapters have isolated HTTP/parser tests with representative fixtures.
- [ ] HLS/LL-HLS parsing, muxing and segment ordering have regression tests.
- [ ] HTTP 403 is not automatically labeled private.
- [ ] Finalization cannot delete the only copy of a recording on failure.
- [ ] File paths are confined to the engine staging root; user-selected SAF destinations are handled by Android code.
- [ ] Duration splitting, including a 20-minute setting, produces distinct closed segments with monotonic sequence numbers.
- [ ] Completed files are distinguishable from active and incomplete files.
- [ ] Tests include cancellation, retry/backoff, concurrent channels, race detection and shutdown.
- [x] gomobile ARM64 AAR build succeeds in CI; Kotlin/device integration remains outstanding.
- [ ] A physical Android 11+ device smoke test confirms start, record, stop, export, process recovery and bounded resource use.

## Repository workflow

All refactoring is to happen on an isolated feature branch and be reviewed through a draft PR. Keep `main` untouched until the engine is demonstrably stable. Do not trigger GitHub Actions for every intermediate commit. Prefer local/static validation and a single deliberate CI run when the source is ready for a real build. A green documentation-only or compile-only workflow is not evidence that recording works on a phone.


## Additional repository findings (2026-12-20)

- The current `.github/workflows/release.yml` is still the inherited GoondVR release pipeline: it builds Linux/Windows/macOS desktop binaries and publishes the inherited Docker image. It does not build an Android APK or AAR. Do not trigger it for intermediate engine changes; the eventual Android release workflow must be designed separately and must not publish the upstream GoondVR Docker image.
- Upstream GoondVR PR #32 (`Community modifications`) contains an Android app, but it is a **remote controller for a GoondVR process running on a PC**, using a network pairing link and PC-side API. It is not a local Android recording engine and does not solve gomobile/SAF/background recording. It also includes a different product scope (Tailscale/PC management, presence detection and image-detection additions). Do not import it wholesale. Review individual crash-safety or test ideas only after comparing them against this local-recorder architecture.
- The existing source's release workflow and desktop-only packaging must be replaced only after the engine/application build path is proven. Keep license/attribution and do not silently retain Docker/desktop release steps in an Android-only release.



## Implementation checkpoint (2026-12-20)

A first implementation pass now exists on the isolated branch `refactor/android-engine-core-v2`. This is source preparation, not a verified Android release.

Implemented in source (not yet executed in CI at the time of this note):

- Added an `engine` package with a deliberately small exported API: `NewEngine(configJSON)`, `Start`, `AddChannel`, `UpdateChannel`, `SetChannelEnabled`, `StartRecording`, `StopRecording`, `RemoveChannel`, `GetSnapshotJSON`, `DrainEventsJSON`, `GetCompletedFilesJSON`, `DeleteCompletedFile`, and `Close`.
- The public facade uses JSON strings, booleans, and errors only. Its event/snapshot structs and the host adapter are unexported, so the binder does not need to expose channel internals or view-oriented structs.
- Engine config requires an absolute private `recording_root`. Channel output patterns are generated beneath that root; the engine defaults to 720p/30fps and a 20-minute segment duration when the channel request omits the duration. An explicit `max_duration: 0` disables time-based splitting.
- Completed recordings are moved into the private `completed/` staging directory by the existing channel finalizer. The facade lists closed files and accepts deletion by basename only; Android must copy to MediaStore/SAF and verify the destination before requesting deletion.
- Channel monitoring is bound to an engine-owned context. Permanent stop is distinguished from pause, and queued resume requests cannot restart a permanently stopped channel.
- Channel metadata snapshots now use a dedicated state lock; finalization state is included in the JSON snapshot.
- Desktop Chromium/browser-helper code is excluded from Android builds using build constraints. Android stubs keep direct HTTP available and report browser-dependent calls as unavailable.
- FFmpeg subprocess code is excluded from Android builds. Android finalization mode is forced to `none`; raw/fragmented recording output remains the supported path until an Android-native finalizer is separately tested.
- Chaturbate and Stripchat configuration is now passed through the request/config objects instead of `server.Config`. The HTTP client no longer reads `server.Config` at all.
- HTTP cookie/user-agent settings are passed into the request client; TLS verification remains enabled by the Go transport defaults.

Known remaining gaps before calling the engine complete:

- The MOUFLON key/player cache is still package-global. The first facade assumes one engine instance per process; this state should be moved into an engine-owned adapter before supporting multiple independent engines.
- Channel state has only had a first synchronization pass. Race testing is still required for pause/resume, monitor restart, metadata updates, segment writes, and finalization.
- The current channel writer still uses ordinary filesystem paths. Android must provide an app-private staging root; no SAF URI is passed into Go.
- Recovery of partial recordings after process death, active-file recovery policy, and explicit incomplete-file reporting are not implemented yet.
- The facade's completed-file handoff reports name/size/modified time; the Android layer must hash/verify its copied destination before calling `DeleteCompletedFile`.
- Chaturbate/Stripchat adapters still need representative HTTP/JSON/HLS fixtures and regression tests, including challenged/denied responses. No bypass behavior is promised.
- HLS/LL-HLS muxing has not been exhaustively regression-tested.
- CI validation passed on 2026-12-20 (run 50588800359): `go test ./...`, `go test -race ./engine ./channel ./chaturbate ./stripchat ./internal`, Android ARM64 cross-compilation, Android dependency-graph isolation, gomobile initialization, and ARM64 AAR binding/artifact upload. No physical-device test or APK build has been performed.
- The Android app, Gradle project, foreground service, notifications, Android Keystore integration, MediaStore/SAF exporter, and GitHub APK release workflow do not exist yet.

The next validation is integration of this AAR into the native Android application, followed by a physical-device test of monitoring, segment finalization, process-death recovery, MediaStore/SAF export, and foreground-service behavior.


## Recovery and stop/export guarantees

- The engine now enforces one live instance per process because the upstream MOUFLON key/player cache remains package-global. Cache state is reset when the engine is created and closed.
- On engine creation, regular files left directly in the private staging root are moved into a dedicated `recovery/` directory. They are never silently promoted to completed recordings or deleted. The app can list them, offer export/discard, and remove them only after explicit action.
- Completed and recovered file listings include byte size and nanosecond modification time. Delete methods require the exact listed metadata as well as a basename, and refuse path traversal, symlinks, non-regular files, or files changed since listing.
- `StopRecording`/disable now waits for the monitor and segment finalization to finish before returning. This gives the Android exporter a stable completed-file list after the call returns. Queued resume requests are invalidated by Pause/Stop.
- The engine's Android AAR proof-of-concept has now been generated successfully by CI for ARM64. The AAR is a build artifact, not yet an app APK and not a physical-device test.


## CI validation record

Successful workflow: [Engine CI run 50588800359](https://github.com/leaenojqdo/KiwaCapture/actions/runs/50588800359).

- `go test ./...`: passed.
- `go test -race ./engine ./channel ./chaturbate ./stripchat ./internal`: passed.
- `GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build ./engine`: passed.
- Android dependency graph contains no desktop server, manager, router, notifier, Gin, or CLI packages.
- `gomobile init` and `gomobile bind -target=android/arm64`: passed.
- AAR artifact: `KiwaCaptureEngine-ARM64-AAR`, 6,598,163 bytes. The artifact is retained by GitHub Actions until 2027-03-20.
- This is an engine-library proof, not an APK, emulator run, or physical-device validation.
