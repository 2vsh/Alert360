# In-car setup: power, cables and audio

## The constraint

The Pixel 7 Pro and the Insta360 X5 each have **one USB-C port**. The phone has to be the **USB host**, because it reads the camera's video stream. In a plain cable connection, the host also *supplies* power. So with a single cable, the phone powers the camera and both batteries drain. The phone also can't charge, because its only port is busy.

That means you need a **USB-C hub with Power Delivery (PD) pass-through**. The hub takes power from the car and feeds both devices, while the phone stays the USB host for data.

## Recommended wiring

```
 Car 12V socket
     │
 [ USB-C PD car charger, ≥ 45 W ]
     │ USB-C to USB-C cable (60 W / 3 A)
     ▼
 [ USB-C hub, PD-in pass-through port ]───── USB-C upstream (host) cable ─────► Pixel 7 Pro (charges + is USB host)
     │ USB 3.x data port (USB-C or USB-A)
     │ USB 3 data cable, ≤ 1 m
     ▼
 Insta360 X5 (USB mode: Android; powered by the hub; battery stays in as a buffer)

 Pixel 7 Pro ──Bluetooth──► car stereo (alerts play like navigation prompts)
```

### Parts

| Part | What to look for | Notes |
|---|---|---|
| **Car charger** | USB-C PD, **≥ 45 W on one USB-C port** | The hub uses about 5–15 W of the PD budget before passing the rest through. The X5 can draw about 5–8 W while streaming. Look for a PD charger from a reputable brand, such as Anker, UGREEN or Belkin, rated 45–65 W. |
| **Hub** | "**USB-C hub with 100 W PD pass-through**" with at least one **USB 3 data port** (USB-C data preferred). Small 4- to 6-port travel hubs are the right size. | Pixel phones work as USB hosts through standard USB-C hubs (Pixel desktop mode depends on it). Plugable's Pixel desktop-mode guide lists its USBC-4IN1, USBC-7IN1 and UDS-7IN1 for Pixel. **The exact hub hasn't been tested with the X5 yet (open question).** Buy one you can return. |
| **Hub to camera cable** | USB 3 (5 Gbps) **data** cable, short | Charge-only cables are a common reason it "doesn't connect". |
| **Camera mount** | Suction or magnet roof mount, or a windshield mount | See placement below. |

### Hub behaviour to test once, in the driveway

1. **Plug order.** Some hubs briefly reset every downstream device when PD power is connected or removed. The phone then sees the camera disconnect and reconnect. Plug the hub into the car charger **first**, then connect the phone, then the camera. Alert360 reconnects to the Insta360 automatically if the link drops (it retries every 3 s).
2. **Ignition off and on.** When the 12 V socket switches off with the car, the hub loses PD and the phone falls back to powering the camera. Confirm that the stream survives, or just stop monitoring when you park.
3. **Who charges whom.** In Android's USB settings (pull down the notification "Charging connected device via USB" / "USB controlled by"), the Pixel should show **"This device"** controls USB and should be charging. If it shows the phone supplying power, the hub isn't negotiating PD. Try another hub or charger.

## Conflicts

- **Wired Android Auto won't work at the same time.** The phone can't be a USB host for the camera and an accessory for the car on the same port. Use **wireless Android Auto**, or plain Bluetooth audio. Alert360 speaks on the *navigation guidance* audio stream, so it plays through Bluetooth or Android Auto the same way map directions do, and ducks music.
- **Insta360 app:** close it. Only one app can hold the camera connection.

## Camera placement

| Placement | Pros | Cons |
|---|---|---|
| **Roof, centred** (magnet or suction) | Full 360°; sees over traffic; best for parked cars on both shoulders | Heat and sun on the camera; weatherproofing; cable through a door seal or sunroof |
| **Behind windshield**, top centre | Easy; protected; cable stays inside | The car body blocks low angles to the sides and rear, so the rear view mostly sees the cabin. Still good for ahead and ahead-left/right. |

Mount the camera **upright with one lens facing straight ahead**. Then set *Front of car = first lens* and *Mount yaw* in the app, as described in the README.

## Heat

On a summer day in Alabama, the phone (Tensor G2, decoding and running ML continuously) and the camera will both run hot.

- Use a vent mount, ideally with an active phone cooler (a clip-on Peltier fan). Keep the phone out of direct sun.
- Keep a battery in the X5. Running on USB power alone works, but the battery buffers power dips, and TechRadar's month of X5 dashcam use ran it both ways.
- Watch the fps and stage timings on Alert360's screen. If fps falls over a drive, the phone is throttling.

## Raspberry Pi instead of the phone?

It isn't recommended for this prototype. The Insta360 CameraSDK is Android/iOS-only, so a Pi could only get video through UVC webcam mode or Wi-Fi RTMP. It would also need its own TTS, Bluetooth audio, GPS and enclosure. The Pixel has all of that built in, plus a faster NPU/GPU.
