#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUTPUT_PATH="${1:-$ROOT_DIR/app/libs/KiwaCaptureEngine.aar}"
MOBILE_VERSION="${KIWA_MOBILE_VERSION:-v0.0.0-20261210021432-8278c22f72ca}"
MODULE_PATH="github.com/HeapOfChaos/goondvr"
BIND_DIR="$(mktemp -d)"
trap 'rm -rf "$BIND_DIR"' EXIT

if [[ ! -f "$ROOT_DIR/go.mod" ]] || ! grep -Fq "module $MODULE_PATH" "$ROOT_DIR/go.mod"; then
  echo "ERROR: expected Go module $MODULE_PATH at $ROOT_DIR/go.mod" >&2
  exit 1
fi
if ! command -v gomobile >/dev/null 2>&1 || ! command -v gobind >/dev/null 2>&1; then
  echo "ERROR: pinned gomobile and gobind must be installed and available on PATH." >&2
  exit 1
fi
if [[ -z "${ANDROID_HOME:-}" || -z "${ANDROID_NDK_HOME:-}" ]]; then
  echo "ERROR: ANDROID_HOME and ANDROID_NDK_HOME must point to the installed Android SDK and NDK." >&2
  exit 1
fi

mkdir -p "$(dirname "$OUTPUT_PATH")"
mkdir -p "$(go env GOPATH)/pkg/gomobile"

# gomobile requires golang.org/x/mobile to be in the active module graph.
# Keep that tool-only dependency in a disposable module so the app's go.mod,
# go.sum, and pinned runtime dependencies remain untouched.
cat > "$BIND_DIR/go.mod" <<EOF
module github.com/HeapOfChaos/kiwacapture-gomobile-bind

go 1.26.0

require (
  $MODULE_PATH v0.0.0
)

replace $MODULE_PATH => "$ROOT_DIR"
EOF

(
  cd "$BIND_DIR"
  # Go 1.26's gomobile checks that gobind is a tool dependency of the
  # active module. Add it here, in this disposable module, never to the
  # application's go.mod/go.sum.
  go get -tool "golang.org/x/mobile/cmd/gobind@\${MOBILE_VERSION}"
  go list -mod=readonly golang.org/x/mobile/bind >/dev/null
  gomobile bind -v -target=android/arm64 \
    -javapkg=com.kiwacapture.engine \
    -o "$OUTPUT_PATH" \
    "$MODULE_PATH/engine"
)

test -s "$OUTPUT_PATH"
echo "Generated ARM64 AAR: $OUTPUT_PATH"
