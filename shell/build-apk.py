#!/usr/bin/env python3
"""Build BCW Tools Pro / BCW Admin APKs from the plain native shell.

No Gradle, no Capacitor: aapt2 + javac + R8 only. Vendor libraries
(WebRTC, OCR, Firebase Messaging) are pinned by version AND SHA-256
and verified on every build, so no dependency step can silently
change what ships.

Usage:  python3 shell/build-apk.py [public|admin|both]
Env:    ANDROID_SDK (default ~/workspace/android-toolchain/sdk)
        JAVA_HOME   (default ~/workspace/android-toolchain/jdk)
        BCW_KEYSTORE (default ~/workspace/android-toolchain/debug.keystore)
        BCW_OUT_DIR  (default ~/workspace/your_files; set it for
                      inspection builds so a test build never
                      overwrites the public APK)
        BCW_BUILD_WORK (default .../hidden_files/build-work)
Output: $BCW_OUT_DIR/bcw-tools-pro.apk / bcw-admin.apk
"""
import base64, hashlib, os, shutil, struct, subprocess, sys, urllib.request, uuid, zipfile
import xml.etree.ElementTree as ET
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
OUT_DIR = Path(os.environ.get(
    "BCW_OUT_DIR", HOME / "workspace/your_files"))
# Per-app versions (owner rule 2026-12-17): Admin gets an update
# ONLY when Admin itself changed, and the public app only when it
# changed. Bump ONLY the app that changed, build only that app
# (python3 shell/build-apk.py public|admin), and publish only that
# app's apk_info/apk_b64 on the server. The other app's users then
# see no update prompt at all. Version names may drift apart;
# that is fine and expected.
VERSIONS = {
    "public": (81, "2.13.2"),
    "admin": (81, "2.12.2"),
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

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

def manifest_components(manifest_text, pkg):
    """Every class Android instantiates BY NAME from the
    manifest: application/activity/service/receiver/provider
    android:name, an activity-alias's targetActivity (the
    alias name itself is not a class and must never be
    required in dex), and Firebase component registrars named
    in meta-data (loaded by Class.forName). Returns fully
    qualified class names in manifest order, de-duplicated.

    This list drives BOTH the R8 keep rules and the post-R8
    dex name check, so a new activity/service/receiver (for
    example a media export service) is protected the moment
    it is declared -- nobody has to remember a second list.
    R8 once renamed BcwSms$ActionReceiver because it was
    missing from the hand-written keeps, and shade
    Reply/Mark-as-read/Delete then pointed at a class that
    no longer existed (owner phone, 2026-12-26)."""
    def resolve(name):
        if not name:
            return None
        if name.startswith("."):
            return pkg + name
        if "." not in name:
            return pkg + "." + name
        return name
    root = ET.fromstring(manifest_text)
    out = []
    for el in root.iter():
        tag = el.tag.rsplit("}", 1)[-1]
        name = None
        if tag in ("application", "activity", "service",
                   "receiver", "provider"):
            name = resolve(el.get(ANDROID_NS + "name"))
        elif tag == "activity-alias":
            name = resolve(el.get(ANDROID_NS + "targetActivity"))
        elif tag == "meta-data":
            meta = el.get(ANDROID_NS + "name") or ""
            prefix = "com.google.firebase.components:"
            if meta.startswith(prefix):
                name = meta[len(prefix):]
        if name and name not in out:
            out.append(name)
    return out


def dex_defined_classes(dex_blobs):
    """Exact class descriptors DEFINED in the dex files, parsed
    from class_defs. A substring search is NOT proof a class
    exists: R8 can rename a class while leaving its old
    descriptor behind as a type reference in signatures
    (that is exactly how v2.12.0 shipped an
    AuthorizationResult defined only under an obfuscated
    name, so Connect YouTube crashed before Google's
    account chooser, owner phone 2026-12-26; the old
    substring check passed on the leftover descriptor)."""
    defined = set()
    for dex in dex_blobs:
        def u32(off):
            return int.from_bytes(dex[off:off + 4], "little")
        string_ids_size, string_ids_off = u32(56), u32(60)
        type_ids_off = u32(68)
        class_defs_size, class_defs_off = u32(96), u32(100)
        strings = []
        for i in range(string_ids_size):
            off = u32(string_ids_off + 4 * i)
            # Skip the uleb128 length, then read to the NUL.
            while dex[off] & 0x80:
                off += 1
            off += 1
            end = dex.index(b"\x00", off)
            strings.append(dex[off:end].decode("utf-8", "replace"))
        for i in range(class_defs_size):
            class_idx = u32(class_defs_off + 32 * i)
            descriptor_idx = u32(type_ids_off + 4 * class_idx)
            defined.add(strings[descriptor_idx])
    return defined


# Google AuthorizationClient (Connect YouTube channel) classes
# reached BY EXACT NAME from outside this dex: SignInHubActivity
# and RevocationBoundService are instantiated by Android from
# the manifest, AuthorizationRequest/RevokeAccessRequest are
# parcelled TO Google Play services (which unparcels them by
# class name), and AuthorizationResult/GoogleSignInAccount are
# parcelled back FROM Play services into this app (unparcelled
# here by class name + CREATOR). In v2.12.0 every one of
# these kept its exact name EXCEPT AuthorizationResult,
# which R8 renamed (verified in the shipped dex, and still
# renamed in the 2026-12-26 local build before this fix):
# Play services parcels the authorize() result back with
# the exact class name, this app could not unparcel it, and
# tapping Connect YouTube threw the member
# out of the app with no chooser and no error. The consumer
# rules only keep names of ReflectedParcelable classes;
# AuthorizationResult is not one, so explicit keeps plus the
# class-definition check below are required in BOTH apps
# (Admin compiles the same Live Studio sources and declares
# the same manifest components).
GOOGLE_AUTH_CLASSES = (
    "com.google.android.gms.auth.api.identity.AuthorizationRequest",
    "com.google.android.gms.auth.api.identity.AuthorizationResult",
    "com.google.android.gms.auth.api.identity.RevokeAccessRequest",
    "com.google.android.gms.auth.api.signin.GoogleSignInAccount",
    "com.google.android.gms.auth.api.signin.RevocationBoundService",
    "com.google.android.gms.auth.api.signin.internal.SignInConfiguration",
    "com.google.android.gms.auth.api.signin.internal.SignInHubActivity",
    "com.google.android.gms.common.api.GoogleApiActivity",
    "com.google.android.gms.common.api.Scope",
    "com.google.android.gms.common.api.Status",
)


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
    # Protected poll sounds (owner security order 2026-12-21):
    # only the encrypted pack ships, in both apps; plain poll
    # audio in res/raw would defeat it, so refuse to build.
    plain = [n for n in ("bcw_poll_create.ogg", "bcw_poll_vote.ogg",
                         "bcw_poll_end.ogg")
             if (SHELL / "res" / "raw" / n).is_file()]
    if plain:
        raise SystemExit(
            "plain poll sounds must not ship: " + ", ".join(plain)
            + " (run node shell/pack-poll-sounds.mjs, then remove them)")
    pack = SHELL / "sounds" / "bcw_poll_pack.bin"
    if pack.is_file():
        shutil.copy2(pack, dest / "bcw_sounds.pack")
    else:
        # Source recovery: the pack is kept in Git as base64 text.
        b64 = SHELL / "sounds" / "bcw_poll_pack.bin.b64"
        assert b64.is_file(), "bcw_poll_pack missing"
        (dest / "bcw_sounds.pack").write_bytes(
            base64.b64decode(b64.read_text()))
    # Protected dialpad tones (owner approved 2026-12-24, fixed
    # always, no Off setting): same encrypted-pack rule.
    plain_dialpad = [p.name for p in
                     (SHELL / "res" / "raw").glob("bcw_dialpad*.wav")]
    if plain_dialpad:
        raise SystemExit(
            "plain dialpad tones must not ship: "
            + ", ".join(plain_dialpad)
            + " (run node shell/pack-dialpad-tones.mjs)")
    dialpad_pack = SHELL / "sounds" / "bcw_dialpad_pack.bin"
    if dialpad_pack.is_file():
        shutil.copy2(dialpad_pack, dest / "bcw_dialpad.pack")
    else:
        b64 = SHELL / "sounds" / "bcw_dialpad_pack.bin.b64"
        assert b64.is_file(), "bcw_dialpad_pack missing"
        (dest / "bcw_dialpad.pack").write_bytes(
            base64.b64decode(b64.read_text()))
    # Protected Hold-to-talk sounds (owner approved 2026-12-26,
    # permanent): same encrypted-pack rule, in both apps (both
    # compile Voice Room and Live Studio from the shared shell).
    plain_hold = [p.name for p in
                  (SHELL / "res" / "raw").glob("bcw_hold_mic_*.wav")]
    if plain_hold:
        raise SystemExit(
            "plain hold sounds must not ship: "
            + ", ".join(plain_hold)
            + " (run node shell/pack-hold-sounds.mjs <folder>)")
    hold_pack = SHELL / "sounds" / "bcw_hold_pack.bin"
    if hold_pack.is_file():
        shutil.copy2(hold_pack, dest / "bcw_hold.pack")
    else:
        b64 = SHELL / "sounds" / "bcw_hold_pack.bin.b64"
        assert b64.is_file(), "bcw_hold_pack missing"
        (dest / "bcw_hold.pack").write_bytes(
            base64.b64decode(b64.read_text()))
    # Protected voice autoplay sounds (owner approved
    # 2026-12-29 evening, permanent): between consecutive
    # voice messages and autoplay ending, same pack rule.
    va_pack = SHELL / "sounds" / "bcw_voice_autoplay_pack.bin"
    if va_pack.is_file():
        shutil.copy2(va_pack, dest / "bcw_voice_autoplay.pack")
    else:
        b64 = SHELL / "sounds" / "bcw_voice_autoplay_pack.bin.b64"
        assert b64.is_file(), "bcw_voice_autoplay_pack missing"
        (dest / "bcw_voice_autoplay.pack").write_bytes(
            base64.b64decode(b64.read_text()))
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
# ONNX Runtime (MIT) for Kraken OCR + Cash Reader. This was
# onnxruntime-mobile 1.18.0, whose arm64 libraries have 4 KB
# ELF LOAD alignment: on a 16 KB-page Android 15/16 device
# they cannot be mapped (Android 16 falls back to page-size
# compat mode with a warning dialog; Play also requires
# 16 KB support for targetSdk 35+). The -mobile artifact
# ended at 1.18.0, so this is the full onnxruntime-android
# 1.21.1: the first release whose arm64 libraries are both
# 16 KB-aligned (1.20.0's JNI library is still 4 KB), it
# still ships armeabi-v7a, and its minSdk is 24, matching
# ours. Cost: the full runtime is much larger than -mobile
# (arm64+v7a .so about 31 MB raw / 12 MB compressed in the
# APK, against about 6.5 MB / 2.8 MB before). Pinned by
# version AND SHA-256, verified on every build like WebRTC;
# a stale 1.18.0 vendor copy is replaced, not shipped.
ORT_VERSION = "1.21.1"
ORT_AAR_SHA256 = (
    "30e594a4b9246fe3ca25768570e90f71e6d33ceb7b7dd72f92dcd7c267611d3f")
ORT_FILES = {
    "classes.jar":
        "17e9e4867d2f71260fc1fba17f6e6e448dc56a8a8f737977c102058f6043f5c6",
    "jni/arm64-v8a/libonnxruntime.so":
        "11ef853b751532dc827bd7799f557f9495e2ee7523b9b355753fc0344576bd5e",
    "jni/arm64-v8a/libonnxruntime4j_jni.so":
        "f657216254a2f88fcbd89c5e73a2f7ae5a8145d092f8700951aedba8e4a60ef2",
    "jni/armeabi-v7a/libonnxruntime.so":
        "2e55ddb9df17bba226a2b3eb4ccd7029010c7631cee93a69a00f928c0e955972",
    "jni/armeabi-v7a/libonnxruntime4j_jni.so":
        "8b53e40fc127190b18e69a524371cd4ce9b52e059354d8fe8f228a345bb8355d",
}
# Archive libraries inside File Manager only (owner
# 2026-12-22): Commons Compress (Apache-2.0, 7z/tar/gz/bz2/xz),
# XZ for Java (public domain), junrar (UnRAR licence, RAR
# extraction only). Pinned versions + SHA-256 verified below.
ARCHIVE_JARS = [
    VENDOR / "archive" / "commons-compress-1.27.1.jar",
    VENDOR / "archive" / "xz-1.10.jar",
    VENDOR / "archive" / "junrar-7.5.5.jar",
    VENDOR / "archive" / "commons-io-2.18.0.jar",
    VENDOR / "archive" / "commons-lang3-3.17.0.jar",
    VENDOR / "archive" / "commons-codec-1.17.1.jar",
]
ARCHIVE_SHA256 = {
    "commons-compress-1.27.1.jar":
        "293d80f54b536b74095dcd7ea3cf0a29bbfc3402519281332495f4420d370d16",
    "xz-1.10.jar":
        "95c63c1a55b22dd6453890a419cc1a640f790bbf7d8ae82db1e30aefefb08888",
    "junrar-7.5.5.jar":
        "e01b949687e2a5b4c68011c1702aa5d2cc8e6c458656ac2c91658b69cebb1bb3",
    "commons-io-2.18.0.jar":
        "f3ca0f8d63c40e23a56d54101c60d5edee136b42d84bfb85bc7963093109cf8b",
    "commons-lang3-3.17.0.jar":
        "6ee731df5c8e5a2976a1ca023b6bb320ea8d3539fbe64c8a1d5cb765127c33b4",
    "commons-codec-1.17.1.jar":
        "f9f6cb103f2ddc3c99a9d80ada2ae7bf0685111fd6bffccb72033d1da4e6ff23",
}
for _jar in ARCHIVE_JARS:
    _digest = hashlib.sha256(_jar.read_bytes()).hexdigest()
    if _digest != ARCHIVE_SHA256[_jar.name]:
        raise SystemExit(f"Archive vendor checksum mismatch: {_jar.name}")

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

# Firebase Messaging 26.0.3, dormant manual-init (2026-12-19):
# the library ships in BOTH apps but with no baked-in config and
# auto-init off; PushClient fetches the public config from the
# backend after login and only then initialises Firebase and
# registers for an FID. This is the exact 58-artifact dependency
# graph the research prototype built and dex-checked (full POM
# graph minus the datatransport runtime/backend telemetry chain
# and two unused Kotlin runtimes; resources only from the three
# AARs marked True: firebase-messaging, play-services-basement,
# androidx.core). Every artifact is pinned by SHA-256 and
# verified on every build; binaries are not kept in Git, they
# download once into shell/vendor/firebase/.
# (filename, url, sha256, include_resources)
FIREBASE_ARTIFACTS = (
    ("com.google.firebase-firebase-messaging-26.0.3.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-messaging/26.0.3/firebase-messaging-26.0.3.aar",
     "ba602eaf3086ec20423470d32936899e00ce18ef981bf64c658c7a6c0869a886", True),
    ("com.google.firebase-firebase-common-23.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-common/23.0.0/firebase-common-23.0.0.aar",
     "f8595dd404aa37bb4a92824ffd7b0325428432079ce4908ea3f97af1c6b33f0f", False),
    ("com.google.firebase-firebase-components-20.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-components/20.0.0/firebase-components-20.0.0.aar",
     "1a39e0a88fe34ee4c911cb10da88488c487714692cbdfacac6015ddeffa0029b", False),
    ("com.google.firebase-firebase-datatransport-21.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-datatransport/21.0.0/firebase-datatransport-21.0.0.aar",
     "72b3a3265676439b21331477653023274bce4f3fb94d8b32b6d1cb0ad335b2eb", False),
    ("com.google.firebase-firebase-encoders-18.0.0.jar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-encoders/18.0.0/firebase-encoders-18.0.0.jar",
     "2f2badbf47d46a3812084f535ad6df378392c6320376bcb846b98a8351ec0f48", False),
    ("com.google.firebase-firebase-encoders-proto-17.0.0.jar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-encoders-proto/17.0.0/firebase-encoders-proto-17.0.0.jar",
     "0ca5fbf8ecd57fca9bd31c652e0c308c708bfa7ed5abb5f13ea55f1a23ac426d", False),
    ("com.google.firebase-firebase-iid-interop-17.1.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-iid-interop/17.1.0/firebase-iid-interop-17.1.0.aar",
     "0b7c3721c84b62e70415307239ed4a7f998989084bf2833f90b9f5bea3095a05", False),
    ("com.google.firebase-firebase-installations-20.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-installations/20.0.0/firebase-installations-20.0.0.aar",
     "30b9c50a81e706bbe7fcac0f112a11cb151afd74f339b522631b8fd2b485e82e", False),
    ("com.google.firebase-firebase-installations-interop-18.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-installations-interop/18.0.0/firebase-installations-interop-18.0.0.aar",
     "fab7f3633204dd1c889a2ea419bfc1937e0e3766aae236a4b9d3c665d59765eb", False),
    ("com.google.firebase-firebase-measurement-connector-19.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-measurement-connector/19.0.0/firebase-measurement-connector-19.0.0.aar",
     "dba74d6bf94647ee397bf7afb2ab07f6fe8d13157e56785fa540a2a13ed82c99", False),
    ("com.google.firebase-firebase-annotations-18.0.0.jar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-annotations/18.0.0/firebase-annotations-18.0.0.jar",
     "cdb20e14f4f77463f6bb6d339cf95efe132a4196eb9592bf3c4dc83856e2670d", False),
    ("com.google.android.datatransport-transport-api-5.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/datatransport/transport-api/5.0.0/transport-api-5.0.0.aar",
     "a42703ad653154bbf365731b91bce5e9313d75ebdc626f1f33d5be0393cf4124", False),
    ("com.google.android.gms-play-services-base-18.9.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-base/18.9.0/play-services-base-18.9.0.aar",
     "a071d2f2b09a81182db7b10fe62f5ce24ec8646529400ff1423f9be1178c2cb5", False),
    ("com.google.android.gms-play-services-basement-18.10.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-basement/18.10.0/play-services-basement-18.10.0.aar",
     "859963500c141053043e6b02ff3065609184078d8c72799f4d162058be52fff8", True),
    ("com.google.android.gms-play-services-tasks-18.4.1.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-tasks/18.4.1/play-services-tasks-18.4.1.aar",
     "e8e3a012e50209f80ce2d988ad3b31927d20fee155d0b6538859bc0d903673d2", False),
    ("com.google.android.gms-play-services-cloud-messaging-17.4.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-cloud-messaging/17.4.0/play-services-cloud-messaging-17.4.0.aar",
     "c525314ab50fb6bb915da1dab99ea71b45fdb2aeb5ea6b857e7b9562ebbb8c85", False),
    # Google AuthorizationClient for Connect YouTube channel
    # (owner order 2026-12-25): play-services-auth 21.5.0 plus
    # its auth-base/auth-api-phone/fido companions. Existing
    # base/basement/tasks are newer than this graph requires.
    ("com.google.android.gms-play-services-auth-21.5.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-auth/21.5.0/play-services-auth-21.5.0.aar",
     "56eb2981e841f7cc9c19bd29b9708906ecadf3876c2267079c9b024dc1049ad0", False),
    ("com.google.android.gms-play-services-auth-base-18.0.10.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-auth-base/18.0.10/play-services-auth-base-18.0.10.aar",
     "d8bff2c98d239633fb550229e527779425bfb51ff04b96ac0f12d3acba0b1f42", False),
    ("com.google.android.gms-play-services-auth-api-phone-18.0.2.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-auth-api-phone/18.0.2/play-services-auth-api-phone-18.0.2.aar",
     "bfdf380e7400a9d950cba4dedc152b1bce614a87353009e851087428927cc240", False),
    ("com.google.android.gms-play-services-fido-20.0.1.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-fido/20.0.1/play-services-fido-20.0.1.aar",
     "b3526f0caedaa96c526cc4c9ba94b229dad5afe31f32f46f6cd668a03624fd42", False),
    ("com.google.android.gms-play-services-stats-17.0.2.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-stats/17.0.2/play-services-stats-17.0.2.aar",
     "dd4314a53f49a378ec146103d36232b96c75454d29526336ccbdf132941764d3", False),
    ("androidx.core-core-1.9.0.aar", "https://dl.google.com/dl/android/maven2/androidx/core/core/1.9.0/core-1.9.0.aar",
     "8bda3ee3a88887d54f6679fb6b6cd788629f73234ac91c8bbed924e721ec85b8", True),
    ("androidx.collection-collection-1.1.0.jar", "https://dl.google.com/dl/android/maven2/androidx/collection/collection/1.1.0/collection-1.1.0.jar",
     "632a0e5407461de774409352940e292a291037724207a787820c77daf7d33b72", False),
    ("androidx.concurrent-concurrent-futures-1.1.0.jar", "https://dl.google.com/dl/android/maven2/androidx/concurrent/concurrent-futures/1.1.0/concurrent-futures-1.1.0.jar",
     "0ce067c514a0d1049d1bebdf709e344ed3266fe9744275682937cdcb13334e9e", False),
    ("androidx.annotation-annotation-jvm-1.8.1.jar", "https://dl.google.com/dl/android/maven2/androidx/annotation/annotation-jvm/1.8.1/annotation-jvm-1.8.1.jar",
     "9aab326d9492800991854360ac248f493ce7f7c3183519309b78ace9e240f6f6", False),
    ("androidx.annotation-annotation-experimental-1.3.0.aar", "https://dl.google.com/dl/android/maven2/androidx/annotation/annotation-experimental/1.3.0/annotation-experimental-1.3.0.aar",
     "abfd29c8556e5bd0325a9f769ab9e9d154ff4a5515c476cdd5a2a8285b1b19dc", False),
    ("androidx.datastore-datastore-preferences-android-1.1.7.aar", "https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-preferences-android/1.1.7/datastore-preferences-android-1.1.7.aar",
     "1b3d703abc765b60517334b04c5b520e6e25168a2f2d73d5b0cd975d20054f8d", False),
    ("androidx.datastore-datastore-android-1.1.7.aar", "https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-android/1.1.7/datastore-android-1.1.7.aar",
     "26c12c6417e7e4cfd36386aa8cc2b9839fe87a6792f820805827bde4d27f9e6e", False),
    ("androidx.datastore-datastore-core-android-1.1.7.aar", "https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-core-android/1.1.7/datastore-core-android-1.1.7.aar",
     "adca1d7cde73406fcca2a0eeabac63459adc9d1fe201b79ba08711fa2e331984", False),
    ("androidx.datastore-datastore-preferences-core-android-1.1.7.aar", "https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-preferences-core-android/1.1.7/datastore-preferences-core-android-1.1.7.aar",
     "31cebf4444b1df57876e695109a0a63c9a93ff05df503d27a3927b86af0cfac0", False),
    ("androidx.datastore-datastore-preferences-proto-1.1.7.jar", "https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-preferences-proto/1.1.7/datastore-preferences-proto-1.1.7.jar",
     "63686a612f39b8ca603bebe3376d55fb6c9ee28a4a5173efa49c89cbcca8a127", False),
    ("androidx.datastore-datastore-preferences-external-protobuf-1.1.7.jar", "https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-preferences-external-protobuf/1.1.7/datastore-preferences-external-protobuf-1.1.7.jar",
     "fcb3f373cf743426c85ebb0d3cc644aefaf26f39b7fa55bb90238d41b689eca7", False),
    ("androidx.datastore-datastore-core-okio-jvm-1.1.7.jar", "https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-core-okio-jvm/1.1.7/datastore-core-okio-jvm-1.1.7.jar",
     "291506b4fce398249793e327207635bd4df25181d9539808d7181a4abd0875f5", False),
    ("com.squareup.okio-okio-jvm-3.4.0.jar", "https://repo1.maven.org/maven2/com/squareup/okio/okio-jvm/3.4.0/okio-jvm-3.4.0.jar",
     "0139ec7a506dbbd54cad62291b019cb850534be097c8c66c1000d5fbe8edef3e", False),
    ("org.jetbrains.kotlin-kotlin-stdlib-2.1.21.jar", "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.1.21/kotlin-stdlib-2.1.21.jar",
     "263bdc679e1f62012db7b091796279b6d71cf36f4797a98ff1ace05835f201c8", False),
    ("org.jetbrains.kotlinx-kotlinx-coroutines-core-jvm-1.10.2.jar", "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.2/kotlinx-coroutines-core-jvm-1.10.2.jar",
     "5ca175b38df331fd64155b35cd8cae1251fa9ee369709b36d42e0a288ccce3fd", False),
    ("org.jetbrains.kotlinx-kotlinx-coroutines-android-1.10.2.jar", "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-android/1.10.2/kotlinx-coroutines-android-1.10.2.jar",
     "e713f1f874244115a07571065cffa0f24f5e78300e9720fea16de3af1d75fd41", False),
    ("org.jetbrains.kotlinx-kotlinx-coroutines-play-services-1.10.2.jar", "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-play-services/1.10.2/kotlinx-coroutines-play-services-1.10.2.jar",
     "a84469d683cffc4427270b7144c62047d2a71ece703e063a4880c8dcc42caf72", False),
    ("androidx.fragment-fragment-1.1.0.aar", "https://dl.google.com/dl/android/maven2/androidx/fragment/fragment/1.1.0/fragment-1.1.0.aar",
     "a14c8b8f2153f128e800fbd266a6beab1c283982a29ec570d2cc05d307d81496", False),
    ("androidx.activity-activity-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/activity/activity/1.0.0/activity-1.0.0.aar",
     "d1bc9842455c2e534415d88c44df4d52413b478db9093a1ba36324f705f44c3d", False),
    ("androidx.versionedparcelable-versionedparcelable-1.1.1.aar", "https://dl.google.com/dl/android/maven2/androidx/versionedparcelable/versionedparcelable/1.1.1/versionedparcelable-1.1.1.aar",
     "57e8d93260d18d5b9007c9eed3c64ad159de90c8609ebfc74a347cbd514535a4", False),
    ("androidx.lifecycle-lifecycle-runtime-2.3.1.aar", "https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-runtime/2.3.1/lifecycle-runtime-2.3.1.aar",
     "dd294f4a689c71ff877fd41f3b67a3a62f7760d44ce420e6130f1fc3569d8f00", False),
    ("androidx.lifecycle-lifecycle-common-2.3.1.jar", "https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-common/2.3.1/lifecycle-common-2.3.1.jar",
     "15848fb56db32f4c7cdc72b324003183d52a4884d6bf09be708ac7f587d139b5", False),
    ("androidx.lifecycle-lifecycle-livedata-2.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-livedata/2.0.0/lifecycle-livedata-2.0.0.aar",
     "c82609ced8c498f0a701a30fb6771bb7480860daee84d82e0a81ee86edf7ba39", False),
    ("androidx.lifecycle-lifecycle-livedata-core-2.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-livedata-core/2.0.0/lifecycle-livedata-core-2.0.0.aar",
     "fde334ec7e22744c0f5bfe7caf1a84c9d717327044400577bdf9bd921ec4f7bc", False),
    ("androidx.lifecycle-lifecycle-viewmodel-2.1.0.aar", "https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-viewmodel/2.1.0/lifecycle-viewmodel-2.1.0.aar",
     "ba55fb7ac1b2828d5327cda8acf7085d990b2b4c43ef336caa67686249b8523d", False),
    ("androidx.arch.core-core-common-2.1.0.jar", "https://dl.google.com/dl/android/maven2/androidx/arch/core/core-common/2.1.0/core-common-2.1.0.jar",
     "fe1237bf029d063e7f29fe39aeaf73ef74c8b0a3658486fc29d3c54326653889", False),
    ("androidx.arch.core-core-runtime-2.1.0.aar", "https://dl.google.com/dl/android/maven2/androidx/arch/core/core-runtime/2.1.0/core-runtime-2.1.0.aar",
     "dd77615bd3dd275afb11b62df25bae46b10b4a117cd37943af45bdcbf8755852", False),
    ("androidx.loader-loader-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/loader/loader/1.0.0/loader-1.0.0.aar",
     "11f735cb3b55c458d470bed9e25254375b518b4b1bad6926783a7026db0f5025", False),
    ("androidx.savedstate-savedstate-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/savedstate/savedstate/1.0.0/savedstate-1.0.0.aar",
     "2510a5619c37579c9ce1a04574faaf323cd0ffe2fc4e20fa8f8f01e5bb402e83", False),
    ("androidx.viewpager-viewpager-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/viewpager/viewpager/1.0.0/viewpager-1.0.0.aar",
     "147af4e14a1984010d8f155e5e19d781f03c1d70dfed02a8e0d18428b8fc8682", False),
    ("androidx.customview-customview-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/customview/customview/1.0.0/customview-1.0.0.aar",
     "20e5b8f6526a34595a604f56718da81167c0b40a7a94a57daa355663f2594df2", False),
    ("androidx.documentfile-documentfile-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/documentfile/documentfile/1.0.0/documentfile-1.0.0.aar",
     "865a061ef2fad16522f8433536b8d47208c46ff7c7745197dfa1eeb481869487", False),
    ("androidx.print-print-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/print/print/1.0.0/print-1.0.0.aar",
     "1d5c7f3135a1bba661fc373fd72e11eb0a4adbb3396787826dd8e4190d5d9edd", False),
    ("androidx.localbroadcastmanager-localbroadcastmanager-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/localbroadcastmanager/localbroadcastmanager/1.0.0/localbroadcastmanager-1.0.0.aar",
     "e71c328ceef5c4a7d76f2d86df1b65d65fe2acf868b1a4efd84a3f34336186d8", False),
    ("androidx.legacy-legacy-support-core-utils-1.0.0.aar", "https://dl.google.com/dl/android/maven2/androidx/legacy/legacy-support-core-utils/1.0.0/legacy-support-core-utils-1.0.0.aar",
     "a7edcf01d5b52b3034073027bc4775b78a4764bb6202bb91d61c829add8dd1c7", False),
    ("com.google.guava-listenablefuture-1.0.jar", "https://repo1.maven.org/maven2/com/google/guava/listenablefuture/1.0/listenablefuture-1.0.jar",
     "e4ad7607e5c0477c6f890ef26a49cb8d1bb4dffb650bab4502afee64644e3069", False),
    ("javax.inject-javax.inject-1.jar", "https://repo1.maven.org/maven2/javax/inject/javax.inject/1/javax.inject-1.jar",
     "91c77044a50c481636c32d916fd89c9118a72195390452c81065080f957de7ff", False),
)
FIREBASE_DIR = VENDOR / "firebase"

# BCW Player own engine (owner 2026-12-22): AndroidX Media3
# ExoPlayer 1.8.0 (Apache-2.0) extractors/renderers, so
# containers are detected by content and many more types play
# than the phone MediaPlayer alone. FFmpeg decoder extension
# is NOT included: Google does not publish it as an AAR, it
# must be built from FFmpeg source (LGPL) with the NDK, so
# codecs the phone itself cannot decode (some AC3/DTS/HEVC
# variants) may still fail honestly. Pinned + SHA-256.
# Media Editor (owner order 2026-12-26) adds Media3
# Transformer + Effect + Muxer 1.8.0 (Apache-2.0, same
# version train; ~719 KB of AARs, no native libraries, so
# no ABI or 16 KB alignment impact, minSdk 21 < 24, fully
# offline). Their only extra dependency,
# androidx.concurrent:concurrent-futures, is already in the
# Firebase vendor set (1.1.0; Transformer uses only
# CallbackToFutureAdapter from it). Effect loads its GLSL
# shaders from assets/shaders/, so prepare_media3 also
# collects asset dirs and the public build packages them.
# Admin stays light (owner decision 2026-12-22): the Media3
# jars are on Admin's javac classpath ONLY, because the
# shared MediaEditors.java references Transformer; they are
# not R8 inputs, resources or assets in Admin, so the Admin
# APK does not grow and never loads them (tools and
# Share/Open are public-app only, and MediaEditors guards
# the Transformer path with ApiClient.isAdmin()).
MEDIA3_ARTIFACTS = (
    ("media3-exoplayer-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer/1.8.0/media3-exoplayer-1.8.0.aar", "606275b20c57e5991834470457a23576ffd0e92db5bfa2a4562ac1782d2166fb", True),
    ("media3-common-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-common/1.8.0/media3-common-1.8.0.aar", "001efb6ce0d21965a32c17b9c5be317c07c8722fb680601b19906f64064536b2", False),
    ("media3-extractor-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-extractor/1.8.0/media3-extractor-1.8.0.aar", "778312cd8a9975debd50c86a20ae4ed7b0770ff43e9b72acfb6664b6ed36d3ae", False),
    ("media3-decoder-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-decoder/1.8.0/media3-decoder-1.8.0.aar", "ffa96597c2418de39d6b24975c788d3aa4bdab00fb89e6b5b22aef2a49a919e8", False),
    ("media3-datasource-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-datasource/1.8.0/media3-datasource-1.8.0.aar", "9bb676ab1f259b822b30f00755879c6111d7e88466622f9041d588fc7aeb6915", False),
    ("media3-container-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-container/1.8.0/media3-container-1.8.0.aar", "3860a15aa5b2a2baf2dcde38c3b638a384a84daf4855ac47867714c9dac0368d", False),
    ("media3-database-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-database/1.8.0/media3-database-1.8.0.aar", "13bf4ccce6bc9e8ef8e04a62e90fa6c1589b89bee8633f0db9f61ae2c23f6ef6", False),
    ("exifinterface-1.3.6.aar", "https://dl.google.com/dl/android/maven2/androidx/exifinterface/exifinterface/1.3.6/exifinterface-1.3.6.aar", "1804105e9e05fdd8f760413bad5de498c381aa329f4f9d94c851bc891ac654c6", False),
    ("guava-33.3.1-android.jar", "https://repo1.maven.org/maven2/com/google/guava/guava/33.3.1-android/guava-33.3.1-android.jar", "2c3e41d1b380f2044d257947a3aa82dabf3ae4b978622745254aa18b6cf89ab0", False),
    ("annotation-jvm-1.6.0.jar", "https://dl.google.com/dl/android/maven2/androidx/annotation/annotation-jvm/1.6.0/annotation-jvm-1.6.0.jar", "60b10b5ef5769b79570172e015b8159405c92f034ba88b9391a977589c9deb4e", False),
    ("collection-1.2.0.jar", "https://dl.google.com/dl/android/maven2/androidx/collection/collection/1.2.0/collection-1.2.0.jar", "16d77e8c443fa55fe9a6074d00445d520ca5c9f913cefdbf4828356255214e42", False),
    ("media3-transformer-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-transformer/1.8.0/media3-transformer-1.8.0.aar", "168e18968ee4ef576c2e29d9cb507cff6f1b38d021c4513220a9b9eac51c404d", False),
    ("media3-effect-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-effect/1.8.0/media3-effect-1.8.0.aar", "36d99f1df6697e6edf918a9affd8e03fe09f5e4665d2307263c832cc8287855d", False),
    ("media3-muxer-1.8.0.aar", "https://dl.google.com/dl/android/maven2/androidx/media3/media3-muxer/1.8.0/media3-muxer-1.8.0.aar", "19a50447e487e84b34a8c77f7ee7be04f0e0a3b63ff62b5c2df2e0da720c479b", False),
)
MEDIA3_DIR = VENDOR / "media3"

def ensure_media3():
    MEDIA3_DIR.mkdir(parents=True, exist_ok=True)
    for filename, url, want, _res in MEDIA3_ARTIFACTS:
        dest = MEDIA3_DIR / filename
        if dest.is_file() and _sha256(dest) == want:
            continue
        print("Downloading Media3 vendor file:", filename)
        tmp = dest.with_suffix(dest.suffix + ".part")
        with urllib.request.urlopen(url, timeout=120) as response, \
                open(tmp, "wb") as out:
            shutil.copyfileobj(response, out)
        got = _sha256(tmp)
        if got != want:
            tmp.unlink()
            raise SystemExit(
                f"Media3 vendor checksum mismatch: {filename}")
        tmp.replace(dest)

def prepare_media3(work):
    jars, res_dirs, rules, assets_dirs = [], [], [], []
    for filename, _url, _sha, include_res in MEDIA3_ARTIFACTS:
        path = MEDIA3_DIR / filename
        if filename.endswith(".jar"):
            jars.append(path)
            continue
        extracted = work / "media3" / filename[:-4]
        extracted.mkdir(parents=True)
        with zipfile.ZipFile(path) as z:
            z.extractall(extracted)
        classes = extracted / "classes.jar"
        if classes.is_file():
            jars.append(classes)
        if include_res and (extracted / "res").is_dir():
            res_dirs.append(extracted / "res")
        # Media3 Effect shaders live in the AAR assets and are
        # loaded from assets/shaders/ at runtime; without them
        # every video effect export fails on the phone.
        if (extracted / "assets").is_dir():
            assets_dirs.append(extracted / "assets")
        proguard = extracted / "proguard.txt"
        if proguard.is_file():
            rules.append(proguard.read_text())
    return dict(jars=jars, res_dirs=res_dirs, rules=rules,
                assets_dirs=assets_dirs)

# Face guidance (owner decision 2026-12-26, local hold):
# Google ML Kit bundled face detection 16.1.7
# (com.google.mlkit:face-detection, ML Kit Terms of
# Service, not open source; the owner accepted about
# 6 MB growth). Bundled = the model ships inside the
# APK (assets/models_bundled/ + libface_detector_v2_jni.so
# for arm64-v8a and armeabi-v7a only; x86/x86_64 stay out,
# as with WebRTC/libVLC), so guidance works fully offline
# with no Play Services model download. Detection itself
# is on-device; ML Kit still sends Google technical
# usage/performance metrics, which the camera screen and
# the Urdu Media Editor guide disclose to members.
# Only the artifacts NOT already in the Firebase/Media3
# vendor sets are listed here: the shared graph
# (play-services base/basement/tasks, firebase-components,
# firebase-encoders, transport-api 5.0.0, androidx core/
# lifecycle/exifinterface/annotation, kotlin-stdlib,
# javax.inject) is already pinned above at versions newer
# than ML Kit's POM asks for, exactly as Gradle's
# newest-wins resolution would pick in this app.
# transport-runtime/backend-cct are therefore 5.0.0 (the
# pair firebase-datatransport 21.0.0 resolves to), not
# ML Kit's older 2.2.6/2.3.3, and firebase-encoders-json
# is 19.0.0 for the same reason. ML Kit common's POM also
# lists appcompat 1.6.1, but no class in any artifact
# below references appcompat (checked 2026-12-26), so it
# is not shipped; if a future ML Kit version references
# it, the R8/dex checks and phone test must catch that.
# Admin stays light: ML Kit jars are on Admin's javac
# classpath ONLY (shared MediaCapture.java references
# them); no ML Kit code, assets, native library or
# manifest component ships in Admin, and MediaCapture
# guards the ML Kit path with ApiClient.isAdmin(),
# falling back to framework face detection there.
MLKIT_ARTIFACTS = (
    ("face-detection-16.1.7.aar", "https://dl.google.com/dl/android/maven2/com/google/mlkit/face-detection/16.1.7/face-detection-16.1.7.aar", "3d8556a418b5474598d7f747f8e235de8f5da23ae529e3b0a2d8d4dbe83f6ded"),
    ("common-18.11.0.aar", "https://dl.google.com/dl/android/maven2/com/google/mlkit/common/18.11.0/common-18.11.0.aar", "66408a08dbb2465687ff5dd0c8f6410b56549ce3ecf449d9096f3712282131d0"),
    ("vision-common-17.2.0.aar", "https://dl.google.com/dl/android/maven2/com/google/mlkit/vision-common/17.2.0/vision-common-17.2.0.aar", "82d48b74656e60e320dda24b7997b409200aeaa6671567d1a992907b8cdb8f0e"),
    ("vision-interfaces-16.1.0.aar", "https://dl.google.com/dl/android/maven2/com/google/mlkit/vision-interfaces/16.1.0/vision-interfaces-16.1.0.aar", "396c13dc49fc689981042203ff1174cd13ee94d6a096691d2fb22d952764cf0b"),
    ("play-services-mlkit-face-detection-17.1.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/gms/play-services-mlkit-face-detection/17.1.0/play-services-mlkit-face-detection-17.1.0.aar", "cb9f8b51d5ed7f28fb72601590f9021a5c4b9adf799b62b2045fe3868d707d5e"),
    ("image-1.0.0-beta1.aar", "https://dl.google.com/dl/android/maven2/com/google/android/odml/image/1.0.0-beta1/image-1.0.0-beta1.aar", "2e71aa31f83a9415277f119de67195726f07d1760e9542c111778c320e3aa1f2"),
    ("firebase-encoders-json-19.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-encoders-json/19.0.0/firebase-encoders-json-19.0.0.aar", "f72d65dfd4a6f3850ac93cacf720433adbe932179884455fa7c5dd5db5a475c4"),
    ("transport-runtime-5.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/datatransport/transport-runtime/5.0.0/transport-runtime-5.0.0.aar", "88f7db549974ddb062d039c909d60955ae8f39c3b54d0fa97021274a948dad1c"),
    ("transport-backend-cct-5.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/datatransport/transport-backend-cct/5.0.0/transport-backend-cct-5.0.0.aar", "0213d2ad87cc1e3b717f6502681fe9c43273a5d9bb5353a5a21c8df404e32d37"),
)
MLKIT_DIR = VENDOR / "mlkit"

def ensure_mlkit():
    MLKIT_DIR.mkdir(parents=True, exist_ok=True)
    for filename, url, want in MLKIT_ARTIFACTS:
        dest = MLKIT_DIR / filename
        if dest.is_file() and _sha256(dest) == want:
            continue
        print("Downloading ML Kit vendor file:", filename)
        tmp = dest.with_suffix(dest.suffix + ".part")
        with urllib.request.urlopen(url, timeout=180) as response, \
                open(tmp, "wb") as out:
            shutil.copyfileobj(response, out)
        got = _sha256(tmp)
        if got != want:
            tmp.unlink()
            raise SystemExit(
                f"ML Kit vendor checksum mismatch: {filename}")
        tmp.replace(dest)

def prepare_mlkit(work):
    """Extract the verified ML Kit artifacts for one build:
    classes.jar list for javac/R8, consumer R8 rules, the
    bundled model assets (assets/models_bundled/, loaded
    by ML Kit at runtime) and the face detector native
    library for the two ABIs the apps ship."""
    jars, rules, assets_dirs = [], [], []
    native_sos = {}
    for filename, _url, _sha in MLKIT_ARTIFACTS:
        path = MLKIT_DIR / filename
        extracted = work / "mlkit" / filename[:-4]
        extracted.mkdir(parents=True)
        with zipfile.ZipFile(path) as z:
            z.extractall(extracted)
        classes = extracted / "classes.jar"
        if classes.is_file():
            jars.append(classes)
        if (extracted / "assets").is_dir():
            assets_dirs.append(extracted / "assets")
        proguard = extracted / "proguard.txt"
        if proguard.is_file():
            rules.append(proguard.read_text())
        if filename.startswith("face-detection-"):
            for abi in ("arm64-v8a", "armeabi-v7a"):
                so = (extracted / "jni" / abi
                      / "libface_detector_v2_jni.so")
                assert so.is_file(), f"ML Kit .so missing: {so}"
                native_sos[abi] = so
    assert len(native_sos) == 2, native_sos
    assert assets_dirs, "ML Kit bundled model assets missing"
    return dict(jars=jars, rules=rules,
                assets_dirs=assets_dirs, native_sos=native_sos)

# Firebase Crashlytics 21.1.1 (owner order 2026-12-26,
# local hold): automatic crash reports to the owner's own
# Firebase console, no member action, no notification to
# tap. This version train matches the pinned Firebase
# graph exactly (firebase-common 23.0.0, components
# 20.0.0, encoders 18.0.0, encoders-json 19.0.0,
# installations 20.0.0, play-services-tasks 18.4.1,
# kotlin-stdlib 2.1.21, datatransport 5.0.0), so only the
# artifacts NOT already pinned are listed here, plus the
# three shared ones (encoders-json, transport-runtime,
# transport-backend-cct) that the ML Kit set also lists:
# Crashlytics ships in BOTH apps while ML Kit is public
# only, so build() drops those three from the ML Kit jars
# and takes them from here for both apps, avoiding
# duplicate classes in the public dex. Two pinned versions
# are older than Crashlytics' POM asks for and were
# checked member-by-member on 2026-12-26 instead of
# upgrading working push code: firebase-measurement-
# connector stays 19.0.0 (Crashlytics calls only
# logEvent/registerAnalyticsConnectorListener, both
# present) and the DataStore train stays 1.1.7 (Sessions
# calls MultiProcessDataStoreFactory.create(Serializer,
# ReplaceFileCorruptionHandler, List, CoroutineScope,
# Function0), present with that exact signature).
# Sessions also needs kotlinx-serialization json+core
# 1.8.1. No NDK/native crash reporting: Java/Kotlin
# crashes and ANRs only, native .so crashes are not
# captured (documented limit). The Crashlytics AAR also
# carries libs/scotty-minified.jar (its upload client),
# which prepare_crashlytics includes.
# Crashlytics refuses to start without a per-build
# mapping_file_id string resource (the Gradle plugin
# normally generates it), so build() generates a fresh
# UUID resource for every build and saves that build's
# R8 mapping.txt beside it under hidden_files/
# crashlytics-mappings/ for the Firebase CLI upload
# (see docs/GUIDEBOOK-UR.md, Crashlytics section).
CRASHLYTICS_ARTIFACTS = (
    ("firebase-crashlytics-21.1.1.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-crashlytics/21.1.1/firebase-crashlytics-21.1.1.aar", "ea98c267072b6a4477879c3a45b80d8fbfae76081e86cdc0152f64f44d3bdc6a"),
    ("firebase-sessions-4.0.3.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-sessions/4.0.3/firebase-sessions-4.0.3.aar", "48456ca61e2bf1b72ef7fa9247d27c51afe1a742a85a474e58a73aff6ac3b407"),
    ("firebase-config-interop-17.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-config-interop/17.0.0/firebase-config-interop-17.0.0.aar", "18ad9f2617660ce6effc4e872dc39c4751a438ca91bd28cd8ee507db9a064df1"),
    ("firebase-encoders-json-19.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-encoders-json/19.0.0/firebase-encoders-json-19.0.0.aar", "f72d65dfd4a6f3850ac93cacf720433adbe932179884455fa7c5dd5db5a475c4"),
    ("transport-runtime-5.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/datatransport/transport-runtime/5.0.0/transport-runtime-5.0.0.aar", "88f7db549974ddb062d039c909d60955ae8f39c3b54d0fa97021274a948dad1c"),
    ("transport-backend-cct-5.0.0.aar", "https://dl.google.com/dl/android/maven2/com/google/android/datatransport/transport-backend-cct/5.0.0/transport-backend-cct-5.0.0.aar", "0213d2ad87cc1e3b717f6502681fe9c43273a5d9bb5353a5a21c8df404e32d37"),
    ("kotlinx-serialization-json-jvm-1.8.1.jar", "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.8.1/kotlinx-serialization-json-jvm-1.8.1.jar", "8769e5647557e3700919c32d508f5c5dad53c5d8234cd10846354fbcff14aa24"),
    ("kotlinx-serialization-core-jvm-1.8.1.jar", "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.8.1/kotlinx-serialization-core-jvm-1.8.1.jar", "3565b6d4d789bf70683c45566944287fc1d8dc75c23d98bd87d01059cc76f2b3"),
)
CRASHLYTICS_DIR = VENDOR / "crashlytics"

def ensure_crashlytics():
    CRASHLYTICS_DIR.mkdir(parents=True, exist_ok=True)
    for filename, url, want in CRASHLYTICS_ARTIFACTS:
        dest = CRASHLYTICS_DIR / filename
        if dest.is_file() and _sha256(dest) == want:
            continue
        print("Downloading Crashlytics vendor file:", filename)
        tmp = dest.with_suffix(dest.suffix + ".part")
        with urllib.request.urlopen(url, timeout=180) as response, \
                open(tmp, "wb") as out:
            shutil.copyfileobj(response, out)
        got = _sha256(tmp)
        if got != want:
            tmp.unlink()
            raise SystemExit(
                f"Crashlytics vendor checksum mismatch: {filename}")
        tmp.replace(dest)

def prepare_crashlytics(work):
    """Extract the verified Crashlytics artifacts for one
    build: classes.jar plus any libs/*.jar inside an AAR
    (Crashlytics' scotty upload client), and consumer R8
    rules from proguard.txt and jar-embedded
    META-INF/com.android.tools/proguard/*.pro
    (kotlinx-serialization). Ships in BOTH apps."""
    jars, rules = [], []
    for filename, _url, _sha in CRASHLYTICS_ARTIFACTS:
        path = CRASHLYTICS_DIR / filename
        if filename.endswith(".jar"):
            jars.append(path)
            with zipfile.ZipFile(path) as z:
                for name in z.namelist():
                    if (name.startswith(
                            "META-INF/com.android.tools/proguard/")
                            and name.endswith(".pro")):
                        rules.append(z.read(name).decode())
            continue
        extracted = work / "crashlytics" / filename[:-4]
        extracted.mkdir(parents=True)
        with zipfile.ZipFile(path) as z:
            z.extractall(extracted)
        classes = extracted / "classes.jar"
        if classes.is_file():
            jars.append(classes)
        libs = extracted / "libs"
        if libs.is_dir():
            jars += sorted(libs.glob("*.jar"))
        proguard = extracted / "proguard.txt"
        if proguard.is_file():
            rules.append(proguard.read_text())
    return dict(jars=jars, rules=rules)

# BCW Player strong engine: libVLC 3.6.4 (VideoLAN, LGPL),
# official Maven Central AAR, pinned + SHA-256 verified.
# Only arm64-v8a + armeabi-v7a native libraries ship; x86,
# lua scripts and HRTF assets stay out (clean, no bloat).
LIBVLC_VERSION = "3.6.4"
LIBVLC_AAR_SHA256 = (
    "98ff4a69f2e022fbeed020d1b1a5ae12789132678bdb837ec3d9da29dda2f7c5")
LIBVLC_FILES = (
    "classes.jar",
    "jni/arm64-v8a/libvlc.so",
    "jni/arm64-v8a/libvlcjni.so",
    "jni/arm64-v8a/libc++_shared.so",
    "jni/armeabi-v7a/libvlc.so",
    "jni/armeabi-v7a/libvlcjni.so",
    "jni/armeabi-v7a/libc++_shared.so",
)
LIBVLC_DIR = VENDOR / "libvlc"
LIBVLC_JAR = LIBVLC_DIR / "classes.jar"

def ensure_libvlc():
    if all((LIBVLC_DIR / name).is_file()
            for name in LIBVLC_FILES):
        return
    print("Downloading libVLC vendor files (one time)...")
    LIBVLC_DIR.mkdir(parents=True, exist_ok=True)
    aar = LIBVLC_DIR / f"libvlc-all-{LIBVLC_VERSION}.aar"
    urllib.request.urlretrieve(
        "https://repo1.maven.org/maven2/org/videolan/android/"
        f"libvlc-all/{LIBVLC_VERSION}/"
        f"libvlc-all-{LIBVLC_VERSION}.aar", aar)
    got = _sha256(aar)
    if got != LIBVLC_AAR_SHA256:
        aar.unlink()
        raise SystemExit(
            "libVLC AAR checksum mismatch:\n"
            f"  expected {LIBVLC_AAR_SHA256}\n  got      {got}")
    with zipfile.ZipFile(aar) as z:
        for name in LIBVLC_FILES:
            dest = LIBVLC_DIR / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(z.read(name))
    aar.unlink()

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

def ensure_firebase():
    """Download (once) and SHA-256-verify all 58 pinned Firebase/Auth
    Messaging artifacts. Verification runs on every build, so a
    changed or corrupted binary fails instead of shipping; a
    missing/corrupt file is re-downloaded once and re-verified."""
    assert len(FIREBASE_ARTIFACTS) == 58
    FIREBASE_DIR.mkdir(parents=True, exist_ok=True)
    for filename, url, want, _res in FIREBASE_ARTIFACTS:
        dest = FIREBASE_DIR / filename
        if dest.is_file() and _sha256(dest) == want:
            continue
        print("Downloading Firebase vendor file:", filename)
        tmp = dest.with_suffix(dest.suffix + ".part")
        with urllib.request.urlopen(url, timeout=120) as response, \
                open(tmp, "wb") as out:
            shutil.copyfileobj(response, out)
        got = _sha256(tmp)
        if got != want:
            tmp.unlink()
            raise SystemExit(
                f"Firebase vendor checksum mismatch: {filename}\n"
                f"  expected {want}\n  got      {got}")
        tmp.replace(dest)

def prepare_firebase(work):
    """Extract the verified artifacts for one build: classes.jar
    list for javac/R8, the 3 resource dirs, consumer R8 rules,
    and the DataStore native libraries (arm64 + armv7 only)."""
    jars, res_dirs, rules = [], [], []
    datastore_sos = {}
    for filename, _url, _sha, include_res in FIREBASE_ARTIFACTS:
        path = FIREBASE_DIR / filename
        if filename.endswith(".jar"):
            jars.append(path)
            with zipfile.ZipFile(path) as z:
                for name in z.namelist():
                    if name == ("META-INF/com.android.tools/"
                                "proguard/coroutines.pro"):
                        rules.append(z.read(name).decode())
            continue
        extracted = work / "firebase" / filename[:-4]
        extracted.mkdir(parents=True)
        with zipfile.ZipFile(path) as z:
            z.extractall(extracted)
        classes = extracted / "classes.jar"
        if classes.is_file():
            jars.append(classes)
        if include_res and (extracted / "res").is_dir():
            res_dirs.append(extracted / "res")
        proguard = extracted / "proguard.txt"
        if proguard.is_file():
            rules.append(proguard.read_text())
        if filename.startswith("androidx.datastore-"
                               "datastore-core-android-"):
            for abi in ("arm64-v8a", "armeabi-v7a"):
                so = (extracted / "jni" / abi
                      / "libdatastore_shared_counter.so")
                assert so.is_file(), f"DataStore .so missing: {so}"
                datastore_sos[abi] = so
    assert len(res_dirs) == 3, res_dirs
    assert len(datastore_sos) == 2, datastore_sos
    return dict(jars=jars, res_dirs=res_dirs, rules=rules,
                datastore_sos=datastore_sos)

def ensure_onnxruntime():
    """Download (once) and SHA-256-verify the pinned ONNX
    Runtime files. Unlike a plain existence check, a stale
    copy from an older version (the 4 KB-aligned 1.18.0
    -mobile build) fails the hash check and is replaced."""
    root = VENDOR / "onnxruntime"
    if all((root / name).is_file()
           and _sha256(root / name) == want
           for name, want in ORT_FILES.items()):
        return
    print("Downloading ONNX Runtime vendor files (one time)...")
    aar = VENDOR / f"onnxruntime-android-{ORT_VERSION}.aar"
    aar.parent.mkdir(parents=True, exist_ok=True)
    urllib.request.urlretrieve(
        "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/"
        f"onnxruntime-android/{ORT_VERSION}/"
        f"onnxruntime-android-{ORT_VERSION}.aar", aar)
    got = _sha256(aar)
    if got != ORT_AAR_SHA256:
        aar.unlink()
        raise SystemExit(
            "ONNX Runtime AAR checksum mismatch:\n"
            f"  expected {ORT_AAR_SHA256}\n  got      {got}")
    with zipfile.ZipFile(aar) as z:
        for name in ORT_FILES:
            dest = root / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(z.read(name))
    aar.unlink()
    ensure_onnxruntime()  # verify the extracted files too

def ensure_vendor():
    """OCR engine (Tesseract4Android AAR, free/open source) and Urdu+
    English tessdata_fast models. Binary files are not kept in Git;
    download them once into shell/vendor/ when missing. ONNX
    Runtime is ensure_onnxruntime() above, pinned and verified."""
    if TESS_JAR.is_file() and (VENDOR / "tessdata" / "urd.traineddata").is_file():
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
def ensure_sounds():
    raw = SHELL / "res" / "raw"
    needed = {
        "generate-notification-sounds.py": ["bcw_sound_signature_rise.ogg"],
        "generate-ocr-sounds.py": ["bcw_ocr_start.wav",
            "bcw_ocr_loop.wav", "bcw_ocr_finish.wav"],
    }
    for script, names in needed.items():
        if not all((raw / name).is_file() for name in names):
            run([sys.executable, SHELL / script])

def ensure_raw_sounds():
    """Exact BCW sounds are kept as base64 text beside the raw
    resources (snapshot pushes are UTF-8 only); materialise the
    identical .wav bytes before aapt2 compiles resources."""
    raw = SHELL / "res" / "raw"
    for encoded in sorted((SHELL / "sounds").glob("*.wav.b64")):
        target = raw / encoded.name[:-4]
        data = base64.b64decode(encoded.read_text())
        if not target.is_file() or target.read_bytes() != data:
            target.write_bytes(data)

def ensure_brand_assets():
    """BCW logo assets are kept as base64 text (snapshot pushes are
    UTF-8 only); materialise the identical image bytes before aapt2
    compiles resources. Held design prepared 2026-12-21 for the
    next combined tester update; building does not publish it."""
    targets = {
        "bcw_logo_full.webp": SHELL / "res" / "drawable-nodpi" / "bcw_logo_full.webp",
        "bcw_logo_mark.webp": SHELL / "res" / "drawable-nodpi" / "bcw_logo_mark.webp",
        "ic_launcher_legacy.png": SHELL / "res" / "mipmap-nodpi" / "ic_launcher.png",
    }
    for name, target in targets.items():
        encoded = SHELL / "brand" / (name + ".b64")
        assert encoded.is_file(), "BCW logo asset missing: " + name
        data = base64.b64decode(encoded.read_text())
        target.parent.mkdir(parents=True, exist_ok=True)
        if not target.is_file() or target.read_bytes() != data:
            target.write_bytes(data)

def check_native_libs(apk):
    """PERMANENT 16 KB / ABI check (Android 16 audit,
    2026-12-25): every arm64-v8a library in the packaged APK
    must have ELF PT_LOAD alignment of at least 16 KB, or it
    cannot be mapped on a 16 KB-page device, and both ABIs
    must carry the same library set, or a 32-bit or 64-bit
    phone silently loses a feature (or crashes loading it).
    The APK is one universal file for both ABIs on purpose:
    one permanent download link and one self-update file,
    no split selection for members to get wrong."""
    with zipfile.ZipFile(apk) as z:
        libs = {}
        for name in z.namelist():
            parts = name.split("/")
            if len(parts) == 3 and parts[0] == "lib" \
                    and parts[2].endswith(".so"):
                libs.setdefault(parts[1], {})[parts[2]] = z.read(name)
    abis = ("arm64-v8a", "armeabi-v7a")
    for abi in abis:
        if abi not in libs or not libs[abi]:
            raise SystemExit(
                f"NATIVE LIB CHECK FAILED: no lib/{abi}/ "
                "libraries in APK. Do not ship this build.")
    if set(libs[abis[0]]) != set(libs[abis[1]]):
        raise SystemExit(
            "NATIVE LIB CHECK FAILED: ABI library sets differ: "
            f"arm64-only {sorted(set(libs[abis[0]]) - set(libs[abis[1]]))}, "
            f"v7a-only {sorted(set(libs[abis[1]]) - set(libs[abis[0]]))}. "
            "Do not ship this build.")
    for name, data in sorted(libs["arm64-v8a"].items()):
        # ELF64 header: e_phoff at 32, e_phentsize at 54,
        # e_phnum at 56; each program header is p_type,
        # p_flags, then six u64 fields ending in p_align.
        if data[:4] != b"\x7fELF" or data[4] != 2:
            raise SystemExit(
                f"NATIVE LIB CHECK FAILED: lib/arm64-v8a/{name} "
                "is not an ELF64 library. Do not ship.")
        phoff = struct.unpack_from("<Q", data, 32)[0]
        phentsize, phnum = struct.unpack_from("<HH", data, 54)
        aligns = []
        for i in range(phnum):
            p_type = struct.unpack_from(
                "<I", data, phoff + i * phentsize)[0]
            if p_type == 1:  # PT_LOAD
                aligns.append(struct.unpack_from(
                    "<Q", data, phoff + i * phentsize + 48)[0])
        if not aligns or min(aligns) < 16384:
            raise SystemExit(
                "16 KB CHECK FAILED: lib/arm64-v8a/" + name
                + " PT_LOAD alignment "
                + ",".join(hex(a) for a in aligns)
                + " is below 16 KB; it will not load on a "
                "16 KB-page Android 15/16 device. "
                "Do not ship this build.")
    print("Native lib check ok:", len(libs["arm64-v8a"]),
          "libraries in each of arm64-v8a + armeabi-v7a, "
          "every arm64 PT_LOAD aligned to at least 16 KB")

def build(kind):
    ensure_brand_assets()
    ensure_raw_sounds()
    ensure_sounds()
    ensure_vendor()
    # Both apps compile the shared sources against the ONNX
    # jar (only the public APK ships its native libraries).
    ensure_onnxruntime()
    ensure_webrtc()
    ensure_firebase()
    # BCW Admin is light (owner decision 2026-12-22 night):
    # no BCW Player, no Media3, no libVLC in Admin. Chat
    # media uses the small check player in
    # shell/src-admin/MediaPlayer.java. Media3 vendor files
    # are still ensured for Admin because the shared
    # MediaEditors.java references Transformer and javac
    # needs the jars on its classpath; nothing Media3 is
    # packaged into the Admin APK (see MEDIA3_ARTIFACTS).
    ensure_media3()
    # ML Kit jars are ensured for both kinds for the javac
    # classpath; only the public app packages them (see
    # MLKIT_ARTIFACTS).
    ensure_mlkit()
    # Crashlytics ships in BOTH apps (see
    # CRASHLYTICS_ARTIFACTS).
    ensure_crashlytics()
    if kind == "public":
        ensure_libvlc()
    cfg = APPS[kind]
    VERSION_CODE, VERSION_NAME = VERSIONS[kind]
    work = Path(os.environ.get("BCW_BUILD_WORK",
        HOME / "workspace/goals/bcw-tools-pro-app"
        / "hidden_files/build-work")) / kind
    if work.exists(): shutil.rmtree(work)
    work.mkdir(parents=True)

    firebase = prepare_firebase(work)
    # Both kinds prepare Media3 for the javac classpath; only
    # the public app packages its code, resources and shader
    # assets (Admin light rule above).
    media3 = prepare_media3(work)
    if kind != "public":
        media3["res_dirs"] = []
        media3["rules"] = []
        media3["assets_dirs"] = []
    mlkit = prepare_mlkit(work)
    if kind != "public":
        mlkit["rules"] = []
        mlkit["assets_dirs"] = []
        mlkit["native_sos"] = {}
    crashlytics = prepare_crashlytics(work)
    # encoders-json + transport-runtime/backend-cct are in
    # both the ML Kit and Crashlytics vendor sets at the
    # same versions; take them from Crashlytics (both
    # apps) so the public dex has no duplicate classes.
    mlkit["jars"] = [j for j in mlkit["jars"]
                     if "encoders-json" not in str(j)
                     and "transport-runtime" not in str(j)
                     and "transport-backend-cct" not in str(j)]
    # Guava (Media3) already contains ListenableFuture; the
    # Firebase listenablefuture-only jar would duplicate it.
    firebase["jars"] = [j for j in firebase["jars"]
                        if "listenablefuture" not in j.name]
    # Firebase already ships a newer annotation-jvm.
    media3["jars"] = [j for j in media3["jars"]
                      if "annotation-jvm" not in j.name
                      and "collection-" not in j.name]

    # Crashlytics mapping file ID: a fresh UUID for THIS
    # build, as the string resource Crashlytics reads at
    # startup (it throws and refuses to start without one;
    # the Gradle plugin normally generates it). The same
    # UUID + this build's R8 mapping.txt are saved after
    # the build for the Firebase CLI mapping upload, so
    # console stack traces de-obfuscate to real names.
    mapping_id = str(uuid.uuid4())
    crashlytics_res = work / "crashlytics-res"
    (crashlytics_res / "values").mkdir(parents=True)
    (crashlytics_res / "values" / "crashlytics.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        "<resources>\n"
        '    <string name="com.google.firebase.crashlytics.'
        'mapping_file_id" translatable="false">'
        + mapping_id + "</string>\n</resources>\n")

    # 1. resources: shell res plus the 3 Firebase AAR resource
    #    sets (messaging, play-services-basement, androidx.core)
    #    plus the generated Crashlytics mapping-id resource.
    res_zips = []
    for i, res_dir in enumerate([SHELL / "res", crashlytics_res]
                                + firebase["res_dirs"]
                                + media3["res_dirs"]):
        res_zip = work / f"res{i}.zip"
        run([BT / "aapt2", "compile", "--dir", res_dir,
             "-o", res_zip])
        res_zips.append(res_zip)

    # 2. assets + link
    assets = work / "assets"
    assemble_assets(kind, assets)
    # Media3 Effect GLSL shaders (public only; empty for
    # Admin): loaded from assets/shaders/ at runtime.
    for assets_dir in media3["assets_dirs"]:
        shutil.copytree(assets_dir, assets, dirs_exist_ok=True)
    # ML Kit bundled face model (public only; empty for
    # Admin): loaded from assets/models_bundled/ at runtime.
    for assets_dir in mlkit["assets_dirs"]:
        shutil.copytree(assets_dir, assets, dirs_exist_ok=True)
    # Manifest version attrs come from the same VERSION_* constants.
    manifest = work / cfg["manifest"]
    manifest.write_text((SHELL / cfg["manifest"]).read_text()
        .replace("__VERSION_CODE__", str(VERSION_CODE))
        .replace("__VERSION_NAME__", VERSION_NAME))
    unsigned = work / "unsigned.apk"
    # --java generates R.java for the app package plus the three
    # library packages whose resources are linked in; library
    # code looks its R fields up by those exact package names.
    gen_dir = work / "gen"
    # minSdk 24 / targetSdk 35 (Android 16 audit, 2026-12-25):
    # there is no maxSdk, so this installs and runs on
    # Android 16 (API 36) phones; targetSdk is a behaviour
    # switch, not an install ceiling. Do NOT bump it to 36
    # as a drive-by: targeting 36 turns on predictive back,
    # under which onBackPressed() is no longer called, and
    # MainActivity + BcwCallActivity still handle Back there
    # (edge-to-edge opt-out also ends, and the android-36
    # platform jar is not in the toolchain yet). That move
    # needs its own back-handling migration and phone test.
    # Play submission will need target 36; sideload/self-
    # update distribution does not.
    run([BT / "aapt2", "link", "-o", unsigned, "-I", ANDROID_JAR,
         "--manifest", manifest, "-A", assets,
         "--java", gen_dir,
         "--extra-packages",
         "com.google.firebase.messaging:"
         "com.google.android.gms.common:androidx.core"
         + (":androidx.media3.exoplayer"
            if kind == "public" else ""),
         "--auto-add-overlay", "--no-version-vectors",
         "--min-sdk-version", "24", "--target-sdk-version", "35",
         "--version-code", str(VERSION_CODE), "--version-name", VERSION_NAME,
         *res_zips])
    # Dormant-push manifest check: FID mode on, auto-init off.
    # Binary XML string pools are UTF-16LE here.
    with zipfile.ZipFile(unsigned) as z:
        manifest_bytes = z.read("AndroidManifest.xml")
    for required in ("firebase_messaging_installation_id_enabled",
                     "firebase_messaging_auto_init_enabled",
                     "firebase_crashlytics_collection_enabled",
                     "com.google.firebase.crashlytics."
                     "CrashlyticsRegistrar",
                     "com.google.firebase.sessions."
                     "FirebaseSessionsRegistrar",
                     "com.google.firebase.MESSAGING_EVENT",
                     ".PushService", ".BcwApplication"):
        if required.encode("utf-16-le") not in manifest_bytes:
            raise SystemExit(
                "MANIFEST CHECK FAILED: " + required
                + " missing from linked APK. Do not ship.")
    # The mapping_file_id value itself must be in the
    # linked resources, or Crashlytics refuses to start
    # on the phone and no crash is ever reported.
    with zipfile.ZipFile(unsigned) as z:
        arsc = z.read("resources.arsc")
    if (mapping_id.encode() not in arsc
            and mapping_id.encode("utf-16-le") not in arsc):
        raise SystemExit(
            "CRASHLYTICS CHECK FAILED: mapping_file_id "
            + mapping_id + " missing from resources.arsc. "
            "Do not ship this build.")

    # 3. java sources: every shell/src/*.java (native screens + shell),
    #    with package / app-kind / OTA manifest URL substituted.
    src_dir = work / "src" / Path(cfg["package"].replace(".", "/"))
    src_dir.mkdir(parents=True)
    java_files = []
    for src in sorted((SHELL / "src").glob("*.java")):
        if kind == "admin" and src.name == "VlcEngine.java":
            continue
        if kind == "admin" and src.name == "MediaPlayer.java":
            src = SHELL / "src-admin" / "MediaPlayer.java"
        text = src.read_text()
        text = text.replace("__PACKAGE__", cfg["package"])
        text = text.replace("__APP_KIND__", kind)
        text = text.replace("__MANIFEST_URL__", cfg["manifest_url"])
        text = text.replace("__VERSION_CODE__", str(VERSION_CODE))
        text = text.replace("__VERSION_NAME__", VERSION_NAME)
        f = src_dir / src.name
        f.write_text(text)
        java_files.append(f)
    # Generated R.java files compile alongside the shell sources.
    java_files += sorted(gen_dir.rglob("*.java"))
    classes = work / "classes"; classes.mkdir()
    classpath = ":".join(str(j) for j in
                         [TESS_JAR, ORT_JAR, WEBRTC_JAR] + ARCHIVE_JARS
                         + firebase["jars"] + media3["jars"]
                         + mlkit["jars"] + crashlytics["jars"]
                         + ([LIBVLC_JAR] if kind == "public"
                            else []))
    # -g:lines,source (not -g:none): Crashlytics traces
    # need line numbers to pinpoint a crash; R8 renames
    # the source-file attribute to plain "SourceFile"
    # (see rules below), so no real file names ship.
    run([JAVA / "javac", "-source", "8", "-target", "8",
         "-g:lines,source",
         "-bootclasspath", ANDROID_JAR,
         "-cp", classpath,
         "-d", classes, *java_files])

    # 4. R8 shrink + obfuscate (code protection): class/method/field
    # names become meaningless, debug info stripped. Keep only the
    # manifest entry points and the JS bridge surface. Runtime label
    # strings (accessibility) are data, unaffected.
    dexdir = work / "dex"; dexdir.mkdir()
    class_files = list(classes.rglob("*.class"))
    rules = work / "r8-rules.pro"
    pkg = cfg["package"]
    # Consumer rules shipped inside the Firebase/AndroidX/
    # coroutines artifacts (registrar keeps, Parcelable CREATORs,
    # ServiceLoader names, volatile fields, ...).
    consumer_rules = "\n".join(
        firebase["rules"] + media3["rules"] + mlkit["rules"]
        + crashlytics["rules"])
    # Manifest components: keep + dex-check list, derived from
    # the manifest itself (see manifest_components). An
    # own-package component with no compiled class is a build
    # failure, not a silent crash-if-started on the phone.
    components = manifest_components(manifest.read_text(), pkg)
    compiled = {str(c.relative_to(classes))[:-len(".class")]
                .replace("/", ".") for c in class_files}
    for comp in components:
        if comp.startswith(pkg + ".") and comp not in compiled:
            raise SystemExit(
                "MANIFEST COMPONENT CHECK FAILED: " + comp
                + " is declared in " + cfg["manifest"]
                + " but no such class was compiled. "
                "Fix the manifest or add the class. "
                "Do not ship this build.")
    component_keeps = "\n".join(
        f"-keep class {comp} {{ *; }}" for comp in components)
    vlc_keep = ("-keep class org.videolan.** { *; }"
                if kind == "public" else "")
    # ML Kit classes reached BY NAME outside the dex: the
    # datatransport backend factory named in manifest
    # meta-data (backend:...) and the bundled-model
    # dynamite module descriptor, looked up by its exact
    # class-name convention. Manifest components and the
    # ML Kit component registrars are already kept via
    # manifest_components above.
    mlkit_keep = ("""
-keep class com.google.android.datatransport.cct.CctBackendFactory { *; }
-keep class com.google.android.gms.dynamite.descriptors.com.google.mlkit.dynamite.face.ModuleDescriptor { *; }
""" if kind == "public" else "")
    rules.write_text(consumer_rules + f"""
{component_keeps}
-keepclassmembers class {pkg}.MainActivity$NativeBridge {{ public *; }}
-keepattributes Signature
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keep class com.googlecode.tesseract.** {{ *; }}
-keep class com.googlecode.leptonica.** {{ *; }}
-keep class cz.adaptech.tesseract4android.** {{ *; }}
-keep class ai.onnxruntime.** {{ *; }}
-keep class org.webrtc.** {{ *; }}
-keep class org.jni_zero.** {{ *; }}
{vlc_keep}
{mlkit_keep}
-keep class com.google.android.gms.auth.api.identity.** {{ *; }}
-keep class com.google.android.gms.auth.api.signin.** {{ *; }}
-keep class com.google.android.gms.common.api.Scope {{ *; }}
-keep class com.google.android.gms.common.api.Status {{ *; }}
-keepnames class com.google.android.gms.internal.auth?api.**
-keepnames class com.google.android.gms.internal.auth.**
-keepattributes *Annotation*
-allowaccessmodification
-assumenosideeffects class android.util.Log {{ public static *** d(...); public static *** v(...); public static *** i(...); public static *** w(...); public static *** e(...); }}
-dontwarn **
""")
    # Media3 jars are R8 inputs only in the public app. In
    # Admin they were javac-classpath only, so the shared
    # MediaEditors Transformer references stay unresolved
    # (-dontwarn **) and no Media3 code ships in Admin;
    # that code path is public-only and isAdmin-guarded.
    # --pg-map-output: this build's R8 mapping, saved
    # below with the mapping_file_id for the Firebase CLI
    # upload that makes Crashlytics traces readable.
    run([JAVA / "java", "-cp", R8_JAR, "com.android.tools.r8.R8", "--release", "--min-api", "24",
         "--lib", ANDROID_JAR, "--pg-conf", rules,
         "--pg-map-output", work / "mapping.txt",
         "--output", dexdir, *class_files, TESS_JAR, ORT_JAR,
         WEBRTC_JAR, *ARCHIVE_JARS, *firebase["jars"],
         *crashlytics["jars"],
         *(media3["jars"] if kind == "public" else []),
         *(mlkit["jars"] if kind == "public" else []),
         *([LIBVLC_JAR] if kind == "public" else [])])

    # PERMANENT native-name check (voice crash, Dec 2026): the
    # WebRTC native library looks classes up BY NAME at runtime
    # (org.jni_zero.JniZero first). R8 once renamed it away and
    # joining crashed the whole app. Fail every build whose dex
    # does not contain these exact names.
    dex_bytes = b"".join(d.read_bytes() for d in sorted(dexdir.glob("*.dex")))
    for required in ((b"Lorg/jni_zero/JniZero;",
                     b"Lorg/webrtc/PeerConnectionFactory;",
                     b"Lorg/webrtc/PeerConnection;",
                     b"Lorg/webrtc/JniHelper;",
                     # Firebase dormant-push entry points and the
                     # classes reached by name/reflection at
                     # runtime (manifest components, component
                     # registrars, ServiceLoader dispatchers).
                     ("L" + pkg.replace(".", "/")
                      + "/BcwApplication;").encode(),
                     ("L" + pkg.replace(".", "/")
                      + "/PushService;").encode(),
                     # Only names reached from outside the dex
                     # must survive verbatim: manifest components,
                     # registrars named in manifest meta-data
                     # (loaded by Class.forName), and coroutines
                     # ServiceLoader factories. Other library
                     # classes are renamed consistently inside
                     # the dex, as in any R8 Firebase build.
                     b"Lcom/google/firebase/iid/FirebaseInstanceIdReceiver;",
                     b"Lcom/google/firebase/components/ComponentDiscoveryService;",
                     b"Lcom/google/firebase/messaging/FirebaseMessagingRegistrar;",
                     b"Lcom/google/firebase/installations/FirebaseInstallationsRegistrar;",
                     b"Lcom/google/firebase/installations/FirebaseInstallationsKtxRegistrar;",
                     b"Lcom/google/firebase/crashlytics/CrashlyticsRegistrar;",
                     b"Lcom/google/firebase/sessions/FirebaseSessionsRegistrar;",
                     b"Lcom/google/firebase/sessions/SessionLifecycleService;",
                     b"Lcom/google/firebase/FirebaseCommonKtxRegistrar;",
                     b"Lcom/google/android/gms/common/api/GoogleApiActivity;",
                     b"Lcom/google/android/gms/auth/api/signin/internal/SignInHubActivity;",
                     b"Lcom/google/android/gms/auth/api/signin/RevocationBoundService;",
                     b"Lkotlinx/coroutines/android/AndroidDispatcherFactory;",
                     b"Lkotlinx/coroutines/android/AndroidExceptionPreHandler;",
                     b"onRegistered",
                     b"firebase_messaging_installation_id_enabled")
                    + ((b"Lorg/videolan/libvlc/LibVLC;",
                        b"Lorg/videolan/libvlc/MediaPlayer;",
                        # ML Kit entry points reached by name:
                        # init provider + component discovery
                        # and its registrars (manifest
                        # meta-data), datatransport scheduling
                        # and backend factory, and the bundled
                        # model dynamite descriptor.
                        b"Lcom/google/mlkit/common/internal/MlKitInitProvider;",
                        b"Lcom/google/mlkit/common/internal/MlKitComponentDiscoveryService;",
                        b"Lcom/google/mlkit/common/internal/CommonComponentRegistrar;",
                        b"Lcom/google/mlkit/vision/face/internal/FaceRegistrar;",
                        b"Lcom/google/mlkit/vision/common/internal/VisionCommonRegistrar;",
                        b"Lcom/google/android/datatransport/runtime/scheduling/jobscheduling/JobInfoSchedulerService;",
                        b"Lcom/google/android/datatransport/runtime/scheduling/jobscheduling/AlarmManagerSchedulerBroadcastReceiver;",
                        b"Lcom/google/android/datatransport/runtime/backends/TransportBackendDiscovery;",
                        b"Lcom/google/android/datatransport/cct/CctBackendFactory;",
                        b"Lcom/google/android/gms/dynamite/descriptors/com/google/mlkit/dynamite/face/ModuleDescriptor;")
                       if kind == "public" else ())
                    # Every manifest component Android instantiates
                    # by name must keep its exact class name, in
                    # BOTH apps. The list is derived from the
                    # manifest (manifest_components), so new
                    # components/services are checked without a
                    # second hand-written list. R8 once renamed
                    # BcwSms$ActionReceiver, so shade
                    # Reply/Mark-as-read/Delete broadcasts pointed
                    # at a class that no longer existed and failed
                    # silently on the phone (owner, 2026-12-26).
                    # Activity-alias names are not classes and
                    # are never required here; their
                    # targetActivity is.
                    + tuple(("L" + comp.replace(".", "/")
                             + ";").encode()
                            for comp in components)):
        if required not in dex_bytes:
            raise SystemExit(
                "NATIVE NAME CHECK FAILED: " + required.decode()
                + " missing from dex; R8 renamed a class the "
                "native voice library looks up by name. "
                "Do not ship this build.")
    print("Native name check ok: JniZero, WebRTC, Firebase "
          "push names and all", len(components),
          "manifest components present")
    # Class-DEFINITION check (Connect YouTube crash,
    # 2026-12-26): every manifest component and every Google
    # AuthorizationClient class reached by exact name from
    # Android/Play services must be DEFINED in the dex under
    # that exact name. The substring check above cannot prove
    # this (a renamed class can leave its old descriptor as a
    # type reference, as AuthorizationResult did in v2.12.0
    # while its definition carried an obfuscated name).
    defined = dex_defined_classes(
        [d.read_bytes() for d in sorted(dexdir.glob("*.dex"))])
    for comp in list(components) + list(GOOGLE_AUTH_CLASSES):
        descriptor = "L" + comp.replace(".", "/") + ";"
        if descriptor not in defined:
            raise SystemExit(
                "DEX CLASS CHECK FAILED: " + comp
                + " has no class definition under that exact "
                "name in the dex; Android/Play services reach "
                "it by name and would crash. Do not ship "
                "this build.")
    print("Dex class check ok:", len(components),
          "manifest components and", len(GOOGLE_AUTH_CLASSES),
          "Google auth classes defined under exact names")

    # 5. package dex, align, sign (same debug keystore as v1/v2)
    final = work / "final-unsigned.apk"
    shutil.copy(unsigned, final)
    with zipfile.ZipFile(final, "a", zipfile.ZIP_DEFLATED) as z:
        for dex in sorted(dexdir.glob("*.dex")):
            z.write(dex, dex.name)
        # Non-dex R8 outputs are jar resources the libraries read
        # at runtime (play-services/Firebase .properties, proto
        # descriptors, DebugProbesKt.bin); package them at their
        # original paths.
        for extra in sorted(dexdir.rglob("*")):
            if not extra.is_file() or extra.suffix == ".dex":
                continue
            rel = str(extra.relative_to(dexdir))
            # Build-time-only jar metadata stays out (signing
            # owns META-INF/MANIFEST.MF). Runtime resources stay:
            # coroutines ServiceLoader registrations under
            # META-INF/services/, .version files, .properties,
            # proto descriptors, kotlin_builtins.
            if rel == "META-INF/MANIFEST.MF" or rel.startswith(
                    ("META-INF/proguard/",
                     "META-INF/com.android.tools/",
                     "META-INF/maven/", "META-INF/versions/")):
                continue
            z.write(extra, rel)
        # DataStore shared-counter native library, both ABIs the
        # apps ship (x86/x86_64 stay out, as with WebRTC).
        for abi, so in sorted(firebase["datastore_sos"].items()):
            z.write(so, f"lib/{abi}/{so.name}")
        # OCR native libraries inside the public APK (Admin has no
        # Document Reader). Deflated + extractNativeLibs=true keeps
        # the self-update download as small as possible.
        # Live Voice Room WebRTC native library in BOTH apps
        # (Admin joins, moderates and records from the room).
        for abi in ("arm64-v8a", "armeabi-v7a"):
            so = (VENDOR / "webrtc" / "jni" / abi
                  / "libjingle_peerconnection_so.so")
            z.write(so, f"lib/{abi}/{so.name}")
        # BCW Player strong engine (libVLC), public app
        # only. Admin is light: no player engines.
        if kind == "public":
            for abi in ("arm64-v8a", "armeabi-v7a"):
                for name in ("libvlc.so", "libvlcjni.so",
                             "libc++_shared.so"):
                    so = LIBVLC_DIR / "jni" / abi / name
                    z.write(so, f"lib/{abi}/{name}")
        # ML Kit bundled face detector native library,
        # public app only (Admin has no camera entry and
        # stays light). Both shipped ABIs, checked for
        # 16 KB alignment by check_native_libs below.
        for abi, so in sorted(mlkit["native_sos"].items()):
            z.write(so, f"lib/{abi}/{so.name}")
        if kind == "public":
            for abi in ("arm64-v8a", "armeabi-v7a"):
                for so in sorted((VENDOR / "tesseract" / "jni" / abi).glob("*.so")):
                    z.write(so, f"lib/{abi}/{so.name}")
                # Better Urdu reading runtime (ONNX Runtime mobile,
                # MIT); the model itself downloads once in-app.
                for so in sorted((VENDOR / "onnxruntime" / "jni" / abi).glob("*.so")):
                    z.write(so, f"lib/{abi}/{so.name}")
    with zipfile.ZipFile(final) as z:
        names = set(z.namelist())
    for required in ((
            "META-INF/services/"
            "kotlinx.coroutines.internal.MainDispatcherFactory",
            "META-INF/services/"
            "kotlinx.coroutines.CoroutineExceptionHandler",
            "lib/arm64-v8a/libdatastore_shared_counter.so",
            "lib/armeabi-v7a/libdatastore_shared_counter.so",
            "classes.dex") + ((
            "lib/arm64-v8a/libvlc.so",
            "lib/armeabi-v7a/libvlc.so",
            # Media3 Effect shaders: video effect exports
            # fail without them, so fail the build instead.
            "assets/shaders/fragment_shader_copy_es2.glsl",
            # ML Kit bundled face model + native library:
            # guidance fails without them, so fail the
            # build instead.
            "assets/models_bundled/blazeface.tfl",
            "lib/arm64-v8a/libface_detector_v2_jni.so",
            "lib/armeabi-v7a/libface_detector_v2_jni.so")
            if kind == "public" else ())):
        if required not in names:
            raise SystemExit(
                "APK CONTENT CHECK FAILED: " + required
                + " missing. Do not ship this build.")
    print("APK content check ok: dex, coroutines services, "
          "DataStore native libraries present")
    check_native_libs(final)
    # Native libraries ship compressed with
    # extractNativeLibs="true" in both manifests: one
    # universal arm64+v7a APK stays far smaller to download
    # and self-update than stored libraries would, and the
    # installer extracts the phone's own ABI. That makes ZIP
    # alignment of the .so entries moot today, but align any
    # uncompressed library to 16 KB anyway (-P 16, not the
    # old 4 KB -p) so packaging can never silently regress
    # if that ever changes. ELF alignment is checked above
    # either way; extractNativeLibs does not fix that.
    aligned = work / "aligned.apk"
    run([BT / "zipalign", "-f", "-P", "16", "4", final, aligned])
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / cfg["out"]
    # Signing schemes pinned, not left to apksigner defaults:
    # minSdk 24 needs no v1/JAR signing; v2 (API 24+) and v3
    # (API 28+) cover every supported phone, Android 16
    # included, with the same key as every earlier release
    # so members update in place.
    run([BT / "apksigner", "sign", "--ks", KEYSTORE,
         "--ks-pass", "pass:android", "--key-pass", "pass:android",
         "--min-sdk-version", "24",
         "--v1-signing-enabled", "false",
         "--v2-signing-enabled", "true",
         "--v3-signing-enabled", "true",
         "--out", out, aligned])
    run([BT / "apksigner", "verify", "--verbose", out])
    print("BUILT", out, out.stat().st_size, "bytes")
    # Save THIS build's Crashlytics mapping bundle OUTSIDE
    # the APK and outside Git: mapping.txt reveals every
    # original class/method name, so it must never ship to
    # members or a public repo. Upload it to the owner's
    # Firebase project for the exact APK that is released
    # (firebase crashlytics:mappingfile:upload, see
    # docs/GUIDEBOOK-UR.md); a mapping from any other
    # build does not de-obfuscate this build's crashes.
    mapping_src = work / "mapping.txt"
    if not mapping_src.is_file() or mapping_src.stat().st_size == 0:
        raise SystemExit(
            "CRASHLYTICS CHECK FAILED: R8 mapping.txt "
            "missing/empty; console traces would stay "
            "obfuscated. Do not ship this build.")
    mapping_root = Path(os.environ.get(
        "BCW_MAPPING_DIR",
        HOME / "workspace/goals/bcw-tools-pro-app"
        / "hidden_files/crashlytics-mappings"))
    mapping_dir = mapping_root / (
        f"{kind}-v{VERSION_NAME}-vc{VERSION_CODE}-{mapping_id}")
    mapping_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(mapping_src, mapping_dir / "mapping.txt")
    shutil.copy2(crashlytics_res / "values" / "crashlytics.xml",
                 mapping_dir / "crashlytics.xml")
    (mapping_dir / "BUILD-INFO.txt").write_text(
        "BCW Crashlytics mapping bundle (PRIVATE: never "
        "share, never commit to a public repo)\n"
        f"app: {kind} ({cfg['package']})\n"
        f"version: {VERSION_NAME} (versionCode {VERSION_CODE})\n"
        f"mapping_file_id: {mapping_id}\n"
        f"apk: {out.name} {out.stat().st_size} bytes\n"
        f"apk sha256: {_sha256(out)}\n"
        "Upload for the exact released APK:\n"
        "  firebase crashlytics:mappingfile:upload "
        "--app=<FIREBASE_ANDROID_APP_ID> "
        f"--resource-file={mapping_dir / 'crashlytics.xml'} "
        f"{mapping_dir / 'mapping.txt'}\n")
    print("Crashlytics mapping bundle saved:", mapping_dir)

if __name__ == "__main__":
    which = sys.argv[1] if len(sys.argv) > 1 else "both"
    for kind in (["admin", "public"] if which == "both" else [which]):
        build(kind)
