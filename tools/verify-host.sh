#!/usr/bin/env bash
# Check the two development fixtures against the same Rust build.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ $# -gt 1 || ( $# -eq 1 && "$1" != "--debug" ) ]]; then
    echo "Usage: bash tools/verify-host.sh [--debug]" >&2
    exit 2
fi
check_build() {
    python3 tools/bindings.py host --check "$@"
}
export EVEN_REQUIRE_RENODE=1
check_build "$@"
(
    cd android
    ./gradlew --max-workers=2 :host-testing:test --rerun-tasks
)
check_build "$@"
xcrun swift test --package-path apple/HostTesting --jobs 2
check_build "$@"
