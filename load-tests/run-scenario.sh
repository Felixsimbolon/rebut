#!/usr/bin/env bash
# Runs the load, stress or soak simulation against the running compose stack. See load-tests/SCENARIOS.md.
#
#   load-tests/run-scenario.sh <load|stress|soak> [-Dname=value ...]
#
# Start the stack as for load-tests/run.sh (no observability profile, which costs memory the run needs):
#   docker compose -f docker-compose.yml -f docker-compose.load.yml up --build --wait
# Every extra argument is passed to the simulation as a system property, e.g.
#   load-tests/run-scenario.sh load -DtargetRate=8 -DholdSeconds=600
#
# Environment:
#   SCALE      1 calls the load balancer, for a stack started with the scale files (see load-tests/run.sh).
#   STATS_OUT  a directory to copy Gatling's report (index.html and simulation.log) into; without it the report's
#              location is printed.
#
# Unlike run.sh this does not check the three promises afterwards: these scenarios measure speed and stability, and
# the stock is sized so that nothing sells out, which the promise check was written for.
set -euo pipefail
cd "$(dirname "$0")/.."

scenario=${1:?scenario: load, stress or soak}
shift
case "$scenario" in
  load)   simulation=LoadSimulation ;;
  stress) simulation=StressSimulation ;;
  soak)   simulation=SoakSimulation ;;
  *) echo "unknown scenario '$scenario', use load, stress or soak" >&2; exit 2 ;;
esac

rm -rf load-tests/target/gatling

gateway_url=http://gateway:8080
inventory_url=http://inventory-service:8080
if [[ "${SCALE:-0}" == 1 ]]; then
  gateway_url=http://lb:8080
  inventory_url=http://lb:8081
fi

# Gatling runs as a container on the compose network and calls the services by name, as in run.sh.
repo=$(pwd -W 2>/dev/null || pwd)
gatling_exit=0
echo "[scenario] $scenario started at $(date +%s)"
MSYS_NO_PATHCONV=1 docker run --rm --name rebut-gatling --network rebut_default --memory 1g \
  -e MAVEN_OPTS=-Xmx256m \
  -v "$repo:/src" -v rebut-m2:/root/.m2 -w /src maven:3.9.16-eclipse-temurin-25 \
  mvn -B -q -pl load-tests gatling:test \
  -Dgatling.simulationClass="io.github.felixsimbolon.rebut.load.$simulation" \
  -DgatewayUrl="$gateway_url" -DinventoryUrl="$inventory_url" \
  -DrunFile="/src/load-tests/target/$scenario-run.properties" \
  "$@" || gatling_exit=$?
echo "[scenario] $scenario finished at $(date +%s)"
# Same ownership fix as run.sh: on Linux the container leaves root-owned files behind.
if [[ "$(uname -s)" == Linux ]]; then
  docker run --rm -v "$repo/load-tests/target:/t" alpine chown -R "$(id -u):$(id -g)" /t
fi

report=$(ls -d load-tests/target/gatling/*/ | head -n 1)
if [[ -n "${STATS_OUT:-}" ]]; then
  mkdir -p "$STATS_OUT"
  cp "$report/index.html" "$report/simulation.log" "$STATS_OUT/"
  echo "[scenario] gatling report copied to $STATS_OUT"
else
  echo "[scenario] gatling report: $report"
fi
echo "[scenario] gatling exit code: $gatling_exit (non-zero means a threshold was crossed or the run broke)"
exit "$gatling_exit"
