# Versions

Every change that reaches the app raises `appVersion` in `app/build.gradle` and adds what it fixes or
adds at the top of `CHANGELOG.md`, in the same commit, in words a user would use to report the
problem. A test checks that the two agree.

Install on the phone only from committed source, so that files can be traced to it (the version
otherwise says `+changes`).

To answer "is this fixed?" about a photo or video, run `python tools/which-version.py <file>`.
