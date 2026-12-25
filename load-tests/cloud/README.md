# Running the stall series on a Google Cloud VM

The six runs of 2026-11-29 (`load-tests/RESULTS.md`, "Stalls under load") ran on a laptop with 2 cores, where the Docker VM had 4 CPUs that were shared with everything else on the machine. The question these scripts answer is whether the failures that remain (504s, slow starts, 60 second timeouts) come from that laptop's CPU and disk. The same stack, the same `series.sh` and the same labels (`off1 on1 off2 on2 off3 on3`) run on a rented Linux machine with 8 vCPUs and an SSD. If the failures stay, the laptop was not the cause. If they go, the laptop was part of it, but see "What this does and does not tell you" before saying which part.

The scripts were run once, on 2026-11-29; the first try needed three fixes (a literal backslash n in the create command, `MSYS_NO_PATHCONV` in the settings, a tilde in the scp paths), which are in. The result is in `load-tests/RESULTS.md`, "The same series on a Google Cloud VM": no buyer's request failed, the three promises held, and the causes of the laptop's hang, 504s and Redis timeouts were not found. What was checked, what that run showed and what is still untested is listed at the end.

## What the scripts do

| Script | Runs on | What it does |
| --- | --- | --- |
| `settings.sh` | laptop | VM name, zone, machine type, image, disk. Every value can be overridden from the environment. |
| `create-vm.sh` | laptop | Creates the VM after showing what it will create. |
| `push-code.sh` | laptop | Copies the committed code (`git archive` of HEAD) to `~/rebut` on the VM. No `.git`, no key, no token. |
| `ssh-vm.sh` | laptop | Opens a shell on the VM, or runs one command there. |
| `setup-vm.sh` | VM | Installs Docker Engine and the compose plugin, a Java 25 JDK, python3 and the small tools the scripts call. Can be run again. |
| `run-series-vm.sh` | VM | Starts the stack, runs the series with the sampler, checks the three promises, writes host info, packs everything into one tarball. |
| `fetch-results.sh` | laptop | Copies the tarball to `load-tests/target/gcp-<date>/` and unpacks it. |
| `delete-vm.sh` | laptop | Deletes the VM and its disk and lists what is left. |

All commands below are run from the repository root in Git Bash.

## Before you start: money

A VM bills for every hour it exists, and a disk bills for every hour it exists even when the VM is stopped. Two things keep that small: you delete everything at the end (step 10), and `create-vm.sh` sets the VM to delete itself after `MAX_RUN_HOURS` hours (8 by default) in case you forget.

**Check the free trial terms yourself, on Google's own page** (search for "Google Cloud free trial", or open https://cloud.google.com/free). Things to read there: whether your account qualifies, how much credit it gives and for how long, whether the trial limits the number of vCPUs or the machine types you may use, and what happens when it ends. I have not checked any of this and the scripts do not depend on a particular answer. The machine type is set to 8 vCPUs because that is believed to be within the trial's vCPU limit; confirm that in step 4.

For a price estimate for `n2-standard-8` plus a 100 GB `pd-ssd` disk for a few hours, use Google's pricing calculator (https://cloud.google.com/products/calculator). I did not look up prices.

## Step by step

### 1. Install the gcloud CLI and sign in

```sh
gcloud --version
```

If that prints a version you have it. If not, install the Google Cloud CLI for Windows from Google's page (search "install gcloud CLI") and open a new Git Bash.

```sh
gcloud init
```

