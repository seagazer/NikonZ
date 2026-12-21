#!/usr/bin/env python3
"""Builds mock camera media from the Unsplash source photos in media_src/.

Outputs tools/mock_camera/media/ (base JPEGs, previews, thumbnails, one synthetic NEF-like TIFF head)
and tools/mock_camera/manifest.json. Run with Pillow available, e.g.:
    /tmp/nikonst-venv/bin/python tools/mock_camera/prepare_media.py
"""
from __future__ import annotations

import json
import shutil
import struct
from datetime import date, datetime, time, timedelta
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "media_src"
OUT = ROOT / "media"
MANIFEST = ROOT / "manifest.json"

NEF_TOTAL_SIZE = 12_600_000
LARGE_JPEG_SIZE = 6_200_000


def save_resized(src: Path, dst: Path, max_side: int, quality: int) -> tuple[int, int]:
    with Image.open(src) as im:
        im = im.convert("RGB")
        im.thumbnail((max_side, max_side), Image.Resampling.LANCZOS)
        im.save(dst, "JPEG", quality=quality, optimize=True, progressive=True)
        return im.size


def build_nef_head(preview_path: Path, preview_offset: int = 1024) -> bytes:
    """Creates the first bytes of a NEF-like TIFF: IFD0 -> ExifIFD + Nikon MakerNote PreviewIFD -> embedded JPEG."""
    preview = preview_path.read_bytes()
    data = bytearray(preview_offset + len(preview))
    data[0:4] = b"II*\x00"
    struct.pack_into("<I", data, 4, 8)  # IFD0 at 8
    struct.pack_into("<H", data, 8, 2)  # 2 entries
    # ExifIFD (0x8769) -> 64
    struct.pack_into("<HHII", data, 10, 0x8769, 4, 1, 64)
    # MakerNote (0x927C), UNDEFINED count 64 -> 128
    struct.pack_into("<HHII", data, 22, 0x927C, 7, 64, 128)
    struct.pack_into("<I", data, 34, 0)  # next IFD = 0
    # Exif IFD at 64: empty
    struct.pack_into("<H", data, 64, 0)
    struct.pack_into("<I", data, 66, 0)
    # MakerNote at 128: "Nikon\0" + 4 version bytes + TIFF header at 138
    data[128:138] = b"Nikon\x00\x02\x10\x00\x00"
    mn = 138
    data[mn:mn + 4] = b"II*\x00"
    struct.pack_into("<I", data, mn + 4, 8)  # MakerNote IFD0 at mn+8
    struct.pack_into("<H", data, mn + 8, 1)
    struct.pack_into("<HHII", data, mn + 10, 0x0011, 4, 1, 48)  # PreviewIFD at mn+48
    struct.pack_into("<I", data, mn + 22, 0)
    pv = mn + 48
    struct.pack_into("<H", data, pv, 2)
    struct.pack_into("<HHII", data, pv + 2, 0x0201, 4, 1, preview_offset - mn)
    struct.pack_into("<HHII", data, pv + 14, 0x0202, 4, 1, len(preview))
    struct.pack_into("<I", data, pv + 26, 0)
    data[preview_offset:preview_offset + len(preview)] = preview
    return bytes(data)


def capture_string(dt: datetime) -> str:
    return dt.strftime("%Y%m%dT%H%M%S")


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    today = date.today()
    day0 = datetime.combine(today, time(0, 0, 0))

    # (number, source, ext, kind, capture offset, base size, pad_to, embedded_preview_name)
    specs = [
        (1001, "lake.jpg", "jpg", "JPEG", day0 + timedelta(hours=9, minutes=12), (2000, 1336), None, None),
        (1002, "forest.jpg", "jpg", "JPEG", day0 + timedelta(hours=10, minutes=5), (1400, 2097), None, None),
        (1003, "city.jpg", "jpg", "JPEG", day0 - timedelta(days=1) + timedelta(hours=18, minutes=40), (2000, 1333), None, None),
        (1004, "mountain.jpg", "nef", "NEF", day0 - timedelta(days=1) + timedelta(hours=16, minutes=22), (2000, 1333), NEF_TOTAL_SIZE, "embed_1004.jpg"),
        (1005, "street.jpg", "jpg", "JPEG", day0 - timedelta(days=2) + timedelta(hours=20, minutes=15), (2000, 1757), None, None),
        (1006, "city2.jpg", "jpg", "JPEG", day0 - timedelta(days=2) + timedelta(hours=21, minutes=30), (2000, 1334), LARGE_JPEG_SIZE, None),
    ]

    items = []
    for number, src_name, ext, kind, captured, (w, h), pad_to, embedded_name in specs:
        src = SRC / src_name
        handle = (0x09000000 if kind == "NEF" else 0x29000000) + number
        name = f"DSC_{number}.{ext.upper()}"
        preview_name = f"prev_{number}.jpg"
        thumb_name = f"thumb_{number}.jpg"
        preview_size = save_resized(src, OUT / preview_name, 1000, 80)
        save_resized(src, OUT / thumb_name, 360, 76)

        if kind == "NEF":
            embed_path = OUT / embedded_name
            with Image.open(src) as im:
                im = im.convert("RGB")
                im.thumbnail((960, 960), Image.Resampling.LANCZOS)
                im.save(embed_path, "JPEG", quality=80, optimize=True)
            head = build_nef_head(embed_path)
            (OUT / f"DSC_{number}.NEF.head").write_bytes(head)
            file_name = f"DSC_{number}.NEF.head"
            size = pad_to
            # NEF files are 0x09000000 + number => low 16 bits = number => DSC_1004.NEF
        else:
            shutil.copyfile(src, OUT / name)
            file_name = name
            size = pad_to if pad_to else (OUT / name).stat().st_size

        items.append({
            "handle": handle,
            "number": number,
            "kind": kind,
            "name": name,
            "file": file_name,
            "size": size,
            "capture": capture_string(captured),
            "width": preview_size[0],
            "height": preview_size[1],
            "orig_width": w,
            "orig_height": h,
            "preview": preview_name,
            "thumb": thumb_name,
            "embedded_preview": embedded_name,
        })

    manifest = {
        "camera_name": "NIKON Z 8 MOCK",
        "model": "Z 8 (Mock)",
        "manufacturer": "Nikon Corporation",
        "firmware": "V1.00",
        "storage_id": 0x00010001,
        "dir_handle": 0x11004000,
        "items": items,
    }
    MANIFEST.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    total = sum(i["size"] for i in items)
    print(f"Prepared {len(items)} mock camera files, total {total / 1_000_000:.2f} MB")
    for i in items:
        print(f"  {i['handle']:#010x} {i['name']:<12} {i['size']/1024/1024:6.2f} MB  capture={i['capture']}")


if __name__ == "__main__":
    main()
