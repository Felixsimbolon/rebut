#!/usr/bin/env bash
# Prints the numbers of one load run from what run.sh copied to its STATS_OUT directory.
#
#   load-tests/report.sh <statsOutDir> [gatlingStartEpoch gatlingEndEpoch]
#
# Gatling's own figures come from index.html (percentiles are Gatling's), the per-buyer figures from buyers.csv, and with the two
# epochs that run.sh prints, the Order and gateway figures from Prometheus on localhost:9090 (skipped when it is not running).
set -euo pipefail

dir=${1:?statsOutDir}
start=${2:-}
end=${3:-}

echo "[report] gatling, from $dir/index.html (ms; groups are the buyers' own waiting times)"
awk '
  /<tr id="[^"]*"( data-parent="[^"]*")? ?>/ {
    match($0, /id="[^"]*"/); id = substr($0, RSTART + 4, RLENGTH - 5)
    parent = ""
    if (match($0, /data-parent="[^"]*"/)) parent = substr($0, RSTART + 13, RLENGTH - 14)
    row = id; col = 0
  }
  row != "" && /class="ellipsed-name">/ {
    name = $0; sub(/.*class="ellipsed-name">/, "", name); sub(/<.*/, "", name)
    path[row] = (parent in path) && parent != "ROOT" ? path[parent] " / " name : name
  }
  row != "" && /class="value (total|ok|ko) col-[0-9]+">/ {
    match($0, /col-[0-9]+/); c = substr($0, RSTART + 4, RLENGTH - 4)
    match($0, />[^<]*</); v[row, c] = substr($0, RSTART + 1, RLENGTH - 2)
  }
  /<\/tr>/ { if (row != "") { order[++n] = row }; row = "" }
  END {
    printf "%-72s %7s %7s %6s %8s %8s %8s\n", "request or group", "total", "failed", "fail%", "p50", "p95", "p99"
    for (i = 1; i <= n; i++) {
      r = order[i]
      printf "%-72s %7s %7s %6s %8s %8s %8s\n", path[r], v[r, 2], v[r, 4], v[r, 5], v[r, 8], v[r, 10], v[r, 11]
    }
  }' <(sed 's|</tr>|</tr>\n|g' "$dir/index.html")

echo "[report] failures by message (all requests; bot refusals are named 'bot order accepted')"
awk '
  /class="error-col-1/ { match($0, />[^<]*</); msg = substr($0, RSTART + 1, RLENGTH - 2) }
  /class="value error-col-2/ { match($0, />[^<]*</); printf "  %6s  %s\n", substr($0, RSTART + 1, RLENGTH - 2), msg }
' "$dir/index.html"

awk '
  /class="error-col-1/ { match($0, />[^<]*</); msg = substr($0, RSTART + 1, RLENGTH - 2) }
  /class="value error-col-2/ {
    match($0, />[^<]*</); n = substr($0, RSTART + 1, RLENGTH - 2) + 0
    if (msg ~ /^bot order accepted, found 403/) bot403 += n
    else if (msg ~ /^bot order accepted, found 429/) bot429 += n
    else if (msg ~ /^bot order accepted/) botother += n
    else if (msg ~ /found 429/) buyer429 += n
    else if (msg ~ /found 403/) buyer403 += n
  }
  END { printf "[report] bots: 403=%d 429=%d other failures=%d; normal buyers: 429=%d 403=%d\n", bot403, bot429, botother, buyer429, buyer403 }
' "$dir/index.html"

