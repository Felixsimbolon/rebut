#!/bin/sh
# Runs inside a privileged alpine container that shares the host's PID and cgroup namespaces, so it
# reads the Docker VM's own /proc and the cgroup of every container. One tab-separated line per
# interval. The time between two lines is a stall measure: the loop only sleeps, so a gap well over
# the interval means this container was not scheduled.
#   vm-sampler.sh <seconds between samples> <output file>
interval=${1:-2}
out=${2:?output file}
echo "# epoch uptime	mem_some_us	mem_full_us	io_some_us	io_full_us	cpu_some_us	pswpin	pswpout	pgmajfault	mem_available_kb	swap_free_kb	dirty_kb	writeback_kb	per container: id:current:high:max:oom:oom_kill:swap" > "$out"
while :; do
  up=$(awk '{print $1}' /proc/uptime)
  ts="$(date +%s) $up"
  mem=$(sed -n 's/.*total=//p' /proc/pressure/memory | tr '\n' ' ')
  io=$(sed -n 's/.*total=//p' /proc/pressure/io | tr '\n' ' ')
  cpu=$(sed -n '1s/.*total=//p' /proc/pressure/cpu)
  vm=$(awk '$1=="pswpin"||$1=="pswpout"||$1=="pgmajfault"{printf "%s ", $2}' /proc/vmstat)
  mi=$(awk '$1=="MemAvailable:"||$1=="SwapFree:"||$1=="Dirty:"||$1=="Writeback:"{a[$1]=$2} END{printf "%s %s %s %s", a["MemAvailable:"], a["SwapFree:"], a["Dirty:"], a["Writeback:"]}' /proc/meminfo)
  cg=""
  # Docker Desktop's VM uses the cgroupfs driver (docker/<id>); Docker Engine on a systemd host (Ubuntu) uses
  # system.slice/docker-<id>.scope. A glob that matches nothing is skipped by the memory.events test.
  for d in /sys/fs/cgroup/docker/*/ /sys/fs/cgroup/system.slice/docker-*.scope/; do
    [ -f "$d/memory.events" ] || continue
    id=$(basename "$d" | sed 's/^docker-//; s/\.scope$//' | cut -c1-12)
    cur=$(cat "$d/memory.current")
    ev=$(awk '$1=="high"||$1=="max"||$1=="oom"||$1=="oom_kill"{printf "%s:", $2}' "$d/memory.events")
    sw=$(cat "$d/memory.swap.current" 2>/dev/null)
    cg="$cg $id:$cur:$ev$sw"
  done
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$ts" "$mem" "$io" "$cpu" "$vm" "$mi" "$cg" >> "$out"
  sleep "$interval"
done
