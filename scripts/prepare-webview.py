#!/usr/bin/env python3
"""Fetch the pinned, untracked WebView build asset; never install it."""
import hashlib
from pathlib import Path
import tempfile
import urllib.request

URL = "https://github.com/JonaNorman/WebViewPackage/releases/download/google/146.0.7680.164_min29_arm32+64.apk"
SHA256 = "8c6fad2d59553f5cd8b00065321bfbf912fb2e90b07076326b57a8449afed221"
TARGET = Path(__file__).resolve().parents[1] / "app/src/main/assets/webview146.apk"


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            value.update(chunk)
    return value.hexdigest()


def main():
    if TARGET.exists():
        if digest(TARGET) != SHA256:
            raise SystemExit("Existing WebView asset has an unexpected checksum; left unchanged.")
        print("Pinned WebView asset already present and verified.")
        return
    TARGET.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=TARGET.parent) as temporary:
        staged = Path(temporary) / "webview.apk"
        with urllib.request.urlopen(URL, timeout=120) as source, staged.open("wb") as out:
            for chunk in iter(lambda: source.read(1024 * 1024), b""):
                out.write(chunk)
        if digest(staged) != SHA256:
            raise SystemExit("Downloaded WebView asset failed SHA-256 verification.")
        staged.replace(TARGET)
    print("Pinned WebView asset downloaded and verified; excluded from Git.")


if __name__ == "__main__":
    main()
