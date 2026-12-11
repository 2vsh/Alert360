"""Replay a drive or monitor an FFmpeg-compatible live camera feed."""

import argparse
import json
import shutil
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path

from .demo import make_demo
from .tracking import Tracker, sighting_from_hit
from .video import HORIZONTAL_FOV, PROJECTIONS, VideoError, VideoSource
from .vision import Detector, VisionError, build_detector

LOCATION = {"front": "ahead", "right": "on the right", "rear": "behind", "left": "on the left"}


class Speaker:
    def __init__(self, enabled: bool):
        self.command = shutil.which("say") if enabled else None
        self.process = None
        if enabled and self.command is None:
            raise RuntimeError("Speech requires the macOS say command. Use --no-speak for text alerts.")

    def __enter__(self):
        return self

    def __exit__(self, exc_type, *_):
        if self.process is not None:
            try:
                self.process.wait(timeout=2 if exc_type is None else 0)
            except subprocess.TimeoutExpired:
                self.process.terminate()
                self.process.wait()

    def announce(self, phrase: str):
        if self.command and (self.process is None or self.process.poll() is not None):
            self.process = subprocess.Popen([self.command, phrase], stdin=subprocess.DEVNULL)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", nargs="?", help="recording path or live video URL")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--demo", action="store_true", help="generate and replay a short synthetic clip")
    mode.add_argument("--live", action="store_true", help="monitor a live source, reconnect on feed loss")
    mode.add_argument("--realtime", action="store_true", help="replay a recording at its original speed")
    parser.add_argument("--listen", action="store_true", help="accept a sender on the specified RTMP URL")
    parser.add_argument("--projection", choices=PROJECTIONS,
                        default="flat", help="input projection (default: flat)")
    parser.add_argument("--yaw", type=float, default=0, help="panorama heading correction in degrees")
    parser.add_argument("--pitch", type=float, default=0, help="panorama tilt correction in degrees")
    parser.add_argument("--width", type=int, default=640, help="per-view width in pixels (default: 640)")
    parser.add_argument("--height", type=int, default=360, help="per-view height in pixels (default: 360)")
    parser.add_argument("--fps", type=float, default=6, help="sample rate for analysis (default: 6)")
    parser.add_argument("--min-confidence", type=float, default=0.5,
                        help="minimum OCR confidence (default: 0.5)")
    parser.add_argument("--accurate", action="store_true",
                        help="use Apple Vision's slower, more accurate text recognizer")
    parser.add_argument("--text-only", action="store_true",
                        help="alert from readable markings only, without the visual fallback")
    parser.add_argument("--confirmations", type=int, default=2,
                        help="observations of the same marking needed for an alert (default: 2)")
    parser.add_argument("--require-vehicle", type=float, metavar="SCORE",
                        help="require this minimum Apple Vision vehicle classification score")
    parser.add_argument("--speak", action=argparse.BooleanOptionalAction, default=None,
                        help="speak alerts (default on for live feeds)")
    parser.add_argument("--events", type=Path, default=Path("alerts.jsonl"),
                        help="append events to this JSON Lines file (default: alerts.jsonl)")
    args = parser.parse_args(argv)
    if not args.demo and not args.source:
        parser.error("provide a video source or use --demo")
    if args.demo and (args.source or args.projection != "flat" or args.require_vehicle is not None):
        parser.error("--demo uses a synthetic flat clip and text recognition alone")
    if args.listen and (not args.live or not args.source.lower().startswith("rtmp://")):
        parser.error("--listen requires --live and an rtmp:// URL")
    if not (160 <= args.width <= 1920 and 90 <= args.height <= 1080
            and args.width % 2 == args.height % 2 == 0):
        parser.error("view dimensions must be even and between 160x90 and 1920x1080")
    if not 0.5 <= args.fps <= 30 or args.confirmations < 1:
        parser.error("--fps must be between 0.5 and 30 and --confirmations must be positive")
    if not -180 <= args.yaw <= 180 or not -90 <= args.pitch <= 90:
        parser.error("--yaw must be between -180 and 180 and --pitch between -90 and 90")
    for score in (args.min_confidence, args.require_vehicle):
        if score is not None and not 0 <= score <= 1:
            parser.error("confidence scores must be between 0 and 1")
    return args


def view_images(frame: bytes, width: int, height: int, views: list[str]):
    if len(views) == 1:
        yield views[0], frame
        return
    row_size = width * 3
    stride = row_size * 2
    mosaic = memoryview(frame)
    for index, view in enumerate(views):
        offset = index // 2 * height * stride + index % 2 * row_size
        rows = (mosaic[start:start + row_size] for start in range(offset, offset + height * stride, stride))
        yield view, b"".join(rows)


