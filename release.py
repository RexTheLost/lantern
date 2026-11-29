#!/usr/bin/env python3
"""
Builds Lantern and publishes it as a GitHub release of RexTheLost/lantern, tagged with the
versionName in AndroidManifest.xml ("v0.3"); the app's updater picks it up from there.
Raise versionCode and versionName in AndroidManifest.xml first.

  release.py "what's new"
"""
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = 'RexTheLost/lantern'


def main():
    notes = sys.argv[1] if len(sys.argv) > 1 else ''
    manifest = open(os.path.join(HERE, 'AndroidManifest.xml'), encoding='utf-8').read()
    version = re.search(r'android:versionName="([^"]+)"', manifest).group(1)
    subprocess.run([sys.executable, os.path.join(HERE, 'build.py')], check=True)
    apk = os.path.join(HERE, 'out', 'lantern.apk')
    subprocess.run(['gh', 'release', 'create', 'v' + version, apk, '--repo', REPO,
                    '--title', 'Lantern ' + version, '--notes', notes or 'Lantern ' + version], check=True)
    print('released v%s' % version)


if __name__ == '__main__':
    main()
