#!/usr/bin/env bash
set -euo pipefail

: "${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}"
: "${GITHUB_RUN_ID:?GITHUB_RUN_ID is required}"
: "${APK_ARTIFACT_NAME:?APK_ARTIFACT_NAME is required}"
: "${BUILD_JOB_NAME:=Build debug APK}"
: "${APK_OUTPUT_DIR:=app/build/outputs/apk/debug}"
: "${WAIT_TIMEOUT_SECONDS:=600}"
: "${POLL_INTERVAL_SECONDS:=3}"

deadline=$(( $(date +%s) + WAIT_TIMEOUT_SECONDS ))
mkdir -p "$APK_OUTPUT_DIR"

while true; do
  artifact_id=$(
    gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/artifacts?per_page=100" \
      | jq -r --arg name "$APK_ARTIFACT_NAME" \
        '[.artifacts[] | select(.name == $name and .expired == false)][0].id // empty'
  )

  if [[ -n "$artifact_id" ]]; then
    tmp_zip=$(mktemp)
    if gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$artifact_id/zip" > "$tmp_zip" \
      && unzip -oq "$tmp_zip" -d "$APK_OUTPUT_DIR" \
      && [[ -f "$APK_OUTPUT_DIR/app-debug.apk" ]]; then
      rm -f "$tmp_zip"
      echo "Downloaded $APK_ARTIFACT_NAME to $APK_OUTPUT_DIR/app-debug.apk"
      exit 0
    fi
    rm -f "$tmp_zip"
  fi

  job_state=$(
    gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/jobs?per_page=100" \
      | jq -r --arg name "$BUILD_JOB_NAME" \
        '[.jobs[] | select(.name == $name)][0] | if . == null then "" else "\(.status):\(.conclusion // "")" end'
  )
  if [[ "$job_state" == completed:* && "$job_state" != "completed:success" ]]; then
    echo "Build job '$BUILD_JOB_NAME' failed ($job_state); aborting wait for $APK_ARTIFACT_NAME." >&2
    exit 1
  fi

  if (( $(date +%s) >= deadline )); then
    echo "Timed out after ${WAIT_TIMEOUT_SECONDS}s waiting for artifact $APK_ARTIFACT_NAME." >&2
    exit 1
  fi

  sleep "$POLL_INTERVAL_SECONDS"
done
