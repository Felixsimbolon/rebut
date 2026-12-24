#!/usr/bin/env bash
# Recreates the gateway so its JVM is cold, then sends a burst at once from a container on the compose network.
#
#   load-tests/experiments/cold-gateway-burst/run.sh <tries> <403|mixed> [compose override]
#
# Needs the stack up (docker compose -f docker-compose.yml -f docker-compose.load.yml up -d --build --wait gateway).
# Environment: N requests per burst (300), TIMEOUT seconds (60), SETTLE seconds between the health check and the
# burst, so the gateway's room directory has been filled (3).
# A try with a TIMEOUT in it saves the gateway's SIGQUIT thread dump to load-tests/target/cold-burst-dump-<try>.txt.
set -euo pipefail
tries=${1:?tries}
mode=${2:?mode}
extra=${3:-}
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../../.."
compose=(docker compose -f docker-compose.yml -f docker-compose.load.yml ${extra:+-f "$extra"})

# A room for a fresh event, so POST /orders without a token is a 403.
inventory=http://localhost:8081
event=$(curl -fsS -X POST $inventory/admin/events -H 'Content-Type: application/json' \
  -d "{\"name\":\"cold-burst-$RANDOM\"}" | sed 's/.*"id":"\([^"]*\)".*/\1/')
category=$(curl -fsS -X POST $inventory/admin/events/$event/categories -H 'Content-Type: application/json' \
  -d '{"name":"general","total":50,"price":150000}' | sed 's/.*"id":"\([^"]*\)".*/\1/')
curl -fsS -X POST localhost:9081/actuator/waitingroom/$event -H 'Content-Type: application/json' -d '{"rate":5}' >/dev/null

# The client runs inside the network, so Docker Desktop's port forwarding does not drop connections.
docker rm -f cold-burst-client >/dev/null 2>&1 || true
MSYS_NO_PATHCONV=1 docker run -d --name cold-burst-client --network rebut_default --memory 512m \
  -v "$(pwd -W 2>/dev/null || pwd)/load-tests/experiments/cold-gateway-burst:/b" \
  -v "$(pwd -W 2>/dev/null || pwd)/load-tests/src/test/resources:/key:ro" eclipse-temurin:25-jdk \
  sh -c 'javac -d /tmp/cls /b/Burst.java && sleep infinity' >/dev/null
until MSYS_NO_PATHCONV=1 docker exec cold-burst-client test -f /tmp/cls/Burst.class 2>/dev/null; do sleep 1; done

hung=0
for i in $(seq 1 "$tries"); do
  "${compose[@]}" up -d --force-recreate --no-deps gateway >/dev/null
  until curl -sf localhost:9081/actuator/health >/dev/null; do sleep 0.5; done
  sleep "${SETTLE:-3}"
  out=$(MSYS_NO_PATHCONV=1 docker exec cold-burst-client java -cp /tmp/cls Burst http://gateway:8080 \
    "$category" "$event" "${N:-300}" "$mode" "${TIMEOUT:-60}")
  echo "[try $i] $out"
  if grep -q TIMEOUT <<<"$out"; then
    hung=$((hung + 1))
    docker exec rebut-gateway-1 kill -3 1
    sleep 1
    docker logs rebut-gateway-1 2>&1 | sed -n '/Full thread dump/,$p' > "load-tests/target/cold-burst-dump-$i.txt"
  fi
done
docker rm -f cold-burst-client >/dev/null
echo "tries=$tries tries_with_timeouts=$hung"
