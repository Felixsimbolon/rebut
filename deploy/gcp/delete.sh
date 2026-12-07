#!/usr/bin/env bash
# Deletes the VM with its disk, the static address and the firewall rule. The data and the admin password go too.
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
gcloud compute instances delete "$VM_NAME" --zone "$ZONE" --quiet || true
gcloud compute addresses delete "$ADDRESS_NAME" --region "$REGION" --quiet || true
gcloud compute firewall-rules delete "$FIREWALL_RULE" --quiet || true
