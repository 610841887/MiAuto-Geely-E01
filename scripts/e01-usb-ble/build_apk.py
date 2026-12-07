"""Build MiAuto E01 from the supported base APK with the USB HCI bridge."""
import argparse
from pathlib import Path
import subprocess
import sys
from zipfile import ZipFile, ZIP_DEFLATED

from verify_source import check_base_apk

p = argparse.ArgumentParser()
p.add_argument("--base-apk", required=True, type=Path)
p.add_argument("--work", required=True, type=Path)
p.add_argument("--android-jar", required=True, type=Path)
p.add_argument("--build-tools", required=True, type=Path)
p.add_argument("--apktool", required=True, type=Path)
p.add_argument("--ndk", required=True, type=Path)
p.add_argument("--btstack", required=True, type=Path)
p.add_argument("--keystore", required=True, type=Path)
p.add_argument("--password-file", required=True, type=Path)
p.add_argument("--output", required=True, type=Path)
p.add_argument("--ap-frequency-mhz", type=int, default=0,
    help="Fallback in MHz if the active E01 hotspot and SDK provide no frequency (default: %(default)s; 0 disables fallback)")
args = p.parse_args()
if args.ap_frequency_mhz != 0 and not 2412 <= args.ap_frequency_mhz <= 7125:
    p.error("--ap-frequency-mhz must be an observed Wi-Fi frequency in MHz")
for key,value in vars(args).items():
    if isinstance(value, Path):
        setattr(args,key,value.resolve())
check_base_apk(args.base_apk)
own = Path(__file__).resolve().parent
args.work.mkdir(parents=True, exist_ok=True)
tree=args.work/"decoded"
if tree.exists():
    raise RuntimeError("Use a fresh work directory.")
def run(*command):
    subprocess.run([str(part) for part in command],check=True)

run("java","-jar",args.apktool,"d","-f","-o",tree,args.base_apk)
run(sys.executable,own/"patch_apk.py",tree,args.ap_frequency_mhz)
native = tree / "lib/arm64-v8a"
run(sys.executable, own / "build_native.py", "--btstack", args.btstack, "--ndk", args.ndk,
    "--output", native / "libmiauto_usb_ble.so")
clang = args.ndk / "toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android21-clang"
run(clang, "-Os", "-Wall", "-Wextra", "-Werror", "-fPIC", "-shared", "-Wl,-z,max-page-size=16384",
    own.parents[1] / "app/src/main/cpp/local_hotspot_radio.c", "-o", native / "liblocal_hotspot_radio.so")
classes=args.work/"java-classes"
classes.mkdir()
run("javac","--release","8","-encoding","UTF-8","-classpath",args.android_jar,
    "-d",classes,*sorted((own/"java").rglob("*.java")))
jar=args.work/"usb-ble.jar"
run("jar","cf",jar,"-C",classes,".")
dex=args.work/"dex"
dex.mkdir()
run(args.build_tools/"d8","--min-api","21","--lib",args.android_jar,"--output",dex,jar)
unsigned=args.work/"unsigned.apk"
run("java","-jar",args.apktool,"b",tree,"-o",unsigned)
with ZipFile(unsigned,"a",compression=ZIP_DEFLATED) as apk:
    names=apk.namelist()
    assert "classes7.dex" not in names
    apk.write(dex/"classes.dex","classes7.dex")
    apk.write(args.btstack/"LICENSE","assets/usb-ble/BTstack-LICENSE.txt")
    apk.write(args.btstack/"3rd-party/micro-ecc/LICENSE.txt","assets/usb-ble/micro-ecc-LICENSE.txt")
aligned=args.work/"aligned.apk"
run(args.build_tools/"zipalign","-f","-p","4",unsigned,aligned)
args.output.parent.mkdir(parents=True,exist_ok=True)
run(args.build_tools/"apksigner","sign","--ks",args.keystore,
    "--ks-pass","file:"+str(args.password_file),"--v1-signing-enabled","true",
    "--v2-signing-enabled","true","--v4-signing-enabled","false","--out",args.output,aligned)
run(args.build_tools/"apksigner","verify","--verbose",args.output)
run(args.build_tools/"zipalign","-c","-p","4",args.output)
with ZipFile(args.output) as apk:
    assert apk.testzip() is None
print(f"Built {args.output.name} ({args.output.stat().st_size} bytes)")
