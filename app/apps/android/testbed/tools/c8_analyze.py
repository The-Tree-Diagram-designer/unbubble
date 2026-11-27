"""C8 analysis: reads `adb logcat -s CfC8` lines of the testbed's C8 probe
(counts, booleans, indices and class names only; never text) and prints, per screen or app, how often each end-of-article
signal fired against the ground truth.

Ground truth:
- testbed screens: the probe's `truth=0/1` (the screen's own layout: the last body paragraph is on screen or above it),
  `truth=na` on the feed (no article);
- a real app: the latest `C8_MARK` the main session sent while the tester read (`truth=<mark>`). Marks `body-end`,
  `comments`, `related` and `bottom` mean "the body has ended"; `top` and `reading` mean it has not; anything else is
  reported apart.

Usage: python -I c8_analyze.py [--summary] <cfc8.log> [more logs...]
"""
import collections
import re
import statistics
import sys

LINE = re.compile(r"CfC8\s*:\s*C8 (\S+) (\w+)(.*)$")
SIGNALS = ["aNo", "aIdx", "aMax", "bHdr", "bClk", "bCls", "bId", "bAny", "aOrB"]
ENDED = {"body-end", "comments", "related", "bottom"}
NOT_ENDED = {"top", "reading"}
PHASES = ("slowdown", "slowup", "flingdown", "flingup")


def kv(rest):
    return dict(p.split("=", 1) for p in rest.split() if "=" in p)


def load(paths):
    runs = collections.OrderedDict()
    for path in paths:
        for raw in open(path, encoding="utf-8", errors="replace"):
            m = LINE.search(raw)
            if not m:
                continue
            label, kind, rest = m.group(1), m.group(2), m.group(3)
            r = runs.setdefault(label, {"mark": "pre", "settle": [], "evt": []})
            if kind == "mark":
                r["mark"] = rest.lstrip("=").split()[0]
            elif kind in ("settle", "evt"):
                d = kv(rest)
                d["mark"] = r["mark"]
                r[kind].append(d)
    return runs


def truth_of(s):
    """1 / 0 / 'na' / None (unknown) for one settled sample."""
    t = s.get("truth")
    if t in ("0", "1", "na"):
        return t
    if t in ENDED:
        return "1"
    if t in NOT_ENDED:
        return "0"
    return None


def derived(s):
    s = dict(s)
    s["bAny"] = "1" if s.get("bHdr") == "1" or s.get("bClk") == "1" else "0"
    s["aOrB"] = "1" if s["bAny"] == "1" or s.get("aNo") == "1" else "0"
    return s


def table(samples, title):
    known = [s for s in samples if truth_of(s) is not None]
    print(f"\n{title}: {len(samples)} settled samples ({len(samples) - len(known)} without ground truth)")
    print("  signal   TP   FP   FN   TN   precision  recall  fires on 'na'")
    for sig in SIGNALS:
        c = collections.Counter()
        for s in known:
            s = derived(s)
            v, t = s.get(sig) == "1", truth_of(s)
            if t == "na":
                c["na1" if v else "na0"] += 1
            else:
                c[("TP" if t == "1" else "FP") if v else ("FN" if t == "1" else "TN")] += 1
        tp, fp, fn, tn = c["TP"], c["FP"], c["FN"], c["TN"]
        prec = f"{tp / (tp + fp):.2f}" if tp + fp else "-"
        rec = f"{tp / (tp + fn):.2f}" if tp + fn else "-"
        na = f"{c['na1']}/{c['na1'] + c['na0']}" if c["na1"] + c["na0"] else "-"
        print(f"  {sig:6} {tp:4} {fp:4} {fn:4} {tn:4}   {prec:>9}  {rec:>6}  {na:>12}")


