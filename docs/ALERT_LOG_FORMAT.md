# Alert log format (`alert360.alert/1`)

Each session folder (`Android/data/com.alert360.app/files/sessions/<yyyyMMdd-HHmmss>/`) has an `alerts.jsonl` file with one JSON object per line. Fields that would be null are omitted.

```json
{"schema":"alert360.alert/1","id":"3f9a1c22","time":"2026-12-11T18:04:31.512Z","session_ms":754210,
 "kind":"marked","confidence":0.9,"bearing_deg":78.4,"direction":"right shoulder","motion":"stopped",
 "spoken":"Marked police vehicle, right shoulder",
 "reasons":["text \"SHERIFF\" in 2 frame(s)","red/blue roof lights"],
 "track_id":412,"first_seen_session_ms":752980,"decision_latency_ms":1230,
 "lat":34.7304,"lon":-86.5861,"speed_mps":27.1,"heading_deg":92.0,
 "snapshot":"snapshots/alert-3f9a1c22.jpg","clip":"clips/alert-3f9a1c22.mp4"}
```

| field | meaning |
|---|---|
| `time` | wall-clock time of the alert (UTC, ISO-8601) |
| `session_ms` | ms since monitoring started; the clip timeline uses the same clock |
| `media_time_ms` | replay only: position in the source file |
| `source_file` | replay only: URI of the file |
| `kind` | `marked`, `emergency_lights` or `unmarked` |
| `confidence` | 0–1, policy-specific |
| `bearing_deg` | 0 = ahead, 90 = right, 180 = behind, 270 = left (relative to the car) |
| `direction` | the spoken direction words |
| `motion` | `unknown`, `stopped`, `same_direction` or `oncoming` (from GPS speed and apparent size) |
| `reasons` | the evidence that triggered the alert |
| `first_seen_session_ms` / `decision_latency_ms` | when the vehicle was first tracked, and how long the decision took. Use these with GPS to measure lead time before passing. |
| `lat`, `lon`, `speed_mps`, `heading_deg` | phone GPS at alert time |
| `snapshot`, `clip` | paths relative to the session folder |

`session.json` records the source, the view layout, the mount settings, the police model in use and the detector delegate.

**BetterDashcams:** to place an alert on the trip timeline, use `time`, or `media_time_ms` when replaying the same file. To place it on the map, use `lat`/`lon`. The direction words and `bearing_deg` say where to look in the 360 footage. This format is a proposal; adjust it to whatever BetterDashcams' importer wants.
