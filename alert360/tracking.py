"""Associate visible markings across frames and adjoining camera views."""

import math
from dataclasses import dataclass

VIEW_BEARINGS = {"front": 0, "right": 90, "rear": 180, "left": 270}


def angle_difference(first: float, second: float) -> float:
    return abs((first - second + 180) % 360 - 180)


@dataclass
class Sighting:
    text: str | None
    confidence: float
    bearing: float
    center_y: float
    vehicle_confidence: float | None = None

    @property
    def direction(self) -> str:
        return min(VIEW_BEARINGS, key=lambda view: angle_difference(self.bearing, VIEW_BEARINGS[view]))


@dataclass
class Track:
    sighting: Sighting
    first_seen: float
    last_seen: float
    observations: int = 1
    alerted: bool = False


class Tracker:
    def __init__(self, confirmations: int, track_gap: float):
        self.confirmations = confirmations
        self.track_gap = track_gap
        self.tracks: list[Track] = []

    def update(self, sightings: list[Sighting], now: float) -> list[Track]:
        self.tracks = [track for track in self.tracks if now - track.last_seen <= self.track_gap]
        # Overlapping views can report the same marking in the same video frame.
        distinct: list[Sighting] = []
        for sighting in sorted(sightings, key=lambda item: (item.text is not None, item.confidence), reverse=True):
            if any(self._matches(sighting, other, 6) for other in distinct):
                continue
            distinct.append(sighting)

        available = list(self.tracks)
        alerts = []
        for sighting in distinct:
            track = self._closest_track(sighting, available, now)
            if track is None:
                track = Track(sighting, now, now)
                self.tracks.append(track)
            else:
                available.remove(track)
                track.sighting = sighting
                track.last_seen = now
                track.observations += 1
            if not track.alerted and track.observations >= self.confirmations:
                track.alerted = True
                alerts.append(track)
        return alerts

    @staticmethod
    def _matches(sighting: Sighting, other: Sighting, max_angle: float) -> bool:
        if sighting.text is None or other.text is None:
            return sighting.direction == other.direction
        return (
            sighting.text == other.text
            and angle_difference(sighting.bearing, other.bearing) <= max_angle
            and abs(sighting.center_y - other.center_y) <= 0.25
        )

    def _closest_track(self, sighting: Sighting, tracks: list[Track], now: float) -> Track | None:
        candidates = (
            track for track in tracks
            if self._matches(sighting, track.sighting, min(50, 10 + 100 * (now - track.last_seen)))
        )
        return min(
            candidates,
            key=lambda track: angle_difference(sighting.bearing, track.sighting.bearing),
            default=None,
        )


def sighting_from_hit(hit: dict, view: str, horizontal_fov: float) -> Sighting:
    center_x = hit["x"] + hit["w"] / 2
    center_y = hit["y"] + hit["h"] / 2
    offset = math.degrees(math.atan((2 * center_x - 1) * math.tan(math.radians(horizontal_fov / 2))))
    return Sighting(
        hit.get("text"),
        hit["confidence"],
        (VIEW_BEARINGS[view] + offset) % 360,
        center_y,
        hit.get("vehicle_confidence"),
    )
