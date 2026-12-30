"""Prevent the development-only date reconstruction preview shipping in 0.6.0."""
from pathlib import Path
import sys
import zipfile

gradle = Path("app/build.gradle.kts").read_text()
if 'versionName = "0.6.0"' not in gradle:
    sys.exit(0)
if not sys.argv[1:]:
    sys.exit("Expected at least one APK")

for path in sys.argv[1:]:
    with zipfile.ZipFile(path) as apk:
        dex = [name for name in apk.namelist() if name.endswith(".dex")]
        if not dex:
            sys.exit(f"No DEX found in {path}")
        for name in ["AndroidManifest.xml", "resources.arsc", *dex]:
            data = apk.read(name)
            for marker in ("DateAddedReconstruction", "Date Added Reconstruction"):
                for encoding in ("utf-8", "utf-16-le"):
                    if marker.encode(encoding) in data:
                        sys.exit(f"Unexpected preview marker in {path}: {name}")
        print(f"Verified 0.6.0 scope in {path}")
