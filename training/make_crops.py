"""Cut a YOLO dataset into vehicle crops for the app's crop classifier.

    python make_crops.py data/public data/own_labelled --out data/crops

The Android app finds vehicles with a general detector, then asks a
classifier about each one. It pads the box 10% on every side and makes it
square, so the crops here are cut the same way. Output is one folder per
class (data/crops/{train,val}/<class>/*.jpg), the layout MediaPipe Model
Maker's image classifier reads.
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from PIL import Image

from classes import CLASSES

PAD = 0.10      # must match the app
MIN_SIDE = 24   # px in the source image: smaller boxes are too far to judge


def square_crop_box(cx, cy, w, h, W, H, pad=PAD):
    """Pixel box (l, t, r, b) for a normalised YOLO box, padded and squared,
    clamped to the image."""
    side = max(w * W, h * H) * (1 + 2 * pad)
    x, y = cx * W, cy * H
    l, t = max(0.0, x - side / 2), max(0.0, y - side / 2)
    r, b = min(float(W), x + side / 2), min(float(H), y + side / 2)
    return round(l), round(t), round(r), round(b)


def crop_dataset(root: Path, out: Path, size: int) -> dict[str, int]:
    counts = {c: 0 for c in CLASSES} | {"too_small": 0}
    for split in ("train", "val", "test"):
        for lbl in sorted((root / "labels" / split).glob("*.txt")) if (root / "labels" / split).is_dir() else []:
            imgs = [p for p in (root / "images" / split).glob(lbl.stem + ".*")]
            if not imgs:
                continue
            with Image.open(imgs[0]) as im:
                im = im.convert("RGB")
                W, H = im.size
                for i, line in enumerate(lbl.read_text().splitlines()):
                    c, cx, cy, w, h = line.split()
                    cx, cy, w, h = map(float, (cx, cy, w, h))
                    if min(w * W, h * H) < MIN_SIDE:
                        counts["too_small"] += 1
                        continue
                    name = CLASSES[int(c)]
                    d = out / split / name
                    d.mkdir(parents=True, exist_ok=True)
                    im.crop(square_crop_box(cx, cy, w, h, W, H)).resize((size, size)).save(
                        d / f"{root.name}__{lbl.stem}__{i}.jpg", quality=92)
                    counts[name] += 1
    return counts


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("datasets", nargs="+", type=Path, help="YOLO datasets (images/ and labels/ inside)")
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--size", type=int, default=224)
    args = ap.parse_args(argv)
    for root in args.datasets:
        c = crop_dataset(root, args.out, args.size)
        print(f"{root}: " + ", ".join(f"{k} {v}" for k, v in c.items() if v))
    return 0


if __name__ == "__main__":
    sys.exit(main())
