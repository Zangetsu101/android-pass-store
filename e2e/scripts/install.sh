#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_SERIAL:=$(adb get-serialno)}"
export ANDROID_SERIAL
adb get-state

# Shared storage refuses writes with "Operation not permitted" for some time
# after boot, even when sys.boot_completed is 1. Before the first unlock of a
# device with a PIN, the storage is not there, and adb reports that
# secure_mkdirs() failed.
push_fixture() {
  local output try tries=30 delay=2
  for ((try = 1; try <= tries; try++)); do
    if output=$(adb push "$1" "$2" 2>&1); then
      echo "$output"
      return
    fi
    echo "$output" >&2
    if [[ "$output" == *"secure_mkdirs() failed"* ]]; then
      echo "The storage on the device is locked. Unlock it with the test PIN: adb shell locksettings verify --old 1234" >&2
      return 1
    fi
    if [[ "$output" != *"Operation not permitted"* ]]; then
      return 1
    fi
    sleep "$delay"
  done
  echo "Storage refused $2 for $((tries * delay)) seconds." >&2
  return 1
}

mkdir -p build/e2e/fixtures
revision=3912051da6e6d4553a990ca63900c3ef2adc06cb
for key in test-key.asc test-key-auth.asc; do
  curl --fail --location --retry 3 "https://raw.githubusercontent.com/Zangetsu101/pass-test-store/$revision/$key" -o "build/e2e/fixtures/$key"
  push_fixture "build/e2e/fixtures/$key" "/sdcard/Download/$key"
done
adb install -r app/build/outputs/apk/debug/app-debug.apk
