#!/usr/bin/env python3
"""Compile the plugin against the SDK and run its tests without a device."""
import json
import os
import sys
from pathlib import Path
import subprocess
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_sdk import android_platform

root = Path(__file__).resolve().parents[1]
java_home = os.environ.get('JAVA_HOME')
def tool(name):
    return str(Path(java_home) / 'bin' / name) if java_home else name
# The SDK's overlay classes use Android views. The tests never draw one,
# so the platform's stub classes are enough to compile and load them.
sdk_root = Path(os.environ.get('ANDROID_HOME', os.environ.get('ANDROID_SDK_ROOT', str(Path.home() / 'android-sdk'))))
try:
    platform = str(android_platform(sdk_root))
except ValueError as error:
    raise SystemExit(str(error)) from error
sources = [*sorted((root / 'sdk/src').rglob('*.java')), *sorted((root / 'src').rglob('*.java')), *sorted((root / 'tests').rglob('*.java'))]
with tempfile.TemporaryDirectory(prefix='kiosk-plugin-test-') as directory:
    subprocess.run([tool('javac'), '--release', '8', '-cp', platform, '-d', directory, *map(str, sources)], check=True)
    for test in ['me.ahoy.kiosk.plugins.bookorbit.BookOrbitPluginTest']:
        subprocess.run([tool('java'), '-ea', '-cp', os.pathsep.join([directory, platform]), test], check=True, cwd=root)

sys.path.insert(0, str(root / 'tools'))
from plugin_manifest import build_manifest

manifest = build_manifest(root / 'kiosk-satellite-plugin.json')
build_manifest(root / 'kiosk-satellite-plugin.json', json.loads(manifest)['version'])
print('Manifest valid:', json.loads(manifest)['id'], json.loads(manifest)['version'])
