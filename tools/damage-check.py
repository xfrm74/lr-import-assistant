#!/usr/bin/env python3
"""Prototyp kontroly poškozených souborů: nekomprimovaný Sony ARW (viz docs/file-damage-check.md).

Soubory jen čte. Potřebuje numpy.

  python3 damage-check.py check   SOUBOR|SLOŽKA ...   nález v souborech, jak jsou
  python3 damage-check.py measure SOUBOR|SLOŽKA ...   umělé poškození v paměti: záchyt a falešné poplachy

Hledá tři věci:
  - hodnoty nad 14 bitů (16383), které foťák nemohl zapsat,
  - souvislé nuly (černá má u foťáku hodnotu kolem 512, ne 0),
  - úsek, který nesedí na okolní řádky stejné barvy, ale sedí po posunu o násobek 1 KB (512 pixelů).
"""
import os
import struct
import sys

import numpy as np

SEG = 256                                   # pixelů v úseku = 512 B
SHIFTS = [s * 512 for n in range(1, 9) for s in (n, -n)]   # posuny o 1 až 8 KB
RATIO = 0.55                                # po posunu musí rozdíl klesnout aspoň na tenhle podíl
FLOOR = 3.0                                 # a původní rozdíl musí být aspoň tolikrát nad běžným šumem
ZERO_RUN = 64
MIN_RUN = 4
PROBE = 96                                  # o kolik pixelů vedle se zkouší, jestli posun sedí jen přesně
SHARP = 0.15                                # a o kolik násobků šumu tam musí sedět hůř


class Unsupported(Exception):
    pass


def raw_strip(data):
    """Poloha, šířka a výška nekomprimovaných 14bitových dat v TIFF struktuře ARW."""
    if data[:4] != b"II*\0":
        raise Unsupported("not a TIFF-based file")
    queue, seen, found = [struct.unpack_from("<I", data, 4)[0]], set(), []
    while queue:
        at = queue.pop()
        if at in seen or not 8 <= at <= len(data) - 2:
            continue
        seen.add(at)
        count = struct.unpack_from("<H", data, at)[0]
        if at + 2 + count * 12 + 4 > len(data):
            continue
        tags = {}
        for i in range(count):
            tag, kind, n, value = struct.unpack_from("<HHII", data, at + 2 + i * 12)
            size = {3: 2, 4: 4}.get(kind)
            if size is None:
                continue
            where = at + 2 + i * 12 + 8 if size * n <= 4 else value
            if where + size * n <= len(data):
                tags[tag] = struct.unpack_from("<%d%s" % (n, "H" if size == 2 else "I"), data, where)
        queue.extend(tags.get(330, ()))
        nxt = struct.unpack_from("<I", data, at + 2 + count * 12)[0]
        if nxt:
            queue.append(nxt)
        if tags.get(262, (0,))[0] == 32803:     # CFA = data ze senzoru
            found.append(tags)
    for t in found:
        width, height = t[256][0], t[257][0]
        offsets, lengths = t.get(273, ()), t.get(279, ())
        if t.get(259, (0,))[0] != 1:
            raise Unsupported("compressed RAW")
        if len(offsets) != 1 or len(lengths) != 1:
            raise Unsupported("raw data in more than one strip")
        if lengths[0] != width * height * 2:
            raise Unsupported("unexpected raw data length")
        if offsets[0] + lengths[0] > len(data):
            raise Unsupported("file is shorter than its raw data (truncated)")
        return offsets[0], width, height
    raise Unsupported("no sensor data found")


def segment_means(values, start):
    n = (len(values) - start) // SEG
    return values[start:start + n * SEG].reshape(n, SEG).mean(axis=1)


def analyse(raw, width, start, noise=None):
    """`raw` = 1D pole uint16, `start` = první pixel na hranici 512 B v souboru. Vrací (nálezy, šum)."""
    findings = []
    over = np.flatnonzero(raw > 16383)
    if len(over):
        findings.append((int(over[0]), "%d values above 14 bits" % len(over)))
    zero = raw == 0
    if zero.any():
        edges = np.flatnonzero(np.diff(np.concatenate(([False], zero, [False])).astype(np.int8)))
        for a, b in zip(edges[::2], edges[1::2]):
            if b - a >= ZERO_RUN:
                findings.append((int(a), "%d zero pixels in a row" % (b - a)))

    v = np.sqrt(raw.astype(np.float32))         # po odmocnině je šum světel a stínů zhruba stejný
    size = len(v)
    local = {}
    for name, ref in (("above", -2 * width), ("below", 2 * width)):
        diff = np.full(size, np.nan, np.float32)
        lo, hi = max(0, -ref), min(size, size - ref)
        diff[lo:hi] = np.abs(v[lo:hi] - v[lo + ref:hi + ref])
        local[name] = (ref, segment_means(diff, start))
    if noise is None:
        noise = float(np.nanmedian(local["above"][1]))

    # Posun se uzná, jen když na stejný posun sedí aspoň MIN_RUN úseků za sebou; ostrá hrana se trefí jen jednou dvakrát.
    matches = {}
    for name, (ref, here) in local.items():
        suspect = np.flatnonzero(here > FLOOR * noise)
        if not len(suspect):
            continue
        index = start + suspect[:, None] * SEG + np.arange(SEG)
        for k in SHIFTS:
            if k + ref == 0:                    # u úzkého obrazu by se úsek porovnával sám se sebou
                continue
            other = index + k + ref
            inside = (other >= 0).all(axis=1) & (other < size).all(axis=1)
            if not inside.any():
                continue
            shifted = np.abs(v[index[inside]] - v[other[inside]]).mean(axis=1)
            before = here[suspect[inside]]
            good = (shifted < RATIO * before) & (before - shifted > (FLOOR - 1) * noise)
            # Skutečný posun sedí jen přesně; hrana nebo linka (futra, dveře) sedí i o kousek vedle.
            gi = np.flatnonzero(good)
            if len(gi):
                iv = index[inside][gi]
                near = [np.abs(v[iv] - v[np.clip(iv + k + ref + d, 0, size - 1)]).mean(axis=1) for d in (-PROBE, PROBE)]
                good[gi] = np.minimum(*near) - shifted[gi] > SHARP * noise
            for seg, s, b in zip(suspect[inside][good], shifted[good], before[good]):
                best = matches.setdefault(k, {}).get(seg)
                if best is None or s / b < best:
                    matches[k][int(seg)] = float(s / b)
    hits = {}
    for k, segments in matches.items():
        run = []
        for seg in sorted(segments) + [None]:
            if run and seg != run[-1] + 1:
                if len(run) >= MIN_RUN:
                    hits.setdefault(run[0], (sum(segments[r] for r in run) / len(run), k, len(run)))
                run = []
            if seg is not None:
                run.append(seg)
    for seg, (ratio, k, n) in sorted(hits.items()):
        findings.append((int(start + seg * SEG), "%d B look shifted by %+d B" % (n * SEG * 2, k * 2)))
    return findings, noise


