# Alert360 detector: training data

Step 1 of the plan: build the dataset the police-car model learns from. The
Android app (see `app/`) finds vehicles with a general detector and asks a
small classifier about each one, so the end product of this folder is a set
of labelled vehicle crops in these classes (`classes.py`):

| class | what counts |
|---|---|
| `police_marked` | clear livery: decals, light bar, POLICE / SHERIFF / TROOPER |
| `police_low_profile` | ghost stripes, slicktops, markings you only see in bright light (e.g. THP's all-black cars) |
| `police_unmarked` | no livery, but visible evidence: push bar, spotlight, LEDs in grille or windshield, exempt plate |
| `emergency_other` | ambulance, fire |
| `civilian` | every other vehicle, including taxis, security cars, white Tahoes and Explorers |

Lights-on cars matter less: the app already catches flashing blue and red/blue.
The priority is **lights-off cruisers**, especially parked on the shoulder.

## Where the data comes from

1. **Public datasets** (`sources.yaml`, `fetch_public.py`). Only CC BY / CC0
   data is used, with credit in `ATTRIBUTION.md`. What exists is small
   (69 and 131 images in the two usable Roboflow sets) and mostly not from
   dashcams, so it's a starting point only. The best public match, Cornell's
   NYC dashcam set (~4.7k police frames), is by request; worth asking.
2. **Regional liveries** (`sources.yaml` → `regional`). Alabama and Tennessee
   state police plus the sheriffs and city PDs on the usual routes. Aim for
   30+ photos of each current livery, from the front, rear and side, by day
   and night. Agency social media and news photos are fine to *look at* for
   reference, but check the license before training on them.
3. **Own footage** (`mine_footage.py`). The 360 camera's own view is what
   the model has to work on. This turns every drive into front / rear / left /
   right frames and uses betterdashcams' Event Search model to put likely
   police cars first, so labelling a few hundred frames finds most of them.

Rough target before the first training run, based on the Cornell study:
**1,000+ police crops and 5,000+ civilian crops**, at least a third from our
own camera.

## Workflow

```bash
pip install -r requirements.txt
pip install -e <path to betterdashcams> && bdc search-setup   # for mine_footage --rank

export ROBOFLOW_API_KEY=...                  # free: app.roboflow.com -> Settings -> API
python fetch_public.py                        # -> data/public (YOLO format)

python mine_footage.py <SD card or folder> --rank --top 500   # -> data/own/to_label
# Label data/own/to_label in Roboflow, CVAT or Label Studio (YOLO export, the
# class names above), and save it as data/own_labelled/{images,labels}/{train,val}.

python make_crops.py data/public data/own_labelled --out data/crops
python -m pytest tests                       # data tools' own tests
```

## Rules that keep the test honest

- **Split by drive, not by frame.** Frames a second apart are near copies; if
  one drive is in both train and test, the score is meaningless.
  `candidates.csv` keeps each frame's clip and time for this.
- **The test set is only our own held-out drives**, never public images,
  because the question is how it does on this camera in this car.
- Keep a few full drives **out of training entirely** for step 3,
  where we measure heads-up rate and false alerts per hour.

## Labelling guide

- Box every vehicle you'd count, police or not; civilian boxes are the
  negatives. Skip vehicles smaller than ~24 px, they're too far to judge.
- `police_unmarked` needs at least one thing you can point to. If you're only
  guessing from the model of car (a black Explorer), label it `civilian`.
- When unsure between `police_marked` and `police_low_profile`, pick marked;
  the app treats both as marked.
