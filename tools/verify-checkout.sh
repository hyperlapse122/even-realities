#!/usr/bin/env bash
# Export tracked and non-ignored new files through a temporary index. The
# caller's index and worktree remain untouched, even on an unborn branch.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ "$(uname -s)" == Darwin ]]; then
  # A package manager's cc can shadow Xcode's driver and lose the SDK
  # libraries when linking a proc macro in the fresh target directory.
  export SDKROOT="${SDKROOT:-$(xcrun --sdk macosx --show-sdk-path)}"
  export CC="${CC:-$(xcrun --sdk macosx --find clang)}"
  export CXX="${CXX:-$(xcrun --sdk macosx --find clang++)}"
  export CARGO_TARGET_AARCH64_APPLE_DARWIN_LINKER="${CARGO_TARGET_AARCH64_APPLE_DARWIN_LINKER:-$CC}"
  export CARGO_TARGET_X86_64_APPLE_DARWIN_LINKER="${CARGO_TARGET_X86_64_APPLE_DARWIN_LINKER:-$CC}"
fi
temp=$(mktemp -d "${TMPDIR:-/tmp}/even-checkout.XXXXXXXX")
trap 'rm -rf -- "$temp"' EXIT
mkdir "$temp/checkout"
(
  export GIT_INDEX_FILE="$temp/index"
  git add --all -- .
  git checkout-index --all --prefix="$temp/checkout/"
)
cd "$temp/checkout"
unset GIT_INDEX_FILE GIT_DIR GIT_WORK_TREE ODD_EMULATOR_WIRE_SCHEMA CARGO_TARGET_DIR
git init --quiet
git add --all -- .
test ! -e apps/emulator
test ! -e target
python3 tools/migration.py
python3 scripts/public-check.py
python3 scripts/compatibility.py
python3 knowledge/tools/update/verify_assets.py
python3 scripts/licenses.py
python3 -m unittest discover -s scripts
python3 -B -m unittest discover -s tools
python3 -B -m unittest discover -s tools/parity
python3 -B tools/parity/validate.py inventory
python3 -m unittest discover -s knowledge/tools/update/tests
cargo build --locked --offline -p even-emulator-cli -p even-bindgen -p even-testing -p even-sdk
cargo test --locked --offline -p even-sdk -p even-protocol -p even-lc3 -p even-testing --lib --tests
target/debug/even-emu doctor > "$temp/status.json"
python3 - "$temp/status.json" <<'PY'
import json
import sys
from pathlib import Path
report = json.loads(Path(sys.argv[1]).read_text())
if not report["schema"]["ok"] or len(report["scenarios"]) != 6:
    raise SystemExit("Missing embedded schema or scenarios")
print("Standalone checkout found six scenarios and", report["schema"]["messages"], "generic messages.")
PY
if [[ "${EVEN_REQUIRE_RENODE:-0}" == 1 ]]; then
  cargo test --locked --offline -p even-testing --test fixtures health_firmware_comparison -- --ignored
fi
