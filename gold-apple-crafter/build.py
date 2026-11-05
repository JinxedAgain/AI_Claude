#!/usr/bin/env python3
"""Build Gold Apple Crafter: compile -> named.jar -> remap to intermediary -> build/libs/<jar>.

Usage:  python build.py [path-to-.build-cache]
The cache folder (default: ../.build-cache, then ./.build-cache) holds Minecraft/Fabric jars that can't go on GitHub:
client-named.jar, api-named.jar, fabric-loader.jar, libs/*.jar, yarn.tiny, remapper.jar
"""
import json, os, shutil, subprocess, sys, zipfile
from pathlib import Path

root = Path(__file__).resolve().parent
cands = [Path(sys.argv[1])] if len(sys.argv) > 1 else [root.parent / ".build-cache", root / ".build-cache"]
cache = next((c for c in cands if (c / "client-named.jar").exists()), None)
if not cache:
    sys.exit("No .build-cache found (looked in: %s)" % ", ".join(map(str, cands)))
version = json.loads((root / "src/main/resources/fabric.mod.json").read_text())["version"].split("+")[0]
jars = [cache / "client-named.jar", cache / "api-named.jar", cache / "fabric-loader.jar"] + sorted((cache / "libs").glob("*.jar"))
cp = os.pathsep.join(map(str, jars))
build = root / "build"
classes = build / "classes"
shutil.rmtree(classes, ignore_errors=True); classes.mkdir(parents=True)
sources = [str(p) for p in (root / "src/main/java").rglob("*.java")]
print("Compiling %d files..." % len(sources))
subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-nowarn", "-cp", cp, "-d", str(classes)] + sources, check=True)
named = build / "named.jar"
with zipfile.ZipFile(named, "w", zipfile.ZIP_DEFLATED) as z:
    for base in (classes, root / "src/main/resources"):
        for f in base.rglob("*"):
            if f.is_file(): z.write(f, f.relative_to(base).as_posix())
    z.write(root / "LICENSE", "LICENSE")
out = build / "libs" / ("gold-apple-crafter-%s-mc1.21.11.jar" % version)
out.parent.mkdir(parents=True, exist_ok=True)
print("Remapping named -> intermediary...")
# Directory output avoids Windows ZIP filesystem read-only detection failures.
remapped = build / "remapped"
shutil.rmtree(remapped, ignore_errors=True); remapped.mkdir(parents=True)
subprocess.run(["java", "-jar", str(cache / "remapper.jar"), str(named), str(remapped), str(cache / "yarn.tiny"), "named", "intermediary"] + list(map(str, jars)), check=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for f in remapped.rglob("*"):
        if f.is_file(): z.write(f, f.relative_to(remapped).as_posix())
print("Built", out, "- this is the jar for the mods folder (never named.jar).")
