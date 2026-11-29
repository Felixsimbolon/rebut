#!/usr/bin/env bash
# Probes the gateway every 5 seconds from inside its container: the management health endpoint (port 9081) and the
# public port (8080). When either does not answer within 10 seconds, saves thread dumps of the gateway and Order and
# the VM's pressure files into <dir>/capture-<epoch>-<n>/, then keeps probing. At most 3 captures per run of this
# script, and the next one only after 3 failed probes in a row, so two dumps of one hang are about 15 seconds apart.
#   watchdog.sh <dir> [probe interval seconds]
export MSYS_NO_PATHCONV=1
dir=${1:?directory}
interval=${2:-5}
mkdir -p "$dir"
log="$dir/probes.log"
captures=0
fails=0
gw=rebut-gateway-1
ord=rebut-order-service-1

# jcmd is not in the service images (JRE). A privileged JDK container in the target's PID namespace binds the target's
# /tmp over its own (the attach socket lives there) and runs jcmd as the target's user, against PID 1 (the JVM).
jdump() { # container outfile-prefix
  local c=$1 prefix=$2 uid dest
  uid=$(timeout 10 docker exec "$c" id -u 2>/dev/null) || uid=999
  # The classic dump comes back on stdout; the JSON dump is written by the target into its own /tmp and copied out.
  timeout 90 docker run --rm --privileged --pid=container:"$c" --network none --memory 256m eclipse-temurin:25-jdk sh -c     "mount --bind /proc/1/root/tmp /tmp && setpriv --reuid=$uid --regid=$uid --clear-groups sh -c 'jcmd 1 Thread.print -e; echo =====JSON-DUMP; jcmd 1 Thread.dump_to_file -format=json /tmp/threads.json'"     > "$prefix-jcmd-run.txt" 2>&1
  # docker.exe under Git Bash needs a Windows path; on Linux there is no cygpath and the path is used as it is.
  dest="$prefix-threads.json"
  if command -v cygpath > /dev/null; then dest=$(cygpath -w "$dest"); fi
  timeout 30 docker cp "$c:/tmp/threads.json" "$dest" > /dev/null 2>&1
  timeout 10 docker exec "$c" rm -f /tmp/threads.json > /dev/null 2>&1
}

capture() {
  local d="$dir/capture-$(date +%s)-$1"
  mkdir -p "$d"
  echo "$(date +%s) capture $1 into $d" >> "$log"
  (timeout 20 docker run --rm --privileged --pid=host alpine sh -c \
     'for f in /proc/pressure/cpu /proc/pressure/memory /proc/pressure/io /proc/vmstat /proc/meminfo /proc/loadavg /proc/uptime; do echo "== $f"; cat $f; done' > "$d/vm.txt" 2>&1) &
  (timeout 20 docker stats --no-stream > "$d/docker-stats.txt" 2>&1) &
  (timeout 20 docker exec rebut-redis-1 sh -c 'redis-cli ping; redis-cli info persistence; redis-cli latency latest; redis-cli info stats | grep -E "instantaneous_ops|total_commands"' > "$d/redis.txt" 2>&1) &
  # SIGQUIT prints the classic dump (mounted threads only) to the container's log.
  timeout 10 docker exec "$gw" kill -3 1 > /dev/null 2>&1
  sleep 2
  timeout 20 docker logs --tail 600 "$gw" > "$d/gateway-logs-tail.txt" 2>&1
  jdump "$gw" "$d/gateway" &
  jdump "$ord" "$d/order" &
  wait
  echo "$(date +%s) capture $1 done" >> "$log"
}

while :; do
  start=$(date +%s)
  res=$(timeout 25 docker exec "$gw" sh -c \
    'm=$(curl -s -m 10 -o /dev/null -w "%{http_code} %{time_total}" http://localhost:9081/actuator/health); p=$(curl -s -m 10 -o /dev/null -w "%{http_code} %{time_total}" http://localhost:8080/); echo "$m $p"' 2>&1)
  rc=$?
  wall=$(( $(date +%s) - start ))
  echo "$start rc=$rc wall=${wall}s mgmt/public: $res" >> "$log"
  if [[ $rc -ne 0 || "$res" == 000* || "$res" == *" 000 "* || "$res" == *" 000"* || $wall -ge 10 ]]; then
    fails=$((fails + 1))
    if [[ ( $fails -eq 1 || $fails -eq 3 ) && $captures -lt 3 ]]; then
      captures=$((captures + 1))
      capture "$captures"
    fi
  else
    fails=0
  fi
  sleep "$interval"
done
