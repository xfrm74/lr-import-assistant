#!/usr/bin/env python3
"""Čte kartu dokola a porovnává obsah s prvním přečtením. Na kartu nezapisuje.

Použití: python3 tools/card-read-test.py [/Volumes/KARTA]   (ukončení Ctrl+C)
"""
import fcntl, glob, hashlib, os, subprocess, sys, time

CHUNK = 1 << 20
F_NOCACHE = 48                      # macOS: číst z karty, ne z mezipaměti
LOG = os.path.expanduser("~/Downloads/card-read-test.log")


def log(text):
    line = time.strftime("%Y-%m-%d %H:%M:%S  ") + text
    print(line, flush=True)
    with open(LOG, "a") as f:
        f.write(line + "\n")


def read_chunks(path, only=None):
    """Vrací (pořadí, data) po 1 MB; s `only` jen ten jeden úsek."""
    fd = os.open(path, os.O_RDONLY)
    try:
        if sys.platform == "darwin":
            fcntl.fcntl(fd, F_NOCACHE, 1)
        index = only or 0
        while True:
            data = os.pread(fd, CHUNK, index * CHUNK)
            if not data:
                return
            yield index, data
            if only is not None:
                return
            index += 1
    finally:
        os.close(fd)


def chunk(path, index):
    return next((d for _, d in read_chunks(path, only=index)), b"")


def describe(at, good, bad):
    diff = [i for i, (a, b) in enumerate(zip(good, bad)) if a != b]
    if not diff:
        return f"offset {at}: length {len(bad)} instead of {len(good)}"
    first, last = diff[0], diff[-1]
    sample = bad[first:first + 64]
    found = good.find(sample) if len(sample) >= 16 else -1
    shifted = f", looks like data from offset {at + found}" if found >= 0 and found != first else ""
    return (f"offset {at + first}..{at + last} ({last - first + 1} B span, {len(diff)} B differ, "
            f"start mod 65536 = {(at + first) % 65536}{shifted})")


def resolve(path, index, seen, expected):
    """Úsek se liší: čte dál, dokud neví, které čtení bylo špatně. Vrací správný otisk."""
    reads = [seen]
    for _ in range(4):
        data = chunk(path, index)
        digest = hashlib.sha256(data).digest()
        if digest == expected:
            log(f"MISMATCH {path}: this read was wrong at {describe(index * CHUNK, data, seen)}")
            return expected
        match = next((r for r in reads if r == data), None)
        if match is not None:
            log(f"MISMATCH {path}: the FIRST round was wrong in chunk {index}")
            return digest
        reads.append(data)
    log(f"MISMATCH {path}: every read of chunk {index} differs")
    return expected


def find_volume():
    found = [os.path.dirname(p) for p in glob.glob("/Volumes/*/DCIM")]
    if len(found) != 1:
        sys.exit(f"Zadej cestu ke kartě, nalezeno: {found or 'nic'}")
    return found[0]


def mount_read_only(volume):
    if os.statvfs(volume).f_flag & os.ST_RDONLY:
        return
    info = subprocess.run(["diskutil", "info", volume], capture_output=True, text=True, check=True).stdout
    device = next(l.split(":", 1)[1].strip() for l in info.splitlines() if "Device Node:" in l)
    subprocess.run(["diskutil", "unmount", device], check=True)
    subprocess.run(["diskutil", "mount", "readOnly", device], check=True)


def main():
    volume = sys.argv[1] if len(sys.argv) > 1 else find_volume()
    if sys.platform == "darwin":
        if volume.startswith("/Volumes/"):
            mount_read_only(volume)
        subprocess.Popen(["caffeinate", "-i", "-w", str(os.getpid())])   # Mac neusne
    files = sorted(p for p in glob.glob(glob.escape(volume) + "/DCIM/**/*", recursive=True) if os.path.isfile(p))
    if not files:
        sys.exit("Na kartě nejsou žádné soubory v DCIM")
    log(f"start: {volume}, {len(files)} files, log {LOG}")

    known = {}                      # (soubor, úsek) -> otisk z prvního kola
    total = mismatches = errors = rounds = 0
    try:
        while True:
            rounds += 1
            began, round_bytes, last = time.time(), 0, time.time()
            for number, path in enumerate(files, 1):
                try:
                    for index, data in read_chunks(path):
                        round_bytes += len(data)
                        digest = hashlib.sha256(data).digest()
                        expected = known.setdefault((path, index), digest)
                        if digest != expected:
                            mismatches += 1
                            known[path, index] = resolve(path, index, data, expected)
                except OSError as e:
                    errors += 1
                    log(f"READ ERROR {path}: {e}")
                    while not os.path.isfile(path):
                        time.sleep(2)
                    log("the card is back")
                if time.time() - last >= 300:
                    last = time.time()
                    log(f"round {rounds}, file {number}/{len(files)}, {(total + round_bytes) / 1e9:.1f} GB, "
                        f"{errors} errors, {mismatches} mismatches")
            total += round_bytes
            speed = round_bytes / 1e6 / max(time.time() - began, 0.001)
            log(f"round {rounds} done: {total / 1e9:.1f} GB total, {speed:.0f} MB/s, "
                f"{errors} errors, {mismatches} mismatches")
    except KeyboardInterrupt:
        log(f"stopped in round {rounds}: {errors} errors, {mismatches} mismatches")


if __name__ == "__main__":
    main()
