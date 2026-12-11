"""Turn your own 360 (or ordinary) dashcam footage into frames to label,
best police-car candidates first.

    python mine_footage.py <footage folder or files> --out data/own [--rank]

1. Every --step seconds, saves a flat front / rear / left / right picture
   of each 360 clip (betterdashcams' lens handling: Insta360 X5 two-stream
   .insv, tilt levelling, exported equirect MP4s). Ordinary clips are saved
   as they are.
2. With --rank, scores every frame with the SigLIP model betterdashcams'
   Event Search uses ("bdc search-setup" installs it) and writes
   candidates.csv, highest first, and copies the top --top frames to
   to_label/ for labelling (Roboflow, CVAT or Label Studio, YOLO format).

The CSV keeps the clip and time of every frame so the train / test split can
be made by drive: frames from one drive must never be on both sides.
"""
from __future__ import annotations

import argparse
import csv
import shutil
import subprocess
import sys
from pathlib import Path

VIDEO_EXT = {".insv", ".mp4", ".mov", ".mkv", ".avi", ".ts"}
VIEWS = ("front", "rear", "left", "right")
# What to look for, and look-alikes to push down. Tune with real results.
POSITIVE = [
    "a police car",
    "a police car with a light bar on the roof",
    "a sheriff's patrol car",
    "a state trooper patrol car",
    "a police SUV parked on the shoulder",
    "an unmarked police car with a push bumper",
]
NEGATIVE = ["an ordinary car", "a taxi", "an ambulance", "a tow truck", "an empty road"]


def spherical():
    try:
        from betterdashcams.cameras import spherical as sph
    except ImportError:
        sys.exit("mine_footage.py needs betterdashcams: pip install -e <path to betterdashcams>")
    return sph


def videos(paths: list[Path]) -> list[Path]:
    out = []
    for p in paths:
        if p.is_dir():
            out += sorted(q for q in p.rglob("*") if q.suffix.lower() in VIDEO_EXT)
        elif p.suffix.lower() in VIDEO_EXT:
            out.append(p)
    # Insta360 ONE X style split lenses (_00_ / _10_): the _00_ file opens both.
    return [p for p in out if "_10_" not in p.name]


def ffmpeg_cmd(src: Path, dest_pattern: Path, view: str | None, step: float,
               width: int, height: int) -> list[str]:
    sph = spherical()
    sample = f"fps=1/{step:g}"
    lay = sph.layout(src) if view else None
    cmd = ["ffmpeg", "-v", "error", "-nostdin", "-y", "-i", str(src)]
    if lay is None:
        cmd += ["-vf", f"{sample},scale={width}:-2"]
    else:
        # Sample before reframing: v360 on an 8K frame is the slow part.
        g = sph.filter_graph(lay, view, 0, "v", width, height)
        src_part, rest = g.split("v360=", 1)
        g = f"{src_part}{sample},v360={rest}"
        cmd += ["-filter_complex", g, "-map", "[v]"]
    return cmd + ["-q:v", "3", str(dest_pattern)]


def extract(src: Path, out: Path, step: float, width: int, height: int) -> list[dict]:
    sph = spherical()
    is360 = sph.layout(src) is not None
    rows = []
    for view in (VIEWS if is360 else (None,)):
        name = f"{src.stem}__{view or 'flat'}"
        d = out / "frames" / name
        if not d.exists() or not any(d.iterdir()):
            d.mkdir(parents=True, exist_ok=True)
            r = subprocess.run(ffmpeg_cmd(src, d / "%06d.jpg", view, step, width, height),
                               capture_output=True, text=True)
            if r.returncode:
                print(f"  {name}: ffmpeg failed: {r.stderr.strip()[-300:]}", file=sys.stderr)
                continue
        for i, f in enumerate(sorted(d.glob("*.jpg"))):
            rows.append({"frame": str(f.relative_to(out)), "clip": str(src), "view": view or "flat",
                         "time_s": round(i * step, 2)})
    return rows


def rank(rows: list[dict], out: Path, batch: int, device: str) -> None:
    import numpy as np
    from PIL import Image
    try:
        from betterdashcams.search.models import Embedder
    except ImportError:
        sys.exit("--rank needs betterdashcams' event search: run `bdc search-setup` first")
    emb = Embedder(device=device)
    pos = np.stack([emb.text(q) for q in POSITIVE]).astype(np.float32)
    neg = np.stack([emb.text(q) for q in NEGATIVE]).astype(np.float32)
    for i in range(0, len(rows), batch):
        chunk = rows[i:i + batch]
        ims = [np.asarray(Image.open(out / r["frame"]).convert("RGB")) for r in chunk]
        v = emb.images(ims).astype(np.float32)
        p, n = v @ pos.T, v @ neg.T
        for r, pi, ni in zip(chunk, p, n):
            r["score"] = round(float(pi.max() - ni.max()), 4)
            r["best_match"] = POSITIVE[int(pi.argmax())]
        print(f"  ranked {min(i + batch, len(rows))}/{len(rows)}", end="\r", flush=True)
    print()
    rows.sort(key=lambda r: r["score"], reverse=True)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("inputs", nargs="+", type=Path)
    ap.add_argument("--out", type=Path, default=Path(__file__).resolve().parent / "data" / "own")
    ap.add_argument("--step", type=float, default=1.0, help="seconds between saved frames (default 1)")
    ap.add_argument("--size", default="1280x720", help="flat view size (default 1280x720)")
    ap.add_argument("--rank", action="store_true", help="score frames for police cars with SigLIP")
    ap.add_argument("--top", type=int, default=500, help="frames to copy to to_label/ (with --rank)")
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--device", default="auto")
    args = ap.parse_args(argv)
    w, h = (int(x) for x in args.size.lower().split("x"))
    clips = videos(args.inputs)
    if not clips:
        print("No video files found.", file=sys.stderr)
        return 1
    rows = []
    for c in clips:
        print(f"{c.name}", flush=True)
        rows += extract(c, args.out, args.step, w, h)
    if args.rank and rows:
        rank(rows, args.out, args.batch, args.device)
        dest = args.out / "to_label"
        dest.mkdir(parents=True, exist_ok=True)
        for r in rows[:args.top]:
            src = args.out / r["frame"]
            shutil.copyfile(src, dest / f"{src.parent.name}__{src.name}")
    with open(args.out / "candidates.csv", "w", newline="") as f:
        cols = ["frame", "clip", "view", "time_s", "score", "best_match"]
        wr = csv.DictWriter(f, fieldnames=cols, extrasaction="ignore")
        wr.writeheader()
        wr.writerows(rows)
    print(f"{len(rows)} frames from {len(clips)} clips -> {args.out / 'candidates.csv'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
