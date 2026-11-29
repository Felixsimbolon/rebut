#!/usr/bin/env bash
# Deletes the VM and its disks, then lists what is left in the project so a leftover shows up.
#   load-tests/cloud/delete-vm.sh [-y]
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud

echo "This deletes $VM_NAME in $ZONE (project $project) and every disk attached to it. Results still on the VM are lost."
echo "Fetched them already? Look in load-tests/target/ for gcp-* directories."
if [[ "${1:-}" != -y ]]; then
  read -r -p "Type the VM name to confirm: " answer
  [[ "$answer" == "$VM_NAME" ]] || { echo "Not confirmed, nothing deleted."; exit 1; }
fi

gcloud compute instances delete "$VM_NAME" --zone "$ZONE" --delete-disks all --quiet

echo
echo "Left in the project (both lists should be empty, or hold only things you made yourself):"
gcloud compute instances list
gcloud compute disks list
