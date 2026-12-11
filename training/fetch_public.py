"""Download the public datasets in sources.yaml and merge them into one
YOLO dataset with the classes in classes.py.

    export ROBOFLOW_API_KEY=...        # free key: app.roboflow.com -> Settings -> API
    python fetch_public.py --out data/public

Writes data/public/{images,labels}/{train,val}, dataset.yaml and
ATTRIBUTION.md (CC BY needs credit). Public data only goes into train and
val: the test set is always Jace's own held-out drives (see README.md).
Re-running skips datasets already downloaded.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import sys
from pathlib import Path

import yaml

from classes import CLASSES, class_id, unified

HERE = Path(__file__).resolve().parent
IMAGE_EXT = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}
SPLITS = {"train": "train", "valid": "val", "val": "val", "test": "val"}


def load_sources(path: Path = HERE / "sources.yaml") -> list[dict]:
    data = yaml.safe_load(path.read_text())
    return [s for s in data.get("roboflow", []) if s.get("use")]


def download(src: dict, raw: Path, api_key: str) -> Path:
    """Latest version of a Roboflow Universe project, YOLO format."""
    dest = raw / src["id"].replace("/", "__")
    if (dest / "data.yaml").exists():
        return dest
    from roboflow import Roboflow
    ws, proj = src["id"].split("/")
    project = Roboflow(api_key=api_key).workspace(ws).project(proj)
    version = src.get("version") or max(int(str(v.version).split("/")[-1]) for v in project.versions())
    project.version(version).download("yolov8", location=str(dest), overwrite=True)
    return dest


def merge(src: dict, root: Path, out: Path) -> dict[str, int]:
    """Copy one downloaded dataset into ``out`` with remapped labels.
    Returns box counts per unified class (plus 'images', 'dropped' boxes and
    'duplicates', images already merged from another dataset)."""
    names = yaml.safe_load((root / "data.yaml").read_text())["names"]
    if isinstance(names, dict):
        names = [names[k] for k in sorted(names)]
    remap = [unified(n, src.get("class_map")) for n in names]
    counts = {c: 0 for c in CLASSES} | {"images": 0, "dropped": 0, "duplicates": 0}
    for split_dir in root.iterdir():
        split = SPLITS.get(split_dir.name)
        if not split or not (split_dir / "images").is_dir():
            continue
        for img in sorted((split_dir / "images").iterdir()):
            if img.suffix.lower() not in IMAGE_EXT:
                continue
            # Name by content hash: the same photo in two datasets lands once.
            stem = hashlib.sha1(img.read_bytes()).hexdigest()[:16]
            if any((out / "labels" / s / (stem + ".txt")).exists() for s in ("train", "val")):
                counts["duplicates"] += 1
                continue
            lines = []
            lbl = split_dir / "labels" / (img.stem + ".txt")
            for line in (lbl.read_text().splitlines() if lbl.exists() else []):
                parts = line.split()
                if len(parts) != 5:  # polygons / malformed: skip the box
                    counts["dropped"] += 1
                    continue
                cls = remap[int(parts[0])]
                if cls is None:
                    counts["dropped"] += 1
                    continue
                counts[cls] += 1
                lines.append(" ".join([str(class_id(cls)), *parts[1:]]))
            (out / "images" / split).mkdir(parents=True, exist_ok=True)
            (out / "labels" / split).mkdir(parents=True, exist_ok=True)
            shutil.copyfile(img, out / "images" / split / (stem + img.suffix.lower()))
            (out / "labels" / split / (stem + ".txt")).write_text("\n".join(lines) + ("\n" if lines else ""))
            counts["images"] += 1
    return counts


def write_meta(out: Path, report: list[tuple[dict, dict]]) -> None:
    (out / "dataset.yaml").write_text(yaml.safe_dump({
        "path": str(out.resolve()), "train": "images/train", "val": "images/val",
        "names": {i: n for i, n in enumerate(CLASSES)}}, sort_keys=False))
    lines = ["# Attribution", "", "Images and labels from these datasets:", ""]
    for src, c in report:
        lines.append(f"- [{src['id']}]({src['url']}), {src['license']}: {c['images']} images")
    (out / "ATTRIBUTION.md").write_text("\n".join(lines) + "\n")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--out", type=Path, default=HERE / "data" / "public")
    ap.add_argument("--raw", type=Path, default=HERE / "data" / "raw")
    args = ap.parse_args(argv)
    key = os.environ.get("ROBOFLOW_API_KEY")
    if not key:
        print("Set ROBOFLOW_API_KEY (free at app.roboflow.com -> Settings -> API).", file=sys.stderr)
        return 2
    report = []
    for src in load_sources():
        print(f"{src['id']}: downloading", flush=True)
        root = download(src, args.raw, key)
        c = merge(src, root, args.out)
        report.append((src, c))
        print(f"  {c['images']} images, " + ", ".join(f"{k} {c[k]}" for k in CLASSES if c[k])
              + f", {c['dropped']} boxes dropped")
    write_meta(args.out, report)
    print(f"Wrote {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
