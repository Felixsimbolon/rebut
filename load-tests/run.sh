#!/usr/bin/env bash
# Runs one ticket rush against the running compose stack, then checks the three promises.
#
#   load-tests/run.sh <buyers> <tickets> [rampSeconds] [serviceToKill]
#
# With a fourth argument, that compose service is killed with SIGKILL partway through the rush
# and started again 5 seconds later, e.g. load-tests/run.sh 1000 200 10 payment-service
set -euo pipefail
cd "$(dirname "$0")/.."

buyers=${1:?buyers}
tickets=${2:?tickets}
ramp=${3:-10}
kill_service=${4:-}
compose=(docker compose -f docker-compose.yml -f docker-compose.e2e.yml ${EXTRA_COMPOSE:+-f "$EXTRA_COMPOSE"})
run_file="$PWD/load-tests/target/load-run.properties"
rm -f "$run_file"

if [[ -n "$kill_service" ]]; then
  (
    # The simulation writes the run file just before the first buyer arrives. Half way through the
    # arrivals, orders and payments are in every stage when the service dies.
    while [[ ! -f "$run_file" ]]; do sleep 1; done
    sleep $((ramp / 2))
    echo "[load] killing $kill_service"
    "${compose[@]}" kill "$kill_service"
    sleep 5
    "${compose[@]}" start "$kill_service"
    echo "[load] $kill_service started again"
  ) &
fi

# The simulation's own assertion (under 1% failed requests) must not hide the promise check below.
gatling_exit=0
./mvnw -B -q -pl load-tests gatling:test -Dbuyers="$buyers" -Dtickets="$tickets" -DrampSeconds="$ramp" -DrunFile="$run_file" || gatling_exit=$?
wait

category=$(grep '^category=' "$run_file" | cut -d= -f2)
./mvnw -B -q -Pe2e -pl e2e-tests -am verify -Dtest=VerifyLoadRunTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dload.category="$category" -Dload.total="$tickets" -De2e.settleSeconds=900

echo "[load] gatling exit code: $gatling_exit (non-zero means over 1% of requests failed)"
exit "$gatling_exit"
