# LightWeightGimble
A light weight camera app for Android, made for the DJI Osmo Mobile SE (advertises as `OMSE-...`).
Plain Java, no third-party libraries.

## Features
- Portrait (blurred background) photos with the rear camera, where the phone offers it; saved at
  preview resolution (1080x1920)
- Photo, video (up to what the camera reports: 720p30, 1080p30/60, 4K30) and timelapse
- Front/rear camera, pinch zoom, tap to focus, light, grid
- Connects to the gimbal by itself and shows its battery
- On-screen joystick with three speeds, recenter, face tracking
- Handle buttons: shutter takes a photo or starts/stops recording, switch flips
  camera, zoom slider zooms, trigger toggles face tracking (twice: recenter)
- Gallery: view photos and videos taken with the app, delete them, and trim videos into a new copy
  (no re-encoding; the start snaps back to a key frame)
- Metadata: photos carry EXIF (camera settings, time and offset, make, model, zoom, compass
  direction, GPS); videos carry date, location, make and model. "Save location" in Settings turns
  GPS off
- Video stabilisation on the rear camera (on by default, in Settings)
- "Wide" switches to the ultra-wide lens where the phone offers one; zooming never changes lens
- Motion timelapse: aim and tap "Set start" and "Set end", pick 30 s to 30 min, press the shutter.
  The gimbal goes to the start and creeps to the end while recording (played back 10x faster)
- 360 photo: choose the 360 mode and press the red button (on screen or on the handle). After a
  countdown (10 s, or 5 s for one strip) the gimbal takes three rows of pictures (down, level, up), each as far round as it pans at that
  tilt, with exposure locked, then six with the selfie camera, exposed the same, to see behind. The phone lines them up by the
  details they share (allowing for the lens sitting off the gimbal's turning point) and stitches
  them into a full equirectangular JPEG with the tags Google Photos needs to let you look around. Hold the phone upright for the most sky and ground; only what is hidden by the
  gimbal itself is out of reach, and is filled with soft colour. "360: sky and ground" in Settings, when off, takes one quicker
  strip at the height you aim. A large notice shows the countdown, time left and result; the red
  button stops it at any stage. It can beep too, if you turn on "360: beeps" in Settings. Put the gimbal on a tripod or set it down: moving it, or anything
  moving or very close, shows up at the joins. The exposure is set by what it faces at the start; a mostly
  dark result has its shadows lifted
- Camera calibration (Settings, Cameras): measures how wide each camera really sees, what its lens
  bends and how the two sit on the phone, from the pictures of one 360 (about two minutes, nothing
  saved to the Gallery). Later 360s start from that. Worth doing on a new phone: put the gimbal
  where there is detail all round. "Reset to default" goes back to the phone's own figures
- In the Gallery, 360 photos (marked 360°) open as a view to look around in: drag to turn and to look
  up and down, pinch to zoom. "Flat view" shows the whole picture at once
- Every photo and video records the version and commit of the app that made it; see CHANGELOG.md
- Settings: hide the joystick and other on-screen buttons, or invert pan or tilt
- Settings > Button guide: a drawing of the handle and what each button does

Follow / tilt-lock / FPV / SpinShot modes are switched with the gimbal's own M
button (per the DJI manual); the app has no control for them.

## Build and install
Needs JDK 17+ and the Android SDK (platform 36, build-tools 36). Enable USB debugging on the phone, then:

    ./gradlew testDebugUnitTest assembleRelease
    adb install -r app/build/outputs/apk/release/app-release.apk
    adb logcat -s Gimbal

The release build is signed with the debug key; it is for testing only.

## The gimbal and the phone
[docs/HARDWARE.md](docs/HARDWARE.md) records what has been found out about the Osmo Mobile SE (its Bluetooth
protocol and how it really behaves) and the phone's cameras, and how to work with both.
