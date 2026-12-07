"""Record an E01 CarWith connection or align video frames with SurfaceFlinger timing."""

import argparse
import csv
from pathlib import Path
import queue
import re
import shlex
import shutil
import signal
import subprocess
import sys
import threading
import time


AUTH_PORT = 57209
TAGS = (
    "MiAuto/USBBLE", "MiAuto/ICCOA", "UCar_ShareLink", "UCar_SocketChannel",
    "UCar_SocketChannelReadTask", "UCar_UCarAuthService", "UCar_ServerKeyNegotiator",
    "UCar_KeyNegotiator", "UCar_WifiApService", "hostapd", "dnsmasq", "AndroidRuntime",
)
LOG_LINE = re.compile(
    r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+)\s+\d+\s+\d+\s+[VDIWEF]\s+([^:]+):\s*(.*)$"
)
EVENTS = re.compile(
    r"CarWith hotspot reply (?:auth port|measured frequency)=\d+|"
    r"CarWith connection information sent over USB Bluetooth\.|"
    r"Phone confirmed the CarWith reply\.|CarWith reply was not confirmed\.|"
    r"Phone MTU is too small|Sending CarWith connection information failed|"
    r"USB BLE 广播已开启|等待 USB 授权|USB 授权被拒绝|"
    r"AP-STA-(?:CONNECTED|DISCONNECTED)|(?:freq|frequency)[=:]\s*\d+|"
    r"DHCP(?:DISCOVER|REQUEST|ACK|NAK)|onConnectingProgress phase=\d+|"
    r"accept an client channel|No client join|key negotiation not finished in \d+|"
    r"read channel closed|server channel connect success|could not generate key in keystore|"
    r"(?:NoSuchMethod|NoClassDefFound|ExceptionInInitializer|Verify)Error|"
    r"(?:SSLHandshake|InvalidKey|InvalidKeySpec|NoSuchAlgorithm|SocketTimeout)Exception|onConnected|错误码 \d+",
    re.IGNORECASE,
)
PEER = re.compile(r"^\d+\.\d+\.\d+\.\d+\s+.*\b(REACHABLE|STALE|DELAY|PROBE)$")
SOCKET = re.compile(
    fr"[\da-f]+:{AUTH_PORT:04x}\s+[\da-f]+:[\da-f]+\s+([\da-f]{{2}})\s+([\da-f]+):([\da-f]+)",
    re.IGNORECASE,
)
TCP_STATES = {"0A": "LISTEN", "03": "SYN_RECV", "01": "ESTABLISHED", "06": "TIME_WAIT"}
VIDEO_TAG = "E01CarLinkFrame"
RECEIVE = re.compile(r"receive ns=(\d+) gapUs=(-?\d+) depth=(\d+)")
SUBMIT = re.compile(r"submit ns=(\d+) receiveNs=(\d+) outputNs=(\d+)")
UNSIGNALED = (1 << 63) - 1
VIDEO_COLUMNS = (
    "receive_ns", "receive_gap_us", "queue_depth", "receive_to_decoder_output_us",
    "surface_ns", "receive_to_surface_us", "surfaceflinger_present_ns", "surface_to_present_us",
    "receive_to_present_us", "present_gap_us", "present_status",
)


def log_events(text):
    row = LOG_LINE.match(text)
    if row:
        stamp, tag, message = row.groups()
        matches = EVENTS.findall(message)
        if matches:
            return f"{stamp} {tag.strip()} {' / '.join(matches)}"
    return None


def network_events(lines):
    previous = None
    for line in lines:
        if line.startswith("SAMPLE "):
            stamp = line.removeprefix("SAMPLE ")
            peers, sockets = [], []
        elif line == "END":
            current = sorted(peers), sorted(sockets)
            if current != previous:
                neighbor_states = ",".join(current[0]) or "none"
                auth_states = ",".join(current[1]) or "none"
                yield f"{stamp} ap0 neighbors={neighbor_states} TCP {AUTH_PORT}={auth_states}"
                previous = current
        elif peer := PEER.match(line):
            peers.append(peer[1])
        elif socket := SOCKET.search(line):
            state = socket[1].upper()
            label = TCP_STATES.get(state, state)
            if state == "01":
                label += f"(RX={int(socket[3], 16)}B TX={int(socket[2], 16)}B)"
            sockets.append(label)


def adb_target(adb, serial):
    target = [adb, "-s", serial]
    device = subprocess.run(target + ["get-state"], text=True, capture_output=True, timeout=8)
    if device.stdout.strip() != "device":
        raise RuntimeError("请先确认指定的车机 ADB 状态为 device。")
    return target


