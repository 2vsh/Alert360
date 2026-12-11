# Insta360 file formats (.insv, .insp, .lrv)

This is what Alert360 relies on about the files an Insta360 X-series camera writes, and what is known about the rest. Insta360 doesn't publish the format. Most of what follows comes from the reverse engineering in Gyroflow's [telemetry-parser](https://github.com/AdrianEddy/telemetry-parser/tree/master/src/insta360) (MIT/Apache-2.0), which has been checked against real X4 and X5 files. Points marked **(unverified)** haven't been checked against a file from Jace's camera. Run `./gradlew :core:run --args="VID_xxx.insv"` on a real clip to check them.

## 1. Files a recording produces

| File | What it is |
|---|---|
| `VID_<yyyymmdd>_<hhmmss>_00_<seq>.insv` | The video. On X4/X5 **both lenses are in this one file** as two video tracks. |
| `VID_..._10_<seq>.insv` | Older bodies (ONE X2, ONE RS, X3) and "split file" mode write the second lens to a separate file. `_00_` holds lens 0 and `_10_` holds lens 1. |
| `LRV_<...>_<seq>.lrv` (or `.insv` with `LRV_` prefix) | A low-resolution proxy of the same clip that the phone app uses for preview. It is **one** video track with both fisheyes side by side, and it carries the same trailer. |
| `IMG_<...>.insp` | A photo. It is a JPEG with both fisheyes side by side, followed by the same trailer. |

Both `.insv` and `.lrv` are ordinary **MP4/ISO-BMFF** files (ftyp/moov/mdat) that any MP4 parser, ffmpeg or Android `MediaExtractor` can open. The Insta360-specific part is a **trailer appended after the last MP4 box**. Players ignore it.

## 2. Picture layout

- **X4 / X5, `.insv`:** two video tracks, each a square fisheye image, 3840×3840 at 30 fps on X5 for "8K"-class modes (resolution depends on mode), H.264 or H.265. The trailer field `pano_record_type = 2` (MULTI_TRACK) says so.
- **Which track is which lens:** on X4/X5/X4 Air/X6/A1, if `pano_record_multi_track_order = 1` (`TRACK0_STREAM10`), track 0 holds lens 1, so the order is reversed. The X5 also writes `stream_type = 4` (`DUAL_STREAM_TRACK_REVERSE`). The X4 writes no `stream_type`, so the track order is the field to trust. Alert360 implements this in `InsvMetadata.lens0Track()`.
- **Older single-file bodies and `.lrv`/`.insp`:** one picture with both lenses **side by side** (2:1), each lens a circle about as tall as the frame.
- **Insta360 SDK USB preview** (what the live app receives): H.264, SPS/PPS in-band, both lenses side by side. The size is fixed at **2656×1328 on X5** and **2880×1440 on X4** (SDK docs).
- **Lens model:** each lens is a fisheye of about 190–200°. telemetry-parser's table gives a 200° class (100° half-field) for the X5 lens types and 190° otherwise. The two lenses point in opposite directions, so the back lens image is mirrored left–right relative to "rig right". Alert360 uses an equidistant model `r = f·θ` with a 200° field, which is good enough for detection. Accurate stitching needs the calibration string (§4.3).
- **Which lens is "front":** the camera has no front or back. The lens on the **screen side** vs the **non-screen side** maps to lens 0 vs lens 1. Which is which on the X5 is **(unverified)**. The app has a "front = first lens" switch for this. Check it once with a known clip.
- The coded picture is a **crop of the sensor window**: 5376² cropped to 5312² on the X5. Calibration is stated against the window (`window_crop_info`), so scaling it straight onto the picture is off by about 1.2%. That doesn't matter for detection, but it does for stitching.

## 3. Trailer container

Everything is **little-endian**. Read it from the **end** of the file:

```
… MP4 boxes … | rec data | descr | rec data | descr | … | FOOTER (72 bytes)

FOOTER  = 32 bytes padding
        | u32 trailer_size      // bytes from the first record to EOF, footer included
        | u32 version           // trailer format version
        | 32 bytes ASCII "8db42d694ccc418790edff439fe026bf"   // magic

descr   = u8 format | u8 record_id | u32 record_size   // 6 bytes, FOLLOWS its data
format  : 0 = binary, 1 = protobuf, 2 = JSON
```

Two ways to index the records:

1. **Descriptor walk (older files):** start just before the footer, read the 6-byte descriptor, step back over `record_size` bytes of data, and repeat until you reach `EOF - trailer_size`.
2. **Offsets table (X4/X5):** the record nearest the footer has `record_id = 0`. Its data is an array of 10-byte entries `u8 id | u8 format | u32 size | u32 offset`, one slot per record type, with `offset` relative to the start of the trailer. A slot with `id = 0` is empty. X4/X5 also still write descriptors after each record, so both walks work. The Antigravity A1 places records in 256 KiB slots and writes no descriptors, so the table is the only index there.

`core/src/main/kotlin/com/alert360/core/insv/Insv.kt` implements both. It is tested with synthetic files in `InsvTest`.

## 4. Records

| id | name | format | contents |
|---|---|---|---|
| 0 | Offsets | binary | index table (above) |
| 1 | Metadata | protobuf | `ExtraMetadata`: camera, firmware, calibration, layout (§4.1) |
| 2 | Thumbnail | binary | one H.264 frame |
| 3 | Gyro | binary | IMU samples (§4.2) |
| 4 | Exposure | binary | per frame: `u64 timestamp, f64 shutter_s`. On autofocus lenses there's also a `u16 AF code` (18 bytes per entry). |
| 5 | ThumbnailExt | binary | H.264 frame |
| 6 | TimelapseTimestamp | binary | `u64` per frame |
| 7 | GPS | binary | 53-byte fixes (§4.4) |
| 8 | StarNum | ? | unknown, 11-byte items |
| 9 | 3A data | binary | 48-byte items (AE/AWB/AF state) |
| 10 | Highlights | binary | `u8 type, u32 count, u64 ts[ ]` (16-byte items for types 2 and 18) |
| 11 | 3A simulation | ? | unknown |
| 12 | Exposure (vin1) | binary | second sensor's exposure, same layout as 4 |
| 13–18 | Magnetic, Euler, SecGyro, Speed, TBox, Editor | ? | unknown or editor state |
| 24 / 25 / 51 | Timelapse quat / Quaternion / Online quaternion | ? | orientation, format unknown |
| 53 | Sensor temperature | binary | `u64 ts, f32 milli-°C` |
| 128 | TimeMap | binary | speed-ramp mapping: header, `num_trims × 4 f64`, then `(f64 t, f64 v)` pairs |

### 4.1 Metadata (`ExtraMetadata`, protobuf)

These are the fields Alert360 reads (`InsvMetadata.kt`). The full reverse-engineered schema has more than 190 fields; see telemetry-parser `extra_info.rs`.

| field | name | notes |
|---|---|---|
| 1 | serial_number | |
| 2 | camera_type | e.g. `"Insta360 X5"` |
| 3 | fw_version | |
| 4 | file_type | |
| 5 / 53 / 54 / 111 / 197 | offset, offset_v2, offset_v3, offset_v6, offset_v8 | lens calibration strings (§4.3) |
| 7 | creation_time | ms since epoch |
| 10 | total_time | |
| 19 | dimension {1: x, 2: y} | coded size of **one** track |
| 20 | frame_rate | |
| 24 | first_frame_timestamp | camera clock, aligns IMU with video |
| 25 | rolling_shutter_time | double |
| 26 | file_group_info {1 type, 2 index, 3 identify, 4 total} | split-file pairing |
| 27 | window_crop_info | sensor window vs coded crop |
| 28 / 29 | gyro_timestamp / is_has_gyro_timestamp | |
| 62 | is_raw_gyro | IMU stored as u16 instead of f64 |
| 65 | gyro_cfg_info {1 acc_range, 2 gyro_range} | for raw IMU scaling |
| 79 | pano_record_type | 1 split file, 2 multi-track |
| 80 | pano_record_multi_track_order | 1 `TRACK0_STREAM10` (reversed), 2 `TRACK0_STREAM00` |
| 131 | stream_type | 1 single, 2 two files, 3 two tracks in lens order, 4 two tracks reversed |
| 176 | is_af_lens | |

### 4.2 IMU (record 3)

Repeated items, each `u64 timestamp` followed by six values: **accelerometer xyz, then gyroscope xyz**.

- If `is_raw_gyro` is false, each value is `f64`. Accel is in g and gyro in rad/s. Items are 56 bytes.
- If it is true, each value is a `u16` with 32768 subtracted. Scale accel by `acc_range/32768` (default ±16 g) and gyro by `gyro_range/32768` (default ±2000 °/s). Items are 20 bytes.
- telemetry-parser divides the timestamp by 1000 to get seconds, which makes the raw unit milliseconds on the camera clock. One comment in its AF code calls the same field µs, so treat the unit as **(unverified)** on X5.
- Typical rate is around 1 kHz. Axes are in the camera body frame. telemetry-parser remaps them per body before stabilisation.

Live alternative: the SDK's `IPreviewStatusListener.onGyroData(List<GyroData>)` delivers the same IMU at 10 Hz in batches of 50 while previewing. Alert360 doesn't use it yet. It could drive horizon levelling or turn-rate gating of alerts.

### 4.3 Calibration strings (`offset*`)

The calibration is an underscore-separated list of numbers. The generation is encoded in the packed tail `(version << 16) | (X << 8) | lens_type`, not in the length.

- **V1:** `radius cx cy yaw pitch roll` per lens.
- **V2:** V1 plus translation plus `r = θ(c0 + c1θ + c2θ² + c3θ³)`.
- **V3:** unified-sphere (Mei) model with Brown distortion.
- **V6:** unified sphere plus a 13-term distortion block. This is preferred.
- **V8:** for focusing lenses, a polynomial in the AF code.

The rotations compose as `Ry(pitch+90°)·Rz(yaw)·Rx(roll)` and leave out the 180° between the lenses, which you have to add. The X5's lens baseline is about 32 mm. That parallax matters for stitching near objects, but not for bearing estimates of cars more than 3 m away. Alert360 doesn't stitch, so it only parses the strings into numbers (`OffsetString`).

### 4.4 GPS (record 7)

53-byte items. These come from the Insta360 GPS remote or the phone app, so many clips have none.

```
u64 unix_seconds | u16 milliseconds | u8 fix ('A' valid / 'V' void)
f64 latitude | u8 'N'/'S' | f64 longitude | u8 'E'/'W'
f64 speed_m_s | f64 track_deg | f64 altitude_m
```

## 5. How Alert360 uses this

- **Replay** (`VideoFileSource`): opens the MP4 part with `MediaExtractor`, reads the trailer with core `Insv` to get the camera model and track order, and decodes both tracks in parallel, pairing them by timestamp.
- **Live** (`Insta360UsbSource`, `insta360` flavor): the SDK preview is H.264 side-by-side, decoded with `MediaCodec`. With "record to SD" on, the camera also writes its own `.insv` for BetterDashcams.
- **Alert ↔ footage alignment:** each alert logs wall-clock time, and `media_time_ms` during replay. Matching a live alert to the camera's own `.insv` is done by time: `creation_time` plus frame offset. Doing that robustly is an open question (see README).

## 6. Pixel 7 Pro decoding notes

- Two 3840×3840 HEVC tracks at 30 fps come to about 885 Mpx/s, which is likely past what the Tensor G2 decoder sustains in real time **(unverified)**. Replay the `.lrv` proxy instead, or turn off "real speed" so that every frame is analysed at whatever rate the phone manages.
- The live preview path, 2656×1328 H.264, is a light load.
