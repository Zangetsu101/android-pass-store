#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_SERIAL:=$(adb get-serialno)}"
export ANDROID_SERIAL
adb get-state

# Shared storage can refuse writes for some time after boot, even when
# sys.boot_completed is 1.
push_fixture() {
  local output try tries=30 delay=2
  for ((try = 1; try <= tries; try++)); do
    if output=$(adb push "$1" "$2" 2>&1); then
      echo "$output"
      return
    fi
    echo "$output" >&2
    if [[ "$output" != *"Operation not permitted"* ]]; then
      return 1
    fi
    sleep "$delay"
  done
  echo "Storage refused $2 for $((tries * delay)) seconds. If the device has a PIN, unlock its storage: adb shell locksettings verify --old 1234" >&2
  return 1
}

mkdir -p build/e2e/fixtures
revision=3912051da6e6d4553a990ca63900c3ef2adc06cb
for key in test-key.asc test-key-auth.asc; do
  curl --fail --location --retry 3 "https://raw.githubusercontent.com/Zangetsu101/pass-test-store/$revision/$key" -o "build/e2e/fixtures/$key"
  push_fixture "build/e2e/fixtures/$key" "/sdcard/Download/$key"
done
adb install -r app/build/outputs/apk/debug/app-debug.apk
