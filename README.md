# LightWeightGimble
A light weight camera app for Android, made for the DJI Osmo Mobile SE (advertises as `OMSE-...`).
Plain Java, no third-party libraries.

## Features
- Photo, video (up to what the camera reports: 720p30, 1080p30/60, 4K30) and timelapse
- Front/rear camera, pinch zoom, tap to focus, light, grid
- Connects to the gimbal by itself and shows its battery
- On-screen joystick with three speeds, recenter, face tracking
- Handle shutter button takes a photo or starts/stops recording
- "Invert" flips pan or tilt if the gimbal turns the wrong way

Not implemented: follow / tilt-lock / FPV / spin mode switching (commands unknown).

## Build and install
Needs JDK 17+ and the Android SDK (platform 36, build-tools 36). Enable USB debugging on the phone, then:

    ./gradlew testDebugUnitTest assembleRelease
    adb install -r app/build/outputs/apk/release/app-release.apk
    adb logcat -s Gimbal

The release build is signed with the debug key; it is for testing only.

## Protocol status on the Osmo Mobile SE
- Confirmed: connect, framing and checksums, battery (set 05 id 06), attitude push (set 04 id 05).
- The on-screen controls drive the gimbal (confirmed by hand on 2026-12-27).
- Checked on the gimbal: pan and tilt directions are right with Invert off,
  recenter works, and recording continues while panning. Face tracking and the
  handle buttons are still untested.
- With the motors inactive (no phone mounted), commands are ignored, although
  the angle command (set 04 id 14, type 0x40) still answers 00 (success).
- A PC paired with the gimbal takes its connection; remove it there first.

## Protocol background
DUML over BLE: service `FFF0`, notify `FFF4`, write `FFF5`. Based on
[om-research](https://github.com/alkersan/om-research) and
[osmo-control](https://github.com/jivanandham/osmo-control), which were tested on Osmo Mobile 2-4.
Messages from the gimbal are logged under the `Gimbal` tag, for working out its buttons and modes.
