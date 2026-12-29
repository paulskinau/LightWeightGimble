# Versions

Every change that reaches the app raises `appVersion` in `app/build.gradle` and adds what it fixes or
adds at the top of `CHANGELOG.md`, in the same commit, in words a user would use to report the
problem. A test checks that the two agree.

Install on the phone only from committed source, so that files can be traced to it (the version
otherwise says `+changes`).

To answer "is this fixed?" about a photo or video, run `python tools/which-version.py <file>`.

# Hardware notes

`docs/HARDWARE.md` records what has been found out about the gimbal and the phone's cameras: enough to
rebuild the app. Keeping it up to date is part of every task.

- Read it before changing anything that talks to the gimbal or the cameras, or that stitches.
- Add to it whenever something is measured, confirmed, disproved, or tried and found not to work, in
  the same commit as the change it led to, or in its own commit if nothing else changed.
- Follow the comments in the file on how to write an entry (they show only in the raw file).
- Before reporting a task done, check that what was learnt about either device is in it.
- Keep names, serial numbers and addresses out of it.
