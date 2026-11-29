#!/usr/bin/env bash
# Copies the newest results tarball from the VM into load-tests/target/gcp-<date>/ on the laptop and unpacks it.
#   load-tests/cloud/fetch-results.sh [run name, for example gcp-2026-11-30-0912]
# Do this before delete-vm.sh: the tarball only exists on the VM's disk.
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
cd "$repo_root"

name=${1:-}
if [[ -z "$name" ]]; then
  name=$(gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command 'basename "$(readlink -f ~/rebut-results/latest.tar.gz)" .tar.gz' | tail -n 1 | tr -d '\r')
fi
if [[ "$name" != gcp-* ]]; then
  echo "No results tarball found on the VM (got: '$name'). Has run-series-vm.sh finished? tail ~/run-series.out" >&2
  exit 1
fi

mkdir -p load-tests/target
# Relative paths: gcloud on Windows reads a C: path as a host name.
gcloud compute scp "$VM_NAME:~/rebut-results/$name.tar.gz" "load-tests/target/$name.tar.gz" --zone "$ZONE"
tar -xzf "load-tests/target/$name.tar.gz" -C load-tests/target

echo
echo "Unpacked to load-tests/target/$name/"
echo "Start with promises.txt, then s1/analysis.txt, s1/driver.log and host-info.txt."
[[ -f "load-tests/target/$name/promises.txt" ]] && tail -n 3 "load-tests/target/$name/promises.txt"
echo "Next: load-tests/cloud/delete-vm.sh"
