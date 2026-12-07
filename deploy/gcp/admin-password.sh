#!/usr/bin/env bash
# Prints the admin account of the deployed demo, read from ~/rebut.env on the VM.
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command "grep -E '^DEMO_ADMIN_(USERNAME|PASSWORD)=' ~/rebut.env"
