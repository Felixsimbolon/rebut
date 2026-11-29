#!/usr/bin/env bash
# Creates the VM the series runs on. Shows what it will create and asks first, because it bills while it exists.
#   load-tests/cloud/create-vm.sh [-y]
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud

if gcloud compute instances describe "$VM_NAME" --zone "$ZONE" > /dev/null 2>&1; then
  echo "A VM named $VM_NAME already exists in $ZONE. Delete it first (delete-vm.sh) or set VM_NAME." >&2
  exit 1
fi

cat <<INFO
Project:       $project
VM:            $VM_NAME in $ZONE
Machine type:  $MACHINE_TYPE
Boot disk:     $DISK_GB GB $DISK_TYPE, deleted with the VM
Image family:  $IMAGE_FAMILY ($IMAGE_PROJECT)
Auto delete:   after $MAX_RUN_HOURS hours
INFO
if [[ "${1:-}" != -y ]]; then
  read -r -p "Create it? [y/N] " answer
  [[ "$answer" == [yY] ]] || { echo "Nothing created."; exit 0; }
fi

# DELETE and not STOP: a stopped VM keeps its disk, and the disk keeps billing.
gcloud compute instances create "$VM_NAME" \
  --zone "$ZONE" \
  --machine-type "$MACHINE_TYPE" \
  --image-family "$IMAGE_FAMILY" --image-project "$IMAGE_PROJECT" \
  --boot-disk-size "${DISK_GB}GB" --boot-disk-type "$DISK_TYPE" --boot-disk-auto-delete \
  --max-run-duration "${MAX_RUN_HOURS}h" --instance-termination-action DELETE \
  --labels purpose=rebut-load \
  --metadata "rebut-disk-type=$DISK_TYPE,rebut-disk-gb=$DISK_GB"

echo
echo "Created. Next: load-tests/cloud/push-code.sh"
echo "When you are done: load-tests/cloud/delete-vm.sh"
