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
import hashlib, os, shutil, subprocess, sys, urllib.request, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent          # github-app/
SHELL = ROOT / "shell"
HOME = Path.home()
SDK = Path(os.environ.get("ANDROID_SDK", HOME / "workspace/android-toolchain/sdk"))
JAVA = Path(os.environ.get("JAVA_HOME", HOME / "workspace/android-toolchain/jdk")) / "bin"
KEYSTORE = Path(os.environ.get("BCW_KEYSTORE", HOME / "workspace/android-toolchain/debug.keystore"))
BT = SDK / "build-tools/35.0.0"
R8_JAR = SDK / "cmdline-tools/latest/lib/r8.jar"
ANDROID_JAR = SDK / "platforms/android-35/android.jar"
OUT_DIR = HOME / "workspace/your_files"
# Per-app versions (owner rule 2026-12-17): Admin gets an update
# ONLY when Admin itself changed, and the public app only when it
# changed. Bump ONLY the app that changed, build only that app
# (python3 shell/build-apk.py public|admin), and publish only that
# app's apk_info/apk_b64 on the server. The other app's users then
# see no update prompt at all. Version names may drift apart;
# that is fine and expected.
VERSIONS = {
    "public": (36, "2.5.8"),
    "admin": (33, "2.5.8"),
}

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
        # All 15 tools are native now: ship NO readable web bundle in
        # the public APK (code protection). A tiny placeholder page
        # keeps the WebView fallback from crashing if ever opened;
        # the OTA bundle can still deliver web code if ever needed.
        public.mkdir(parents=True)
        (public / "index.html").write_text(
            "<!doctype html><html><head><meta charset=utf-8>"
            "<title>BCW Tools Pro</title></head><body>"
            "<h1>BCW Tools Pro</h1><p>Tools are in the app. "
            "Use Back to return.</p></body></html>")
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
    if kind == "public":
        ensure_vendor()
        td = dest / "tessdata"; td.mkdir(parents=True, exist_ok=True)
        for lang in ("eng", "urd"):  # others download once in-app
            shutil.copy2(VENDOR / "tessdata" / (lang + ".traineddata"),
                         td / (lang + ".traineddata"))
    # OCR language models ship in assets (copied out on first use);
    # native libraries ship in lib/<abi>/ below. Android blocks
    # loading downloaded .so files from the writable app folder,
    # so bundling is the only route that actually works.

VENDOR = SHELL / "vendor"
TESS_JAR = VENDOR / "tesseract" / "classes.jar"
ORT_JAR = VENDOR / "onnxruntime" / "classes.jar"

# Live Voice Room WebRTC engine (io.github.webrtc-sdk:android,
# BSD-3-Clause, the prebuilt libwebrtc used by LiveKit). Pinned
# version AND SHA-256: the AAR is verified at download time and
# the extracted files are verified on every build, so a changed
# or corrupted binary fails the build instead of shipping.
# Only arm64-v8a + armeabi-v7a ship (x86/x86_64 stay out).
WEBRTC_VERSION = "150.7871.10"
WEBRTC_AAR_SHA256 = (
    "a7fce0bd117e52e7dcf5f89a8a706ff4b7c03fb54f496fb404a03f87b215e343")
WEBRTC_FILES = {
    "classes.jar":
        "07448a43dc6631a29698f26f8a337af94c4fe24edc5986465624daa42b048686",
    "jni/arm64-v8a/libjingle_peerconnection_so.so":
        "46f77ec9d0e624d38f88e9a7ff49e68aed9b5ebceb700876cc28944620e6efc5",
    "jni/armeabi-v7a/libjingle_peerconnection_so.so":
        "900ae2fc077f5238b744ece32a433eaef11d6a0653b365dd6d1a04003f96efc4",
}
WEBRTC_JAR = VENDOR / "webrtc" / "classes.jar"

