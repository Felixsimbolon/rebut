#!/usr/bin/env bash
# Stops the VM: the machine is no longer billed, the disk and the static address still are (a few dollars a month).
# Start it again with: deploy/gcp/start.sh
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
gcloud compute instances stop "$VM_NAME" --zone "$ZONE"
