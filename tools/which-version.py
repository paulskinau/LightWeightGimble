#!/usr/bin/env python3
"""Says which build of Gimbal Camera made a photo or video, and what has changed since."""
import re
import subprocess
import sys


def git(*args):
    return subprocess.run(['git', *args], capture_output=True, text=True, encoding='utf-8')


def main(path):
    with open(path, 'rb') as f:
        data = f.read()
    found = re.search(rb'Gimbal Camera (\d+\.\d+)(?:\.\d+ \(([^ )]+) ([0-9a-f]{7,40})( \+changes)?\))?', data)
    if not found:
        sys.exit('No Gimbal Camera version in this file.')
    print(found.group(0).decode())
    if not found.group(3):
        sys.exit('This build did not record its source. Compare the date of the file with 0.1 in CHANGELOG.md.')
    branch, commit = found.group(2).decode(), found.group(3).decode()
    git('fetch', '-q')
    if git('cat-file', '-e', commit + '^{commit}').returncode:
        sys.exit(f'Commit {commit} of branch {branch} is not in this repository.')
    if found.group(4):
        print('Built with uncommitted changes: it may differ from this commit.')
    print(f'\nSource: git checkout {commit}')
    later = git('log', '--oneline', '--no-merges', f'{commit}..origin/main').stdout.strip()
    print('\nIn main since:\n' + later if later else '\nNothing in main is newer.')


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