if [[ -f "$dir/buyers.csv" ]]; then
  echo "[report] buyers.csv: outcomes"
  awk -F, 'NR > 1 { q[$10]++; f[$12]++; s[$13]++; n++ }
    END {
      printf "  buyers=%d\n", n
      for (k in q) printf "  queue end %-12s %d\n", (k == "" ? "(none)" : k), q[k]
      for (k in f) printf "  first outcome %-10s %d\n", (k == "" ? "(none)" : k), f[k]
      for (k in s) printf "  final status %-12s %d\n", (k == "" ? "(none)" : k), s[k]
    }' "$dir/buyers.csv"
  awk -F, 'NR > 1 { if ($13 == "SOLD_OUT_AT_THE_DOOR") door++; else if ($13 == "SOLD_OUT") order++ }
    END { printf "  sold out at the door (stock gate, no order row)=%d  sold out by Order=%d\n", door, order }' "$dir/buyers.csv"
  # Quartile 1 is the first quarter of the buyers by arrival (and by join, with a room). "Won" is a first outcome of HELD.
  for seqcol in 2 3; do
    name=$([[ $seqcol == 2 ]] && echo arrival || echo join)
    awk -F, -v col="$seqcol" -v name="$name" 'NR > 1 && $col != "" { seq[NR] = $col + 0; n++; if ($col + 0 > max) max = $col + 0; row[NR] = $0 }
      END {
        if (n == 0) exit
        for (r in row) {
          split(row[r], x, ","); qt = int((seq[r] - 1) * 4 / max) + 1
          buyers[qt]++
          if (x[12] == "HELD") { won[qt]++; tickets[qt] += x[4]; total += x[4] }
        }
        printf "[report] fairness by %s quartile (buyers, won, tickets won, share of tickets won)\n", name
        for (qt = 1; qt <= 4; qt++) printf "  Q%d  buyers=%d  won=%d  tickets=%d  share=%.1f%%\n", qt, buyers[qt], won[qt], tickets[qt], (total > 0 ? 100 * tickets[qt] / total : 0)
      }' "$dir/buyers.csv"
  done
fi

if [[ -n "$start" && -n "$end" ]] && curl -fs localhost:9090/-/healthy >/dev/null 2>&1; then
  window=$((end - start + 1))
  echo "[report] prometheus, window ${window}s ending at $end (samples every 5 s, so a shorter peak can be missed)"
  prom() {
    local value
    value=$(curl -fs localhost:9090/api/v1/query --data-urlencode "query=$1" --data-urlencode "time=$end" |
      sed -n 's/.*"value":\[[^,]*,"\([^"]*\)"\].*/\1/p')
    printf '  %-46s %s\n' "$2" "${value:-n/a}"
  }
  for app in order-service gateway; do
    prom "sum(jvm_gc_pause_seconds_sum{application=\"$app\"}) - (sum(jvm_gc_pause_seconds_sum{application=\"$app\"} offset ${window}s) or vector(0))" "$app GC pauses total (s)"
    prom "max_over_time((sum(jvm_gc_pause_seconds_sum{application=\"$app\"}) - sum(jvm_gc_pause_seconds_sum{application=\"$app\"} offset 5s))[${window}s:5s])" "$app GC longest 5 s step (s)"
    prom "max(max_over_time(jvm_memory_committed_bytes{application=\"$app\",area=\"heap\"}[${window}s])) / 1048576" "$app heap committed max (MiB)"
  done
  prom "max(max_over_time(hikaricp_connections_pending{application=\"order-service\"}[${window}s]))" "Order pending connections (max)"
  prom "max(max_over_time(outbox_oldest_unpublished_age_seconds{application=\"order-service\"}[${window}s]))" "Order outbox oldest (max, s)"
  prom "sum(gateway_ratelimit_failopen_total) - (sum(gateway_ratelimit_failopen_total offset ${window}s) or vector(0))" "gateway rate limit fail-open"
  prom "sum(gateway_waitingroom_joined_total) - (sum(gateway_waitingroom_joined_total offset ${window}s) or vector(0))" "gateway room joined"
  prom "sum(gateway_waitingroom_admitted_total) - (sum(gateway_waitingroom_admitted_total offset ${window}s) or vector(0))" "gateway room admitted"
  prom "sum(gateway_waitingroom_skipped_abandoned_total) - (sum(gateway_waitingroom_skipped_abandoned_total offset ${window}s) or vector(0))" "gateway room skipped (abandoned)"
  prom "sum(gateway_waitingroom_tokens_rejected_total) - (sum(gateway_waitingroom_tokens_rejected_total offset ${window}s) or vector(0))" "gateway room tokens rejected (403)"
  prom "sum(gateway_waitingroom_redis_failures_total) - (sum(gateway_waitingroom_redis_failures_total offset ${window}s) or vector(0))" "gateway room Redis failures"
fi
