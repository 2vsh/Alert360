"""Decode a video into fixed-size RGB frames for the local detector."""

from __future__ import annotations

import math
import re
import subprocess
import threading
import time
from collections import deque
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Iterator
from urllib.parse import urlsplit


PROJECTIONS = ("flat", "equirect", "dual-fisheye", "insta360-x5")
VIEWS = ("front", "right", "rear", "left")
HORIZONTAL_FOV = 104
LENS_FOV = 200
START_TIMEOUT = 12
LISTEN_TIMEOUT = 30
FRAME_TIMEOUT = 6


class VideoError(RuntimeError):
    """The source stopped or FFmpeg could not decode it."""


@dataclass(frozen=True)
class Frame:
    index: int
    rgb: bytes
    received_at: float
    generation: int = 0


class VideoSource:
    """One FFmpeg process. Live reading keeps only the newest complete frame."""

    def __init__(
        self,
        source: str,
        projection: str,
        live: bool,
        width: int,
        height: int,
        fps: float,
        yaw: float,
        pitch: float,
        *,
        realtime: bool = False,
        listen: bool = False,
    ) -> None:
        if projection not in PROJECTIONS:
            raise ValueError(f"Unsupported projection {projection!r}")
        if width < 2 or height < 2 or width % 2 or height % 2:
            raise ValueError("View size must use positive even dimensions")
        if not math.isfinite(fps) or fps <= 0:
            raise ValueError("Frame rate must be positive and finite")
        if not math.isfinite(yaw) or not -90 <= pitch <= 90:
            raise ValueError("Yaw must be finite and pitch must be from -90 to 90 degrees")
        if listen and (not live or not source.lower().startswith("rtmp://")):
            raise ValueError("An RTMP listener needs a live rtmp:// source")

        self.views = ["front"] if projection == "flat" else list(VIEWS)
        self.live = live
        self._frame_size = width * height * 3 * len(self.views)
        self._address = "://" in source
        self._source = source if self._address else str(Path(source).expanduser().absolute())
        self._start_timeout = LISTEN_TIMEOUT if listen else START_TIMEOUT
        self._command = self._ffmpeg_command(projection, width, height, fps, yaw, pitch, realtime, listen)
        self._process: subprocess.Popen[bytes] | None = None
        self._threads: list[threading.Thread] = []
        self._errors: deque[str] = deque(maxlen=8)
        self._frames_ready = threading.Condition()
        self._latest: Frame | None = None
        self._finished = False
        self._truncated = False

    def _ffmpeg_command(
        self, projection: str, width: int, height: int, fps: float, yaw: float, pitch: float,
        realtime: bool, listen: bool,
    ) -> list[str]:
        cmd = ["ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error"]
        if realtime:
            cmd += ["-re"]
        if listen:
            cmd += ["-listen", "1"]
        if self.live and self._address:
            if self._source.lower().startswith(("rtsp://", "rtsps://")):
                cmd += ["-rtsp_transport", "tcp"]
            cmd += ["-probesize", "262144", "-analyzeduration", "1000000"]
        graph = self._filters(projection, width, height, fps, yaw, pitch)
        return cmd + [
            "-i", self._source, "-filter_complex", graph, "-map", "[output]",
            "-an", "-sn", "-dn", "-c:v", "rawvideo", "-pix_fmt", "rgb24",
            "-fps_mode", "passthrough", "-f", "rawvideo", "pipe:1",
        ]

    def _filters(self, projection: str, width: int, height: int, fps: float, yaw: float, pitch: float) -> str:
        # Live mode never invents duplicate frames to bridge a pause in the feed.
        interval = max(0, 1 / fps - 1e-7)  # Allow for PTS rounding at exact frame intervals.
        sample = (
            f"select='isnan(prev_selected_t)+gte(t-prev_selected_t,{interval:.9f})'"
            if self.live else f"fps=fps={fps:g}:start_time=0"
        )
        if projection == "flat":
            return (
                f"[0:v:0]{sample},scale={width}:{height}:force_original_aspect_ratio=decrease,"
                f"pad={width}:{height}:(ow-iw)/2:(oh-ih)/2,setsar=1[output]"
            )

        # BetterDashcams verified that the X5's second video track is the front lens.
        source = "[0:v:1][0:v:0]hstack=inputs=2:shortest=1," if projection == "insta360-x5" else "[0:v:0]"
        fisheye = projection != "equirect"
        vertical_fov = math.degrees(2 * math.atan(math.tan(math.radians(HORIZONTAL_FOV / 2)) * height / width))
        branches = [f"{source}{sample},split=4[a][b][c][d]"]
        for index, (label, offset) in enumerate(zip("abcd", (0, 90, 180, -90))):
            # v360 centers on the right lens at zero yaw; our front lens is on the left.
            rotation = 180 if fisheye else 0
            view_yaw = (yaw + offset + rotation + 180) % 360 - 180
            lens = f"dfisheye:ih_fov={LENS_FOV}:iv_fov={LENS_FOV}" if fisheye else "equirect"
            branches.append(
                f"[{label}]v360=input={lens}:output=flat:w={width}:h={height}:h_fov={HORIZONTAL_FOV}:"
                f"v_fov={vertical_fov:.3f}:yaw={view_yaw:.3f}:pitch={pitch:.3f}:rorder=pyr[view{index}]"
            )
        branches.append("[view0][view1][view2][view3]xstack=inputs=4:layout=0_0|w0_0|0_h0|w0_h0[output]")
        return ";".join(branches)

    def __enter__(self) -> VideoSource:
        try:
            self._process = subprocess.Popen(
                self._command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            )
        except OSError as exc:
            raise VideoError(f"Could not start FFmpeg: {exc}") from exc
        self._start_thread(self._read_errors)
        if self.live:
            self._start_thread(self._read_live)
        return self

    def _start_thread(self, target: Callable[[], None]) -> None:
        thread = threading.Thread(target=target, daemon=True)
        thread.start()
        self._threads.append(thread)

    def __exit__(self, *_) -> None:
        process = self._process
        if process is None:
            return
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=1)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        for thread in self._threads:
            thread.join(timeout=1)
        for pipe in (process.stdout, process.stderr):
            if pipe is not None:
                pipe.close()

    def _read_errors(self) -> None:
        assert self._process is not None and self._process.stderr is not None
        for line in self._process.stderr:
            self._errors.append(line.decode(errors="replace").strip())

    def _read_live(self) -> None:
        assert self._process is not None and self._process.stdout is not None
        index = 0
        try:
            while True:
                data = self._process.stdout.read(self._frame_size)
                if len(data) != self._frame_size:
                    self._truncated = bool(data)
                    return
                with self._frames_ready:
                    self._latest = Frame(index, data, time.monotonic())
                    self._frames_ready.notify()
                index += 1
        finally:
            with self._frames_ready:
                self._finished = True
                self._frames_ready.notify()

    def frames(self) -> Iterator[Frame]:
        process = self._process
        if process is None or process.stdout is None:
            raise RuntimeError("Use VideoSource as a context manager before reading frames")
        if self.live:
            yield from self._live_frames()
            return

        index = 0
        while True:
            data = process.stdout.read(self._frame_size)
            if len(data) != self._frame_size:
                self._finish(required_frame=index == 0, partial_frame=bool(data))
                return
            yield Frame(index, data, time.monotonic())
            index += 1

    def _live_frames(self) -> Iterator[Frame]:
        last_index = -1
        while True:
            timeout = self._start_timeout if last_index == -1 else FRAME_TIMEOUT
            with self._frames_ready:
                available = self._frames_ready.wait_for(
                    lambda: self._finished or (self._latest is not None and self._latest.index > last_index),
                    timeout,
                )
                if not available:
                    raise VideoError(f"No live video frame received for {timeout} seconds")
                frame = self._latest
            if frame is None or frame.index == last_index:
                self._finish(required_frame=True, partial_frame=self._truncated)
                return
            last_index = frame.index
            yield frame

    def _finish(self, *, required_frame: bool, partial_frame: bool) -> None:
        assert self._process is not None
        try:
            status = self._process.wait(timeout=2)
        except subprocess.TimeoutExpired as exc:
            raise VideoError("FFmpeg stopped producing frames") from exc
        self._threads[0].join(timeout=1)  # Drain FFmpeg's diagnostic pipe.
        if status or required_frame or partial_frame:
            details = " | ".join(self._errors)[-1800:]
            if self._address:
                parsed = urlsplit(self._source)
                details = details.replace(self._source, "<live source>")
                # FFmpeg may print a normalized URL or the user info alone.
                if "@" in parsed.netloc:
                    details = details.replace(parsed.netloc.rsplit("@", 1)[0], "<credentials>")
                details = re.sub(r"\b\w+://\S+", "<live source>", details)
                if parsed.query:
                    details = details.replace(parsed.query, "<parameters>")
            elif not details and partial_frame:
                details = "incomplete decoded frame"
            fallback = "live feed ended" if self.live else "no usable frames"
            raise VideoError(f"FFmpeg: {details or fallback}")