def _sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def ensure_webrtc():
    """Download (once) and checksum-verify the WebRTC vendor
    files, same pattern as the OCR vendor files. Binary files
    are not kept in Git; shell/vendor/webrtc/ is rebuilt from
    the pinned Maven Central AAR when missing."""
    root = VENDOR / "webrtc"
    if all((root / name).is_file() for name in WEBRTC_FILES):
        for name, want in WEBRTC_FILES.items():
            got = _sha256(root / name)
            if got != want:
                raise SystemExit(
                    f"WebRTC vendor checksum mismatch: {name}\n"
                    f"  expected {want}\n  got      {got}\n"
                    "Delete shell/vendor/webrtc/ and rebuild to "
                    "re-download the pinned AAR.")
        return
    print("Downloading WebRTC vendor files (one time)...")
    aar = VENDOR / f"webrtc-android-{WEBRTC_VERSION}.aar"
    aar.parent.mkdir(parents=True, exist_ok=True)
    urllib.request.urlretrieve(
        "https://repo1.maven.org/maven2/io/github/webrtc-sdk/android/"
        f"{WEBRTC_VERSION}/android-{WEBRTC_VERSION}.aar", aar)
    got = _sha256(aar)
    if got != WEBRTC_AAR_SHA256:
        aar.unlink()
        raise SystemExit(
            "WebRTC AAR checksum mismatch:\n"
            f"  expected {WEBRTC_AAR_SHA256}\n  got      {got}")
    with zipfile.ZipFile(aar) as z:
        for name in WEBRTC_FILES:
            dest = root / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(z.read(name))
    aar.unlink()
    ensure_webrtc()  # verify the extracted files too

def ensure_vendor():
    """OCR engine (Tesseract4Android AAR, free/open source) and Urdu+
    English tessdata_fast models. Binary files are not kept in Git;
    download them once into shell/vendor/ when missing."""
    if TESS_JAR.is_file() and (VENDOR / "tessdata" / "urd.traineddata").is_file() \
            and ORT_JAR.is_file():
        return
    print("Downloading OCR vendor files (one time)...")
    aar = VENDOR / "tesseract.aar"
    aar.parent.mkdir(parents=True, exist_ok=True)
    urllib.request.urlretrieve(
        "https://jitpack.io/com/github/adaptech-cz/Tesseract4Android/"
        "tesseract4android/4.8.0/tesseract4android-4.8.0.aar", aar)
    with zipfile.ZipFile(aar) as z:
        for name in z.namelist():
            if name == "classes.jar" or (
                    name.startswith("jni/arm64-v8a/")
                    or name.startswith("jni/armeabi-v7a/")) \
                    and name.endswith(".so"):
                dest = VENDOR / "tesseract" / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(z.read(name))
    (VENDOR / "tessdata").mkdir(parents=True, exist_ok=True)
    for lang in ("eng", "urd", "ara", "fas", "hin", "ben", "pan",
                 "pus", "snd", "tur"):
        urllib.request.urlretrieve(
            "https://github.com/tesseract-ocr/tessdata_fast/raw/main/"
            + lang + ".traineddata",
            VENDOR / "tessdata" / (lang + ".traineddata"))
    # ONNX Runtime mobile 1.18.0 (MIT) for better Urdu reading;
    # binary files are not kept in Git either.
    if not ORT_JAR.is_file():
        aar = VENDOR / "onnxruntime-mobile.aar"
        urllib.request.urlretrieve(
            "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/"
            "onnxruntime-mobile/1.18.0/onnxruntime-mobile-1.18.0.aar", aar)
        with zipfile.ZipFile(aar) as z:
            for name in z.namelist():
                if name == "classes.jar" or (
                        name.startswith("jni/arm64-v8a/")
                        or name.startswith("jni/armeabi-v7a/")) \
                        and name.endswith(".so"):
                    dest = VENDOR / "onnxruntime" / name
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_bytes(z.read(name))

