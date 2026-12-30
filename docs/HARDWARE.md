# Hardware notes: DJI Osmo Mobile SE and Moto g82 5G

<!--
HOW TO KEEP THIS FILE UP TO DATE (for an AI, or anyone, working on this repository)

Why it exists: so that the app could be rebuilt from this file, and so that nobody repeats an
experiment that has already failed. Read it before changing anything that talks to the gimbal or the
cameras, or that stitches.

When to write: as soon as you measure, confirm or disprove something about the gimbal or the phone,
find a quirk, or try a fix that does not work. Commit it with the code it led to, or on its own if no
code changed. Do not leave it to the end of the task: findings get lost.

How to write an entry:
- Say what was observed, with numbers and units, and how it was found out (command, log, picture).
- Give the date as YYYY-MM-DD.
- Say how sure it is. "Measured": seen on this gimbal or phone. "Stated": a maker's or someone else's
  figure, not checked here (give the link and the date you read it). "Guess": not checked.
  "Not tried": say so, so that nobody takes silence for a no.
- A limit the app ran into is not proof of a limit of the hardware: say which commands were tried.
- When something turns out to be wrong, correct it where it stands, and say it was wrong if someone
  might still believe the old version. Never leave two statements that disagree.
- Keep failed attempts, with what worked instead. They save the most time.
- Keep it short and factual. What changed in the app belongs in CHANGELOG.md.
- Nothing personal or identifying: no names, serial numbers, unit suffixes, IP or MAC addresses.
- Another model of gimbal or phone gets its own section or file. Do not mix its figures with these.
-->

What has been found out about the two devices, kept so that the app could be rebuilt from scratch.
"Measured" means seen on this gimbal or phone. "Stated" means a maker's or someone else's figure, not
checked here. "Guess" means it has not been checked. Dates are when it was found.

## The gimbal

<!-- A new message: add a row to the table (set, id, direction, what) and give its payload below it.
A new limit or quirk: add it under "How it really behaves", with the commands that showed it. -->

DJI Osmo Mobile SE. Its USB port appears only to charge it; everything goes over Bluetooth LE.

### Finding and connecting

- It advertises a name starting `OM` (seen as `OMSE-` and a unit suffix), with DJI's company ID
  `0x08AA` in the manufacturer data.
- It takes **one controller at a time**. While a PC is connected to it, the phone cannot find it.
- Once **paired** with the phone it no longer advertises, and may not appear among connected GATT
  devices either: connect to the bonded device directly, alternating with scanning.
- Pairing is needed for the handle's buttons to reach Android (as a keyboard).
- GATT service `FFF0`: write commands to `FFF5`, notifications come from `FFF4` (enable through
  descriptor `2902`). There is a second service, `FF61`, not explored.
- Ask for a larger MTU (247) before discovering services: a command is 21 bytes, more than the
  default carries. Write without response where offered, and only one write outstanding at a time.
- It drops the link now and then; reconnect by itself.

### Messages (DUML)

Frame: `55 | length (10 bits), version 1 (6 bits) | CRC8 | sender | receiver | sequence (16) |
type | set | id | payload | CRC16`, little endian.

- CRC8 over the first 3 bytes: start `0x77`, reflected polynomial `0x8C`.
- CRC16 over everything before it: start `0x3692`, reflected polynomial `0x8408`.
- The app is sender `0x02`, the gimbal `0x04`. Type `0x00` plain, `0x40` wants a reply, `0x80` is one.

The layout came from the om-research and osmo-control projects (tested by them on older Osmo
Mobiles). It works on the SE with no handshake (measured 2026-12-27).

| Set, id | Direction | What |
|---|---|---|
| `04 0C` | to gimbal | turn at a speed |
| `04 14` | to gimbal | turn to an angle, or by an amount |
| `04 05` | from gimbal | attitude: int16 pitch, roll, yaw at offsets 0, 2, 4, in 0.1 degree |
| `05 06` | from gimbal | battery: byte 0 is per cent |
| `04 57` | from gimbal | streams constantly; byte 4 bit `0x10` = trigger once, `0x20` = twice |

`04 0C` and `04 14` carry 8 bytes: int16 yaw, roll, pitch (0.1 degree, or degrees per second),
a mode byte, and a time in 0.1 s.

