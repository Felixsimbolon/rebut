#!/usr/bin/env bash
# Runs ON the VM: starts the stack the way the 2026-11-29 run did, runs the off/on series with the sampler beside it,
# checks the three promises of every run, writes host info and packs the output into one tarball.
#
#   ~/rebut/load-tests/cloud/run-series-vm.sh --detach     starts it under setsid and nohup and returns; log in ~/run-series.out
#   ~/rebut/load-tests/cloud/run-series-vm.sh              runs in the foreground; start it inside tmux so a dropped ssh does not stop it
#
# Environment:
#   LABELS      the runs, in order (default: off1 on1 off2 on2 off3 on3, as on 2026-11-29; "on" labels open the waiting room)
#   RUN_NAME    the output directory name under load-tests/target (default: gcp-<date and time>)
#   SKIP_SMOKE  1 skips the small run before the series (see below)
#   SCALE       1 runs the series against two of each service behind the load balancer
set -euo pipefail

self=$(readlink -f "$0")
if [[ "${1:-}" == --detach ]]; then
  setsid nohup "$self" > "$HOME/run-series.out" 2>&1 < /dev/null &
  echo "Started, pid $!. Follow it with: tail -f ~/run-series.out"
  exit 0
fi

cd "$(dirname "$self")/../.."
repo=$PWD
read -ra labels <<< "${LABELS:-off1 on1 off2 on2 off3 on3}"
run_name=${RUN_NAME:-gcp-$(date +%Y-%m-%d-%H%M)}
run_dir=$repo/load-tests/target/$run_name
series_dir=$run_dir/s1
results_dir=$HOME/rebut-results
# The compose project name comes from the directory name, and run.sh and the watchdog address containers as rebut-*-1.
[[ "$(basename "$repo")" == rebut ]] || { echo "The code must be in a directory named rebut, not $(basename "$repo")." >&2; exit 1; }
compose=(docker compose -f docker-compose.yml -f docker-compose.load.yml)
if [[ "${SCALE:-0}" == 1 ]]; then
  export SCALE
  compose=(docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.scale.limits.yml
    -f docker-compose.load.yml)
fi
say() { echo "[cloud $(date +%H:%M:%S)] $*"; }

mkdir -p "$series_dir" "$results_dir"
stats_pid=""
packed=0

start_sampler() { # output file; the directory holding it is mounted into the container
  docker rm -f rebut-sampler > /dev/null 2>&1 || true
  docker run -d --name rebut-sampler --privileged --pid=host --cgroupns=host --memory 64m \
    -v "$repo/load-tests/experiments/stall-watch:/w:ro" -v "$(dirname "$1"):/out" \
    alpine sh /w/vm-sampler.sh 2 "/out/$(basename "$1")" > /dev/null
}
start_stats() { # output file
  nohup load-tests/experiments/stall-watch/docker-stats-loop.sh 5 "$1" > /dev/null 2>&1 &
  stats_pid=$!
}
stop_helpers() {
  docker rm -f rebut-sampler > /dev/null 2>&1 || true
  if [[ -n "$stats_pid" ]]; then kill "$stats_pid" 2> /dev/null || true; stats_pid=""; fi
  pkill -f stall-watch/watchdog.sh 2> /dev/null || true
}

pack() {
  [[ $packed -eq 1 ]] && return 0
  packed=1
  tar -C "$repo/load-tests/target" -czf "$results_dir/$run_name.tar.gz" "$run_name" || true
  ln -sfn "$results_dir/$run_name.tar.gz" "$results_dir/latest.tar.gz"
  say "packed $results_dir/$run_name.tar.gz ($(du -h "$results_dir/$run_name.tar.gz" | cut -f1))"
}
# A failure half way still leaves a tarball of what was collected.
on_exit() {
  local status=$?
  stop_helpers
  pack
  say "finished with status $status"
}
trap on_exit EXIT

host_info() {
  section() { printf '\n== %s\n' "$*"; }
  meta() { curl -fs -m 3 -H 'Metadata-Flavor: Google' "http://metadata.google.internal/computeMetadata/v1/$1" || echo unavailable; }
  {
    section date; date -u +%Y-%m-%dT%H:%M:%SZ
    section "pushed commit"; cat "$repo/.pushed-commit" 2> /dev/null || echo unknown
    section nproc; nproc
    section "free -m"; free -m
    section lscpu; lscpu
    section uname; uname -a
    section os-release; head -n 4 /etc/os-release
    # The metadata server gives the machine type and CPU platform; the boot disk type is only known from what create-vm.sh set.
    section "machine type (metadata, project number removed)"; meta instance/machine-type | sed 's|.*/||'
    section "zone (metadata)"; meta instance/zone | sed 's|.*/||'
    section "cpu platform (metadata)"; meta instance/cpu-platform
    section "disk type and size as created (metadata set by create-vm.sh)"
    meta instance/attributes/rebut-disk-type; meta instance/attributes/rebut-disk-gb
    section "root file system"; findmnt -no SOURCE,FSTYPE,OPTIONS /; df -h /
    section "block devices"; lsblk -d -o NAME,SIZE,ROTA,TYPE,MODEL
    section swap; swapon --show; cat /proc/swaps
    section "pressure stall files"; head /proc/pressure/cpu /proc/pressure/memory /proc/pressure/io
    section "docker version"; docker version
    section "docker info (driver lines)"; docker info 2> /dev/null | grep -iE 'cgroup|storage driver|kernel version|total memory|cpus|logging driver'
    section java; java -version 2>&1
    section "docker images"; docker images --format '{{.Repository}}:{{.Tag}} {{.Size}}'
  } > "$run_dir/host-info.txt" 2>&1 || true
}

