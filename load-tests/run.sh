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
# With a fourth argument, that compose service is killed with SIGKILL once the rush is under way
# and started again 5 seconds later, e.g. load-tests/run.sh 700 140 10 payment-service
#
# Environment:
#   SCALE          1 runs against two of each service behind the load balancer. Start the stack with:
#                  docker compose -f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.scale.limits.yml \
#                    -f docker-compose.load.yml up --build --wait
#                  A fourth argument names one instance, e.g. order-service-2.
#   EXTRA_COMPOSE  a compose override, used only by the kill and start commands. To apply an
#                  experiment, recreate the service with it yourself first.
#   BOTS           how many bots send POST /orders in a loop during the rush, each with its own buyer id (default 0)
#   BOT_SECONDS    how long the bots keep sending (default 20)
#   KILL_AFTER_ORDERS  orders of the run's category that must exist before the kill (default a quarter of the buyers).
#                  With Pattern B the stock gate keeps most buyers from writing a row, and one run had only 151 orders for
#                  700 buyers, so the default of 175 was never reached and the run waited for the kill indefinitely.
#   RESERVED       1 rushes numbered seats: <tickets> seats, 20 to a row. EXACT_SHARE percent of the buyers (default 50)
#                  name seats among the first FRONT_SEATS (default 40); the rest ask for the best available.
#   WAITING_ROOM   1 opens a waiting room for the run's event; buyers then queue, and bots (no token) must get no order
#   ADMIT_RATE     buyers let in per second, needed with WAITING_ROOM=1 unless ADAPTIVE=1, where it is the starting rate
#   OPENS_AT_DELAY with WAITING_ROOM=1, the sale opens this many seconds after the run creates the room; buyers who
#                  arrive earlier wait in the lobby and are drawn in random order. The queue wait then includes it.
#   ADAPTIVE       1, with WAITING_ROOM=1, lets the gateway move the rate between MIN_RATE and MAX_RATE to keep the p95
#                  of Order's answers under TARGET_P95 (a duration such as 500ms); those left out take its defaults
#   PUSH           1 makes buyers hold event streams (Server-Sent Events), the queue's and then the order's, instead
#                  of polling (the default).
#                  The gateway holds 2000 streams at once (gateway.stream.max-open); buyers above that poll and are
#                  counted as failed requests.
#   STATS_OUT      a directory to copy Gatling's report (index.html with the statistics table, and
#                  simulation.log) and the per-buyer buyers.csv into, with report.txt from load-tests/report.sh;
#                  without it the report's location is printed.
set -euo pipefail
cd "$(dirname "$0")/.."

buyers=${1:?buyers}
tickets=${2:?tickets}
ramp=${3:-10}
kill_service=${4:-}
compose_files=(-f docker-compose.yml)
services=(order-service inventory-service payment-service gateway notification-service)
# What Gatling calls: the services themselves, or the load balancer in front of their two instances.
gateway_url=http://gateway:8080
inventory_url=http://inventory-service:8080
management_url=http://gateway:9081
if [[ "${SCALE:-0}" == 1 ]]; then
  compose_files+=(-f docker-compose.scale.yml -f docker-compose.scale.limits.yml)
  services+=("${services[@]/%/-2}")
  gateway_url=http://lb:8080
  inventory_url=http://lb:8081
  management_url=http://lb:9081
fi
compose_files+=(-f docker-compose.load.yml)
compose=(docker compose "${compose_files[@]}" ${EXTRA_COMPOSE:+-f "$EXTRA_COMPOSE"})
run_file="$PWD/load-tests/target/load-run.properties"
verify_log="$PWD/load-tests/target/verify.log"
buyers_csv="$PWD/load-tests/target/buyers.csv"
waiting_room=${WAITING_ROOM:-0}
adaptive=${ADAPTIVE:-0}
if [[ "$waiting_room" == 1 ]]; then
  if [[ "$adaptive" != 1 ]]; then
    : "${ADMIT_RATE:?ADMIT_RATE is needed with WAITING_ROOM=1}"
  fi
elif [[ "$adaptive" == 1 || -n "${OPENS_AT_DELAY:-}" ]]; then
  echo "[load] ADAPTIVE and OPENS_AT_DELAY need WAITING_ROOM=1" >&2
  exit 1
fi
rm -f "$run_file" "$buyers_csv"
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
  for service in "${services[@]}"; do
    echo "$service=$(docker exec "rebut-$service-1" sh -c 'grep "^max " /sys/fs/cgroup/memory.events' | cut -d' ' -f2)"
  done | tr '\n' ' '
}
limits_before=$(limit_hits)

# Orders of the run's category, counted in Order's database.
order_count() {
  docker exec rebut-postgres-1 psql -U postgres -d order_db -tAc     "select count(*) from orders where category_id = '$category' and $1"
}

