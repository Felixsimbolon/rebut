#!/usr/bin/env bash
# Replays the sequence of the 2026-11-23 waiting room runs with the VM sampler, the docker stats loop and the
# gateway watchdog running beside each run. "off" labels run without a room, "on" labels with ADMIT_RATE=40.
#   series.sh <output dir> <label>...        for example: series.sh load-tests/target/stall-2026-11-29/s1 off1 on1 off2 on2
# Needs the stack up (docker-compose.yml + docker-compose.load.yml, plus prometheus) and the rebut-sampler container
# started with vm-sampler.sh (see README of this directory in RESULTS.md).
set -uo pipefail
# For the docker exec paths of the watchdog; run.sh needs it unset, or the host mvnw cannot find its class path.
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../../.."
out=${1:?output dir}; shift
mkdir -p "$out"
compose=(docker compose -f docker-compose.yml -f docker-compose.load.yml)
recreated=(order-service gateway)
# run.sh reads SCALE itself. The watchdog below probes the first gateway and Order only.
if [[ "${SCALE:-0}" == 1 ]]; then
  compose=(docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.scale.limits.yml
    -f docker-compose.load.yml)
  recreated+=(order-service-2 gateway-2)
fi
say() { echo "[series $(date +%H:%M:%S) $(date +%s)] $*" | tee -a "$out/driver.log"; }

for label in "$@"; do
  room=0; [[ "$label" == on* ]] && room=1
  mkdir -p "$out/$label"
  say "$label: recreate order-service and gateway"
  "${compose[@]}" up -d --force-recreate --wait "${recreated[@]}" > "$out/$label.recreate.log" 2>&1
  say "$label: recreate exit $?"
  docker ps --no-trunc --format '{{.ID}} {{.Names}}' | sed "s/^\(............\)[^ ]*/$(date +%s) \1/" >> "$out/container-ids.txt"
  load-tests/experiments/stall-watch/watchdog.sh "$out/$label" 5 > /dev/null 2>&1 &
  wd=$!
  say "$label: warm-up 200:40"
  env -u MSYS_NO_PATHCONV BOTS=10 BOT_SECONDS=15 load-tests/run.sh 200 40 10 > "$out/$label.warmup.log" 2>&1
  say "$label: warm-up exit $?"
  sleep 20
  say "$label: measured run 700:140 room=$room"
  if [[ $room == 1 ]]; then
    env -u MSYS_NO_PATHCONV BOTS=10 BOT_SECONDS=15 WAITING_ROOM=1 ADMIT_RATE=40 STATS_OUT="$out/$label" load-tests/run.sh 700 140 10 > "$out/$label.run.log" 2>&1
  else
    env -u MSYS_NO_PATHCONV BOTS=10 BOT_SECONDS=15 STATS_OUT="$out/$label" load-tests/run.sh 700 140 10 > "$out/$label.run.log" 2>&1
  fi
  say "$label: run exit $?"
  sleep 20
  kill "$wd" 2>/dev/null; wait "$wd" 2>/dev/null
  pkill -f "stall-watch/watchdog.sh" 2>/dev/null
  say "$label: done"
done
say "series finished"
