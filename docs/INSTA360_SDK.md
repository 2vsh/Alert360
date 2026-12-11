# Building with the Insta360 CameraSDK

The live USB source (`app/src/insta360/…/Insta360Source.kt`) uses Insta360's proprietary **CameraSDK for Android**. The default `oss` build leaves it out, so the app builds and CI runs without the SDK.

## 1. Get the SDK

Apply at <https://www.insta360.com/sdk/apply>. Insta360 sends a demo project with a private Maven repository URL and credentials. The public README is at <https://github.com/Insta360Develop/CameraSDK-Android>, and newer docs are at <https://insta360develop.github.io/Insta360-Developer_Docs/en/x/android/api/>.

Supported cameras: X5, X4, X3, ONE X2, ONE X, ONE RS, ONE RS 1-Inch.

## 2. Point Gradle at it

Put this in `~/.gradle/gradle.properties`, not in the repo:

```properties
insta360.maven.url=https://…      # from the SDK demo's build.gradle
insta360.maven.user=…
insta360.maven.password=…
insta360.sdk.version=1.8.2_build_04   # or whatever the demo uses; 1.8.2+ has 16 KB-aligned .so files
```

Then build and install:

```sh
./gradlew :app:assembleInsta360Debug
adb install -r app/build/outputs/apk/insta360/debug/app-insta360-debug.apk
```

The SDK flavor installs as `com.alert360.app.insta360`, so it can sit next to the `oss` build.

## 3. What the code does

| SDK call | Where | Notes |
|---|---|---|
| `InstaCameraSDK.init(app)` | `Alert360App` | once at startup |
| `openCamera(CONNECT_TYPE_USB)` | `Insta360UsbSource.start` | camera must be in **USB mode: Android**; main thread |
| `ICameraChangedCallback.onCameraStatusChanged` | → starts preview | also auto-reconnects on drop |
| `startPreviewStream(PreviewParamsBuilder…)` | `PREVIEW_TYPE_RECORD` when *Save clips* is on, otherwise `PREVIEW_TYPE_NORMAL` | X5 preview is fixed at 2656×1328 |
| `IPreviewStatusListener.onVideoData(VideoData)` | → `H264StreamDecoder` → pipeline | H.264 Annex-B with in-band SPS/PPS; `timestamp` is ms since camera power-on |
| `startNormalRecord()` / `stopNormalRecord()` | `onOpened` / `stop` | full-quality `.insv` on the SD card for BetterDashcams |

The service runs in the foreground. The SDK docs warn that the USB connection drops when the app goes to the background without one.

## 4. Things to check once the SDK is in hand

- **Package names.** The imports follow the SDK demo layout (`com.arashivision.sdkcamera.camera.*`) and may need adjusting. `VideoData` and `PreviewParamsBuilder` are the most likely to have moved.
- **`IPreviewStatusListener` methods.** If the interface has no default methods, implement `onExposureData` and `onGyroData` as empty methods. `onGyroData` is worth wiring up later for horizon levelling.
- **Preview layout.** The code assumes both fisheyes side by side, lens 0 on the left. If the preview comes in some other layout, adjust `DualFisheye.sideBySide` or flip *Front = first lens*.
- **Record and stream together.** If `startNormalRecord()` fails during preview, turn off *Save clips*. Alert360's own MP4 clips still get saved.
- **OkGo conflict.** If the build hits duplicate OkGo classes, use the SDK FAQ's exclude: `exclude("com.github.jeasonlzy", "okhttp-OkGo")`.