def capture(adb, serial, seconds):
    target = adb_target(adb, serial)

    # Bound the device loop too, in case the relay drops before the host can close it.
    sample = f'''
i=0
while [ "$i" -lt {seconds + 4} ]; do
    echo "SAMPLE $(date '+%m-%d %H:%M:%S')"
    ip neigh show dev ap0 2>/dev/null | grep -E 'REACHABLE|STALE|DELAY|PROBE'
    grep -i ':{AUTH_PORT:04x}' /proc/net/tcp /proc/net/tcp6 2>/dev/null
    echo END
    i=$((i + 1))
    sleep 1
done
'''
    events = queue.Queue()

    def collect(source, proc, parse):
        lines = (line.rstrip() for line in proc.stdout)
        for event in parse(lines):
            if event:
                events.put((source, event))
        events.put((source, None))

    readers = (
        ("logcat", target + ["logcat", "-T", "1", "-v", "threadtime", "-s", *(tag + ":V" for tag in TAGS)],
         lambda lines: map(log_events, lines)),
        ("network", target + ["shell", sample], network_events),
    )
    running = []
    try:
        for source, command, parse in readers:
            proc = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                    text=True, errors="replace", bufsize=1)
            running.append(proc)
            threading.Thread(target=collect, args=(source, proc, parse), daemon=True).start()
        deadline = time.monotonic() + seconds
        while (remaining := deadline - time.monotonic()) > 0:
            try:
                source, event = events.get(timeout=remaining)
            except queue.Empty:
                break
            if event is None:
                raise RuntimeError(f"{source} 采集提前结束，现有记录仅覆盖部分测试。")
            yield event
    finally:
        for proc in running:
            proc.terminate()
        for proc in running:
            try:
                proc.wait(timeout=2)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()


def video_frames(lines):
    received, submitted = {}, {}
    for line in lines:
        row = LOG_LINE.match(line)
        if not row or row[2].strip() != VIDEO_TAG:
            continue
        if match := RECEIVE.fullmatch(row[3]):
            ns, gap, depth = map(int, match.groups())
            received[ns] = gap, depth
        elif match := SUBMIT.fullmatch(row[3]):
            surface, arrival, output = map(int, match.groups())
            if arrival <= output <= surface:
                submitted[arrival] = surface, output
    return received, submitted


def surface_frames(text):
    for line in text.splitlines():
        if re.fullmatch(r"\s*\d+\s+\d+\s+\d+\s*", line):
            desired, present, ready = map(int, line.split())
            if 0 < desired < UNSIGNALED:
                yield desired, (present, ready)


