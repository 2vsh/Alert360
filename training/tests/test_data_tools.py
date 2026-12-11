import subprocess
import sys
from pathlib import Path

import pytest
import yaml
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import classes  # noqa: E402
import fetch_public  # noqa: E402
import make_crops  # noqa: E402


def test_aliases_and_overrides():
    assert classes.unified("Police-Car") == "police_marked"
    assert classes.unified("Normal-Cars") == "civilian"
    assert classes.unified("Ambulance") == "emergency_other"
    assert classes.unified("thing", {"thing": None}) is None
    with pytest.raises(KeyError):
        classes.unified("spaceship")
    with pytest.raises(ValueError):
        classes.unified("x", {"x": "not_a_class"})


def test_sources_manifest_maps_every_used_class():
    for src in fetch_public.load_sources():
        assert src["license"].startswith("CC"), src["id"]
        for name, target in (src.get("class_map") or {}).items():
            assert target is None or target in classes.CLASSES


def fake_export(root: Path, names, rows):
    (root / "train" / "images").mkdir(parents=True)
    (root / "train" / "labels").mkdir(parents=True)
    (root / "data.yaml").write_text(yaml.safe_dump({"names": names}))
    for i, (color, label) in enumerate(rows):
        Image.new("RGB", (100, 80), color).save(root / "train" / "images" / f"im{i}.jpg")
        (root / "train" / "labels" / f"im{i}.txt").write_text(label)


def test_merge_remaps_drops_and_dedupes(tmp_path):
    a, b, out = tmp_path / "a", tmp_path / "b", tmp_path / "out"
    fake_export(a, ["Normal-Cars", "Police-Cars"], [
        ("red", "1 0.5 0.5 0.2 0.2\n0 0.1 0.1 0.1 0.1\n"),
        ("blue", "1 0.5 0.5 0.2 0.2\n0 0.1 0.1 0.1 0.1 0.2 0.2\n"),  # polygon dropped
    ])
    fake_export(b, ["police"], [("red", "0 0.4 0.4 0.3 0.3\n")])  # same pixels as a/im0
    src_a = {"id": "w/a", "url": "u", "license": "CC BY 4.0",
             "class_map": {"Police-Cars": "police_marked", "Normal-Cars": "civilian"}}
    c = fetch_public.merge(src_a, a, out)
    assert (c["images"], c["police_marked"], c["civilian"], c["dropped"]) == (2, 2, 1, 1)
    c2 = fetch_public.merge({"id": "w/b"}, b, out)
    assert (c2["images"], c2["duplicates"]) == (0, 1)
    labels = sorted((out / "labels" / "train").glob("*.txt"))
    assert len(labels) == 2
    assert sorted(l.read_text() for l in labels) == [
        "0 0.5 0.5 0.2 0.2\n", "0 0.5 0.5 0.2 0.2\n4 0.1 0.1 0.1 0.1\n"]
    fetch_public.write_meta(out, [(src_a, c)])
    meta = yaml.safe_load((out / "dataset.yaml").read_text())
    assert meta["names"][0] == "police_marked"


def test_square_crop_box_pads_squares_and_clamps():
    assert make_crops.square_crop_box(0.5, 0.5, 0.2, 0.1, 1000, 1000) == (380, 380, 620, 620)
    l, t, r, b = make_crops.square_crop_box(0.02, 0.5, 0.2, 0.2, 1000, 1000)
    assert l == 0 and r < 1000


def test_crop_dataset(tmp_path):
    root = tmp_path / "ds"
    (root / "images" / "val").mkdir(parents=True)
    (root / "labels" / "val").mkdir(parents=True)
    Image.new("RGB", (640, 640), "white").save(root / "images" / "val" / "x.jpg")
    (root / "labels" / "val" / "x.txt").write_text("0 0.5 0.5 0.3 0.2\n4 0.1 0.1 0.01 0.01\n")
    c = make_crops.crop_dataset(root, tmp_path / "crops", 224)
    assert c["police_marked"] == 1 and c["too_small"] == 1
    with Image.open(next((tmp_path / "crops" / "val" / "police_marked").glob("*.jpg"))) as im:
        assert im.size == (224, 224)


@pytest.mark.skipif(not __import__("shutil").which("ffmpeg"), reason="needs ffmpeg")
def test_mine_footage_extracts_four_views(tmp_path, monkeypatch):
    pytest.importorskip("betterdashcams.cameras.spherical")
    import mine_footage
    from betterdashcams.cameras import spherical as sph
    clip = tmp_path / "drive.mp4"
    subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=size=1024x512:rate=10",
                    "-t", "3", str(clip)], check=True)
    monkeypatch.setattr(sph, "layout", lambda p: sph.Layout("equirect", 1024, 512, 3.0))
    rows = mine_footage.extract(clip, tmp_path / "out", 1.0, 320, 180)
    assert {r["view"] for r in rows} == {"front", "rear", "left", "right"}
    assert len(rows) == 12
    with Image.open(tmp_path / "out" / rows[0]["frame"]) as im:
        assert im.size == (320, 180)
