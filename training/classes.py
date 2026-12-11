"""The detector's classes, and how each public dataset's labels map onto them.

One list so the dataset tools, training and the Android app agree on ids.
"""
from __future__ import annotations

import re

# YOLO class id = position in this list. Append only; never reorder.
CLASSES = [
    "police_marked",       # clear livery: decals, light bar, "POLICE"/"SHERIFF"/"TROOPER"
    "police_low_profile",  # ghost stripes / slicktop with subtle or reflective markings
    "police_unmarked",     # no livery, but visible evidence: push bar, spotlight, hidden LEDs, exempt plate
    "emergency_other",     # ambulance, fire: lights and stripes but not police (keeps them from alerting)
    "civilian",            # any other vehicle, incl. taxis, security, tow trucks: the "no" answer
]

# Lower-cased source label -> unified class, or None to drop the box.
# Matched after normalising (lower case, separators -> "_").
ALIASES: dict[str, str | None] = {
    "police": "police_marked",
    "police_car": "police_marked",
    "policecar": "police_marked",
    "police_cars": "police_marked",
    "police_vehicle": "police_marked",
    "cop_car": "police_marked",
    "sheriff": "police_marked",
    "trooper": "police_marked",
    "ghost_police": "police_low_profile",
    "slicktop": "police_low_profile",
    "unmarked": "police_unmarked",
    "unmarked_police": "police_unmarked",
    "unmarked_police_car": "police_unmarked",
    "ambulance": "emergency_other",
    "fire_truck": "emergency_other",
    "firetruck": "emergency_other",
    "fire_engine": "emergency_other",
    # Ordinary vehicles are the negatives the app's crop classifier needs.
    "car": "civilian", "normal_cars": "civilian", "normal_car": "civilian",
    "vehicle": "civilian", "taxi": "civilian", "truck": "civilian", "bus": "civilian",
    "van": "civilian", "suv": "civilian", "security": "civilian", "tow_truck": "civilian",
}


def normalise(name: str) -> str:
    return re.sub(r"[^a-z0-9]+", "_", name.strip().lower()).strip("_")


def unified(name: str, overrides: dict[str, str | None] | None = None) -> str | None:
    """The unified class for a source label, None to drop it.

    ``overrides`` (from sources.yaml) win over the shared aliases. A label
    nobody knows raises, so a new dataset can't slip in boxes silently.
    """
    key = normalise(name)
    table = {normalise(k): v for k, v in (overrides or {}).items()}
    for t in (table, ALIASES):
        if key in t:
            v = t[key]
            if v is not None and v not in CLASSES:
                raise ValueError(f"{name!r} maps to unknown class {v!r}")
            return v
    raise KeyError(f"no mapping for source label {name!r}; add it to classes.ALIASES "
                   f"or the source's class_map in sources.yaml")


def class_id(name: str) -> int:
    return CLASSES.index(name)
