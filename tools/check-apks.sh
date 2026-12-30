#!/usr/bin/env bash
# Inspect only the build outputs. No connected Android device is required.
set -euo pipefail
cd "$(dirname "$0")/../android"
aapt="${ANDROID_HOME:?set ANDROID_HOME to the Android SDK}/build-tools/36.0.0/aapt"
for variant in debug release; do
  apks=(app/build/outputs/apk/"$variant"/*.apk)
  if [[ ${#apks[@]} != 1 || ! -f "${apks[0]}" ]]; then
    echo "Expected one $variant APK. Build :app:assembleDebug and :app:assembleRelease." >&2
    exit 1
  fi
  badging=$("$aapt" dump badging "${apks[0]}")
  grep -Fq "package: name='dev.h82.evenrealities.example'" <<< "$badging"
  debuggable=no
  if grep -qx 'application-debuggable' <<< "$badging"; then debuggable=yes; fi
  echo "$variant SDK example is debuggable: $debuggable"
  if [[ "$variant:$debuggable" != debug:yes && "$variant:$debuggable" != release:no ]]; then
    exit 1
  fi
done
