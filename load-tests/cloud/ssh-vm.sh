#!/usr/bin/env bash
# Opens a shell on the VM, or runs one command there.
#   load-tests/cloud/ssh-vm.sh
#   load-tests/cloud/ssh-vm.sh 'tail -n 20 ~/run-series.out'
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud

if [[ $# -gt 0 ]]; then
  gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command "$*"
else
  gcloud compute ssh "$VM_NAME" --zone "$ZONE"
fi
