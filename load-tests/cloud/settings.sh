#!/usr/bin/env bash
# Settings and helpers shared by the scripts that run on the laptop. Source it, it runs nothing.
# Every value can be set from the environment for one call, for example:
#   MACHINE_TYPE=n2-standard-4 load-tests/cloud/create-vm.sh
# The project is not set here: gcloud uses the one chosen with `gcloud init`, or CLOUDSDK_CORE_PROJECT if set.

VM_NAME=${VM_NAME:-rebut-load}

# Jakarta, the closest region to the laptop, so ssh and scp stay quick. The series itself does not depend on the zone.
ZONE=${ZONE:-asia-southeast2-a}

# 8 vCPUs and 32 GB: four times the laptop's cores, and no more than the 8 vCPUs the free trial is believed to allow
# (not confirmed, see README.md). N2 rather than E2 because E2 can land on Intel or AMD hosts; run-series-vm.sh records
# the CPU platform the VM got either way.
MACHINE_TYPE=${MACHINE_TYPE:-n2-standard-8}

IMAGE_FAMILY=${IMAGE_FAMILY:-ubuntu-2404-lts-amd64}
IMAGE_PROJECT=${IMAGE_PROJECT:-ubuntu-os-cloud}

# SSD, so the disk is not the new bottleneck the run is meant to rule out, and 100 GB because the Docker images, their
# build layers, the Maven caches (host and Gatling container) and the results need tens of GB, while a Persistent Disk's
# throughput also grows with its size.
DISK_TYPE=${DISK_TYPE:-pd-ssd}
DISK_GB=${DISK_GB:-100}

# GCP deletes the VM and its boot disk by itself after this many hours, so a forgotten VM cannot bill for days.
# Fetch the results before then.
MAX_RUN_HOURS=${MAX_RUN_HOURS:-8}

# Git Bash rewrites arguments that look like Unix paths, which breaks remote paths given to gcloud.
export MSYS_NO_PATHCONV=1

cloud_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd "$cloud_dir/../.." && pwd)

require_gcloud() {
  command -v gcloud > /dev/null || {
    echo "gcloud is not installed or not on PATH; see load-tests/cloud/README.md, step 1." >&2
    exit 1
  }
  project=$(gcloud config get-value project 2> /dev/null || true)
  if [[ -z "$project" ]]; then
    echo "No project selected. Run: gcloud init   (or gcloud config set project <id>)" >&2
    exit 1
  fi
}

# A fresh VM refuses ssh for a short while after it reports RUNNING, and the first ssh also creates a key pair.
wait_for_ssh() {
  local attempt
  for attempt in 1 2 3 4 5 6 7 8 9 10; do
    if gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command true > /dev/null 2>&1; then
      return 0
    fi
    echo "ssh not ready yet (try $attempt of 10), waiting 15 s"
    sleep 15
  done
  echo "ssh to $VM_NAME did not work; run it by hand to see the error: gcloud compute ssh $VM_NAME --zone $ZONE" >&2
  return 1
}
