"""Compile and exercise E01 without assembling, signing or installing an APK."""
import argparse
from hashlib import sha256
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from uuid import uuid4
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
TESTS = HERE / "tests"
BASE_APK_SHA256 = "92a76ab45fdb364cc6e0948d6366711df3c89936045d3af22fae44dc8db1b3a1"


def check_base_apk(path):
    if sha256(path.read_bytes()).hexdigest() != BASE_APK_SHA256:
        raise ValueError("Supply the existing E01 test4 APK")


def run(*args):
    subprocess.run(list(map(str, args)), check=True)


def check_sdk_patches(work, base, apktool):
    check_base_apk(base)
    decoded = work / "decoded"
    run("java", "-jar", apktool, "d", "-f", "-o", decoded, base)
    run(sys.executable, "-B", HERE / "patch_apk.py", decoded)
    dex = work / "smali-dex"
    dex.mkdir()
    run("java", "--class-path", apktool, TESTS / "VerifySmali.java", decoded, dex)
    platform = {"darwin": "macosx", "linux": "linux"}[sys.platform]
    aapt2 = work / "aapt2"
    with ZipFile(apktool) as archive:
        aapt2.write_bytes(archive.read(f"prebuilt/{platform}/aapt2"))
    aapt2.chmod(0o700)
    run(aapt2, "compile", "--legacy", "--dir", decoded / "res", "-o", work / "resources.zip")
    print("PASS E01 patched resources", flush=True)
    return dex / "smali_classes3.dex"


def check_android(adb, serial, dex, sdk_dex):
    adb = [str(adb), "-s", serial]
    api = subprocess.check_output(adb + ["shell", "getprop ro.build.version.sdk"], text=True).strip()
    if api != "22":
        raise RuntimeError(f"Select an Android 5.1 test device (reported API {api!r})")
    remote = "/data/local/tmp/miauto-e01-" + uuid4().hex
    run(*adb, "shell", "mkdir", remote)
    try:
        run(*adb, "push", dex, remote + "/tests.dex")
        tests = ["UsbBleSelfTest", "WifiCompatSelfTest", "E01CarLinkHandoffSelfTest",
                 "E01BootHotspotSelfTest", "E01ProjectionWidgetSelfTest", "CarLinkVideoTimingSelfTest"]
        classpath = remote + "/tests.dex"
        if sdk_dex:
            run(*adb, "push", sdk_dex, remote + "/sdk.dex")
            classpath += ":" + remote + "/sdk.dex"
            tests.extend(["E01MicLifecycleSelfTest", "CarLinkAudioPlaybackSelfTest", "CarLinkVideoQueueSelfTest"])
        for test in tests:
            result = subprocess.check_output(adb + ["shell", f"CLASSPATH={classpath} app_process "
                f"/system/bin com.share.connect.ble.{test} {remote}"], text=True, timeout=40)
            print(result, end="", flush=True)
            if "PASS " not in result or "FAIL " in result:
                raise RuntimeError(f"Android did not confirm {test}")
    finally:
        run(*adb, "shell", "rm", "-r", remote)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-jar", required=True, type=Path)
    parser.add_argument("--d8", required=True, type=Path)
    parser.add_argument("--btstack", type=Path)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", help="Optional local Android 5.1 emulator serial")
    parser.add_argument("--base-apk", type=Path)
    parser.add_argument("--apktool", type=Path)
    args = parser.parse_args()
    if (args.base_apk is None) != (args.apktool is None):
        parser.error("--base-apk and --apktool are required together")

    with TemporaryDirectory(prefix="miauto-e01-source-") as work_dir:
        work = Path(work_dir)
        classes = work / "classes"
        classes.mkdir()
        sources = sorted((HERE / "java").rglob("*.java")) + sorted((TESTS / "com").rglob("*.java"))
        run("javac", "--release", "8", "-encoding", "UTF-8", "-classpath", args.android_jar,
            "-d", classes, *sources)
        jar = work / "tests.jar"
        run("jar", "cf", jar, "-C", classes, ".")
        run(args.d8, "--min-api", "21", "--lib", args.android_jar, "--output", work, jar)
        run("java", "-cp", f"{classes}:{args.android_jar}", "com.share.connect.ble.HotspotLogSelfTest")
        run("java", "-cp", classes, "com.share.connect.ble.CarLinkVideoInputSelfTest")
        run(sys.executable, "-B", "-m", "unittest", "discover", "-s", TESTS, "-p", "test_capture_video.py")

        if args.btstack:
            host = work / "usb-ble-host"
            run(sys.executable, "-B", HERE / "build_native.py", "--btstack", args.btstack, "--output", host)
            run(sys.executable, "-B", HERE / "test_host.py", host)
        sdk_dex = check_sdk_patches(work, args.base_apk, args.apktool) if args.base_apk else None
        if args.serial:
            check_android(args.adb, args.serial, work / "classes.dex", sdk_dex)


if __name__ == "__main__":
    main()