def first_fire(r, phase):
    ss = [derived(s) for s in r["settle"] if s["mark"] == phase]
    if not ss:
        return None
    ft = next((i for i, s in enumerate(ss) if truth_of(s) == "1"), None)
    out = [f"samples={len(ss)}", f"truthAt={ft}"]
    for sig in SIGNALS:
        fs = next((i for i, s in enumerate(ss) if s.get(sig) == "1"), None)
        out.append(f"{sig}:" + ("never" if fs is None else (f"{fs}(no truth)" if ft is None else f"{fs - ft:+d}")))
    return " ".join(out)


def summary(runs, groups):
    """One line per group x signal: totals over all runs and phases, and the first fire in each slow-down."""
    print("group            signal  TP  FP  FN  TN  precision recall  first fire per slow-down run (samples after the body end; - = never)")
    for name, labels in groups.items():
        samples = [derived(s) for l in labels for s in runs[l]["settle"]]
        for sig in SIGNALS:
            c = collections.Counter()
            for s in samples:
                t = truth_of(s)
                if t is None:
                    continue
                v = s.get(sig) == "1"
                if t == "na":
                    c["na1" if v else "na0"] += 1
                else:
                    c[("TP" if t == "1" else "FP") if v else ("FN" if t == "1" else "TN")] += 1
            ff = []
            for l in labels:
                ss = [derived(x) for x in runs[l]["settle"] if x["mark"] == "slowdown"]
                ft = next((i for i, x in enumerate(ss) if truth_of(x) == "1"), None)
                fs = next((i for i, x in enumerate(ss) if x.get(sig) == "1"), None)
                ff.append("-" if fs is None else (f"{fs}" if ft is None else f"{fs - ft:+d}"))
            tp, fp, fn, tn = c["TP"], c["FP"], c["FN"], c["TN"]
            prec = f"{tp / (tp + fp):.2f}" if tp + fp else "-"
            rec = f"{tp / (tp + fn):.2f}" if tp + fn else "-"
            extra = f"  fires on feed: {c['na1']}/{c['na1'] + c['na0']}" if c["na1"] + c["na0"] else ""
            print(f"{name:16} {sig:6} {tp:3} {fp:3} {fn:3} {tn:3}  {prec:>9} {rec:>6}  {' '.join(ff)}{extra}")


def main(paths):
    if paths and paths[0] == "--summary":
        runs = load(paths[1:])
        groups = collections.OrderedDict()
        for label in runs:
            if runs[label]["settle"]:
                groups.setdefault(label.rsplit("-r", 1)[0], []).append(label)
        summary(runs, groups)
        return
    runs = load(paths)
    groups = collections.OrderedDict()
    for label in runs:
        if runs[label]["settle"]:
            groups.setdefault(label.rsplit("-r", 1)[0], []).append(label)
    for name, labels in groups.items():
        samples = [s for l in labels for s in runs[l]["settle"]]
        print("=" * 100)
        cls = collections.Counter(s.get("cls") for s in samples).most_common(3)
        print(f"{name}: runs {len(labels)}, settled samples {len(samples)}, raw events {sum(len(runs[l]['evt']) for l in labels)}, containers {cls}")
        table(samples, "all")
        marks = sorted({s["mark"] for s in samples})
        for ph in [p for p in PHASES if p in marks] + [m for m in marks if m not in PHASES]:
            table([s for s in samples if s["mark"] == ph], f"mark {ph}")
        ms = [int(s["ms"]) for s in samples if s.get("ms", "").isdigit()]
        fe = [int(s["fetch"]) for s in samples if s.get("fetch", "").isdigit()]
        if ms:
            print(f"\n  cost per settled sample: {statistics.mean(ms):.1f} ms mean, {max(ms)} ms max; getChild {statistics.mean(fe):.1f} mean, {max(fe)} max")
        for l in labels:
            for ph in ("slowdown", "flingdown"):
                ff = first_fire(runs[l], ph)
                if ff:
                    print(f"  first fire, {l} {ph} (samples after the first truth=1): {ff}")


if __name__ == "__main__":
    main(sys.argv[1:])
