#!/usr/bin/env bash
set -euo pipefail

# Runs the five repository ESLint scopes with content-based caching (so fresh CI
# checkouts with new git mtimes still hit restored .cache/eslint entries) and
# memory-safe parallelism:
# - Heavy scopes (`app`, `app-test`) each require up to 8 GiB heap and run one
#   at a time so peak RSS stays safely within 16 GiB CI runners.
# - Light scopes (`packages`, `apps`, `root`) run in parallel in the shadow of
#   the heavy scopes whenever the host has >= 12 GiB RAM and >= 2 CPUs.

detect_mem_gib() {
  if [[ -r /sys/fs/cgroup/memory.max ]]; then
    local limit
    limit=$(cat /sys/fs/cgroup/memory.max)
    if [[ $limit =~ ^[0-9]+$ ]]; then
      echo $((limit / 1024 / 1024 / 1024))
      return
    fi
  fi
  if [[ -r /proc/meminfo ]]; then
    awk '/^MemTotal:/ { printf "%d\n", $2 / 1024 / 1024 }' /proc/meminfo
    return
  fi
  if command -v sysctl >/dev/null 2>&1; then
    local bytes
    bytes=$(sysctl -n hw.memsize 2>/dev/null || echo 0)
    if [[ $bytes =~ ^[0-9]+$ && $bytes -gt 0 ]]; then
      echo $((bytes / 1024 / 1024 / 1024))
      return
    fi
  fi
  echo 8
}

detect_cpus() {
  if command -v nproc >/dev/null 2>&1; then
    nproc
  elif command -v sysctl >/dev/null 2>&1; then
    sysctl -n hw.ncpu 2>/dev/null || echo 2
  else
    echo 2
  fi
}

mem_gib=$(detect_mem_gib)
cpus=$(detect_cpus)
parallel_light=false
if (( mem_gib >= 12 && cpus >= 2 )); then
  parallel_light=true
fi
if [[ ${ALPHA_ESLINT_JOBS:-} == 1 ]]; then
  parallel_light=false
fi

base_node_options="${NODE_OPTIONS:-}"
tmp_dir=$(mktemp -d "${TMPDIR:-/tmp}/alpha-eslint.XXXXXX")
trap 'rm -rf "$tmp_dir"' EXIT

run_scope() {
  local scope=$1
  local heap_mb=$2
  local log="$tmp_dir/${scope}.log"
  local common=(eslint --max-warnings 0 --cache --cache-strategy content --cache-location ".cache/eslint/${scope}")
  NODE_OPTIONS="${base_node_options:+$base_node_options }--max-old-space-size=${heap_mb}" \
    case_exec "$scope" "$log" "${common[@]}"
}

case_exec() {
  local scope=$1
  local log=$2
  shift 2
  case "$scope" in
    app)
      "$@" --ignore-pattern "apps/app/test/**" apps/app >"$log" 2>&1
      ;;
    app-test)
      "$@" apps/app/test >"$log" 2>&1
      ;;
    packages)
      "$@" packages >"$log" 2>&1
      ;;
    apps)
      "$@" --ignore-pattern "apps/app/**" apps >"$log" 2>&1
      ;;
    root)
      "$@" --ignore-pattern "apps/**" --ignore-pattern "packages/**" . >"$log" 2>&1
      ;;
  esac
}

flush_log() {
  local scope=$1
  if [[ -s "$tmp_dir/${scope}.log" ]]; then
    cat "$tmp_dir/${scope}.log"
  fi
}

failed=0
if [[ $parallel_light == true ]]; then
  # Run light scopes sequentially in one background worker (3 GiB heap) in the
  # shadow of the two heavy scopes (8 GiB heap each, run sequentially). Peak
  # RSS stays <= ~11 GiB while eliminating the entire wall time of packages,
  # apps, and root.
  (
    light_failed=0
    for scope in packages apps root; do
      run_scope "$scope" 3072 || light_failed=1
    done
    exit "$light_failed"
  ) &
  light_pid=$!

  for scope in app app-test; do
    rc=0
    run_scope "$scope" 8192 || rc=$?
    flush_log "$scope"
    (( rc != 0 )) && failed=1
  done

  light_rc=0
  wait "$light_pid" || light_rc=$?
  for scope in packages apps root; do
    flush_log "$scope"
  done
  (( light_rc != 0 )) && failed=1
else
  for scope in root packages apps app app-test; do
    rc=0
    run_scope "$scope" 8192 || rc=$?
    flush_log "$scope"
    (( rc != 0 )) && failed=1
  done
fi

exit "$failed"
