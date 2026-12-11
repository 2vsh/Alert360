"""Generate a short, self-contained recording for a pipeline smoke test."""

import subprocess
from pathlib import Path


def make_demo(executable: Path, path: Path) -> None:
    if subprocess.run([str(executable), "--demo-images", str(path.parent)], check=False).returncode:
        raise RuntimeError("Could not render the demonstration frames.")
    plain, marked = path.parent / "plain.png", path.parent / "marked.png"
    command = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin"]
    for image, duration in ((plain, "1"), (marked, "2"), (plain, "1")):
        command += ["-loop", "1", "-framerate", "8", "-t", duration, "-i", str(image)]
    command += [
        "-filter_complex", "[0:v][1:v][2:v]concat=n=3:v=1:a=0[demo]", "-map", "[demo]",
        "-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", str(path),
    ]
    if subprocess.run(command, check=False).returncode:
        raise RuntimeError("FFmpeg could not generate the demonstration clip.")