Mode byte: `0x80` for speed. For angles, bit 0 = absolute (clear = relative), bits 1, 2, 3 =
ignore yaw, roll, pitch (this reading of the bits is a guess that fits every value that works).
In use: `0x05` absolute yaw and pitch, `0x0D` absolute yaw only, `0x04` (plus `0x02` or `0x08`)
relative.

**Signs.** Speed commands: yaw right and pitch up are positive. Angle commands and reports: yaw
right is positive, pitch **down** is positive.

### How it really behaves (measured 2026-12-27 to 28)

- **It reports its attitude only about once a second.** Treat a report up to 3 s old as current,
  and wait for one made after the movement stopped before relying on it.
- With its motors off or in standby (for one, with no phone mounted) it still answers, and even
  replies `00` (success) to a `04 14` sent with type `0x40`, but does not move. Check that its own thumbstick moves it first.
- **Level tilt can read as 0 or as 180 degrees.** It does not treat +180 and -180 as the same
  place: asked for the wrong one, it turns the long way round and jams. Aim for the sign of the
  current reading, 1 degree short of 180. It jams at about 131.
- Absolute angle commands will not take the tilt across level on the far side: cross with speed
  commands first.
- **The pan limit moves with the tilt** (measured 2026-12-29 by sending angle commands from a PC and
  reading the reports). The span stays about 249 degrees and slides round:

  | Tilt | Lowest pan | Highest pan |
  |---|---|---|
  | 48 down | -139.3 | not tried |
  | 43 down | -138 | about +109 (where the bottom row of three 360s stopped) |
  | level | -124.2 | +125.5 |
  | 36 up | -104 | +145 |

  The "123 each way" noted on 2026-12-28 holds only when level. Up to 0.12 the 360 asked for +-120 in
  every row: the top row stopped at -102 and the bottom row at +108, and nothing noticed (`shots.txt`).
  Relative moves (modes `0x04` and `0x00`) go no further than angle commands.
  In a real 360 (2026-12-30) it stopped at -131 looking 44 down when asked for -137, and reached
  +142.9 looking up with only 30 of tilt when asked for 39. A later run the same day reached -136.9
  (looking 46 down) and, looking up, had 32.6 of tilt at -102 and 36 at +143.
- Tilt reaches about **40 up and 45 down** (49 down measured; up stopped at 36 facing ahead, and 42
  has been logged panned 72).
- Asked by angle for a place round the back (+160 while at -138), it did not move: it goes the short
  way, into the end stop. Go by way of 0.
- **No command found rolls it** (2026-12-29): a roll value with mode `0x0A`, `0x0B` or `0x00` did
  nothing, and with speed mode `0x80` the roll stayed put while a 36 degree upward tilt returned to
  level (why is not known). Landscape is switched with the Switch button on the handle.
- DJI's specification gives a mechanical range of pan -161.2 to +171.95, roll -136.7 to +198 and tilt
  -106.54 to +235.5 degrees, and no controllable range (<https://dji.com/osmo-mobile-se/specs>, read
  2026-12-29).
- **Speed commands stop working past about 95 degrees of pan**: beyond it they are ignored
  altogether, tilt included. Angle commands still reach 123, and relative moves work there at
  about 0.75 of the speed asked.
- Speed commands sent at 10 Hz, each lasting 0.3 s, give smooth movement.
- Turning it off and on recentres it.

### Handle buttons

With the phone paired, these arrive as Android key events:

| Button | Arrives as | The app does |
|---|---|---|
| Shutter | volume up key | photo, or start and stop (also volume down, camera, enter) |
| Switch | scan code 241 | flips the camera |
| Zoom + / - | scan codes 418 / 419 | zooms |
| Trigger | not a key: message `04 57` above | once: face tracking; twice: recentre |

The gimbal does some things by itself: M once changes follow / lock / FPV / spin mode, and Switch
pressed twice turns the phone between portrait and landscape.

### Sending test commands from a PC (debug build only)

    adb shell am start -n com.lightweight.gimbal/.MainActivity --es raw "02 04 00 04 05 ..."

The fields are sender, receiver, type, set, id, then the payload, in hex. The gimbal moves at once:
have someone beside it. The app logs each attitude report under the tag `Gimbal` as
`ATT tilt roll pan`, the raw values in 0.1 degree.

## The phone

