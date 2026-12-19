#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

select_snake_draft_shard_flows() {
  local shard_index=$1 shard_total=$2
  local all_flows=() file f i block owner
  while IFS= read -r file; do
    all_flows+=("$file")
  done < <(
    for f in e2e/scenarios/*.yaml; do
      [[ -f "$f" ]] || continue
      printf '%010d\t%s\n' "$(wc -c < "$f" | tr -d ' ')" "$f"
    done | LC_ALL=C sort -t $'\t' -k1,1nr -k2,2 | cut -f2-
  )
  for ((i = 0; i < ${#all_flows[@]}; i++)); do
    block=$((i / shard_total))
    if (( block % 2 == 0 )); then
      owner=$(((i % shard_total) + 1))
    else
      owner=$((shard_total - (i % shard_total)))
    fi
    if (( owner == shard_index )); then
      flows+=("${all_flows[$i]}")
    fi
  done
}

flows=()
if [[ "${1:-all}" == "--shard" ]]; then
  shard_spec=${2:-}
  if [[ ! "$shard_spec" =~ ^([1-9][0-9]*)/([1-9][0-9]*)$ ]]; then
    echo "Invalid shard spec: '$shard_spec' (expected <index>/<total>, e.g. 1/5)" >&2
    exit 1
  fi
  shard_index=${BASH_REMATCH[1]}
  shard_total=${BASH_REMATCH[2]}
  if (( shard_index > shard_total )); then
    echo "Shard index $shard_index exceeds total $shard_total" >&2
    exit 1
  fi
  select_snake_draft_shard_flows "$shard_index" "$shard_total"
  if (( ${#flows[@]} == 0 )); then
    echo "Shard $shard_index/$shard_total has no scenarios assigned."
    exit 0
  fi
  echo "Shard $shard_index/$shard_total scenarios: ${flows[*]}"
else
  scenario=${1:-all}
  if [[ "$scenario" == all ]]; then
    flows=(e2e/scenarios)
  elif [[ "$scenario" =~ ^[A-Za-z0-9_-]+$ && -f "e2e/scenarios/$scenario.yaml" ]]; then
    flows=("e2e/scenarios/$scenario.yaml")
  else
    available=$(for f in e2e/scenarios/*.yaml; do basename "$f" .yaml; done | paste -sd ', ' -)
    echo "Unknown scenario: $scenario (choose all, $available, or --shard <index>/<total>)" >&2
    exit 1
  fi
fi

: "${MAESTRO_BIN:=$(command -v maestro || echo "$HOME/.maestro/bin/maestro")}"
: "${ANDROID_SERIAL:=$(adb get-serialno)}"
export MAESTRO_BIN ANDROID_SERIAL
export MAESTRO_CLI_NO_ANALYTICS=1 MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED=true
mkdir -p build/e2e
rm -f build/e2e/.driver-installed
bash e2e/scripts/prepare-device.sh
maestro_args=()
if [[ -e build/e2e/.driver-installed || "${MAESTRO_NO_REINSTALL_DRIVER:-0}" == 1 ]]; then
  maestro_args+=(--no-reinstall-driver)
fi
stop_file=build/e2e/biometric-helper.stop
rm -f "$stop_file"
bash e2e/scripts/accept-biometric-prompts.sh "$stop_file" > build/e2e/biometric-helper.log 2>&1 &
helper_pid=$!
stop_helper() {
  touch "$stop_file"
  wait "$helper_pid" || true
}
trap stop_helper EXIT
"$MAESTRO_BIN" test --device "$ANDROID_SERIAL" "${maestro_args[@]}" --format junit --output build/e2e/report.xml \
  --test-output-dir build/e2e/artifacts --debug-output build/e2e/debug "${flows[@]}"
