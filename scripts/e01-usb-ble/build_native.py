"""Build the pinned USB Bluetooth host for macOS protocol tests or Android API 21."""
from pathlib import Path
import argparse
import subprocess

PIN = "9edb5d82ea6ec4466a393415d65030929330acdf"
SOURCES = [
    "src/btstack_memory.c", "src/btstack_linked_list.c", "src/btstack_memory_pool.c",
    "src/btstack_run_loop.c", "src/btstack_util.c", "src/btstack_crypto.c", "src/btstack_tlv.c",
    "src/hci.c", "src/hci_cmd.c", "src/hci_dump.c", "src/hci_event.c",
    "src/l2cap.c", "src/l2cap_signaling.c", "src/ad_parser.c",
    "src/ble/att_dispatch.c", "src/ble/att_db.c", "src/ble/att_db_util.c", "src/ble/att_server.c",
    "src/ble/sm.c", "src/ble/le_device_db_memory.c",
    "platform/posix/btstack_run_loop_posix.c",
    "3rd-party/rijndael/rijndael.c", "3rd-party/micro-ecc/uECC.c",
]
parser = argparse.ArgumentParser()
parser.add_argument("--btstack", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
parser.add_argument("--ndk", type=Path)
options = parser.parse_args()
root = options.btstack.resolve()
assert subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],text=True).strip() == PIN
own = Path(__file__).resolve().parent
compiler = str(options.ndk / "toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android21-clang") if options.ndk else "clang"
args = [compiler, "-std=c11", "-Os", "-fPIE", "-fdata-sections", "-ffunction-sections",
        "-Wall", "-Wextra", "-Wno-unused-parameter", "-pthread"]
if options.ndk:
    args += ["-pie", "-Wl,--gc-sections", "-Wl,-z,max-page-size=16384"]
else:
    args += ["-g"]
for directory in [own/"native", root/"src", root/"platform/posix",
                  root/"3rd-party/rijndael", root/"3rd-party/micro-ecc"]:
    args += ["-I",str(directory)]
options.output.parent.mkdir(parents=True, exist_ok=True)
host_source = own / "native/usb_ble.c"
subprocess.run(args + [str(host_source)] + [str(root / file) for file in SOURCES]
               + ["-o", str(options.output)], check=True)
