#!/usr/bin/env bash
# Copies the committed code at HEAD to ~/rebut on the VM. Run it again after a new commit.
#   load-tests/cloud/push-code.sh
# The repository is private and nothing on the VM can reach GitHub: no key, token or .git is copied.
# git archive writes tracked files only, so untracked files (CLAUDE.md, local keys, .env files) cannot go along.
set -euo pipefail
# shellcheck source=settings.sh
source "$(dirname "$0")/settings.sh"
require_gcloud
cd "$repo_root"

if ! git diff --quiet HEAD --; then
  echo "Warning: tracked files have uncommitted changes. Only what is committed at HEAD is copied." >&2
fi

# A second check on top of git archive, in case someone committed one by mistake.
if git ls-files | grep -iE '(^|/)(\.env|id_rsa|id_ed25519|credentials[^/]*)$|\.(pem|key|p12|jks|tfvars)$'; then
  echo "The files above look like secrets and are tracked. Not copying." >&2
  exit 1
fi

commit=$(git rev-parse HEAD)
# Relative on purpose: gcloud on Windows does not understand Git Bash's /tmp or /d/ paths, and a C: path reads as a host.
archive=load-tests/target/rebut-src.tar.gz
mkdir -p load-tests/target
git archive --format=tar.gz --prefix=rebut/ -o "$archive" HEAD
echo "Archive of ${commit:0:10}: $(du -h "$archive" | cut -f1)"

wait_for_ssh
gcloud compute scp "$archive" "$VM_NAME:~/rebut-src.tar.gz" --zone "$ZONE"

# Files committed from Windows lose their execute bit in git, and series.sh runs run.sh directly.
gcloud compute ssh "$VM_NAME" --zone "$ZONE" --command "set -e; mkdir -p ~/rebut; \
  tar -xzf ~/rebut-src.tar.gz --strip-components=1 -C ~/rebut; rm ~/rebut-src.tar.gz; \
  chmod +x ~/rebut/mvnw ~/rebut/load-tests/*.sh ~/rebut/load-tests/cloud/*.sh ~/rebut/load-tests/experiments/stall-watch/*.sh; \
  echo $commit > ~/rebut/.pushed-commit; echo unpacked ${commit:0:10} to ~/rebut"

echo
echo "Next: load-tests/cloud/ssh-vm.sh '~/rebut/load-tests/cloud/setup-vm.sh'"
