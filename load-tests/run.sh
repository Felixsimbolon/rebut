#!/usr/bin/env bash
# Runs one ticket rush against the running compose stack, then checks the three promises.
#
#   load-tests/run.sh <buyers> <tickets> [rampSeconds] [serviceToKill]
#
# Start the stack first, without the observability profile (Grafana costs memory the run needs):
#   docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait
# Prometheus is optional, for finding out why a run was slow:
#   docker compose -f docker-compose.yml -f docker-compose.load.yml up -d prometheus
#
# With a fourth argument, that compose service is killed with SIGKILL partway through the rush
# and started again 5 seconds later, e.g. load-tests/run.sh 700 140 10 payment-service
#
# Environment:
#   EXTRA_COMPOSE  a compose override, used only by the kill and start commands. To apply an
#                  experiment, recreate the service with it yourself first.
#   STATS_OUT      a directory to copy Gatling's report (index.html with the statistics table, and
#                  simulation.log) into; without it the report's location is printed.
set -euo pipefail
cd "$(dirname "$0")/.."

buyers=${1:?buyers}
tickets=${2:?tickets}
ramp=${3:-10}
kill_service=${4:-}
compose=(docker compose -f docker-compose.yml -f docker-compose.load.yml ${EXTRA_COMPOSE:+-f "$EXTRA_COMPOSE"})
run_file="$PWD/load-tests/target/load-run.properties"
verify_log="$PWD/load-tests/target/verify.log"
rm -f "$run_file"
rm -rf load-tests/target/gatling

# Pages the Docker VM has written to swap since it booted. A run during which this grows measured
# a machine out of memory, not the services.
swapped_out() {
  docker run --rm alpine sh -c "grep '^pswpout ' /proc/vmstat" | cut -d' ' -f2
}
swap_before=$(swapped_out)

# Times a service's container hit its own memory limit. A JVM that goes over the limit has its pages
# pushed to swap or dropped from the page cache, which slows it without any error.
limit_hits() {
  for service in order-service inventory-service payment-service; do
    echo "$service=$(docker exec "rebut-$service-1" sh -c 'grep "^max " /sys/fs/cgroup/memory.events' | cut -d' ' -f2)"
  done | tr '\n' ' '
}
limits_before=$(limit_hits)

if [[ -n "$kill_service" ]]; then
  (
    # The simulation writes the run file just before the first buyer arrives. Half way through the
    # arrivals, orders and payments are in every stage when the service dies.
    while [[ ! -f "$run_file" ]]; do sleep 1; done
    sleep $((ramp / 2))
    echo "[load] killing $kill_service at $(date +%s)"
    "${compose[@]}" kill "$kill_service"
    sleep 5
    "${compose[@]}" start "$kill_service"
    echo "[load] $kill_service started again at $(date +%s)"
  ) &
fi

# Gatling runs as a container on the compose network and calls the services by name, so the numbers
# do not include Docker Desktop's port forwarding from the host. The Maven cache lives in a volume.
# The official Maven image matches the wrapper's version; mvnw itself needs unzip, which JDK images lack.
# The simulation's own assertion (under 1% failed requests) must not hide the promise check below.
repo=$(pwd -W 2>/dev/null || pwd)
gatling_exit=0
gatling_start=$(date +%s)
echo "[load] gatling started at $gatling_start"
MSYS_NO_PATHCONV=1 docker run --rm --name rebut-gatling --network rebut_default --memory 1g \
  -e MAVEN_OPTS=-Xmx256m \
  -v "$repo:/src" -v rebut-m2:/root/.m2 -w /src maven:3.9.16-eclipse-temurin-25 \
  mvn -B -q -pl load-tests gatling:test \
  -Dbuyers="$buyers" -Dtickets="$tickets" -DrampSeconds="$ramp" \
  -DorderUrl=http://order-service:8080 -DinventoryUrl=http://inventory-service:8080 \
  -DrunFile=/src/load-tests/target/load-run.properties || gatling_exit=$?
echo "[load] gatling finished at $(date +%s)"
wait

category=$(grep '^category=' "$run_file" | cut -d= -f2)
./mvnw -B -q -Pe2e -pl e2e-tests -am verify -Dtest=VerifyLoadRunTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dload.category="$category" -Dload.total="$tickets" -De2e.settleSeconds=900 | tee "$verify_log"

swap_after=$(swapped_out)
echo "[load] pages swapped out during the run: $((swap_after - swap_before))"
echo "[load] container memory limit hits before: $limits_before"
echo "[load] container memory limit hits after:  $(limit_hits)"

# Gatling 3.16 has no stats.json; the numbers are in the report's index.html and the raw log.
report=$(ls -d load-tests/target/gatling/*/ | head -n 1)
if [[ -n "${STATS_OUT:-}" ]]; then
  mkdir -p "$STATS_OUT"
  cp "$report/index.html" "$report/simulation.log" "$STATS_OUT/"
  echo "[load] gatling report copied to $STATS_OUT"
else
  echo "[load] gatling report: $report"
fi
echo "[load] gatling exit code: $gatling_exit (non-zero means over 1% of requests failed)"
exit "$gatling_exit"
