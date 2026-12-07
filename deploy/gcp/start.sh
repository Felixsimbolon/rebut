#!/usr/bin/env bash
# Starts a stopped VM and brings the whole stack back up (only the demo and Caddy have a restart policy).
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
gcloud compute instances start "$VM_NAME" --zone "$ZONE"
wait_for_ssh
gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command \
  "cd ~/rebut && sudo docker compose -f docker-compose.yml -f docker-compose.public.yml --profile demo up -d"
