# Changes

Every photo and video says which app made it, for example
`Gimbal Camera 0.2.34 (main 0123456789)`: release 0.2, the 34th commit, branch `main`, commit
`0123456789`. `+changes` means it was built with work not yet committed. To check a file, run
`python tools/which-version.py <file>`.

## 0.17 (2026-12-30)
- New: camera calibration, under Settings, Cameras. It takes the pictures of a 360, measures how wide
  each camera really sees, what its lens bends and how the two sit on the phone, and later 360s
  start from that. It helps most where there is little to line the pictures up by, such as behind the
  phone in poor light. "Reset to default" undoes it

## 0.16 (2026-12-30)
- 360 photos: starting with the gimbal turned far to one side could leave part of the bottom missing
- 360 photos of a single strip, taken aimed up or down, could lose part of one end

## 0.15 (2026-12-30)
- 360 photos: the lawn behind the phone could be covered in white speckles, and the sky there turn
  grey, because the selfie camera's pictures were washed out. It now takes them no brighter than it
  would choose to itself

## 0.14 (2026-12-30)
- 360 photos: behind the phone, rooflines and other edges could show a hazy slanted break with doubled
  lines where the picture changed from one camera to the other. The change is now clean, though a
  faint band can still be seen
- 360 photos: straight up could show a starburst of rays meeting at a point. It is now a soft patch

## 0.13 (2026-12-29)
- 360 photos: the area straight behind the phone, which could show as an olive or oddly coloured
  patch with a break in a roofline, is much narrower. The gimbal turns further when tilted, so the
  main camera now takes most of it and the selfie camera a much narrower strip
- 360 photos: the rows looking down and up were stopping short at one end, which left more to the
  selfie camera

## 0.12 (2026-12-29)

- 360 photos: in dim light the area straight behind the phone could show as an olive patch, with
  greenish brickwork and shade. It now stands out less, though it can still be seen

## 0.11 (2026-12-29)

- Gallery: 360 photos open as a view you can look around in. Drag to turn and to look up and down,
  pinch to zoom, or press "Flat view" for the whole picture at once. They are marked 360° in the grid

## 0.10 (2026-12-29)

- 360 photos: behind the phone the window could look teal, shade greenish and brickwork olive.
  The selfie camera's colours are now matched much more closely to the main camera's

## 0.9 (2026-12-29)

- 360 photos beeped. They are now silent unless "360: beeps" is turned on in Settings

## 0.8 (2026-12-29)

- 360 photos: behind the phone still looked like another picture stuck in, with the roof edge
  doubled, despite 0.6 and 0.7. The selfie camera sees about a fifth less than the phone says, so
  its pictures were drawn too big. How much it sees is now measured from the pictures
- 360 photos: the lawn behind the phone was a pale, bluish patch
- 360 photos: a thin line could show straight behind the phone, where the two selfie pictures
  barely met. They are now taken closer together

## 0.7 (2026-12-28)

- 360 photos: with some lenses the selfie pictures behind the phone were still placed on their own
- 360 photos: the selfie pictures could pull the main camera's pictures out of place

## 0.6 (2026-12-28)

- 360 photos: behind the phone looked like another picture pasted in, with ghosting and walls
  seen twice. The selfie camera's pictures are now placed by the main camera's. Tried on made-up
  pictures only so far

## 0.5 (2026-12-28)

- 360 photos could show patches or a green cast where one picture had to be darkened

## 0.4 (2026-12-28)

- 360 photos outdoors had burnt-out white patches and a green tint in the sky, mostly straight up
  and behind the phone

## 0.3 (2026-12-28)

- A build with uncommitted work was not marked `+changes`
- Trimming a video that named no version made it look recorded by the trimming build
- Version lookup: said nothing was newer when it could not check; missed the trimming build

## 0.2 (2026-12-28)

- Photos and videos record the version, branch and commit of the app. Trimmed videos keep the
  version that recorded them.

## 0.1

Files from these builds only say `Gimbal Camera 0.1`, so only their date tells them apart, and
roughly: a build was often on the phone a while before its commit. Times are those of the commits.

### 2026-12-28

- The first 360 photo after opening the app counted down only 5 s (ebede65)
- Lifting a dark 360 photo could change the hue of strong colours (ebede65)
- Joystick, tracking and motion timelapse did nothing past 95 degrees of pan (d0241e9, fab8405)
- Dark 360 photos have their shadows lifted; 10 s countdown for all-around (d0241e9)
- 360 photos: blocked gimbal looping, long way round from exactly level, black notches in strips,
  video quality changing afterwards, stitching running on after the screen restarted (dc9d1f1)
- 360 photos had doubled text and selfie-camera areas far too bright (61fe77d)
- 360 photos covered only a thin band; now a full sphere, or a strip if chosen (6825ed7)
- 360 photo failed with "the gimbal did not reach the next picture" (4a87c75)
- 360 progress large enough to read across the room; red button stops it (a83afc2)
- Problems found in code review (1b15545)
- Double press of the trigger recentres (9fa7337)
- Recenter tipped the phone or jammed the tilt (db35e3f, 3bc223c)
- 360 photo mode added (86ac47d)

### 2026-12-27

- Motion timelapse gave up right after starting (5dc6ec9)
- Motion timelapse; labels in landscape (44f3e01)
- Gallery, file metadata, ultra-wide lens, stabilisation (4b0b126)
- Settings, button guide, portrait mode, icon, gimbal buttons (21b57bc, c55d73a, 642b0e6)
- First version (4130d04)

## Known limits

- 360 photos: anything moving, or very close, can show at the joins; the patch the gimbal hides is
  filled with soft colour.
- 360 photos take their exposure from what is ahead at the start.
