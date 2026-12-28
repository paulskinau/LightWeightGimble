#!/usr/bin/env python3
"""Says which build of Gimbal Camera made a photo or video, and what has changed since."""
import os
import re
import subprocess
import sys

STAMP = rb'Gimbal Camera (\d+\.\d+)(?:\.\d+ \(([^ ]+) ([0-9a-f]{7,40})( \+changes)?\)| \(source unknown\))?'
TRIMMED = b'; trimmed by '


def git(*args):
    # In the repository holding this script, wherever it is run from.
    here = os.path.dirname(os.path.abspath(__file__))
    return subprocess.run(['git', *args], cwd=here, capture_output=True, text=True, encoding='utf-8')


def main(path):
    with open(path, 'rb') as f:
        data = f.read()
    recorded = None
    for found in re.finditer(STAMP, data):
        if data[:found.start()].endswith(TRIMMED):
            print('Trimmed by: ' + found.group(0).decode())
        elif recorded is None:
            recorded = found
    if b'unknown' + TRIMMED in data:
        sys.exit('The video this was trimmed from did not say which build recorded it.')
    if recorded is None:
        sys.exit('No Gimbal Camera version in this file.')
    print('Recorded by: ' + recorded.group(0).decode())
    if not recorded.group(3):
        sys.exit('This build did not record its source. Compare the date of the file with CHANGELOG.md.')
    branch, commit = recorded.group(2).decode(), recorded.group(3).decode()
    if git('fetch', '-q').returncode:
        print('WARNING: could not fetch, so fixes made since the last fetch are missing below.')
    if git('cat-file', '-e', commit + '^{commit}').returncode:
        sys.exit(f'Commit {commit} of branch {branch} is not in this repository.')
    if recorded.group(4):
        print('Built with uncommitted changes: it may differ from this commit.')
    print(f'\nSource: git checkout {commit}')
    log = git('log', '--oneline', '--no-merges', f'{commit}..origin/main')
    if log.returncode:
        sys.exit('Could not compare with main: ' + log.stderr.strip())
    later = log.stdout.strip()
    print('\nIn main since:\n' + later if later else '\nNothing in main is newer.')


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