def video_rows(received, submitted, composed):
    presents = {}
    surfaces = {surface for surface, _ in submitted.values()}
    for surface in surfaces:
        if surface in composed:
            present, ready = composed[surface]
            if surface <= present < UNSIGNALED and (not 0 < ready < UNSIGNALED or present >= ready):
                presents[surface] = present
    # An unmatched submission or compositor record breaks the chain of confirmed adjacent frames.
    gaps = {}
    previous = None
    for surface in sorted(surfaces.union(composed)):
        present = presents.get(surface)
        if previous is not None and present is not None and present > previous:
            gaps[surface] = (present - previous) // 1_000
        previous = present
    for arrival, (gap, depth) in sorted(received.items()):
        row = (arrival, gap if gap >= 0 else None, depth)
        if arrival not in submitted:
            yield (*row, None, None, None, None, None, None, None, "no_surface_submission")
            continue
        surface, output = submitted[arrival]
        row += ((output - arrival) // 1_000, surface, (surface - arrival) // 1_000)
        present = presents.get(surface)
        if present is not None:
            yield (*row, present, (present - surface) // 1_000, (present - arrival) // 1_000,
                   gaps.get(surface), "matched")
        elif surface in composed:
            reported = composed[surface][0]
            status = "invalid_present_time" if 0 < reported < UNSIGNALED else "present_time_unavailable"
            yield (*row, reported if 0 < reported < UNSIGNALED else None, None, None, None, status)
        else:
            yield (*row, None, None, None, None, "no_surfaceflinger_match")


def capture_video(adb, serial, seconds, stopped):
    target = adb_target(adb, serial)

    def shell(*args, timeout=6):
        return subprocess.check_output(target + ["shell", shlex.join(args)], text=True,
                                       errors="replace", timeout=timeout)

    prop = f"log.tag.{VIDEO_TAG}"
    previous = shell("getprop", prop).strip()
    if stopped():
        raise RuntimeError("逐帧采样已终止。")
    restore = False
    interruption = None
    composed = {}
    logs = []
    with subprocess.Popen(target + ["logcat", "-T", "1", "-v", "threadtime", "-s", VIDEO_TAG + ":D"],
                          stdout=subprocess.PIPE, text=True, errors="replace") as logcat:
        def read_logs():
            logs.extend(line.rstrip() for line in logcat.stdout)

        reader = threading.Thread(target=read_logs, daemon=True)
        reader.start()
        try:
            if previous != "D":
                # The write may reach the device before ADB reports an error.
                restore = True
                shell("setprop", prop, "D")
            if shell("getprop", prop).strip() != "D":
                raise RuntimeError("车机未能开启 CarLink 逐帧采样。")
            print(f"正在采样 {seconds} 秒，请在 CarLink 投屏页连续拖动地图。", file=sys.stderr, flush=True)
            deadline = time.monotonic() + seconds
            while not stopped():
                if logcat.poll() is not None:
                    raise RuntimeError("逐帧日志连接提前结束。")
                listing = shell("dumpsys", "SurfaceFlinger", "--list")
                layers = [line.strip() for line in listing.splitlines() if "SurfaceView" in line]
                projection = [layer for layer in layers if "IcocaProjectionActivity" in layer]
                for layer in dict.fromkeys(projection or layers or ["SurfaceView"]):
                    if stopped():
                        break
                    composed.update(surface_frames(shell("dumpsys", "SurfaceFlinger", "--latency", layer)))
                remaining = deadline - time.monotonic()
                if remaining <= 0 or stopped():
                    break
                time.sleep(min(1, remaining))
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            interruption = str(error)
        finally:
            try:
                logcat.terminate()
                reader.join(timeout=2)
                if reader.is_alive():
                    logcat.kill()
                    reader.join(timeout=2)
            finally:
                if restore:
                    for delay in (0, 0.25, 0.75):
                        time.sleep(delay)
                        try:
                            shell("setprop", prop, previous, timeout=2)
                            if shell("getprop", prop, timeout=2).strip() == previous:
                                break
                        except (OSError, subprocess.SubprocessError):
                            continue
                    else:
                        print("未能确认车机逐帧日志开关已恢复，请检查 ADB 连接。", file=sys.stderr)
    received, submitted = video_frames(logs)
    if not received:
        raise RuntimeError(interruption or ("逐帧采样已终止。" if stopped() else
                           "没有收到逐帧数据，请用这版 APK 进入 CarLink 投屏后再采样。"))
    return video_rows(received, submitted, composed), interruption


def main():
    parser = argparse.ArgumentParser(description="采集 CarWith 连接时间线或 CarLink 视频计时")
    parser.add_argument("--serial", required=True, help="adb devices 中显示的车机序列号")
    parser.add_argument("--adb", default=shutil.which("adb") or
                        str(Path.home() / "Library/Android/sdk/platform-tools/adb"))
    parser.add_argument("--seconds", type=int, default=90, help="采集时长，默认 90 秒")
    parser.add_argument("--video", action="store_true", help="输出逐帧 CSV，对齐 CarLink 收帧、送显和 SurfaceFlinger")
    args = parser.parse_args()
    if not 1 <= args.seconds <= 300:
        parser.error("--seconds 必须在 1 至 300 之间")
    stop_signal = None

    def stop(signum, _frame):
        nonlocal stop_signal
        if stop_signal is None:
            stop_signal = signum

    try:
        if args.video:
            for name in ("SIGINT", "SIGTERM", "SIGHUP"):
                if hasattr(signal, name):
                    signal.signal(getattr(signal, name), stop)
            rows, interruption = capture_video(args.adb, args.serial, args.seconds, lambda: stop_signal is not None)
            writer = csv.writer(sys.stdout)
            writer.writerow(VIDEO_COLUMNS)
            writer.writerows(rows)
            sys.stdout.flush()
            if stop_signal is not None:
                parser.exit(128 + stop_signal, "采样已终止，CSV 已保留收到的数据。\n")
            if interruption:
                parser.exit(1, f"采样中断，CSV 已保留收到的数据。{interruption}\n")
        else:
            print("等待第一条 ap0 状态后，在手机上点一次 CarWith。", file=sys.stderr)
            for event in capture(args.adb, args.serial, args.seconds):
                print(event, flush=True)
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        parser.exit(128 + stop_signal if stop_signal is not None else 1, f"{error}\n")


if __name__ == "__main__":
    main()
