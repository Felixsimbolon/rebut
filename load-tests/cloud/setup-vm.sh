#!/usr/bin/env bash
# Runs ON the VM. Installs what the series needs and can be run again.
#   ~/rebut/load-tests/cloud/setup-vm.sh
# Docker runs the stack and the Gatling container. The host needs a JDK because run.sh calls ./mvnw for the promise check.
set -euo pipefail

if [[ $(id -u) -eq 0 ]]; then
  echo "Run this as your normal ssh user, not root: the docker group is set up for that user." >&2
  exit 1
fi

export DEBIAN_FRONTEND=noninteractive
codename=$(. /etc/os-release && echo "$VERSION_CODENAME")

sudo apt-get update -qq
# unzip: mvnw falls back to a .tar.gz without it, which fails the wrapper's pinned SHA-256 of the .zip.
# gawk: report.sh was written against gawk, and Ubuntu's default awk is mawk.
sudo apt-get install -y -qq ca-certificates curl gnupg unzip jq gawk python3 tmux

sudo install -m 0755 -d /etc/apt/keyrings

sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $codename stable" |
  sudo tee /etc/apt/sources.list.d/docker.list > /dev/null

curl -fsSL https://packages.adoptium.net/artifactory/api/gpg/key/public | sudo gpg --dearmor --yes -o /etc/apt/keyrings/adoptium.gpg
echo "deb [signed-by=/etc/apt/keyrings/adoptium.gpg] https://packages.adoptium.net/artifactory/deb $codename main" |
  sudo tee /etc/apt/sources.list.d/adoptium.list > /dev/null

sudo apt-get update -qq
sudo apt-get install -y -qq docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin temurin-25-jdk

sudo systemctl enable --now docker
sudo usermod -aG docker "$USER"

echo
echo "docker:  $(sudo docker --version)"
echo "compose: $(sudo docker compose version)"
echo "java:    $(java -version 2>&1 | head -n 1)"
echo "python3: $(python3 --version)"
if [[ -r /proc/pressure/cpu ]]; then
  echo "pressure stall files: present"
else
  echo "pressure stall files: MISSING. vm-sampler.sh reads /proc/pressure; run-series-vm.sh will stop. See README.md, Troubleshooting." >&2
fi
echo
echo "Done. Open a new ssh session before the next step: the docker group only applies to new logins."
