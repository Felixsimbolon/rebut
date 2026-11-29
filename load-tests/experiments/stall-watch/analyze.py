"""Reads vm.tsv from vm-sampler.sh, driver.log and container-ids.txt of one series and prints, per phase, the stalls.

    python -I analyze.py <series dir> [gap threshold seconds]

A stall here is a gap between two samples of more than the threshold (the loop itself takes about 2.7 s per
sample because it reads every cgroup), or a pressure interval with a high share of stalled time.
"""
import re, sys, os, collections

d = sys.argv[1]
gap_thr = float(sys.argv[2]) if len(sys.argv) > 2 else 5.0

rows = []
for line in open(os.path.join(d, "vm.tsv")):
    if line.startswith("#") or not line.strip():
        continue
    f = line.rstrip("\n").split("\t")
    epoch, up = f[0].split()
    mem_some, mem_full = [int(x) for x in f[1].split()]
    io_some, io_full = [int(x) for x in f[2].split()]
    cpu_some = int(f[3])
    pswpin, pswpout, majf = [int(x) for x in f[4].split()]
    avail, swapfree, dirty, wb = [int(x) for x in f[5].split()]
    cg = {}
    for item in f[6].split():
        p = item.split(":")
        if len(p) < 7:
            continue
        cg[p[0]] = dict(cur=int(p[1]), high=int(p[2]), max=int(p[3]), oom=int(p[4]), oomk=int(p[5]), swap=int(p[6] or 0))
    rows.append(dict(epoch=int(epoch), up=float(up), mem_some=mem_some, mem_full=mem_full, io_some=io_some, io_full=io_full,
                     cpu=cpu_some, pswpin=pswpin, pswpout=pswpout, majf=majf, avail=avail, swapfree=swapfree, cg=cg))

names = {}
p = os.path.join(d, "container-ids.txt")
if os.path.exists(p):
    for line in open(p):
        t = line.split()
        if len(t) == 3:
            names[t[1]] = t[2].replace("rebut-", "").replace("-1", "")

phases = []
for line in open(os.path.join(d, "driver.log")):
    m = re.match(r"\[series \S+ (\d+)\] (\S+): (.*)", line)
    if m:
        phases.append((int(m.group(1)), m.group(2), m.group(3)))

def window(lo, hi):
    return [r for r in rows if lo <= r["epoch"] <= hi]

def report(label, lo, hi):
    w = window(lo, hi)
    if len(w) < 2:
        print(f"{label}: no samples"); return
    gaps = []; mem_full = []; mem_some = []; io_full = []; io_some = []
    for a, b in zip(w, w[1:]):
        dt = b["up"] - a["up"]
        gaps.append((dt, a["epoch"]))
        mem_full.append(((b["mem_full"] - a["mem_full"]) / 1e6 / dt * 100, a["epoch"]))
        mem_some.append(((b["mem_some"] - a["mem_some"]) / 1e6 / dt * 100, a["epoch"]))
        io_full.append(((b["io_full"] - a["io_full"]) / 1e6 / dt * 100, a["epoch"]))
        io_some.append(((b["io_some"] - a["io_some"]) / 1e6 / dt * 100, a["epoch"]))
    big = [g for g in gaps if g[0] > gap_thr]
    pout = w[-1]["pswpout"] - w[0]["pswpout"]; pin = w[-1]["pswpin"] - w[0]["pswpin"]
    print(f"{label}: {len(w)} samples over {hi - lo}s | gaps > {gap_thr}s: {len(big)} (max {max(g[0] for g in gaps):.1f}s)"
          f" | mem stall some max {max(mem_some)[0]:.0f}% full max {max(mem_full)[0]:.0f}%"
          f" | io some max {max(io_some)[0]:.0f}% full max {max(io_full)[0]:.0f}% | swapped out {pout} in {pin}"
          f" | min MemAvailable {min(r['avail'] for r in w) // 1024} MiB")
    for g in big[:6]:
        print(f"    gap {g[0]:.1f}s starting at epoch {g[1]}")
    top = sorted(io_full, reverse=True)[:3]
    print("    top io full intervals (%, epoch): " + ", ".join(f"{v:.0f}@{e}" for v, e in top))
    top = sorted(mem_full, reverse=True)[:3]
    print("    top mem full intervals (%, epoch): " + ", ".join(f"{v:.0f}@{e}" for v, e in top))
    ids = set().union(*[set(r["cg"]) for r in w])
    ev = []
    for i in sorted(ids):
        first = next((r["cg"][i] for r in w if i in r["cg"]), None)
        last = next((r["cg"][i] for r in reversed(w) if i in r["cg"]), None)
        if first and last:
            dm = last["max"] - first["max"]; do = last["oom"] - first["oom"]; ds = max(r["cg"][i]["swap"] for r in w if i in r["cg"])
            if dm or do or ds > 1e6:
                ev.append(f"{names.get(i, i)}: max +{dm}, oom +{do}, swap peak {ds // 2**20} MiB")
    print("    limit hits / swap in container cgroups: " + ("; ".join(ev) if ev else "none"))

starts = {}
for ep, label, text in phases:
    if text.startswith("warm-up 200:40"):
        starts[(label, "warm-up")] = [ep, None]
    elif text.startswith("measured run"):
        starts[(label, "measured")] = [ep, None]
    m = re.match(r"(warm-up exit|run exit)", text)
    if m:
        k = (label, "warm-up" if text.startswith("warm-up") else "measured")
        if k in starts:
            starts[k][1] = ep
for (label, kind), (lo, hi) in sorted(starts.items(), key=lambda x: x[1][0]):
    if hi is None:
        hi = rows[-1]["epoch"]
    report(f"{label} {kind}", lo, hi)
