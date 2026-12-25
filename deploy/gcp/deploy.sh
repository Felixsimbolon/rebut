#!/usr/bin/env bash
# Creates the VM if it does not exist, copies the committed code at HEAD to it and starts the live demo behind HTTPS.
# Run it again after a new commit to update the demo. Meant for Google Cloud Shell, where gcloud is logged in already.
#   deploy/gcp/deploy.sh
#   SCALE=1 deploy/gcp/deploy.sh   two of each service behind the load balancer; without it, one of each again
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
cd "$repo_root"

gcloud services enable compute.googleapis.com --quiet

# A static address, so the URL stays the same when the VM is stopped and started.
if ! gcloud compute addresses describe "$ADDRESS_NAME" --region "$REGION" > /dev/null 2>&1; then
  gcloud compute addresses create "$ADDRESS_NAME" --region "$REGION"
fi
ip=$(gcloud compute addresses describe "$ADDRESS_NAME" --region "$REGION" --format 'value(address)')
# sslip.io answers 34-1-2-3.sslip.io with 34.1.2.3, so Caddy can get a Let's Encrypt certificate without a domain.
# Set PUBLIC_HOST to your own domain instead once its A record points at the address.
host=${PUBLIC_HOST:-${ip//./-}.sslip.io}

if ! gcloud compute firewall-rules describe "$FIREWALL_RULE" > /dev/null 2>&1; then
  gcloud compute firewall-rules create "$FIREWALL_RULE" --network default --direction INGRESS \
    --allow tcp:80,tcp:443 --target-tags "$TAG" --source-ranges 0.0.0.0/0
fi

if ! gcloud compute instances describe "$VM_NAME" --zone "$ZONE" > /dev/null 2>&1; then
  gcloud compute instances create "$VM_NAME" --zone "$ZONE" --machine-type "$MACHINE_TYPE" \
    --image-family "$IMAGE_FAMILY" --image-project "$IMAGE_PROJECT" \
    --boot-disk-size "${DISK_GB}GB" --boot-disk-type pd-balanced \
    --address "$ip" --tags "$TAG"
fi
wait_for_ssh

if ! git diff --quiet HEAD --; then
  echo "Warning: tracked files have uncommitted changes. Only what is committed at HEAD is deployed." >&2
fi
# git archive writes tracked files only, so untracked .env files or keys cannot go along.
if git ls-files | grep -iE '(^|/)(\.env|id_rsa|id_ed25519|credentials[^/]*)$|\.(pem|key|p12|jks|tfvars)$'; then
  echo "The files above look like secrets and are tracked. Not deploying." >&2
  exit 1
fi
commit=$(git rev-parse HEAD)
mkdir -p deploy/gcp/target
archive=deploy/gcp/target/rebut-src.tar.gz
git archive --format=tar.gz --prefix=rebut/ -o "$archive" HEAD
gcloud compute scp "$archive" deploy/gcp/vm-up.sh "$VM_NAME:" --zone "$ZONE"
gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command "bash ~/vm-up.sh '$host' '$commit' '${SCALE:-0}'"

echo
echo "The demo:     https://$host/"
echo "Rush page:    https://$host/rush.html"
echo "Admin login:  shown above on the first deploy; later: deploy/gcp/admin-password.sh"
echo "Stop billing: deploy/gcp/stop.sh (keeps the data), or deploy/gcp/delete.sh (removes everything)"
