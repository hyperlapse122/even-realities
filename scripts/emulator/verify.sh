#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
out="${EVEN_EVIDENCE_DIR:-$PWD/target/evidence}"
mkdir -p "$out"
schema=318
features=()
if [[ -n "${ODD_EMULATOR_WIRE_SCHEMA:-}" ]]; then
  export ODD_EMULATOR_WIRE_SCHEMA="$(realpath "$ODD_EMULATOR_WIRE_SCHEMA")"
  features=(--features even-emulator-core/full-schema-tests)
  schema=362
fi
export EVEN_REQUIRE_RENODE=1
export EVEN_FIRMWARE_CACHE="${EVEN_FIRMWARE_CACHE:-$HOME/.cache/odd-realities/firmware}"
for pair in g2/2.5.0.14 g2/2.5.1.12 r1/2.5.0.0005 r1/2.5.1.0007; do
  python3 knowledge/tools/update/fetch_firmware.py ensure --device "${pair%/*}" --version "${pair#*/}" --cache-dir "$EVEN_FIRMWARE_CACHE"
done
if [[ ! -s "$EVEN_FIRMWARE_CACHE/g2/2.4.1.4/bundle.bin" ]]; then
  echo "The OTA suite requires the previous G2 bundle. See docs/emulator/renode-g2.md." >&2
  exit 1
fi
with_deps=("$PWD/scripts/emulator/with-linux-deps.sh")
bash "${with_deps[@]}" cargo test --workspace --locked "${features[@]}" -- --test-threads=1
cargo test --locked --release -p even-testing --tests -- --ignored --skip official_ota:: --test-threads=1
for target in 2.5.0.14 2.5.1.12; do
  EVEN_G2_CAPTURE_INSTALL=1 EVEN_TEST_G2_TARGET="$target" cargo test --locked --release -p even-testing --test session -- --ignored official_ota:: --test-threads=1
done
cargo test --locked -p even-emulator-bridge --test gatt_source_parity -- --ignored --test-threads=1
cargo build --locked -p even-emulator-cli
emu="${CARGO_TARGET_DIR:-target}/debug/even-emu"
"$emu" doctor >"$out/doctor.json"
"$emu" scenarios >"$out/scenarios.json"
"$emu" features >"$out/features.json"
"$emu" firmware inspect "$EVEN_FIRMWARE_CACHE/g2/2.5.0.14/bundle.bin" >"$out/g2.json"
"$emu" firmware inspect "$EVEN_FIRMWARE_CACHE/r1/2.5.1.0007/application.dat" >"$out/r1.json"
"$emu" send --message DevCfgDataPackage --sid 0x80 --fields '{"commandId":4,"magicRandom":101,"authMgr":{"secAuth":true,"phoneType":4}}' >"$out/auth.json"
python3 - "$out" "$schema" <<'PY'
import json, sys
from pathlib import Path
def read(name):
    return json.loads((Path(sys.argv[1]) / (name + ".json")).read_text())
doctor = read("doctor")
assert doctor["schema"]["ok"] and doctor["schema"]["messages"] == int(sys.argv[2])
assert len(doctor["scenarios"]) == 6
assert read("auth")["result"]["payload_hex"] == "080410651a0408011004"
g2, r1 = read("g2"), read("r1")
assert g2["kind"] == "EVENOTA" and g2["bundle"]["version"] == "2.5.0.14"
assert len(g2["bundle"]["components"]) == 6
assert r1["kind"] == "NordicDFUInitPacket" and r1["init"]["firmware_size"] == 624852
PY
"$emu" test --all --out "$out/scenarios"
bash "${with_deps[@]}" cargo build --locked -p even-emulator-gpui --features driver
bash scripts/emulator/gpui-capture.sh --binary "$(realpath "${CARGO_TARGET_DIR:-target}/debug/even-emu-gpui")" --out "$out/gpui"
for screen in device device-zoom2 logs events inspector protocol-console scenarios; do
  test -s "$out/gpui/$screen.png"
done
