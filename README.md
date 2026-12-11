# Alert360

A local macOS prototype that looks for marked police vehicles in dashcam footage, announces the direction, and logs each sighting. It can replay a recording or monitor a live video feed, including when the vehicle's emergency lights are off.

## Try it

Use macOS with Python 3.10 or newer, [FFmpeg](https://ffmpeg.org/download.html) on your PATH, and the Xcode Command Line Tools (`xcode-select --install`). Run these commands from the repository. The first run builds the Apple Vision helper. There are no Python packages or model weights to install.

```sh
python3 -m alert360 --demo --events demo-alerts.jsonl
```

The four-second demo shows a stylized car with readable lettering, then clears it. Expect one alert. This checks the software pipeline. Use actual footage to evaluate detection quality.

## Replay your footage

```sh
# Flat dashcam recording
python3 -m alert360 "/path/to/drive.mp4"

# Stitched 360° recording, paced like the original drive
python3 -m alert360 "/path/to/panorama.mp4" --projection equirect --realtime --speak

# Native Insta360 X5 recording with two video tracks
python3 -m alert360 "/path/to/VID_001.insv" --projection insta360-x5
```

Use `--projection dual-fisheye` for a single stream containing both fisheye lenses with the forward lens on the left. The X5 preset expects the forward lens on the second video track, as documented by [BetterDashcams](https://github.com/2vsh/betterdashcams/blob/main/docs/cameras.md#360-footage-insta360). Verify the reported direction on a known clip and adjust `--yaw` or `--pitch` for your mount. Use `--help` for frame rate, confidence, and confirmation settings.

## Monitor a live feed

```sh
python3 -m alert360 "rtsp://camera.local/stream" --live --projection equirect
```

Use the projection your feed supplies. The Mac processes the newest available decoded frame, speaks through its current audio output, and retries if the feed stops. `--no-speak` keeps console and file alerts only. Press Ctrl+C to stop.

For an RTMP sender such as the Insta360 app in 360° live mode, use a listener on a trusted local network. Replace the address with your Mac's LAN IP and point the sender at the same URL. The feed must be reachable from the sender. Check your camera and app's behavior if you also need an SD-card recording.

```sh
python3 -m alert360 "rtmp://192.168.1.23:1935/live/alert360" \
  --live --listen --projection equirect
```

This prototype consumes a video feed supplied by your camera or its app. Direct USB capture using the Insta360 SDK and an Android build are future integration work. [Insta360 X5 live-stream guide](https://onlinemanual.insta360.com/x5/en-us/camera/appuse/live)

## What an alert means

The detector looks for readable markings such as **POLICE** or **SHERIFF** with Apple's on-device text recognition. When it finds no text match, Apple's image classifier can report a **possible marked vehicle**. Both paths require repeated observations before alerting. A building sign can still trigger a text alert. Add `--require-vehicle 0.5` to also check the image around the text for a vehicle. Use `--text-only` to disable the visual fallback or `--accurate` to try a slower OCR mode on recorded footage. Detection range and false alerts still need to be measured on actual drives.

Alerts append to `alerts.jsonl` by default. Each event includes the direction, available text and model scores, and the time in a replay or elapsed time in a live session. `decoded_frame_to_decision_ms` measures processing after the frame reaches Alert360. Measure camera-to-speaker latency separately, including the source, transport, and audio. To evaluate driving usefulness, compare the time of each alert with when the vehicle is passed and count false alerts per hour.