It opens a browser to sign in, then asks which project to use. Pick an existing project or create one (a new project's id looks like `rebut-load-123456`). The project has to be linked to a billing account, which you can see in the console under Billing. Check what is selected:

```sh
gcloud config get-value project
```

**Cloud Shell as an alternative.** Cloud Shell is a terminal inside the Google Cloud console (the `>_` button at the top right), already signed in with `gcloud` installed. It is good for the console side of this guide: looking at quotas, `gcloud compute instances list`, `gcloud compute disks list`, deleting the VM. It is not a good place to run `push-code.sh`, because that script needs this repository, which is private and would have to be cloned there with GitHub credentials. Use Git Bash on the laptop for the whole flow. I have not tried Cloud Shell with these scripts.

### 2. Turn on the Compute Engine API

A new project cannot create VMs until this is on.

```sh
gcloud services enable compute.googleapis.com
```

It can take a minute, and it fails if the project has no billing account linked.

### 3. Set a budget alert (in the console, not in this repository)

1. Open https://console.cloud.google.com/billing and pick your billing account.
2. Go to **Budgets & alerts**, then **Create budget**.
3. Give it a name, choose the project, set an amount you would be sad to go past, and keep the alert thresholds (for example 50%, 90% and 100%).
4. Make sure the emails go to an address you read.

Why: a budget alert **does not stop anything**. It sends an email when spending crosses a line, so a forgotten VM is noticed after hours instead of at the end of the month. The real protection is step 10 and the auto delete.

### 4. Check the quota and the machine type

```sh
gcloud compute regions describe asia-southeast2 --format="yaml(quotas)" | grep -B1 -A1 -E "metric: (CPUS|N2_CPUS|SSD_TOTAL_GB)$"
gcloud compute machine-types list --zones asia-southeast2-a --filter="name=n2-standard-8"
```

The first shows the limits for vCPUs in the region (`CPUS`, `N2_CPUS`) and SSD disk space. `limit` should be at least 8 for the CPUs and at least 100 for `SSD_TOTAL_GB`. The second should list one row; an empty answer means this zone has no such machine, so set `ZONE=asia-southeast2-b` (or another zone) in the environment for every script. The same limits are on the console page IAM & Admin, Quotas. If you must lower something, `MACHINE_TYPE=n2-standard-4` and `DISK_GB=60` are plain overrides.

### 5. Create the VM

```sh
load-tests/cloud/create-vm.sh
```

It prints the project, zone, machine type and disk, and asks. It creates `rebut-load` in `asia-southeast2-a`: `n2-standard-8` (8 vCPUs, 32 GB), Ubuntu 24.04 LTS, 100 GB `pd-ssd` boot disk that is deleted with the VM. The new VM can only be reached with ssh; GCP's default network does not open the stack's ports (8080 and the rest) to the internet. If creation fails with "network default not found", your project has no default network; see Troubleshooting.

### 6. Push the code

Commit first: only what is committed at HEAD is copied, and the scripts of this directory have to be in that commit.

```sh
git status
load-tests/cloud/push-code.sh
```

The first ssh creates a key pair for you (it asks for a passphrase; an empty one is fine for a VM that lives for an afternoon) and waits until the new VM accepts connections, which can take a minute. The code ends up in `~/rebut` on the VM. The directory must be named `rebut`, because Docker Compose takes its project name from it and `run.sh` addresses the containers as `rebut-<service>-1`. Push again after a new commit; files you deleted in git stay on the VM until you delete the VM.

The repository is private and the VM has no GitHub key or token. The code goes laptop to VM through `gcloud compute scp`.

### 7. Set up the VM

```sh
load-tests/cloud/ssh-vm.sh '~/rebut/load-tests/cloud/setup-vm.sh'
```

Several minutes. It installs Docker Engine and the compose plugin from Docker's own apt repository, Temurin JDK 25 from the Adoptium apt repository (the Maven wrapper and the promise check run on the host), python3 for `analyze.py`, `jq`, `gawk`, `unzip`, `curl` and `tmux`, and adds your user to the `docker` group. That group only applies to new logins, so the next command is a new `ssh-vm.sh` call, which is automatic. It ends by printing the versions, and it warns if the kernel has no `/proc/pressure` files (the sampler needs them).

### 8. Run the series

```sh
load-tests/cloud/ssh-vm.sh '~/rebut/load-tests/cloud/run-series-vm.sh --detach'
```

`--detach` starts the run under `setsid` and `nohup` and returns at once, so closing the terminal, a dropped ssh or a laptop going to sleep does not stop it. The log is `~/run-series.out` on the VM.

What it does, in order:

1. Preflight: Docker answers, the pressure files exist, `./mvnw` starts. This is so a missing piece shows in the first minute and not after an hour.
2. `host-info.txt`: `nproc`, `free -m`, `lscpu`, the machine type and CPU platform from the metadata server, the disk type and size set by `create-vm.sh`, the block devices, Docker's version and cgroup driver, Java.
3. The stack from nothing, as on 2026-11-29: `down -v`, then `up --build --wait` with `docker-compose.yml` and `docker-compose.load.yml`, then `up -d prometheus`. The whole start took 157 s on 2026-11-29 (`timeline.txt`), images built included. The sampler and the docker stats loop run during the start too.
4. A **smoke run** of 40 buyers for 8 tickets (not in the 2026-11-29 run). It fills the Maven cache of the Gatling container and proves the promise check works. If it does not pass the check, the script stops here. `SKIP_SMOKE=1` skips it.
5. `series.sh` with the `rebut-sampler` container (`vm-sampler.sh` every 2 s) and `docker-stats-loop.sh` beside it, labels `off1 on1 off2 on2 off3 on3`. Each label recreates Order and the gateway, runs a 200:40 warm-up, a pause, the measured 700:140 run (the "on" labels with `WAITING_ROOM=1 ADMIT_RATE=40`), and a pause. The watchdog runs beside each. These are the commands and parameters of 2026-11-29.
6. `analyze.py` on the sampler output (`s1/analysis.txt`).
7. The three-promise check, written to `promises.txt`. See "The promise check" below.
8. The compose logs, then `docker compose down -v` (the VM is deleted afterwards, so nothing is kept), then one tarball: `~/rebut-results/gcp-<date and time>.tar.gz`, with `latest.tar.gz` pointing to it.

On the laptop the series took about an hour (00:24 to 01:23 in `RESULTS.md`) plus about 4.7 minutes for the cold start. On the VM on 2026-11-29 the cold start took 157 s and the series 27 min 40 s (`timeline.txt`), plus the smoke run before it.

Look at progress:

```sh
load-tests/cloud/ssh-vm.sh 'tail -n 20 ~/run-series.out'
load-tests/cloud/ssh-vm.sh 'tail -n 20 ~/rebut/load-tests/target/gcp-*/s1/driver.log'
```

Other settings go in front of the command, for example three runs only, or another output name:

```sh
load-tests/cloud/ssh-vm.sh 'LABELS="off1 on1 off2" RUN_NAME=gcp-try1 ~/rebut/load-tests/cloud/run-series-vm.sh --detach'
```

**Without `--detach`, with tmux**, if you prefer to watch it:

```sh
load-tests/cloud/ssh-vm.sh                       # opens a shell on the VM
tmux new -s series
~/rebut/load-tests/cloud/run-series-vm.sh        # runs in the foreground
# press Ctrl-b, then d, to leave it running; log out freely
tmux attach -t series                            # later, from a new ssh session
```

To stop a run: `ssh-vm.sh 'pkill -f series.sh; pkill -f run-series-vm.sh'`, then `docker compose down -v` on the VM if you want the stack gone. The tarball is still written.

### 9. Fetch the results

```sh
load-tests/cloud/fetch-results.sh
```

It copies the newest tarball to `load-tests/target/<run name>/` (the run name looks like `gcp-2026-11-30-0912`) and unpacks it. `load-tests/target/` is not committed. Do this before step 10: once the VM is deleted the results are gone.

What is in the directory:

- `promises.txt`: per run, whether the promise check passed, plus the swap, notification and bot-order lines of `run.sh`.
- `s1/driver.log`, `s1/*.run.log`, `s1/*.warmup.log`: the same files as `load-tests/target/stall-2026-11-29/s1/`.
- `s1/<label>/`: the Gatling report and `report.txt` per run, and `probes.log` and any `capture-*` directories from the watchdog.
- `s1/vm.tsv`, `s1/stats.txt`, `s1/analysis.txt`: the sampler, the docker stats loop and the analysis, for comparison with `load-tests/target/stall-2026-11-29/s1/analysis.txt`.
- `host-info.txt`, `timeline.txt`, `startup.log`, `compose-config.yml`, `compose-logs.txt`, `smoke.log`.

### 10. Delete the VM and the disk

```sh
load-tests/cloud/delete-vm.sh
```

It asks you to type the VM name, deletes the VM with `--delete-disks all`, and then runs the two listings below. Check them yourself afterwards, and look again later in the console (Compute Engine, VM instances and Disks) if you want to be sure:

```sh
gcloud compute instances list
gcloud compute disks list
```

Both should print `Listed 0 items.` (or only things you made yourself). A disk that is left behind keeps billing until you delete it: `gcloud compute disks delete <name> --zone asia-southeast2-a`. The budget alert from step 3 can stay.

## A series with two of every service

Set `SCALE=1` on the VM; the series and every run in it then use the scale files with the base file's memory limits:

```sh
load-tests/cloud/ssh-vm.sh "SCALE=1 ~/rebut/load-tests/cloud/run-series-vm.sh --detach"
```

This has not been run. The watchdog probes the first gateway and the first Order instance only, and `analyze.py` was
written for one of each, so read what it says about containers with that in mind.

## The promise check

The three promises (never more tickets sold than exist, held tickets always go back on sale, nobody charged without tickets or a refund; see the top of the main `README.md`) are checked by `run.sh` itself after every run: it starts `./mvnw -Pe2e -pl e2e-tests -am verify` with `VerifyLoadRunTest` on the VM host against the stack's published ports. On 2026-11-29 that step failed in all twelve calls because `series.sh` had exported `MSYS_NO_PATHCONV=1`, which stops Git Bash from converting the Maven wrapper's class path. The variable is unset for `run.sh` now, and on Linux it does nothing; on the VM the check ran in all 13 runs of 2026-11-29 (the smoke run, six warm-ups and six measured runs) and passed in each. The line `[e2e] load run: ...` is printed only after the check has passed, so `promises.txt` marks a run as "PROMISES HELD" when it is in the log and "NO RESULT" when it is not. Gatling's own pass or fail (over 1% of requests failed) is a different thing and is in the "gatling exit code" line.

## What this does and does not tell you

The VM differs from the laptop in more than CPU and disk, and a result should be read with that in mind:

- 8 vCPUs and 32 GB against a Docker VM of 4 CPUs and about 4.9 GB. The compose memory limits add up to more than 4.9 GB (see `RESULTS.md`) and far less than 32 GB, so memory oversubscription is gone too. A clean series would say "not the stack alone" and would not separate CPU from memory. To try separating them, run with the same CPUs and less memory: `MACHINE_TYPE=n2-highcpu-8` (8 vCPUs, 8 GB). That was run later on 2026-11-29 and was as clean as the 32 GB run, but 7.9 GB is still above the laptop Docker VM's 4.9 GB, so it does not separate memory from CPU and disk (see `RESULTS.md`).
- No swap is configured on the VM; the laptop's Docker VM had 2 GiB.
- Docker runs natively on Linux and not inside Docker Desktop's VM, so there is no Windows host between the containers and the hardware, and the sampler reads the real host.
- The smoke run (step 8.4) means off1 starts after the stack has seen a little traffic; on the laptop on 2026-11-29 it started from the freshly built stack.
- The gateway hang of 2026-11-23 has not been seen again, so six runs without it prove little either way.
- Six runs, one of each, were what 2026-11-29 had; the noise between runs there was large.
- **What the one VM series of 2026-11-29 gave:** no buyer's request failed in six runs, no sampler gap over 5 s, no swap, and the promises held; the hang, the 504s and the Redis timeouts did not occur, so they were not reproduced and their causes are not found. The `n2-highcpu-8` run made later that day (7.9 GB) was clean too, so 32 GB was not needed, but memory and CPU are still not separated. The bots sent about 100,000 requests per run on the VM against 10 to 101 on the laptop, so Gatling's "All Requests" failure rate reads about 98% and its totals cannot be compared with the laptop's; use the buyers' rows. Details are in `RESULTS.md`.

## Troubleshooting

- **`gcloud` asks to install PuTTY or a key tool on Windows.** Accept, or install OpenSSH for Windows. `gcloud compute ssh` uses whichever it finds.
- **Creation fails with `Quota 'CPUS' exceeded` or `N2_CPUS`.** The project or trial allows fewer vCPUs than asked. Lower with `MACHINE_TYPE=n2-standard-4`, or ask for more quota in the console (IAM & Admin, Quotas).
- **`ZONE_RESOURCE_POOL_EXHAUSTED`.** The zone has no capacity right now. `ZONE=asia-southeast2-b` (or `-c`), for every script.
- **`network default not found`.** Create the default network and its ssh rule, then run `create-vm.sh` again: `gcloud compute networks create default --subnet-mode=auto`, then `gcloud compute firewall-rules create default-allow-ssh --network default --allow tcp:22`.
- **ssh does not work right after creation.** `push-code.sh` retries for a few minutes. If it still fails, run `gcloud compute ssh rebut-load --zone asia-southeast2-a` by hand and read the message.
- **`permission denied` from Docker, or "docker does not answer".** The `docker` group applies to new ssh sessions only. Start a new `ssh-vm.sh` call. In an old session, `newgrp docker` also works.
- **"`/proc/pressure/cpu` is missing".** The kernel has pressure stall information switched off. Untested fix: add `psi=1` to the kernel command line (on Ubuntu images on GCP, the line `GRUB_CMDLINE_LINUX_DEFAULT` in `/etc/default/grub.d/50-cloudimg-settings.cfg`), `sudo update-grub`, `sudo reboot`, and run the script again.
- **A smoke run that fails.** `~/rebut/load-tests/target/gcp-*/smoke.log` has the Gatling and Maven output. The usual causes are the stack not healthy (`docker compose ps` in `~/rebut`) or Java missing from the PATH of a non-login shell.
- **Disk full.** `df -h /`. The images, build layers and Maven caches use tens of GB; raise `DISK_GB` for a new VM.

## What was checked and what was not

Checked, on the Windows laptop, without any cloud resource:

- Every script passes `bash -n`. `shellcheck` was not available, so it was not run.
- `git archive` of HEAD has no `.git`, no `CLAUDE.md` and no `target/` content, LF line endings, and the new scripts carry the execute bit (the old ones do not, which is why `push-code.sh` runs `chmod +x`).
- The sampler's cgroup loop was run against a fake directory tree with both layouts (`docker/<id>` and `system.slice/docker-<id>.scope`) and gives the 12 character ids that `analyze.py` expects.
- `summarize_promises` and `host_info` were run against fake logs.
- The Docker and Adoptium apt repositories list `docker-ce`, `docker-compose-plugin`, `docker-buildx-plugin` and `temurin-25-jdk` for Ubuntu 24.04 (noble).
- The `gcloud compute instances create` flags used (`--max-run-duration`, `--instance-termination-action`, `--boot-disk-type`, `--metadata`) exist in the installed gcloud.

Not checked before the run, each needing a real VM, and what the run of 2026-11-29 showed:

- `gcloud` calls against a project: create, ssh, scp and the series worked after the three fixes named at the top. The VM was deleted after the results were fetched and the instances and disks lists were empty afterwards (that listing is not saved in a file). The quota commands and the free trial's limits were not checked.
- `n2-standard-8` exists in `asia-southeast2-a` (the VM ran there, `host-info.txt`), and the Ubuntu 24.04 GCP kernel (7.0.0-1018-gcp) has `/proc/pressure`. `setup-vm.sh` end to end: the VM ended with Docker Engine 29.10.1 and Temurin 25.0.5.1 and the series ran; its output is not in the saved results, so how long it took and whether it needed a second run are not known.
- The sampler container with `--cgroupns=host` on Docker Engine with the systemd cgroup driver: it worked (`s1/vm.tsv` has the per-container cgroup columns and `analysis.txt` reports limit hits per container).
- The Gatling container's `chown` step and everything after it, including the promise check on the VM host: it worked, and the check passed in 13 of 13 runs.
- How long the series takes: 27 min 40 s for the six runs and 157 s for the cold start, plus the smoke run (`timeline.txt`).

Still not checked: the watchdog's `jcmd` sidecar on Linux (its rule never fired, so no capture was taken).
