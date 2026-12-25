#!/usr/bin/env bash
# Runs ON the VM, copied there by deploy.sh: installs Docker once, unpacks the code and (re)starts the demo.
#   bash ~/vm-up.sh PUBLIC_HOST COMMIT [SCALE]
set -euo pipefail
host=$1
commit=$2
scale=${3:-0}
export DEBIAN_FRONTEND=noninteractive

if ! command -v docker > /dev/null; then
  sudo apt-get update -qq
  sudo apt-get install -y -qq ca-certificates curl
  sudo install -m 0755 -d /etc/apt/keyrings
  sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  sudo chmod a+r /etc/apt/keyrings/docker.asc
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" |
    sudo tee /etc/apt/sources.list.d/docker.list > /dev/null
  sudo apt-get update -qq
  sudo apt-get install -y -qq docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
  sudo systemctl enable --now docker
fi

# The code is replaced on every deploy; the settings live next to it in ~/rebut.env and are kept.
rm -rf ~/rebut
mkdir -p ~/rebut
tar -xzf ~/rebut-src.tar.gz --strip-components=1 -C ~/rebut
rm ~/rebut-src.tar.gz
chmod +x ~/rebut/mvnw

if [[ ! -f ~/rebut.env ]]; then
  # Made once, here on the VM, so the password never travels through a command line or a log on the laptop side.
  umask 077
  printf 'DEMO_ADMIN_USERNAME=admin\nDEMO_ADMIN_PASSWORD=%s\nHOLD_DURATION=10m\n' "$(openssl rand -base64 18 | tr -d '/+=')" > ~/rebut.env
  first=1
fi
# The master key of identity's signing keys, made on the VM like the password. Separate from the block above so that
# a VM set up before it existed gets one too; once written it must never change, or the stored keys cannot be read.
if ! grep -q '^IDENTITY_KEY_ENCRYPTION_KEY=' ~/rebut.env; then
  printf 'IDENTITY_KEY_ENCRYPTION_KEY=%s\n' "$(openssl rand -base64 32)" >> ~/rebut.env
fi
grep -v '^PUBLIC_HOST=' ~/rebut.env > ~/rebut.env.new || true
echo "PUBLIC_HOST=$host" >> ~/rebut.env.new
mv ~/rebut.env.new ~/rebut.env
chmod 600 ~/rebut.env
cp ~/rebut.env ~/rebut/.env

cd ~/rebut
echo "$commit" > .deployed-commit
# The first build downloads Maven and every dependency: 10 to 20 minutes. Later ones reuse the layers.
files=(-f docker-compose.yml -f docker-compose.public.yml)
if [[ $scale == 1 ]]; then
  # The public file goes last: it takes away the ports the others publish.
  files=(-f docker-compose.yml -f docker-compose.scale.yml -f docker-compose.scale.limits.yml -f docker-compose.public.yml)
else
  # After a deploy at scale, "up" alone would leave the second instances running beside the new ones.
  sudo docker compose "${files[@]}" --profile scale rm -sf \
    lb gateway-2 order-service-2 inventory-service-2 payment-service-2 notification-service-2 identity-service-2
fi
# start.sh brings the VM back with the same files.
echo "${files[*]}" > .compose-files
sudo docker compose "${files[@]}" --profile demo up -d --build --remove-orphans
sudo docker compose "${files[@]}" --profile demo ps

if [[ ${first:-0} == 1 ]]; then
  echo
  echo "Admin account for Manage events and the rush controls:"
  grep -E '^DEMO_ADMIN_(USERNAME|PASSWORD)=' ~/rebut.env
  echo "Keep it somewhere safe. It is also in ~/rebut.env on the VM."
fi
echo "Deployed ${commit:0:10}. The demo needs a minute or two after this to finish starting."
