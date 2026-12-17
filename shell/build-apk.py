#!/usr/bin/env python3
"""Build BCW Tools Pro / BCW Admin APKs from the plain native shell.

No Gradle, no AndroidX, no Capacitor, no Kotlin: aapt2 + javac + d8 only,
so there is no dependency/resource-merge step that can silently break launch.

Usage:  python3 shell/build-apk.py [public|admin|both]
Env:    ANDROID_SDK (default ~/workspace/android-toolchain/sdk)
        JAVA_HOME   (default ~/workspace/android-toolchain/jdk)
        BCW_KEYSTORE (default ~/workspace/android-toolchain/debug.keystore)
Output: ~/workspace/your_files/bcw-tools-pro.apk / bcw-admin.apk
"""
import os, shutil, subprocess, sys, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent          # github-app/
SHELL = ROOT / "shell"
HOME = Path.home()
SDK = Path(os.environ.get("ANDROID_SDK", HOME / "workspace/android-toolchain/sdk"))
JAVA = Path(os.environ.get("JAVA_HOME", HOME / "workspace/android-toolchain/jdk")) / "bin"
KEYSTORE = Path(os.environ.get("BCW_KEYSTORE", HOME / "workspace/android-toolchain/debug.keystore"))
BT = SDK / "build-tools/35.0.0"
ANDROID_JAR = SDK / "platforms/android-35/android.jar"
OUT_DIR = HOME / "workspace/your_files"
VERSION_CODE = 13
VERSION_NAME = "2.1.3"

APPS = {
    "public": dict(package="com.blindcommunicationworld.bcwtoolspro",
                   manifest="AndroidManifest-public.xml",
                   manifest_url="https://bcw-tools-pro-api.bcw786.workers.dev/api/app/bundle?app=public",
                   out="bcw-tools-pro.apk"),
    "admin": dict(package="com.blindcommunicationworld.bcwadmin",
                  manifest="AndroidManifest-admin.xml",
                  manifest_url="https://bcw-tools-pro-api.bcw786.workers.dev/api/app/bundle?app=admin",
                  out="bcw-admin.apk"),
}

def run(cmd):
    print("+", " ".join(str(c) for c in cmd)[:220])
    r = subprocess.run([str(c) for c in cmd], capture_output=True, text=True)
    if r.returncode != 0:
        print(r.stdout[-3000:]); print(r.stderr[-3000:])
        raise SystemExit(f"FAILED: {cmd[0]}")
    return r

def assemble_assets(kind, dest):
    """dest = assets dir; web bundle goes under dest/public/."""
    public = dest / "public"
    if kind == "public":
        shutil.copytree(ROOT / "frontend", public,
                        ignore=shutil.ignore_patterns("README.md"))
    else:
        shutil.copytree(ROOT / "admin", public,
                        ignore=shutil.ignore_patterns("README.md"))
        # Shared non-private assets the admin app imports as ../frontend/...
        shared = public / "frontend"
        (shared / "js").mkdir(parents=True)
        for rel in ["styles.css", "config.js", "js/ui.js", "js/i18n.js",
                    "js/http.js", "js/device.js"]:
            shutil.copy2(ROOT / "frontend" / rel, shared / rel)
    assert (public / "index.html").is_file(), "index.html missing from bundle"

def build(kind):
    cfg = APPS[kind]
    work = Path("/tmp/bcw-shell-build") / kind
    if work.exists(): shutil.rmtree(work)
    work.mkdir(parents=True)

    # 1. resources
    res_zip = work / "res.zip"
    run([BT / "aapt2", "compile", "--dir", SHELL / "res", "-o", res_zip])

    # 2. assets + link
    assets = work / "assets"
    assemble_assets(kind, assets)
    # Manifest version attrs come from the same VERSION_* constants.
    manifest = work / cfg["manifest"]
    manifest.write_text((SHELL / cfg["manifest"]).read_text()
        .replace("__VERSION_CODE__", str(VERSION_CODE))
        .replace("__VERSION_NAME__", VERSION_NAME))
    unsigned = work / "unsigned.apk"
    run([BT / "aapt2", "link", "-o", unsigned, "-I", ANDROID_JAR,
         "--manifest", manifest, "-A", assets,
         "--min-sdk-version", "24", "--target-sdk-version", "35",
         "--version-code", str(VERSION_CODE), "--version-name", VERSION_NAME, res_zip])

    # 3. java sources: every shell/src/*.java (native screens + shell),
    #    with package / app-kind / OTA manifest URL substituted.
    src_dir = work / "src" / Path(cfg["package"].replace(".", "/"))
    src_dir.mkdir(parents=True)
    java_files = []
    for src in sorted((SHELL / "src").glob("*.java")):
        text = src.read_text()
        text = text.replace("__PACKAGE__", cfg["package"])
        text = text.replace("__APP_KIND__", kind)
        text = text.replace("__MANIFEST_URL__", cfg["manifest_url"])
        text = text.replace("__VERSION_CODE__", str(VERSION_CODE))
        text = text.replace("__VERSION_NAME__", VERSION_NAME)
        f = src_dir / src.name
        f.write_text(text)
        java_files.append(f)
    classes = work / "classes"; classes.mkdir()
    run([JAVA / "javac", "-source", "8", "-target", "8",
         "-bootclasspath", ANDROID_JAR, "-d", classes, *java_files])

    # 4. dex
    dexdir = work / "dex"; dexdir.mkdir()
    class_files = list(classes.rglob("*.class"))
    run([BT / "d8", "--min-api", "24", "--lib", ANDROID_JAR,
         "--output", dexdir, *class_files])

    # 5. package dex, align, sign (same debug keystore as v1/v2)
    final = work / "final-unsigned.apk"
    shutil.copy(unsigned, final)
    with zipfile.ZipFile(final, "a", zipfile.ZIP_DEFLATED) as z:
        for dex in sorted(dexdir.glob("*.dex")):
            z.write(dex, dex.name)
    aligned = work / "aligned.apk"
    run([BT / "zipalign", "-f", "-p", "4", final, aligned])
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / cfg["out"]
    run([BT / "apksigner", "sign", "--ks", KEYSTORE,
         "--ks-pass", "pass:android", "--key-pass", "pass:android",
         "--out", out, aligned])
    run([BT / "apksigner", "verify", "--verbose", out])
    print("BUILT", out, out.stat().st_size, "bytes")

if __name__ == "__main__":
    which = sys.argv[1] if len(sys.argv) > 1 else "both"
    for kind in (["admin", "public"] if which == "both" else [which]):
        build(kind)