if [[ -n "$kill_service" ]]; then
  (
    # The simulation writes the run file when it starts, which is before the first buyer arrives, so
    # waiting a fixed time killed services before any work existed. Wait for orders instead: a quarter
    # of the buyers placed, or for Payment at least 10 orders already past "held", so charges are in flight.
    while [[ ! -f "$run_file" ]]; do sleep 1; done
    category=$(grep '^category=' "$run_file" | cut -d= -f2)
    if [[ "$kill_service" == payment-service* ]]; then
      until [[ $(order_count "status not in ('PENDING','HELD','SOLD_OUT','FAILED','EXPIRED')") -ge 10 ]]; do sleep 0.5; done
    else
      until [[ $(order_count true) -ge ${KILL_AFTER_ORDERS:-$((buyers / 4))} ]]; do sleep 0.5; done
    fi
    echo "[load] orders by status when $kill_service is killed: $(docker exec rebut-postgres-1 psql -U postgres -d order_db -tAc       "select string_agg(status || '=' || n, ' ' order by status) from (select status, count(*) n from orders where category_id = '$category' group by status) s")"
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
  -DgatewayUrl="$gateway_url" -DinventoryUrl="$inventory_url" \
  -Dbots="${BOTS:-0}" -DbotSeconds="${BOT_SECONDS:-20}" \
  -DwaitingRoom="$([[ "$waiting_room" == 1 ]] && echo true || echo false)" -DadmitRate="${ADMIT_RATE:-0}" \
  -DopensAtDelay="${OPENS_AT_DELAY:-0}" -Dadaptive="$([[ "$adaptive" == 1 ]] && echo true || echo false)" \
  -DminRate="${MIN_RATE:-0}" -DmaxRate="${MAX_RATE:-0}" -DtargetP95="${TARGET_P95:-}" \
  -Dpush="$([[ "${PUSH:-0}" == 1 ]] && echo true || echo false)" \
  -DmanagementUrl="$management_url" -DbuyersCsv=/src/load-tests/target/buyers.csv \
  -Dreserved="$([[ "${RESERVED:-0}" == 1 ]] && echo true || echo false)" \
  -DexactShare="${EXACT_SHARE:-50}" -DfrontSeats="${FRONT_SEATS:-40}" \
  -DrunFile=/src/load-tests/target/load-run.properties || gatling_exit=$?
gatling_end=$(date +%s)
echo "[load] gatling finished at $gatling_end"
# On Linux the container runs as root and leaves root-owned files in load-tests/target, which this script's own rm cannot
# remove at the next run. Docker Desktop maps ownership, so Git Bash does not need this.
if [[ "$(uname -s)" == Linux ]]; then
  docker run --rm -v "$repo/load-tests/target:/t" alpine chown -R "$(id -u):$(id -g)" /t
fi
wait

category=$(grep '^category=' "$run_file" | cut -d= -f2)
./mvnw -B -q -Pe2e -pl e2e-tests -am verify -Dtest=VerifyLoadRunTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dload.category="$category" -Dload.total="$tickets" -De2e.settleSeconds=900 | tee "$verify_log"

swap_after=$(swapped_out)
echo "[load] pages swapped out during the run: $((swap_after - swap_before))"
echo "[load] container memory limit hits before: $limits_before"
echo "[load] container memory limit hits after:  $(limit_hits)"

# A notified final status (CONFIRMED, PAYMENT_FAILED, REFUNDED, EXPIRED) needs a notification of that kind. The promise check
# above already fails the run if one is missing; this prints the numbers.
orders_final=$(docker exec rebut-postgres-1 psql -U postgres -d order_db -tAF' ' \
  -c "select id, status from orders where category_id = '$category'")
notified=$(docker exec rebut-postgres-1 psql -U postgres -d notification_db -tAF' ' -c "select order_id, kind from notifications")
echo "[load] notifications sent / expected: $(awk 'NR == FNR { if ($1 != "") sent[$1 " " $2] = 1; next }
  $2 ~ /^(CONFIRMED|PAYMENT_FAILED|REFUNDED|EXPIRED)$/ { expected++; if (($1 " " $2) in sent) found++ }
  END { printf "%d / %d", found, expected }' <(echo "$notified") <(echo "$orders_final"))"

# Bots send no token, so with a room none of their orders may exist, whatever status the gateway answered.
bot_orders=$(docker exec rebut-postgres-1 psql -U postgres -d order_db -tAc \
  "select count(*) from orders where category_id = '$category' and buyer_id like 'bot-%'")
echo "[load] bot orders in Order's database: $bot_orders"
bot_exit=0
if [[ "$waiting_room" == 1 && "$bot_orders" -gt 0 ]]; then
  echo "[load] FAILED: $bot_orders bot orders were created although the room was open"
  bot_exit=1
fi

# Gatling 3.16 has no stats.json; the numbers are in the report's index.html and the raw log.
report=$(ls -d load-tests/target/gatling/*/ | head -n 1)
if [[ -n "${STATS_OUT:-}" ]]; then
  mkdir -p "$STATS_OUT"
  cp "$report/index.html" "$report/simulation.log" "$STATS_OUT/"
  [[ -f "$buyers_csv" ]] && cp "$buyers_csv" "$STATS_OUT/"
  echo "[load] gatling report copied to $STATS_OUT"
  load-tests/report.sh "$STATS_OUT" "$gatling_start" "$gatling_end" | tee "$STATS_OUT/report.txt" || true
else
  echo "[load] gatling report: $report"
fi
echo "[load] gatling exit code: $gatling_exit (non-zero means over 1% of requests failed)"
[[ "$gatling_exit" -ne 0 ]] && exit "$gatling_exit"
exit "$bot_exit"
