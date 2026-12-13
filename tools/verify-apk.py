#!/usr/bin/env python3
"""Release guard: reject archived transports/prototypes and embedded signing material."""
import re
import sys
from zipfile import ZipFile

apk = sys.argv[1]
forbidden = re.compile(rb"openssh|libssh2?|/ssh/(?:enable|disable)|ssh-keygen|dot[-_]ssh|desktop[-_]mcp[-_]prototype", re.I)
with ZipFile(apk) as archive:
    files = archive.namelist()
    assert "AndroidManifest.xml" in files
    assert "res/font/boutique_bitmap_circle_dot.ttf" in files
    assert "assets/licenses/BoutiqueBitmap9x9.txt" in files
    dex = [f for f in files if re.fullmatch(r"classes\d*\.dex", f)]
    assert dex
    for name in files:
        if forbidden.search(name.encode()) or re.search(r"\.(?:jks|keystore|apk)$", name, re.I):
            sys.exit(f"FAIL: unrelated artifact bundled: {name}")
        if name.startswith(("assets/experiments/", "assets/history/", "assets/third-party/openssh/")):
            sys.exit(f"FAIL: an archived experiment is packaged: {name}")
    for name in dex + ["AndroidManifest.xml"]:
        if forbidden.search(archive.read(name)):
            sys.exit(f"FAIL: retired transport marker in {name}")
    assert archive.testzip() is None
    print(f"PASS: APK integrity and retired-transport scan ({len(files)} entries, {len(dex)} DEX files)")
