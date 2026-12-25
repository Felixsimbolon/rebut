#!/usr/bin/env bash
# Settings shared by the deploy scripts. Source it, it runs nothing. Every value can be set from the environment.
# The project is the one gcloud uses: `gcloud config set project ...`, or CLOUDSDK_CORE_PROJECT.

VM_NAME=${VM_NAME:-rebut-demo}
REGION=${REGION:-asia-southeast2}
ZONE=${ZONE:-asia-southeast2-a}
# 4 vCPUs and 16 GB: the stack's memory limits add up to about 6 GB, and the images are built on the VM.
# SCALE=1 starts more containers, with higher limits in total; set a larger type here if the VM runs short.
MACHINE_TYPE=${MACHINE_TYPE:-e2-standard-4}
DISK_GB=${DISK_GB:-50}
IMAGE_FAMILY=${IMAGE_FAMILY:-ubuntu-2404-lts-amd64}
IMAGE_PROJECT=${IMAGE_PROJECT:-ubuntu-os-cloud}
# Network tag the firewall rule below opens 80 and 443 for. Nothing else is opened beyond GCP's defaults (ssh).
TAG=${TAG:-rebut-demo-web}
ADDRESS_NAME=${ADDRESS_NAME:-rebut-demo-ip}
FIREWALL_RULE=${FIREWALL_RULE:-rebut-demo-allow-web}

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)

require_gcloud() {
  command -v gcloud > /dev/null || { echo "gcloud is not installed. Use Google Cloud Shell, which has it." >&2; exit 1; }
  if [[ -z $(gcloud config get-value project 2> /dev/null) && -z ${CLOUDSDK_CORE_PROJECT:-} ]]; then
    echo "No project chosen. Run: gcloud config set project YOUR_PROJECT_ID" >&2
    exit 1
  fi
}

wait_for_ssh() {
  for _ in $(seq 1 30); do
    if gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command true --quiet > /dev/null 2>&1; then return 0; fi
    sleep 10
  done
  echo "The VM did not answer ssh in 5 minutes." >&2
  exit 1
}
