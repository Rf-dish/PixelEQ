#!/usr/bin/env bash
# Jalankan dari root proyek. Hanya butuh python3 (tanpa paket tambahan).
# Pemakaian: ./buat_ikon.sh [folder_res]   (bawaan: app/src/main/res)
set -euo pipefail
RES="${1:-app/src/main/res}"
[ -d "$RES" ] || { echo "Folder res tidak ditemukan: $RES" >&2; exit 1; }

python3 - "$RES" <<'PY'
import os, struct, sys, zlib

BG, FG = (0x11, 0x13, 0x18), (0xA8, 0xC7, 0xFA)
# kotak (x0, y0, x1, y1) pada bidang 24x24, sama dengan ic_eq.xml
BARS = [(10, 4, 14, 20), (4, 12, 8, 20), (16, 9, 20, 20)]

def pixel(u, v):
    """u, v pada 0..1. Kotak membulat dengan tiga bar."""
    r = 0.2
    dx = max(r - u, 0, u - (1 - r))
    dy = max(r - v, 0, v - (1 - r))
    if dx * dx + dy * dy > r * r:
        return None
    x, y = (u * 32) - 4, (v * 32) - 4
    hit = any(a <= x < c and b <= y < d for a, b, c, d in BARS)
    return FG if hit else BG

def png(path, n, ss=4):
    raw = bytearray()
    for py in range(n):
        raw.append(0)
        for px in range(n):
            hits = [pixel((px + (i + .5) / ss) / n, (py + (j + .5) / ss) / n)
                    for i in range(ss) for j in range(ss)]
            solid = [h for h in hits if h]
            if solid:
                raw += bytes(sum(h[k] for h in solid) // len(solid) for k in range(3))
                raw.append(255 * len(solid) // len(hits))
            else:
                raw += bytes(4)
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n"
                + chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 6, 0, 0, 0))
                + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
                + chunk(b"IEND", b""))

for name, size in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
    folder = os.path.join(sys.argv[1], "mipmap-" + name)
    os.makedirs(folder, exist_ok=True)
    png(os.path.join(folder, "ic_launcher.png"), size)
    print("dibuat:", folder + "/ic_launcher.png", size)
PY
