#!/usr/bin/env python3
"""Gera os ícones do app e da web sem dependências externas (PNG puro)."""
import math
import os
import struct
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def clamp(v, lo=0.0, hi=1.0):
    return lo if v < lo else hi if v > hi else v


def mix(a, b, t):
    t = clamp(t)
    return tuple(a[i] + (b[i] - a[i]) * t for i in range(3))


def inside_crescent(x, y):
    outer = (x - 0.455) ** 2 + (y - 0.535) ** 2 <= 0.285 ** 2
    cut = (x - 0.585) ** 2 + (y - 0.405) ** 2 <= 0.245 ** 2
    return outer and not cut


def inside_star(x, y):
    dx = abs(x - 0.725)
    dy = abs(y - 0.305)
    r = 0.068
    return (dx ** 0.62 + dy ** 0.62) ** (1.0 / 0.62) <= r ** 0.62 * 0.82


def inside_dot(x, y):
    return (x - 0.815) ** 2 + (y - 0.455) ** 2 <= 0.017 ** 2


def sample(x, y, foreground):
    # fundo: gradiente azul-noite com um leve halo quente no canto superior direito
    top = (18, 29, 58)
    bottom = (8, 12, 26)
    base = mix(top, bottom, clamp(y * 0.85 + x * 0.15))
    glow = math.exp(-(((x - 0.82) / 0.50) ** 2 + ((y - 0.12) / 0.55) ** 2))
    base = mix(base, (52, 38, 30), glow * 0.35)

    if foreground:
        a_bg = 0.0
        bg = (0.0, 0.0, 0.0)
    else:
        a_bg = 1.0
        bg = base

    if inside_crescent(x, y):
        moon = mix((255, 213, 138), (255, 180, 88), clamp((y - 0.25) / 0.6))
        return moon[0], moon[1], moon[2], 255.0
    if inside_star(x, y):
        return 255.0, 240.0, 212.0, 255.0
    if inside_dot(x, y):
        return 255.0, 201.0, 126.0, 255.0
    return bg[0], bg[1], bg[2], 255.0 * a_bg


def render(size, foreground):
    ss = 4
    rows = []
    inv = 1.0 / ss
    for py in range(size):
        row = bytearray()
        row.append(0)
        for px in range(size):
            r = g = b = a = 0.0
            for sy in range(ss):
                for sx in range(ss):
                    x = (px + (sx + 0.5) * inv) / size
                    y = (py + (sy + 0.5) * inv) / size
                    cr, cg, cb, ca = sample(x, y, foreground)
                    r += cr * ca
                    g += cg * ca
                    b += cb * ca
                    a += ca
            n = ss * ss
            a /= n
            if a > 0:
                r /= a * n
                g /= a * n
                b /= a * n
            row += bytes((int(round(clamp(r, 0, 255))), int(round(clamp(g, 0, 255))), int(round(clamp(b, 0, 255))), int(round(clamp(a, 0, 255)))))
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    header = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")


def save(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)
    print(f"{os.path.relpath(path, ROOT)} ({len(data)} bytes)")


def main():
    web = os.path.join(ROOT, "app/src/main/assets/web/icons")
    res = os.path.join(ROOT, "app/src/main/res")
    full_cache = {}
    fg_cache = {}

    def full(size):
        if size not in full_cache:
            full_cache[size] = render(size, False)
        return full_cache[size]

    def fg(size):
        if size not in fg_cache:
            fg_cache[size] = render(size, True)
        return fg_cache[size]

    for name, size in [("apple-touch-icon.png", 180), ("icon-192.png", 192), ("icon-512.png", 512)]:
        save(os.path.join(web, name), full(size))
    save(os.path.join(ROOT, "docs/icon.png"), full(512))

    densities = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
    for density, scale in densities.items():
        folder = os.path.join(res, f"mipmap-{density}")
        save(os.path.join(folder, "ic_launcher.png"), full(int(48 * scale)))
        save(os.path.join(folder, "ic_launcher_foreground.png"), fg(int(108 * scale)))

    # recorte do ícone para o README
    save(os.path.join(ROOT, "docs/icon-192.png"), full(192))


if __name__ == "__main__":
    main()
