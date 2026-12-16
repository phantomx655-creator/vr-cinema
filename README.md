# VR Cinema

Watch normal movies from your phone's storage in a phone VR box, with gyro head tracking.

- Side-by-side stereo view with lens distortion correction (like a real VR headset)
- A big cinema screen floating in a dark room, fixed in space as you turn your head
- **Shake your head twice** (left-right-left-right) to show or hide the controls
- Controls: **back 30s, play/pause, forward 30s**, plus a progress bar
- A gaze pointer follows your head. **Hold it on a button for 5 seconds** to press it (a ring fills up)
- **Volume key** re-centers the screen in front of you
- Remembers where you stopped each movie

## Get the app (no computer needed)

1. Push this folder to a GitHub repository.
2. Open the repo's **Actions** tab, wait for **Build APK** to finish (about 5 minutes).
3. Open the finished run, download **VRCinema-debug-apk**, unzip it, and install `app-debug.apk` on your phone
   (allow "install unknown apps" when Android asks).

## Tuning for your VR box

Open the app and use the sliders:

| Setting | What it does |
| --- | --- |
| Hold gaze to press | Seconds you look at a button to press it (default 5) |
| Screen size | Size of the cinema screen |
| Lens correction | Increase if straight lines bend outward at the edges, decrease if they bend inward |
| Zoom | Make the picture bigger or smaller inside your lenses |

Constants like the seek step (`SEEK_SECONDS`) live in `Models.kt`.
