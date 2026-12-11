# Alert360

Alert360 gives drivers a second pair of eyes. A car-mounted Insta360 camera streams its 360° view over USB-C to an Android phone (built for a **Pixel 7 Pro**). The phone looks for police vehicles on the device itself and speaks a short directional heads-up, such as **"Marked police vehicle, right shoulder."** Every alert is logged with its time, direction, GPS position, a snapshot and a short clip, so you can review it after the drive in BetterDashcams.

> **Status: working prototype (v0.1).** The full pipeline runs end to end, and CI checks it on an Android emulator with synthetic 360 footage. Detection has not been tested on real drives yet. See [What's verified](#whats-verified) and [Open questions](#open-questions).

## How it works

```
Insta360 X5 ──USB-C──► Pixel 7 Pro
  H.264 preview         MediaCodec decode
  (dual fisheye,        ──► remap into 5 perspective views (front, right, rear, left at 100°, plus a 50° front zoom)
   2656×1328)           ──► EfficientDet-Lite0 finds cars, trucks and buses in each view
                        ──► per vehicle, collect police evidence:
                              • roof lights: flashing blue or red+blue (police-only colours in AL and TN)
                              • on-device OCR: POLICE, SHERIFF, STATE TROOPER, ALEA, HIGHWAY PATROL…
                              • optional trained police classifier/detector (drop-in .tflite)
                        ──► track each vehicle across frames and views, then apply the alert policy
                        ──► chime + spoken alert (ducks music, plays through car Bluetooth)
                            + heads-up notification + alerts.jsonl + snapshot + MP4 clip
```

The alert policy follows the product rules:

| Alert | Requires |
|---|---|
| **Marked police vehicle** | Police wording read on the vehicle in **2+ frames**, or the trained classifier at ≥ 0.80 over 3+ frames, or one strong read plus another signal |
| **Police lights** | Flashing blue or red+blue on the roof over 4+ frames. Blue alone is enough in AL/TN because only police may use it. Steady blue (a blue car) and red alone (brake lights, fire, EMS) never alert. |
| **Unmarked police vehicle** | **Only** the trained classifier at ≥ 0.90 over 6+ frames. No heuristic can produce an unmarked alert. |
| *(silence)* | Everything else, including ambiguous vehicles |

Each vehicle alerts once. The same kind of alert in the same direction is suppressed for 20 s in case the tracker drops a car and picks it up again. Direction words are *ahead, ahead right, right, behind right, behind…*. A vehicle that isn't moving gets **"right shoulder"** or **"left shoulder"** when it is beside the road, or **"ahead, stopped"** when it is in our lane. A vehicle coming the other way gets **"oncoming, …"**. Detecting stopped and oncoming vehicles uses GPS speed and the change in the vehicle's apparent size.

All the thresholds live in one place, `core/.../policy/AlertPolicy.kt` (`PolicyConfig`).

## Try it

### 1. Get the APK

Every push builds a debug APK in GitHub Actions. Open the latest **Build** run under the repo's *Actions* tab, download **alert360-oss-debug-apk**, unzip it, and install it with `adb install -r app-oss-debug.apk`. You can also copy it to the phone and open it there.

To build it yourself, install Android Studio (or the Android SDK plus JDK 17) and run `./gradlew :app:assembleOssDebug`.

### 2. Test without the 360 camera

- **Phone camera:** choose *Phone back camera*, put the phone on the windshield in landscape, and tap **Start**. Only "ahead" is covered.
- **Replay a recording:** choose *Replay a video file*, pick a `.insv`, `.lrv` or `.mp4`, and tap **Start**. X4/X5 two-track `.insv` files are decoded lens by lens using the track order stored in the file. If replay is choppy, use the matching `LRV_…` proxy file, or turn off *Replay at real speed* so every frame gets analysed.
- **Test voice** plays a sample alert so you can check the audio path in the car.

The screen shows the five processed views with tracked vehicles boxed in green (vehicle), yellow (some police evidence) or red (alerted). It also shows fps, timings and the most recent alerts. **Review past alerts** lists every logged alert. Tap one to play its clip.

### 3. Live from the Insta360 over USB

The live USB stream needs Insta360's **CameraSDK for Android**. Insta360 hands it out after an application, and it can't be committed here.

1. Apply at <https://www.insta360.com/sdk/apply> (mention Android, X5 and preview streaming).
2. Put the SDK's Maven URL and credentials in `~/.gradle/gradle.properties` (see [docs/INSTA360_SDK.md](docs/INSTA360_SDK.md)).
3. Build the `insta360` flavor with `./gradlew :app:assembleInsta360Debug`.
4. On the camera, set **USB mode → Android**, connect it to the phone with a USB-C cable, choose *Insta360 over USB*, and tap **Start**.

Until the SDK arrives, try *USB webcam (UVC)* with the camera in webcam mode. Whether the Pixel exposes it as a camera is an open question.

### Mounting and direction calibration

Mount the camera upright on the roof or behind the windshield with one lens facing straight ahead. If the alerts come out mirrored (left and right swapped), flip **Front of car = first lens**. If they are rotated, set **Mount yaw correction** in degrees, where a positive value means the camera is turned right. Check the setup once by driving past something on a known side and watching the box bearing in the preview.

## Output for BetterDashcams

Each session writes to `Android/data/com.alert360.app/files/sessions/<yyyyMMdd-HHmmss>/`:

- `session.json` records the source, settings, device and start time.
- `alerts.jsonl` has one alert per line (schema `alert360.alert/1`, see [docs/ALERT_LOG_FORMAT.md](docs/ALERT_LOG_FORMAT.md)): wall-clock time, session and media time, kind, confidence, bearing, direction words, reasons, GPS position, speed and heading, plus the snapshot and clip paths.
- `snapshots/alert-<id>.jpg` is the view at alert time, with the vehicle boxed.
- `clips/alert-<id>.mp4` is an overview video from 8 s before to 4 s after the alert.

With the `insta360` flavor and *Save clips* on, the camera is also asked to record its own full-quality `.insv` to the SD card while streaming, so BetterDashcams can show the real footage around each alert by time.

## Repository layout

| Path | What |
|---|---|
| `core/` | Pure Kotlin, no Android. 360 geometry (equirect, dual-fisheye and pinhole into perspective views), tracker, evidence and alert policy, direction wording, alert JSON, and the `.insv` trailer parser plus `insv-dump` CLI. Unit tested with `./gradlew :core:test`. |
| `app/` | Android app: sources (Insta360 SDK, UVC, phone camera, file replay), MediaCodec decoding, view renderer, LiteRT (TensorFlow Lite) detector, ML Kit OCR, TTS and notifications, session log, clip encoder, UI. |
| `app/src/androidTest/` | End-to-end device test plus fixture videos. |
| `tools/fixtures/` | Scripts that generate those fixtures (equirect and dual-fisheye). |
| `docs/` | [Insta360 file format](docs/INSTA360_FILE_FORMAT.md), [SDK integration](docs/INSTA360_SDK.md), [detection design](docs/DETECTION.md), [alert log format](docs/ALERT_LOG_FORMAT.md) |
| `.github/workflows/build.yml` | CI: core tests, APK build, emulator end-to-end test |

To check what a real camera file contains, run `./gradlew :core:run --args="/path/VID_….insv"`. It prints the trailer records, camera model, firmware, track layout, IMU rate and GPS count as JSON.

## What's verified

- **Core logic:** 32 unit tests covering projection maths, tracking through a pass-by sweep, policy rules (two reads needed, no alert on brake lights or a steady blue car, flashing blue alerts, a borderline unmarked classifier stays silent), direction wording including "right shoulder" for a parked car, and the `.insv` trailer in both index layouts, protobuf metadata, raw and float IMU, and GPS.
- **App:** CI builds the APK and runs an **end-to-end test on an Android 14 emulator**. A synthetic 360 drive, in both equirect and dual-fisheye layouts, has a "POLICE" pickup passing on the right and a plain pickup on the left. The test asserts exactly one *Marked police vehicle* alert on the right, with a snapshot and an MP4 clip, and that the plain pickup stays silent. A separate test checks that on-device OCR reads "POLICE". All three pass. (OCR takes about 3 s per crop on the emulator, against tens of ms expected on a Pixel.)
- **Not verified:** the Insta360 SDK flavor (it couldn't be compiled without the SDK), real-camera geometry, speed and accuracy on the Pixel 7 Pro, and detection range on real roads.

## Assumptions

- **Camera:** Insta360 **X5**. X4 and X3 are also handled; preview sizes come from the SDK docs.
- **Phone:** **Pixel 7 Pro** (Tensor G2, Android 14+) as the in-car brain. A Raspberry Pi was considered and not chosen. It has no hardware H.264/HEVC decode path that's easy to use with the Insta360 SDK (the SDK is Android/iOS only), and no TTS or Bluetooth car-audio integration out of the box.
- **Region:** **Alabama and Tennessee** (Huntsville, Florence, Waynesboro, Lawrenceburg and the surrounding area). Keywords include ALEA, STATE TROOPER, TENNESSEE HIGHWAY PATROL and THP, plus SHERIFF and POLICE for counties and cities. Under AL Code 32-5A-115 and TN Code 55-9-414, **blue lights are police-only**, which makes flashing blue a strong signal.
- **US English** voice. Alerts go through the navigation-guidance audio stream, so they come through the car like map directions.
- **Speed over completeness:** frames are dropped rather than queued, so alerts are never late because of a backlog.

## Open questions

1. **SDK access:** has Insta360 approved an SDK application? The live USB path is blocked until it does. The code in `app/src/insta360/` follows the public README; package names may need small fixes once the real SDK is in hand.
2. **Record and stream at once:** can the X5 record to SD (`startNormalRecord`) while streaming the USB preview? The SDK's `PREVIEW_TYPE_RECORD` suggests it can. If it can't, Alert360's own clips are the only footage.
3. **Lens orientation:** which X5 lens (screen side or other side) is "lens 0" in the preview and in `.insv` files? This decides the default of *Front = first lens*.
4. **UVC on Pixel:** does the Pixel 7 Pro expose the X5 webcam mode as an external camera?
5. **Detection range:** EfficientDet-Lite0 on 640 px views needs a car to be about 20 px wide, which is roughly 40–60 m with the zoom view. Is that early enough at highway speed? Measure it on real drives, then consider EfficientDet-Lite2 or a police-specific detector.
6. **Trained model:** a separate training effort is producing `police_classifier.tflite` / `police_detector.tflite` (classes `police_marked`, `police_low_profile`, `police_unmarked`, negatives). The app already loads either from assets or from `/sdcard/Android/data/com.alert360.app/files/` with no rebuild. Until one ships, **unmarked alerts can't happen**, and marked alerts rely on readable text or lights.
7. **BetterDashcams import:** what format does BetterDashcams want for alert markers? `alerts.jsonl` is a proposal. Matching live alerts to the camera's own `.insv` by timestamp also needs checking.
8. **Thermal and battery:** a sustained 5-view detection loop on the Pixel in a hot car needs testing. The fps and stage timings on screen are the first thing to watch.

## Roadmap

1. Get the SDK, verify the live X5 path, and fix the direction defaults.
2. Record a few drives and replay them with *real speed* off to measure lead time (first alert to passing the vehicle) and false alerts per hour.
3. Add the trained police model, then tune `PolicyConfig` on the recorded drives.
4. Use the camera IMU from `onGyroData` to keep views level on hills, and to ignore detections during sharp turns.
5. Show alert markers in BetterDashcams.