def load(path):
    with open(path, "rb") as f:
        data = f.read()
    offset, width, height = raw_strip(data)
    raw = np.frombuffer(data, "<u2", width * height, offset)
    start = ((-offset) % 512) // 2
    return raw, width, height, start


def files_in(args):
    for a in args:
        if os.path.isdir(a):
            for root, _, names in os.walk(a):
                for n in sorted(names):
                    if n.lower().endswith(".arw") and not n.startswith("."):
                        yield os.path.join(root, n)
        else:
            yield a


DAMAGE = (
    ("64 KB shifted by 1 KB", "shift", 32768),
    ("2 KB shifted by 1 KB", "shift", 1024),
    ("1023 B of foreign data", "foreign", 512),
    ("8 KB from elsewhere", "moved", 4096),
    ("4 KB of zeros", "zeros", 2048),
    ("1 flipped bit", "bit", 1),
)


def damage(raw, width, kind, length, rng, start):
    """Poškozená kopie okolí náhodného místa: (výřez, poloha poškození ve výřezu, začátek výřezu)."""
    # Vadný blok z čtečky začíná na hranici 512 B v souboru.
    at = start + int(rng.integers(16, (len(raw) - length - 8192) // SEG)) * SEG
    first = max(0, at // width - 8) // 2 * 2
    last = min(len(raw) // width, (at + length) // width + 10)
    part = raw[first * width:last * width].copy()
    a = at - first * width
    if kind == "shift":
        k = 512 if rng.random() < 0.5 else -512
        source = at + k if 0 <= at + k <= len(raw) - length else at - k
        part[a:a + length] = raw[source:source + length]
    elif kind == "foreign":
        part[a:a + length] = rng.integers(0, 65536, length, np.uint16)
    elif kind == "moved":
        source = int(rng.integers(0, len(raw) - length))
        part[a:a + length] = raw[source:source + length]
    elif kind == "zeros":
        part[a:a + length] = 0
    else:
        part[a] ^= np.uint16(1 << int(rng.integers(0, 16)))
    return part, a, first * width


def measure(paths, trials=20, seed=1):
    rng = np.random.default_rng(seed)
    total = {name: [0, 0] for name, _, _ in DAMAGE}
    clean, alarmed = 0, 0
    for path in paths:
        try:
            raw, width, _, start = load(path)
        except (Unsupported, OSError) as e:
            print("skipped  %s: %s" % (path, e))
            continue
        findings, noise = analyse(raw, width, start)
        clean += 1
        alarmed += bool(findings)
        print("%s  %s" % ("ALARM " if findings else "clean ", path))
        for at, text in findings[:5]:
            print("         row %d, column %d: %s" % (at // width, at % width, text))
        for name, kind, length in DAMAGE:
            for _ in range(trials):
                part, a, origin = damage(raw, width, kind, length, rng, start)
                first = (start - origin) % SEG
                found, _ = analyse(part, width, first, noise)
                near = any(a - 4 * width <= pos < a + length + 4 * width for pos, _ in found)
                total[name][0] += near
                total[name][1] += 1
    if not clean:
        print("\nNo uncompressed ARW to measure.")
        return 1
    print("\nHealthy files: %d, false alarms: %d (%.1f %%)" % (clean, alarmed, 100.0 * alarmed / clean))
    print("Detected artificial damage:")
    for name, _, _ in DAMAGE:
        print("  %-26s %5.1f %%" % (name, 100.0 * total[name][0] / total[name][1]))
    return 0


def check(paths):
    worst = 0
    for path in paths:
        try:
            raw, width, _, start = load(path)
        except (Unsupported, OSError) as e:
            print("Cannot check     %s: %s" % (path, e))
            continue
        findings, _ = analyse(raw, width, start)
        print("%-16s %s" % ("Suspicious" if findings else "No damage found", path))
        for at, text in findings[:10]:
            print("    row %d, column %d: %s" % (at // width, at % width, text))
        if len(findings) > 10:
            print("    … %d more" % (len(findings) - 10))
        worst |= bool(findings)
    return worst


def main(argv):
    if len(argv) < 3 or argv[1] not in ("check", "measure"):
        print(__doc__)
        return 2
    return (check if argv[1] == "check" else measure)(files_in(argv[2:]))


if __name__ == "__main__":
    sys.exit(main(sys.argv))