# run.sh prints "[e2e] load run: ..." only after VerifyLoadRunTest has passed, which is the check of the three promises.
# On 2026-11-29 that step failed in every call, so a run without the line is reported as no result.
summarize_promises() {
  local out=$run_dir/promises.txt label kind log line held=0 missing=0
  : > "$out"
  for label in "${labels[@]}"; do
    for kind in warmup run; do
      log=$series_dir/$label.$kind.log
      {
        echo "== $label $kind"
        if [[ ! -f "$log" ]]; then
          echo "NO RESULT: $log does not exist"
        elif line=$(grep -a '^\[e2e\] load run:' "$log" | tail -n 1) && [[ -n "$line" ]]; then
          echo "PROMISES HELD: $line"
        else
          echo "NO RESULT: the promise check printed nothing, last lines of the log:"
          tail -n 5 "$log" | sed 's/^/    /'
        fi
        grep -a -E '^\[load\] (pages swapped out|notifications sent|bot orders|gatling exit code|FAILED)' "$log" 2> /dev/null || true
      } >> "$out"
      if [[ $kind == run ]]; then
        if grep -aq '^\[e2e\] load run:' "$log" 2> /dev/null; then held=$((held + 1)); else missing=$((missing + 1)); fi
      fi
    done
  done
  {
    echo
    echo "measured runs with the promise check passed: $held of ${#labels[@]}"
    echo "measured runs without a result: $missing"
  } >> "$out"
  cat "$out"
  return "$missing"
}

# Everything that can fail after an hour of load should fail here instead.
say "preflight"
docker info > /dev/null 2>&1 || { echo "docker does not answer. After setup-vm.sh, open a new ssh session: the docker group applies to new logins." >&2; exit 1; }
docker compose version > /dev/null
for f in cpu memory io; do
  [[ -r /proc/pressure/$f ]] || { echo "/proc/pressure/$f is missing, so the sampler would record nothing. See README.md, Troubleshooting." >&2; exit 1; }
done
./mvnw -B -v | sed -n 1p
df -h "$repo" | tail -n 1

{ echo "start $(date +%s)"; echo "labels ${labels[*]}"; } > "$run_dir/timeline.txt"

# From nothing, as on 2026-11-29: the load files, then Prometheus.
say "starting the stack from nothing (image builds take several minutes)"
start_sampler "$run_dir/vm-startup.tsv"
start_stats "$run_dir/stats-startup.txt"
"${compose[@]}" down -v --remove-orphans
echo "startup start $(date +%s)" >> "$run_dir/timeline.txt"
"${compose[@]}" up --build --wait 2>&1 | tee "$run_dir/startup.log"
"${compose[@]}" up -d prometheus
echo "startup end $(date +%s)" >> "$run_dir/timeline.txt"
"${compose[@]}" config > "$run_dir/compose-config.yml"
host_info
stop_helpers

# A small run first. It primes the Maven cache of the Gatling container (an empty VM has none, and on 2026-11-29 the first
# warm-up's compile was never separated from the cold stack) and proves the promise check runs before the long part.
if [[ "${SKIP_SMOKE:-0}" != 1 ]]; then
  say "smoke run 40:8"
  load-tests/run.sh 40 8 5 > "$run_dir/smoke.log" 2>&1 || true
  grep -aq '^\[e2e\] load run:' "$run_dir/smoke.log" || {
    echo "The smoke run did not pass the promise check. Last lines of $run_dir/smoke.log:" >&2
    tail -n 20 "$run_dir/smoke.log" >&2
    exit 1
  }
  say "smoke run passed the promise check"
fi

say "series: ${labels[*]}"
start_sampler "$series_dir/vm.tsv"
start_stats "$series_dir/stats.txt"
echo "series start $(date +%s)" >> "$run_dir/timeline.txt"
load-tests/experiments/stall-watch/series.sh "$series_dir" "${labels[@]}" || true
echo "series end $(date +%s)" >> "$run_dir/timeline.txt"
stop_helpers

say "analysis, promises, logs"
python3 -I load-tests/experiments/stall-watch/analyze.py "$series_dir" > "$series_dir/analysis.txt" 2>&1 \
  || echo "analyze.py failed, see $series_dir/analysis.txt"
status=0
summarize_promises || status=$?
"${compose[@]}" logs --no-color --timestamps > "$run_dir/compose-logs.txt" 2>&1 || true

# The VM is deleted afterwards, so nothing is kept.
"${compose[@]}" down -v --remove-orphans || true
pack
if [[ $status -ne 0 ]]; then
  say "$status measured run(s) without a promise result. The tarball has the logs."
  exit 1
fi
say "done. On the laptop: load-tests/cloud/fetch-results.sh"