<!-- Check what Android or the maker states against real pictures before relying on it, and record
both figures when they differ. -->

Moto g82 5G (`rhodep`), Snapdragon 695 (`SM6375`), Android 13 (API 33), screen 1080x2400.

### Cameras

From `adb shell dumpsys media.camera`, which works with the phone locked (2026-12-29):

| Camera2 id | What | Focal length, aperture | Still | ISO | In the public list |
|---|---|---|---|---|---|
| 0 | main rear | 4.27 mm f/1.8 | 4080x3072 | 100-6400 | yes |
| 1 | selfie | 3.27 mm f/2.4 | 2304x1728 | 100-1550 | yes |
| 2 | macro or depth | 2.07 mm f/2.4 | 1600x1200 | 100-1200 | yes |
| 3 | ultra-wide rear | 1.66 mm f/2.2 | 3264x2448 | 100-1600 | **no** |
| 4 | logical (0 and 3), zoom 0.5-8, background blur | 4.27 mm | 4080x3072 | 100-6400 | **no** |

- **The ultra-wide and blur cameras are not listed by `getCameraIdList()`**: try ids 0 to 7. The
  ultra-wide is the widest rear camera of at least 5 megapixels (which skips the macro one).
- Exposure time runs from under 0.1 ms to 0.25 s or more. All support manual exposure, and are
  hardware level 3.
- Held upright, the ultra-wide sees **79 degrees across** and about 96 top to bottom. Its stated
  focal length is accurate, and so is the main camera's.

### The selfie camera cannot be taken at its word

- **It says it sees 56 degrees across; it sees about 46.** Measured twice from real 360s: focal
  length 1.21 and 1.22 times the stated 1635 px. Drawing it at the stated size made it a fifth too
  big, which was the ghosting behind the phone (2026-12-29).
- Its stored lens calibration is a placeholder (principal point 0,0), as is camera 2's. Cameras 0
  and 3 have real ones.
- On automatic, facing a bright screen indoors, it came out about 10 times brighter than the main
  camera. Copying the main camera's exposure (time x ISO, scaled by aperture squared) fixes that,
  but in dim evening light its pictures are then about half as bright as the main camera's, nearly
  without colour and blue-violet (2026-12-29).
- **The same exposure does not give the same brightness from run to run.** With the main camera's
  settings copied, it was darker than or level with the main camera in four 360s, and at 16:13 on
  2026-12-30 (bright, cloudy) far brighter: grass 185 to 232 of 255, and 19 to 59% of each picture
  pure white, against 144 for the same grass from the main camera. Why is not known. So since 0.15
  it is left on automatic while being metered and then given the lower of the two exposures.
  One 360 with 0.15 (16:35, much brighter: main 1/1400) gave it the main camera's exposure and the
  pictures came out normal, grass 80 to 116 against 129 to 145. **The cap has not yet been seen to
  act.** (`EXIF` of the saved source pictures shows what each was given.)
- It mixes colours differently from the main camera, by different amounts in dark and light, and
  by different amounts in different parts of the picture.
- It has no stabilisation.

### What calibration measures

Calibration (0.17) is the stitcher's own geometry fit run on one whole 360. On six saved sets from
this phone, two days and several lights (measured on a PC, 2026-12-30):

| Figure | Across the six |
|---|---|
| Ultra-wide focal length against the stated one | 0.999 to 1.007 |
| Ultra-wide distortion k1, k2 | -0.006 to -0.002, 0.001 to 0.003 |
| Selfie focal length against the stated one | 1.21 to 1.25 (46 to 47 degrees across, not 56) |
| Selfie camera off facing straight back | 0.6 to 1.1 degrees |

So the geometry is the phone's and can be measured once. Exposure and colour are not: they are left
to each 360.

### The ultra-wide darkens towards its corners

Measured by comparing the same spot seen near the middle of one picture and further out in another,
in four 360s (2026-12-29 and 30, JPEG values): beyond half way to a corner it falls off, to about
13% darker in green, 10% in blue and 9% in red at the very corner. Its hazy corners also showed at a
seam, but making up for the darkening did **not** remove that (see the stitching table).

### Other behaviour

- A still capture with background blur on **stalls and never arrives**, whatever the size. The
  portrait photo is therefore the preview frame at 1080x1920. Blur is offered up to 1920x1080.
