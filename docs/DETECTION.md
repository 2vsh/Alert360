# Detection design

## Why two stages

No public, permissively licensed model detects "police vehicle" well on US roads, and Jace has no labelled 360 footage yet. So Alert360 does this:

1. A **general vehicle detector** that works well today: EfficientDet-Lite0 (COCO, Apache-2.0, the TensorFlow Lite task-library build with on-model NMS, about 4.6 MB int8), run with LiteRT (TensorFlow Lite) on the GPU when available. It runs on every perspective view and finds cars, trucks and buses.
2. **Police evidence** gathered on each vehicle found, from cues that need no training data:
   - **Text:** ML Kit on-device OCR on the vehicle crop (upscaled to at least 200 px tall), matched against police words with tolerance for OCR noise (`KeywordMatcher`). The word list covers AL and TN: POLICE, SHERIFF, STATE TROOPER, ALEA, TENNESSEE HIGHWAY PATROL, THP, DEPUTY, CONSTABLE and others. Weak words (PATROL, K9, 911) can only support other evidence.
   - **Roof lights:** the fraction of bright, saturated red and blue pixels in the roof band of the box (`LightbarAnalyzer`), tracked over time (`TrackEvidence.emergencyLightScore`). Blue must be present and must flicker. In AL and TN, blue emergency lights are restricted to police by law.
   - **Trained model (optional, being trained separately):** a crop classifier or a view detector with labels `police_marked`, `police_low_profile`, `police_unmarked` and negatives. Drop `police_classifier.tflite` or `police_detector.tflite` into assets or the app files folder. It's the only path to *unmarked* alerts.
3. **Tracking and policy** (`Tracker`, `AlertPolicy`) combine the evidence over frames and views and decide once per vehicle.

## Views

The 360 frame is remapped into five 640×640 views: front, right, rear and left at 100° horizontal FOV (10° of overlap on each seam), plus a **50° front zoom** that doubles the detector's resolution where early warning matters most. The views are pitched about 3° down. Boxes above +20° elevation (signs, sky) or below −35° (our own roof) are ignored. Duplicates where views overlap are merged, keeping the less distorted one.

## Budget on a Pixel 7 Pro (estimates, to be measured)

| stage | per frame |
|---|---|
| remap 5 views (CPU gather) | 15–30 ms |
| EfficientDet-Lite0 × 5 (GPU) | 5 × 8–15 ms |
| roof-light analysis | < 2 ms |
| OCR on up to 3 crops | 3 × 20–60 ms, rate-limited to once per 250 ms per vehicle |
| mosaic + clip JPEG | 10–20 ms |

The target is 5–10 processed frames per second. Frames that arrive while analysis is busy are dropped, never queued.

## Failure modes to watch on real drives

- **Distance:** OCR needs letters roughly 10 px or taller, so door text is readable only within about 20–30 m from the side. Text on the rear or the hood is often the first thing readable when approaching from behind. The trained model is what will extend range.
- **Lights:** sunlight on a blue car can saturate it. The flicker requirement handles that, but a lightbar with a steady (non-flashing) blue would be missed, which is acceptable. Look out for blue LED accent lights on civilian cars.
- **Wording false positives:** "POLICE" on a bus ad or a box truck. It has to be read on a vehicle twice, and the trained model will help.
- **Ghost/low-profile markings:** these are by definition hard to read, so they depend on the trained model.

## Measuring success

Run recorded drives through replay with *real speed* off and compare `alerts.jsonl` with hand-marked passes:
- **lead time** = time the car was passed minus `time` (or `media_time_ms`) of the alert;
- **false alerts per hour**;
- **missed** police vehicles.