def build(kind):
    ensure_vendor()
    ensure_webrtc()
    cfg = APPS[kind]
    VERSION_CODE, VERSION_NAME = VERSIONS[kind]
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
    run([JAVA / "javac", "-source", "8", "-target", "8", "-g:none",
         "-bootclasspath", ANDROID_JAR,
         "-cp", str(TESS_JAR) + ":" + str(ORT_JAR) + ":" + str(WEBRTC_JAR),
         "-d", classes, *java_files])

    # 4. R8 shrink + obfuscate (code protection): class/method/field
    # names become meaningless, debug info stripped. Keep only the
    # manifest entry points and the JS bridge surface. Runtime label
    # strings (accessibility) are data, unaffected.
    dexdir = work / "dex"; dexdir.mkdir()
    class_files = list(classes.rglob("*.class"))
    rules = work / "r8-rules.pro"
    pkg = cfg["package"]
    rules.write_text(f"""
-keep class {pkg}.MainActivity {{ *; }}
-keep class {pkg}.AdminNotify {{ *; }}
-keep class {pkg}.AdminNotify$BootReceiver {{ *; }}
-keep class {pkg}.UpdateNotify {{ *; }}
-keepclassmembers class {pkg}.MainActivity$NativeBridge {{ public *; }}
-keepattributes Signature
-keep class com.googlecode.tesseract.** {{ *; }}
-keep class com.googlecode.leptonica.** {{ *; }}
-keep class cz.adaptech.tesseract4android.** {{ *; }}
-keep class ai.onnxruntime.** {{ *; }}
-keep class {pkg}.VoiceRoomService {{ *; }}
-keep class org.webrtc.** {{ *; }}
-keep class org.jni_zero.** {{ *; }}
-keepattributes *Annotation*
-dontwarn **
""")
    run([JAVA / "java", "-cp", R8_JAR, "com.android.tools.r8.R8", "--release", "--min-api", "24",
         "--lib", ANDROID_JAR, "--pg-conf", rules,
         "--output", dexdir, *class_files, TESS_JAR, ORT_JAR,
         WEBRTC_JAR])

    # PERMANENT native-name check (voice crash, Dec 2026): the
    # WebRTC native library looks classes up BY NAME at runtime
    # (org.jni_zero.JniZero first). R8 once renamed it away and
    # joining crashed the whole app. Fail every build whose dex
    # does not contain these exact names.
    dex_bytes = b"".join(d.read_bytes() for d in sorted(dexdir.glob("*.dex")))
    for required in (b"Lorg/jni_zero/JniZero;",
                     b"Lorg/webrtc/PeerConnectionFactory;",
                     b"Lorg/webrtc/PeerConnection;",
                     b"Lorg/webrtc/JniHelper;"):
        if required not in dex_bytes:
            raise SystemExit(
                "NATIVE NAME CHECK FAILED: " + required.decode()
                + " missing from dex; R8 renamed a class the "
                "native voice library looks up by name. "
                "Do not ship this build.")
    print("Native name check ok: JniZero and WebRTC names present")

    # 5. package dex, align, sign (same debug keystore as v1/v2)
    final = work / "final-unsigned.apk"
    shutil.copy(unsigned, final)
    with zipfile.ZipFile(final, "a", zipfile.ZIP_DEFLATED) as z:
        for dex in sorted(dexdir.glob("*.dex")):
            z.write(dex, dex.name)
        # OCR native libraries inside the public APK (Admin has no
        # Document Reader). Deflated + extractNativeLibs=true keeps
        # the self-update download as small as possible.
        # Live Voice Room WebRTC native library in BOTH apps
        # (Admin joins, moderates and records from the room).
        for abi in ("arm64-v8a", "armeabi-v7a"):
            so = (VENDOR / "webrtc" / "jni" / abi
                  / "libjingle_peerconnection_so.so")
            z.write(so, f"lib/{abi}/{so.name}")
        if kind == "public":
            for abi in ("arm64-v8a", "armeabi-v7a"):
                for so in sorted((VENDOR / "tesseract" / "jni" / abi).glob("*.so")):
                    z.write(so, f"lib/{abi}/{so.name}")
                # Better Urdu reading runtime (ONNX Runtime mobile,
                # MIT); the model itself downloads once in-app.
                for so in sorted((VENDOR / "onnxruntime" / "jni" / abi).glob("*.so")):
                    z.write(so, f"lib/{abi}/{so.name}")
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