- Video: 720p30, 1080p30 and 1080p60 record; no 4K is offered.
- Stabilisation works on the main and ultra-wide cameras.
- Face detection is supported (used by face tracking).
- The graphics chip takes a whole 360 photo (5860 pixels wide) as one texture.

## The 360 photo

<!-- How capture and stitching work now: update it when Panorama.java, Align.java or Pano.java change
what is said here. An approach that failed goes in the table, with what works instead. A fault not
yet fixed goes under "Still open" with the date; once fixed, take it out and keep the lesson. -->

- Rows tilted -44, -3 and 39 degrees. Six main (ultra-wide) pictures in each, spread evenly over what
  the gimbal pans at that tilt (since 0.13: -137 to 108, -123 to 124, -102 to 143); selfie pictures
  at -18 and 18 in each row, which look backwards with the tilt reversed. 24 pictures. The level row
  aims just below level so as never to cross it. A single strip goes only as far each side as the
  shorter side does (since 0.16), so that it cannot wrap round behind.
- With a calibration (0.17) the stitcher starts from the measured lenses and mounting, and the selfie
  positions are spaced for the measured view (18 degrees for this phone's 46, as without). The
  selfie focal length is held to it loosely (0.7%), so that good pictures overrule it. Tried on a PC
  with a calibration from another day: leftover selfie-to-main misalignment fell in five sets of six
  (median 1.59 to 0.88 degrees at best) and was unchanged in the sixth; with the selfie pictures
  deliberately blurred, the focal length stayed within a few percent where it was 14 to 21% out
  without. **Not yet run on the phone.**
- Up to 0.12 the main camera left 41 degrees behind to the selfie camera (more in the top and bottom
  rows, which stopped short). Since 0.13 it covers all but a diagonal strip behind: mostly 9 to 14
  degrees wide and 22 just below level, computed from the pan limits for a 79 x 96 degree view. In the
  first real 360 with it (2026-12-30, bright garden) the olive patch had gone.
- **Landscape**, computed the same way, **not tried**, and assuming the pan limits are the same with
  the phone on its side (not measured). Main camera only:

  | Arrangement | Strip behind | Unseen overhead | Unseen underfoot | Pictures |
  |---|---|---|---|---|
  | portrait (0.13) | up to 22 degrees | 12 degrees across | none | 18 |
  | landscape, three rows | 8 | 28 | 14 | 15 |
  | landscape, four rows | 5 | 28 | 4 | 20 |
  | portrait rows, then 4 landscape at the ends | 4 | 12 | none | 22 |

  No choice of two or three extra landscape pictures closed the strip. The app already turns pictures
  to suit how the phone is held (read in the code), but it cannot roll the gimbal: that takes the
  Switch button, pressed twice.
- Exposure and white balance are locked for the main camera, freed before switching to the selfie
  camera, given 1.5 s, and locked again (for exposure see the selfie camera, above). Whether its white balance settles in that time with
  manual exposure is **not known**.
- A run takes a few seconds per picture, plus stitching: about 2 to 2.5 minutes in all.
- What it cannot reach: a little around straight down (the tripod's legs show there, as they
  should) and straight up, where at best the edges of the top pictures reach; any gap is filled with
  soft colour, averaged round the circle near the pole.

### What stitching it taught

Kept so as not to try these again.

| Tried | What happened | What works |
|---|---|---|
| Placing pictures by the gimbal's angles | several degrees out: doubled text | match details between pictures and solve each direction |
| Averaging where pictures overlap | doubled edges | fine detail from one picture only; blend broad colour |
| Ignoring that the lens sits off the pivot | near things do not line up | solve the lens's position and a map of nearness |
| Selfie pictures placed each on its own | ghosting behind | each follows the main picture from the same gimbal position |
| Forcing the main camera's exposure on the selfie camera whatever it gives | washed-out selfie pictures: white and olive speckles on the lawn behind, grey sky | no brighter than the selfie camera's own choice (0.15; one run since, in light where the cap did not need to act) |
| Holding a calibrated selfie focal length as firmly as the main lens's | pictures that showed 1.248 stayed at the calibrated 1.214 | hold it to 0.7%: follows good pictures, still holds with blurred ones (a tenth of that drifted to 1.39) |
| Calibrating exposure between the two cameras once | not tried: the brightness of one against the other differs from run to run | judge exposure in each 360 |
| Believing the selfie camera's field of view | ghosting behind | measure its focal length from the pictures |
| One brightness multiplier per colour | sky burnt out and green | ease off towards white |
| A tone curve per colour | olive shade, teal window | a 5x5x5 table over colour space |
| Fitting colour with a polynomial | white turned cream | the table |
| The table applied pixel by pixel | grass smeared | scale each pixel as the average round it would be |
| One table for the whole picture | olive patch in dim light | carry what still differs smoothly across, by direction |
| The ease-off-to-white curve for that step | only a quarter of it applied: the curve fades from 80 | apply in full up to 180 |
| Detail and broad colour choosing their picture by different measures | where main met selfie, a hazy slanted break with doubled lines: detail from a main picture's rim on colour from the selfie picture | detail by middle x square root of weight, matching colour's weight x middle^2 (0.14) |
| Making up for the ultra-wide's darker corners, fitted from the overlaps | the break at the main-selfie seam stayed | left out of the app; the cause was the row above |
| Filling unseen sky from the pixels beside it | rays meeting at a point straight up | average what was filled round the circle within 20 degrees of a pole (0.14) |

Judge changes by **looking** at the rendered view as well as by numbers: an average colour score
missed smeared grass. Compare colours with the per-picture gains applied, or the numbers mislead.

**Still open** (2026-12-30).

- Behind, where only the selfie camera saw, a faint band remains: most visible on a roofline high up,
  where it is a little darker and crisper than the hazy rims of the main pictures either side. Selfie
  and main pictures still line up worse than main ones among themselves (median 0.52 against 0.16
  degrees on 2026-12-30, 0.96 against 0.14 on the 29th).
- In dim light the selfie camera records little colour, so that band is plain to see, most of all
  looking down. More exposure or a different white balance for its pictures might help; neither has
  been tried. 360s taken in good light are much better.
- Straight up there can be a soft patch where nothing was seen. Its straight edges show against a
  blue sky.
- The stitcher has no answer to a washed-out selfie picture: it darkens what it can, leaving the
  pure white as speckles.

## Working with the devices

<!-- Traps and commands that will save the next session time. Give only commands that have been run. -->

- Use Android's **wireless debugging** (Settings, System, Developer options): the USB cable works
  loose with the phone in the gimbal. Pair once with the code; the port changes every time and is
  found with `adb mdns services`. It switches itself off now and then, and on weak Wi-Fi large
  copies drop: copy one file at a time and check sizes.
- The screen may time out after seconds, and nothing on screen can be tested with it locked.
  Camera specifications and installing still work.
- `am start` does not get past the lock screen: after a time-out the app comes forward behind it and
  cannot open the camera. Once in front it keeps the screen on. `input keyevent 224` (wake) just
  before and after `adb install` kept the phone unlocked through an install (2026-12-29).
- `adb shell input keyevent 24` presses the shutter. Only the main screen can be started from
  `adb`; reach the gallery by tapping it.
- A **debug build keeps the last 360's source pictures**:
  `adb exec-out run-as com.lightweight.gimbal cat files/shots/shots.txt`, with `0.jpg` and on
  beside it. Each line: file, pan, tilt, row, selfie (0 or 1), turn to upright, focal length in
  pixels. Release builds keep nothing. Both are signed with the debug key, so each installs over
  the other.

## Stitching on a PC

<!-- If the stitching code gains a file or a dependency, update these commands and run them. -->

`tools/stitch/` restitches a copied set of source pictures with the app's own code, so that a
change can be tried without the gimbal. From the top of the repository:

    javac -d out app/src/main/java/com/lightweight/gimbal/Pano.java app/src/main/java/com/lightweight/gimbal/Align.java app/src/main/java/com/lightweight/gimbal/Calibration.java tools/stitch/Stitch.java
    java -Xmx4g -cp out com.lightweight.gimbal.Stitch <folder with shots.txt> result.jpg
    python -I tools/stitch/view.py result.jpg behind.png 180 0 100

`Stitch <folder> measure` prints the calibration those pictures give, as words and as the line the
app keeps; that line, in quotes after `result.jpg`, stitches from it.

The last of the three gives what a 360 viewer shows looking at (yaw, pitch) with that width of view; yaw 180 is
behind. It needs Pillow.
