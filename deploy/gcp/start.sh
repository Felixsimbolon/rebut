#!/usr/bin/env bash
# Starts a stopped VM and brings the whole stack back up, including a service left down with the Kill button.
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
gcloud compute instances start "$VM_NAME" --zone "$ZONE"
wait_for_ssh
# Single quotes: the list of compose files is read on the VM. A VM deployed before the list was written has one of each.
gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command \
  'cd ~/rebut && sudo docker compose $(cat .compose-files 2> /dev/null || echo -f docker-compose.yml -f docker-compose.public.yml) --profile demo up -d'