def monitor(args, source, detector, speaker, log, session_start) -> int:
    tracker = Tracker(args.confirmations, max(0.75, 2.5 / args.fps))
    count = 0
    receiving = False
    with VideoSource(source, args.projection, args.live, args.width, args.height, args.fps,
                     args.yaw, args.pitch, realtime=args.realtime, listen=args.listen) as video:
        for frame in video.frames():
            if args.live and not receiving:
                print("Live video received. Alerts active.", file=sys.stderr, flush=True)
                receiving = True
            live_elapsed = frame.received_at - session_start
            sample_seconds = frame.index / args.fps
            sightings = []
            for view, image in view_images(frame.rgb, args.width, args.height, video.views):
                for hit in detector.inspect(image):
                    vehicle_score = hit.get("vehicle_confidence")
                    if (hit.get("text") is not None and hit["confidence"] < args.min_confidence) or (
                        args.require_vehicle is not None
                        and (vehicle_score is None or vehicle_score < args.require_vehicle)
                    ):
                        continue
                    sightings.append(sighting_from_hit(hit, view, HORIZONTAL_FOV))
            delay = time.monotonic() - frame.received_at
            if args.live and delay > max(1, args.confirmations / args.fps):
                continue
            for track in tracker.update(sightings, live_elapsed if args.live else sample_seconds):
                sighting = track.sighting
                direction = sighting.direction if args.projection != "flat" else "front"
                if sighting.text is None:
                    label = "Possible marked vehicle"
                elif sighting.vehicle_confidence is None:
                    label = "Police marking"
                else:
                    label = "Marked vehicle"
                message = f"{label} {LOCATION[direction]}"
                elapsed = live_elapsed if args.live else sample_seconds
                event = {
                    "logged_at": datetime.now(timezone.utc).isoformat(timespec="milliseconds"),
                    "mode": "live" if args.live else "replay",
                    "direction": direction,
                    "bearing_degrees": round(sighting.bearing, 1) % 360
                    if args.projection != "flat" and sighting.text is not None else None,
                    "marking": sighting.text,
                    "ocr_confidence": round(sighting.confidence, 3) if sighting.text is not None else None,
                    "vehicle_confidence": sighting.vehicle_confidence,
                    "recording": Path(source).name if not args.live else None,
                    "source_seconds": round(sample_seconds, 3) if not args.live else None,
                    "session_seconds": round(live_elapsed, 3) if args.live else None,
                    "first_observed_seconds": round(track.first_seen, 3),
                    "decoded_frame_to_decision_ms": round(delay * 1000),
                }
                print(json.dumps(event), file=log, flush=True)
                details = f" ({sighting.text})" if sighting.text else ""
                print(f"[{elapsed:7.2f}s] {message}{details}", flush=True)
                speaker.announce(message)
                count += 1
    return count


def run(args: argparse.Namespace) -> None:
    if not shutil.which("ffmpeg"):
        raise RuntimeError("FFmpeg is required. Install it and make sure it is on PATH.")
    executable = build_detector()
    with tempfile.TemporaryDirectory(prefix="360alert-") as temp:
        source = args.source
        if args.demo:
            demo = Path(temp) / "demo.mp4"
            make_demo(executable, demo)
            source = str(demo)
        if args.events.exists() and Path(source).is_file() and args.events.samefile(source):
            raise RuntimeError("The event log must be a different file from the recording.")
        with (
            Detector(executable, args.width, args.height,
                     classify=args.require_vehicle is not None, visual=not (args.text_only or args.demo),
                     accurate=args.accurate) as detector,
            Speaker(args.live if args.speak is None else args.speak) as speaker,
            args.events.open("a", encoding="utf-8") as log,
        ):
            session_start = time.monotonic()
            print(f"{'Monitoring live feed' if args.live else 'Replaying footage'}. "
                  f"Events append to {args.events}.", file=sys.stderr, flush=True)
            while True:
                try:
                    count = monitor(args, source, detector, speaker, log, session_start)
                except VideoError as error:
                    if not args.live:
                        raise
                    print(f"Live alerts unavailable. {error} Reconnecting in 2 seconds…",
                          file=sys.stderr, flush=True)
                    time.sleep(2)
                    continue
                print(f"Replay finished with {count} alert{'s' if count != 1 else ''}.",
                      file=sys.stderr)
                return


def main() -> int:
    args = parse_args()
    try:
        run(args)
    except KeyboardInterrupt:
        print("\nStopped.", file=sys.stderr)
        return 130
    except (OSError, RuntimeError) as error:
        print(f"360Alert: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
