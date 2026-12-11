"""Build and drive the persistent native Apple Vision process."""

import json
import shutil
import subprocess
import sys
import tempfile
from contextlib import suppress
from pathlib import Path

PROJECT = Path(__file__).resolve().parent.parent


class VisionError(RuntimeError):
    """The native vision helper could not be built or run."""


def build_detector() -> Path:
    if sys.platform != "darwin":
        raise VisionError("This prototype uses Apple Vision and requires macOS.")
    source = PROJECT / "vision" / "Detect.swift"
    build = PROJECT / ".build"
    executable = build / "detect-markings"
    if executable.exists() and executable.stat().st_mtime_ns >= source.stat().st_mtime_ns:
        return executable
    swift = shutil.which("swiftc")
    if not swift:
        raise VisionError("Install the Xcode Command Line Tools to build the vision helper.")
    build.mkdir(exist_ok=True)
    print("Building the Apple Vision helper…", file=sys.stderr, flush=True)
    with tempfile.TemporaryDirectory(dir=build) as staging:
        binary = Path(staging) / executable.name
        command = [
            swift, "-O", "-module-cache-path", str(build / "swift-cache"),
            str(source), "-o", str(binary),
        ]
        if subprocess.run(command, check=False).returncode:
            raise VisionError("Apple Vision helper failed to compile.")
        binary.replace(executable)
    return executable


class Detector:
    def __init__(self, executable: Path, width: int, height: int, *, classify: bool, visual: bool, accurate: bool):
        self.command = [str(executable), str(width), str(height)]
        if classify:
            self.command.append("--classify")
        if visual:
            self.command.append("--visual")
        if accurate:
            self.command.append("--accurate")

    def __enter__(self):
        self.process = subprocess.Popen(self.command, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        return self

    def __exit__(self, *_):
        with suppress(BrokenPipeError):
            self.process.stdin.close()
        try:
            self.process.wait(timeout=1)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()
        finally:
            self.process.stdout.close()

    def inspect(self, image: bytes) -> list[dict]:
        try:
            self.process.stdin.write(image)
            self.process.stdin.flush()
            line = self.process.stdout.readline()
        except BrokenPipeError as error:
            raise VisionError("The Apple Vision helper stopped receiving frames.") from error
        if not line:
            raise VisionError("The Apple Vision helper stopped before returning a result.")
        try:
            return json.loads(line)["hits"]
        except (ValueError, KeyError, TypeError) as error:
            raise VisionError("The Apple Vision helper returned an invalid result.") from error
