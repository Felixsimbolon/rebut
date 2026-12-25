# The live demo on Google Cloud

https://rebut-demo.vercel.app is only the browser simulation (`?fixture`): no service runs behind it. These scripts
run the real stack, every service from `docker-compose.yml` with the `demo` profile, on one VM, with Caddy in front
for HTTPS.

## Deploy

In [Google Cloud Shell](https://shell.cloud.google.com) (gcloud is logged in there already):

```bash
gcloud config set project YOUR_PROJECT_ID
git clone https://github.com/Felixsimbolon/rebut && cd rebut
deploy/gcp/deploy.sh
```

The first run creates a static address, a firewall rule for ports 80 and 443 and an `e2-standard-4` VM in Jakarta,
installs Docker and builds every image on the VM: 15 to 25 minutes. It ends with the URL, of the form
`https://34-1-2-3.sslip.io/`, and, on the first run only, the admin password. `deploy/gcp/admin-password.sh` shows it
again. Run `deploy/gcp/deploy.sh` again after a new commit to update the demo; the password and data are kept.

The same file on the VM, `~/rebut.env`, holds `IDENTITY_KEY_ENCRYPTION_KEY`, the master key that identity's signing
keys are encrypted under. It is generated on the first deploy that needs it and then left alone. Do not change it: the
keys already in the database could not be read any more and identity would not start.

**A VM deployed before the identity service existed** needs nothing done by hand: the one-shot `db-init` service in
`docker-compose.yml` creates `identity_db` on the existing Postgres volume, so `vm-up.sh` does not have to. Accounts made
before are not migrated, the old admin login included: the admin is created again in `identity_db` from `~/rebut.env`.

To use your own domain, point its A record at the address and run `PUBLIC_HOST=demo.example.com deploy/gcp/deploy.sh`.

## Two of every service

```bash
SCALE=1 deploy/gcp/deploy.sh
```

This deploys the stack of `docker-compose.scale.yml` (see the main README) with the base file's memory limits. Caddy
and the demo stay as they are; the demo calls the load balancer. Leave `SCALE` out on the next deploy to go back to one
of each. `start.sh` brings up whatever was deployed last.

It has not been deployed this way. More containers need more memory: if the VM runs short, set `MACHINE_TYPE` before the
VM is created. The demo's Kill and Start buttons act on the first instance of a service only.

## What a visitor can do

- Browse the store, sign up, buy, pay on Rebut Pay, and watch the rush page live.
- Start rush, Stop rush, Kill and Start need the admin account (`REBUT_DEMO_LOCK_CONTROLS=true` in
  `docker-compose.public.yml`), because the demo service holds the Docker socket. So does Manage events, as before.
- Only Caddy's ports 80 and 443 are published; Postgres, Kafka, RabbitMQ and the gateway are not.

## Cost and stopping

An `e2-standard-4` in `asia-southeast2` runs all month for roughly US$120 to 150, plus the disk and the address.

```bash
deploy/gcp/stop.sh
```

```bash
deploy/gcp/start.sh
```

```bash
deploy/gcp/delete.sh
```

`stop.sh` stops paying for the machine and keeps the disk and the address; `start.sh` brings the demo back at the
same URL; `delete.sh` removes the VM, its disk, the address and the firewall rule.
