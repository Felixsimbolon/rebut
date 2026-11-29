#!/usr/bin/env bash
# One docker stats snapshot every few seconds, with the host's epoch seconds, appended to a file.
#   docker-stats-loop.sh <seconds> <output file>
interval=${1:-5}
out=${2:?output file}
while :; do
  now=$(date +%s)
  timeout 20 docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}} {{.MemPerc}} {{.BlockIO}} {{.PIDs}}' 2>/dev/null | sed "s/^/$now /" >> "$out"
  sleep "$interval"
done
