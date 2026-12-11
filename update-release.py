#!/usr/bin/env python3
"""Update the download page and package after a successful APK build."""

from __future__ import annotations

import hashlib
import os
import re
import shutil
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def find_site() -> Path:
    """Locate the PowerTV web root; this project may sit beside it or inside it."""
    configured = os.environ.get("POWERTV_SITE")
    candidates = ([Path(configured)] if configured else []) + [
        ROOT.parent / "PowerTV",
        ROOT.parent,
        ROOT,
    ]
    for candidate in candidates:
        if (candidate / "index.php").is_file() or (candidate / "download.html").is_file():
            return candidate.resolve()
    return ROOT


SITE = find_site()
DOWNLOAD = SITE / "download.html"
ZIP = SITE / "powertv-download-page.zip"


def main() -> int:
    if len(sys.argv) != 4:
        raise SystemExit("usage: update-release.py BUILD VERSION APK")
    build, version, apk = int(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
    if not apk.is_file():
        raise SystemExit("missing APK: " + str(apk))
    DIST = SITE / "dist" / ("PowerTV-WebView-%s.apk" % version)
    DIST.parent.mkdir(parents=True, exist_ok=True)
    if apk.resolve() != DIST.resolve():
        shutil.copy2(apk, DIST)
    raw = DIST.read_bytes()
    sha = hashlib.sha256(raw).hexdigest()
    size_kb = max(1, round(len(raw) / 1024))

    apk_name = "PowerTV-WebView-%s.apk" % version
    if DOWNLOAD.is_file():
        html = DOWNLOAD.read_text(encoding="utf-8")
        # Keep the link relative so it resolves to dist/ wherever the site is served.
        html = re.sub(r'(?:https://powerplayx\.com/PowerTV/)?dist/PowerTV-WebView-[^"]+\.apk',
                      "dist/" + apk_name, html)
        html = re.sub(r'download="PowerTV-WebView-[^"]+\.apk"', 'download="%s"' % apk_name, html)
        html = re.sub(r'(<dt>File</dt><dd>)dist/PowerTV-WebView-[^<]+\.apk(</dd>)',
                      r'\g<1>dist/' + apk_name + r'\g<2>', html)
        html = re.sub(r'(<span class="filesize"><strong>Version )[^<]+(</strong>)',
                      r'\g<1>' + version + r'\g<2>', html, count=1)
        html = re.sub(r'(<strong>Version )[^<]+(</strong>)', r'\g<1>' + version + r'\g<2>', html, count=1)
        html = re.sub(r'(<span class="filesize">.*?)[0-9]+ KB', r'\g<1>' + str(size_kb) + ' KB', html, count=1)
        html = re.sub(r'\b[0-9]+ KB\b', str(size_kb) + ' KB', html)
        html = re.sub(r'\d+\.\d+(?:\.\d+)? \(versionCode \d+\)',
                      version + ' (versionCode ' + str(build) + ')', html)
        html = re.sub(r'(<dt>SHA-256</dt><dd><code>)[0-9a-f]{64}', r'\g<1>' + sha, html)
        DOWNLOAD.write_text(html, encoding="utf-8")
    else:
        print("no download page at %s; page and zip left untouched" % DOWNLOAD)

    files = [
        "download.html", "download-android.html",
        "dist/" + "PowerTV-WebView-%s.apk" % version, "dist/PowerplayX-TV-1.3.apk",
        "dist/PowerTV-android.apk", "dist/powerplayx-tv-icon.png",
        "dist/powerplayx-tv-banner.png", "dist/powertv-icon.png",
        "screenshot-tv.png", "screenshot-tablet.png", "screenshot-phone.png",
        "powertv-icon.png", "powertv-banner.png",
    ]
    if (SITE / "powerTV.html").is_file():
        files.append("powerTV.html")
    existing = [f for f in files if (SITE / f).is_file()]
    for old in (SITE / "PowerTV-WebView-2.0.apk", SITE / "dist" / "PowerTV-WebView-2.0.apk"):
        try:
            if old.is_file() and old != apk and old != DIST:
                old.unlink()
        except OSError:
            pass
    if DOWNLOAD.is_file() and existing:
        with zipfile.ZipFile(ZIP, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
            for f in existing:
                z.write(SITE / f, f)
        package = "zip %d" % ZIP.stat().st_size
    else:
        package = "no zip"
    print("release:", version, "code", build, "sha", sha, "size", len(raw), package)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
