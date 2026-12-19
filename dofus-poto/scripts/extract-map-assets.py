#!/usr/bin/env python3
"""
Extrait les textures de sol du client Dofus Retro (g1.swf / g2.swf) vers
dofus-poto/public/map-assets afin de pouvoir dessiner les vraies cartes
du jeu dans le navigateur (canvas).

Usage :
    python scripts/extract-map-assets.py
"""
import io
import json
import math
import os
import struct
import zlib
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
CLIENT = Path(os.environ.get(
    "DOFUS_CLIENT_DIR",
    ROOT.parent / "client-dofus-retro-1.39.8" / "resources" / "app" / "retroclient",
))
GFX_DIR = CLIENT / "clips" / "gfx"
OUT_DIR = ROOT / "public" / "map-assets"
GROUND_DIR = OUT_DIR / "grounds"


class BitReader:
    def __init__(self, data: bytes):
        self.data = data
        self.bit = 0

    def read(self, n: int) -> int:
        value = 0
        for _ in range(n):
            value = (value << 1) | ((self.data[self.bit // 8] >> (7 - (self.bit % 8))) & 1)
            self.bit += 1
        return value

    def read_signed(self, n: int) -> int:
        value = self.read(n)
        if n and ((value >> (n - 1)) & 1):
            value -= 1 << n
        return value

    def align(self):
        self.bit = (self.bit + 7) // 8 * 8

    def u8(self) -> int:
        self.align()
        value = self.data[self.bit // 8]
        self.bit += 8
        return value

    def u16(self) -> int:
        self.align()
        value = struct.unpack_from("<H", self.data, self.bit // 8)[0]
        self.bit += 16
        return value

    def rect(self):
        self.align()
        n = self.read(5)
        return [self.read_signed(n) for _ in range(4)]

    def matrix(self):
        sx = sy = 1.0
        r0 = r1 = 0.0
        if self.read(1):
            n = self.read(5)
            sx = self.read_signed(n) / 65536.0
            sy = self.read_signed(n) / 65536.0
        if self.read(1):
            n = self.read(5)
            r0 = self.read_signed(n) / 65536.0
            r1 = self.read_signed(n) / 65536.0
        n = self.read(5)
        tx = self.read_signed(n)
        ty = self.read_signed(n)
        self.align()
        return {"sx": sx, "sy": sy, "r0": r0, "r1": r1, "tx": tx, "ty": ty}


IDENTITY = {"sx": 1.0, "sy": 1.0, "r0": 0.0, "r1": 0.0, "tx": 0.0, "ty": 0.0}


def compose(parent, child):
    return {
        "sx": parent["sx"] * child["sx"] + parent["r1"] * child["r0"],
        "sy": parent["sy"] * child["sy"] + parent["r0"] * child["r1"],
        "r0": parent["r0"] * child["sx"] + parent["sy"] * child["r0"],
        "r1": parent["sx"] * child["r1"] + parent["r1"] * child["sy"],
        "tx": parent["sx"] * child["tx"] + parent["r1"] * child["ty"] + parent["tx"],
        "ty": parent["r0"] * child["tx"] + parent["sy"] * child["ty"] + parent["ty"],
    }


def parse_swf(path: Path):
    raw = path.read_bytes()
    data = raw[:8] + zlib.decompress(raw[8:]) if raw[:3] == b"CWS" else raw
    nbits = data[8] >> 3
    pos = 8 + (5 + 4 * nbits + 7) // 8 + 4
    chars = {}
    exports = {}
    while pos + 2 <= len(data):
        hdr = struct.unpack_from("<H", data, pos)[0]
        pos += 2
        code = hdr >> 6
        length = hdr & 0x3F
        if length == 0x3F:
            length = struct.unpack_from("<I", data, pos)[0]
            pos += 4
        body = data[pos:pos + length]
        if code in (2, 6, 8, 20, 21, 22, 32, 35, 36, 39, 83):
            chars[struct.unpack_from("<H", body, 0)[0]] = (code, body)
        elif code == 56:
            count = struct.unpack_from("<H", body, 0)[0]
            q = 2
            for _ in range(count):
                cid = struct.unpack_from("<H", body, q)[0]
                q += 2
                end = body.find(b"\0", q)
                name = body[q:end].decode("latin1", "replace")
                q = end + 1
                exports[name] = cid
        if code == 0:
            break
        pos += length
    return chars, exports


def parse_sprite_placements(body: bytes):
    sp = body[4:]
    q = 0
    out = []
    while q + 2 <= len(sp):
        hdr = struct.unpack_from("<H", sp, q)[0]
        q += 2
        code = hdr >> 6
        length = hdr & 0x3F
        if length == 0x3F:
            length = struct.unpack_from("<I", sp, q)[0]
            q += 4
        b = sp[q:q + length]
        q += length
        if code == 26:
            flags = b[0]
            p = 3
            charid = None
            mat = None
            if flags & 2:
                charid = struct.unpack_from("<H", b, p)[0]
                p += 2
            if flags & 4:
                mat = BitReader(b[p:]).matrix()
            if charid is not None:
                out.append((charid, mat or IDENTITY))
        if code == 0:
            break
    return out


def parse_fill(br: BitReader, code: int):
    ftype = br.u8()
    if ftype == 0:
        rgb = [br.u8() for _ in range(3)]
        alpha = br.u8() if code in (32, 83) else 255
        br.align()
        return {"type": "solid", "color": tuple(rgb + [alpha])}
    if ftype in (0x40, 0x41, 0x42, 0x43):
        bitmap_id = br.u16()
        mat = br.matrix()
        return {"type": "bitmap", "id": bitmap_id, "matrix": mat}
    if ftype in (0x10, 0x12, 0x13):
        mat = br.matrix()
        count = br.u8()
        br.align()
        stops = []
        for _ in range(count):
            ratio = br.u8()
            br.align()
            rgb = [br.u8() for _ in range(3)]
            alpha = br.u8() if code in (32, 83) else 255
            stops.append((ratio, tuple(rgb + [alpha])))
        if ftype == 0x13:
            br.align()
            br.read(16)
            br.read(16)
        color = stops[0][1] if stops else (128, 128, 128, 255)
        return {"type": "solid", "color": color}
    raise ValueError(f"fill style inconnu: {ftype}")


def parse_fill_list(br: BitReader, code: int):
    br.align()
    count = br.u8()
    if code in (22, 32, 83) and count == 0xFF:
        count = br.u16()
    return [parse_fill(br, code) for _ in range(count)]


def parse_line_list(br: BitReader, code: int):
    br.align()
    count = br.u8()
    if code in (22, 32, 83) and count == 0xFF:
        count = br.u16()
    for _ in range(count):
        width = br.u16()
        br.align()
        if code == 83:
            flags = br.u16()
            join = (flags >> 4) & 0b11
            if join == 2:
                br.read(16)
                br.align()
            has_fill = (flags & (1 << 3)) != 0
            if has_fill:
                parse_fill(br, code)
            else:
                br.read(4 * 8)
                br.align()
        else:
            br.read((4 if code == 32 else 3) * 8)
            br.align()


def parse_shape(body: bytes, code: int):
    br = BitReader(body[2:])
    bounds = br.rect()
    if code == 83:
        br.rect()
        br.u8()
    fills = parse_fill_list(br, code)
    parse_line_list(br, code)
    nfill = br.read(4)
    nline = br.read(4)

    x = y = 0
    right_fill = 0
    left_fill = 0
    current_fill = 0
    current_points = []
    paths = []

    def flush():
        nonlocal current_points
        if len(current_points) >= 2 and current_fill:
            paths.append((current_fill - 1, list(current_points)))
        current_points = []

    def start_path():
        nonlocal current_points
        current_points = [(x, y)]

    while True:
        is_edge = br.read(1)
        if is_edge:
            straight = br.read(1)
            nbits = br.read(4) + 2
            if straight:
                is_diag = br.read(1)
                is_vert = (not is_diag) and br.read(1)
                dx = br.read_signed(nbits) if (is_diag or not is_vert) else 0
                dy = br.read_signed(nbits) if (is_diag or is_vert) else 0
                x += dx
                y += dy
                if current_points:
                    current_points.append((x, y))
            else:
                cdx = br.read_signed(nbits)
                cdy = br.read_signed(nbits)
                adx = br.read_signed(nbits)
                ady = br.read_signed(nbits)
                x0, y0 = x, y
                cx, cy = x0 + cdx, y0 + cdy
                ex, ey = x0 + cdx + adx, y0 + cdy + ady
                if current_points:
                    for step in range(1, 7):
                        t = step / 6.0
                        px = (1 - t) ** 2 * x0 + 2 * (1 - t) * t * cx + t * t * ex
                        py = (1 - t) ** 2 * y0 + 2 * (1 - t) * t * cy + t * t * ey
                        current_points.append((px, py))
                x, y = ex, ey
        else:
            flags = br.read(5)
            if flags == 0:
                break
            if flags & 1:
                nbits = br.read(5)
                x = br.read_signed(nbits)
                y = br.read_signed(nbits)
                flush()
                start_path()
            if flags & 2:
                left_fill = br.read(nfill) if nfill else 0
            if flags & 4:
                right_fill = br.read(nfill) if nfill else 0
            if flags & 8:
                if nline:
                    br.read(nline)
            if flags & 16:
                fills = parse_fill_list(br, code)
                parse_line_list(br, code)
                nfill = br.read(4)
                nline = br.read(4)
            new_fill = right_fill or left_fill
            if new_fill != current_fill:
                flush()
                current_fill = new_fill
                if current_fill:
                    current_points = [(x, y)]
            elif not current_points and current_fill:
                current_points = [(x, y)]
    flush()
    return bounds, fills, paths


def extract_image(chars, cid: int):
    code, body = chars.get(cid, (None, None))
    if code == 21:
        return Image.open(io.BytesIO(body[2:])).convert("RGB")
    if code == 6:
        return Image.open(io.BytesIO(body[2:])).convert("RGB")
    if code == 35:
        offset = struct.unpack_from("<I", body, 2)[0]
        jpeg = body[6:6 + offset]
        alpha = body[6 + offset:]
        im = Image.open(io.BytesIO(jpeg)).convert("RGB")
        if alpha:
            a = zlib.decompress(alpha)
            if len(a) == im.width * im.height:
                im.putalpha(Image.frombytes("L", im.size, a))
        return im
    if code == 20:
        fmt = body[2]
        w, h = struct.unpack_from("<HH", body, 3)
        raw = zlib.decompress(body[7:])
        if fmt == 3:
            return Image.frombytes("RGB", (w, h), raw)
        if fmt == 5:
            return Image.frombytes("RGBA", (w, h), raw)
    return None


def transform_point(mat, x, y):
    """twips -> pixels écran."""
    return (
        (mat["sx"] * x + mat["r1"] * y + mat["tx"]) / 20.0,
        (mat["r0"] * x + mat["sy"] * y + mat["ty"]) / 20.0,
    )


def render_shape(chars, body, code, placement):
    bounds, fills, paths = parse_shape(body, code)
    if not paths:
        return None
    # Prépare les polygones transformés en pixels et les images de fill bitmap.
    prepared = []
    xs = []
    ys = []
    for fill_idx, points in paths:
        if fill_idx < 0 or fill_idx >= len(fills):
            continue
        fill = fills[fill_idx]
        if fill["type"] == "solid":
            poly = [transform_point(placement, x, y) for x, y in points]
            if len(poly) < 3:
                continue
            xs.extend(p[0] for p in poly)
            ys.extend(p[1] for p in poly)
            prepared.append(("solid", fill["color"], poly))
        elif fill["type"] == "bitmap":
            im = extract_image(chars, fill["id"])
            if im is None:
                continue
            full = compose(placement, fill["matrix"])
            corners = [(0, 0), (im.width, 0), (im.width, im.height), (0, im.height)]
            pts = [transform_point(full, u, v) for u, v in corners]
            left = min(p[0] for p in pts)
            top = min(p[1] for p in pts)
            width = max(p[0] for p in pts) - left
            height = max(p[1] for p in pts) - top
            if width <= 0 or height <= 0:
                continue
            poly = [transform_point(placement, x, y) for x, y in points]
            if len(poly) < 3:
                continue
            xs.extend([left, left + width])
            ys.extend([top, top + height])
            prepared.append(("bitmap", (im, left, top, width, height), poly))
    if not prepared:
        return None
    pad = 1
    min_x = math.floor(min(xs)) - pad
    min_y = math.floor(min(ys)) - pad
    max_x = math.ceil(max(xs)) + pad
    max_y = math.ceil(max(ys)) + pad
    width = max(1, max_x - min_x)
    height = max(1, max_y - min_y)
    canvas = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    for kind, data, poly in prepared:
        local_poly = [(p[0] - min_x, p[1] - min_y) for p in poly]
        mask = Image.new("L", (width, height), 0)
        ImageDraw.Draw(mask).polygon(local_poly, fill=255)
        if kind == "solid":
            layer = Image.new("RGBA", (width, height), data)
            canvas.paste(layer, (0, 0), mask)
        else:
            im, left, top, iw, ih = data
            target_w = max(1, int(round(iw)))
            target_h = max(1, int(round(ih)))
            resized = im.convert("RGBA").resize((target_w, target_h), Image.LANCZOS)
            layer = Image.new("RGBA", (width, height), (0, 0, 0, 0))
            layer.paste(resized, (int(round(left - min_x)), int(round(top - min_y))))
            alpha = layer.getchannel("A")
            from PIL import ImageChops
            alpha = ImageChops.multiply(alpha, mask)
            layer.putalpha(alpha)
            canvas = Image.alpha_composite(canvas, layer)
    return {
        "image": canvas,
        "left": float(min_x),
        "top": float(min_y),
        "width": float(width),
        "height": float(height),
        "bounds": [v / 20.0 for v in bounds],
    }


def resolve_export(chars, exports, name: str):
    cur = exports.get(name)
    if cur is None:
        return None
    transform = IDENTITY
    for _ in range(8):
        code, body = chars.get(cur, (None, None))
        if code == 39:
            placements = parse_sprite_placements(body)
            if not placements:
                return None
            child, mat = placements[0]
            transform = compose(transform, mat)
            cur = child
        else:
            break
    code, body = chars.get(cur, (None, None))
    if code in (2, 22, 32, 83):
        return render_shape(chars, body, code, transform)
    if code in (6, 21, 35, 20):
        im = extract_image(chars, cur)
        if im is None:
            return None
        return {
            "image": im.convert("RGBA"),
            "left": 0.0,
            "top": 0.0,
            "width": float(im.width),
            "height": float(im.height),
            "bounds": [0.0, float(im.width), 0.0, float(im.height)],
        }
    return None


def main():
    GROUND_DIR.mkdir(parents=True, exist_ok=True)
    g1_chars, g1_exports = parse_swf(GFX_DIR / "g1.swf")
    g2_chars, g2_exports = parse_swf(GFX_DIR / "g2.swf")

    numbers = sorted({int(n) for n in list(g1_exports) + list(g2_exports) if n.isdigit()})
    manifest = {}
    total_bytes = 0
    failed = []
    for number in numbers:
        resolved = resolve_export(g1_chars, g1_exports, str(number))
        if resolved is None:
            resolved = resolve_export(g2_chars, g2_exports, str(number))
        if resolved is None:
            failed.append(number)
            continue
        im = resolved["image"].convert("RGBA")
        width = max(1, int(round(resolved["width"])))
        height = max(1, int(round(resolved["height"])))
        if im.size != (width, height):
            im = im.resize((width, height), Image.LANCZOS)
        filename = f"{number}.webp"
        out_path = GROUND_DIR / filename
        im.save(out_path, "WEBP", quality=88, method=4)
        total_bytes += out_path.stat().st_size
        manifest[str(number)] = {
            "file": f"/static/map-assets/grounds/{filename}",
            "w": width,
            "h": height,
            "left": round(resolved["left"], 2),
            "top": round(resolved["top"], 2),
            "bounds": [round(v, 2) for v in resolved["bounds"]],
        }
        if number % 100 == 0:
            print(f"extrait {number} ({len(manifest)} textures)")

    (OUT_DIR / "grounds.json").write_text(json.dumps(manifest, separators=(",", ":")), encoding="utf-8")
    print(f"{len(manifest)} textures extraites ({total_bytes / 1024 / 1024:.1f} Mo) -> {OUT_DIR}")
    if failed:
        print("échecs:", failed[:40], "total", len(failed))


if __name__ == "__main__":
    main()
