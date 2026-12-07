"""Patch the E01 test4 SDK for USB Bluetooth and Android 5.1."""
from copy import deepcopy
from pathlib import Path
import re
import shutil
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1])
fallback_frequency = int(sys.argv[2]) if len(sys.argv) > 2 else 0
service_path = root/"smali_classes3/com/share/connect/ble/BluetoothLeService.smali"
service = service_path.read_text()
owner = "Lcom/share/connect/ble/BluetoothLeService;"
usb = "Lcom/share/connect/ble/E01UsbBle;"
boot = "Lcom/share/connect/ble/E01ProjectionBoot;"

def insert(text, signature, code):
    start = text.index(signature + "\n")
    line = re.search(r"(?m)^    \.locals \d+\n", text[start:])
    assert line
    offset = start + line.end()
    return text[:offset] + "\n" + code + "\n" + text[offset:]


def edit_method(path, signature, edit):
    code = path.read_text()
    start = code.index(f".method {signature}\n")
    end = code.index(".end method\n", start) + len(".end method\n")
    path.write_text(code[:start] + edit(code[start:end]) + code[end:])


def cut(start, end, replacement=""):
    def edit(code):
        left = code.index(start) + len(start)
        right = code.index(end, left)
        return code[:left] + replacement + code[right:]
    return edit


def strip_byd_channels(root):
    smali = root / "smali"
    app = smali / "com/andrerinas/openheadunit"
    settings = app / "main/SettingsFragment.smali"
    fields = "Lcom/andrerinas/openheadunit/main/SettingsFragment;->"
    byd_pref = fields + "pendingBydNavigationEnabled:Ljava/lang/Boolean;"
    cluster_pref = fields + "pendingClusterMapEnabled:Ljava/lang/Boolean;"
    edit_method(settings, "private final updateSettingsList()V",
                cut("    :cond_1b\n", "    .line 131\n"))
    edit_method(settings, "private final checkChanges()V",
                cut("    if-eqz v0, :cond_43\n",
                    f"    iget-object v0, p0, {cluster_pref}\n"))
    edit_method(settings, "private final saveSettings()V", cut("    :cond_2\n", "    :cond_4\n"))
    for signature, next_line in (
        ("private final reloadPendingStateFromSettings()V", 39),
        ("public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V", 66),
    ):
        edit_method(settings, signature,
                    cut(f"    iput-object v0, p0, {fields}pendingUseGps:Ljava/lang/Boolean;\n",
                        f"    .line {next_line}\n"))
    code = settings.read_text()
    pending_field = ".field private pendingBydNavigationEnabled:Ljava/lang/Boolean;\n\n"
    assert code.count(pending_field) == 1
    settings.write_text(code.replace(pending_field, ""))
    for signature in (
        "public static synthetic X(Landroid/content/DialogInterface;I)V",
        "public static synthetic p(Lcom/andrerinas/openheadunit/main/SettingsFragment;"
        "Ljava/lang/String;Landroid/content/DialogInterface;I)V",
        "public static final synthetic access$setPendingBydNavigationEnabled$p("
        "Lcom/andrerinas/openheadunit/main/SettingsFragment;Ljava/lang/Boolean;)V",
        "public static final synthetic access$showBydChannelDiagnostics("
        "Lcom/andrerinas/openheadunit/main/SettingsFragment;)V",
        "private final copyBydChannelDiagnostics(Ljava/lang/String;)V",
        "private final showBydChannelDiagnostics()V",
        "private static final showBydChannelDiagnostics$lambda$87(Landroid/content/DialogInterface;I)V",
        "private static final showBydChannelDiagnostics$lambda$88(Lcom/andrerinas/openheadunit/main/SettingsFragment;Ljava/lang/String;Landroid/content/DialogInterface;I)V",
    ):
        edit_method(settings, signature, lambda _: "")

    edit_method(app / "main/MainActivity.smali", "protected onCreate(Landroid/os/Bundle;)V",
                cut("->onCreate(Landroid/os/Bundle;)V\n", "    .line 16\n"))
    service = app / "aap/AapService.smali"
    for signature in ("public onDestroy()V", "public onTaskRemoved(Landroid/content/Intent;)V"):
        edit_method(service, signature, cut("    .line 1\n", "    .line 4\n"))

    # Open standard Android Wi-Fi settings without the DiLink home-screen detour.
    edit_method(settings, "private final openCarClientWifiSettings()V",
                cut("    invoke-direct {v0, v1}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V\n",
                    "    :try_start_1\n"))
    edit_method(smali / "a1/g1.smali", "public final b(Landroid/content/Context;Landroid/content/Intent;)V",
                cut("    invoke-static {p2, v0}, Lv3/l;->f(Ljava/lang/Object;Ljava/lang/String;)V\n",
                    "    :try_start_1\n"))
    preferences = smali / "a1/b1.smali"
    edit_method(preferences, "public final F()Z", lambda _: "")
    edit_method(preferences, "public final u2(Z)V", lambda _: "")

    # The two remaining y0 classes are Android signing helpers used by the updater.
    byd_classes = [path for path in (smali / "y0").glob("*.smali") if path.stem not in {"s", "t"}]
    byd_classes.extend(settings.with_name(name + ".smali") for name in (
        "SettingsFragment$updateSettingsList$20", "SettingsFragment$updateSettingsList$21", "e6", "f6",
    ))
    removed = [f"L{path.relative_to(smali).with_suffix('').as_posix()};" for path in byd_classes]
    removed.extend((byd_pref, "La1/b1;->F()Z", "La1/b1;->u2(Z)V", fields + "access$showBydChannelDiagnostics"))
    references = re.compile("|".join(map(re.escape, removed)))
    for path in byd_classes:
        path.unlink()
    for dex in root.glob("smali*"):
        for path in dex.rglob("*.smali"):
            match = references.search(path.read_text())
            if match:
                raise ValueError(f"Reference to removed BYD code in {path}: {match.group()}")
    shutil.rmtree(root / "assets/byd-hud-icons")


def strip_carlink_updates(root):
    smali = root / "smali"
    app = smali / "com/andrerinas/openheadunit"
    application = app / "App.smali"
    edit_method(application, "public onCreate()V", cut("    .line 168\n", "    .line 187\n"))
    for signature in ("public static synthetic a(Lcom/andrerinas/openheadunit/App;)V",
                      "private static final h(Lcom/andrerinas/openheadunit/App;)V"):
        edit_method(application, signature, lambda _: "")

    main = app / "main"
    drive = main / "DriveSettingsFragment.smali"
    drive_type = "Lcom/andrerinas/openheadunit/main/DriveSettingsFragment;"
    view = "Landroid/view/View;"
    edit_method(drive, "public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
                cut("    .line 196\n    :cond_0\n", "    return-void\n"))
    for signature in (
        f"public static final synthetic access$hostContext({drive_type})Landroid/content/Context;",
        f"public static final synthetic access$refreshUpdateBadge({drive_type}{view})V",
        "private final hostContext()Landroid/content/Context;",
        f"public static synthetic j({drive_type}{view})V",
        f"private static final onViewCreated$lambda$3({drive_type}{view})V",
        f"private final refreshUpdateBadge({view})V",
        "public onDestroyView()V",
        "public onResume()V",
    ):
        edit_method(drive, signature, lambda _: "")

    settings = main / "SettingsFragment.smali"
    edit_method(settings, "private final updateSettingsList()V", cut("    .line 496\n", "    .line 502\n"))
    edit_method(settings, "public constructor <init>()V", cut("    .line 428\n", "    .line 440\n"))
    edit_method(settings, "public onDestroyView()V", lambda _: "")
    edit_method(settings, "public static final synthetic access$getUpdateController$p("
                "Lcom/andrerinas/openheadunit/main/SettingsFragment;)Lcom/miauto/app/update/UpdatePromptController;",
                lambda _: "")
    for path, modifiers in ((drive, "private"), (settings, "private final")):
        field = f".field {modifiers} updateController:Lcom/miauto/app/update/UpdatePromptController;\n\n"
        code = path.read_text()
        assert code.count(field) == 1, path
        path.write_text(code.replace(field, ""))

    for path in (smali / "s0/g.smali", main / "p1.smali", main / "DriveSettingsFragment$onViewCreated$3.smali",
                 main / "SettingsFragment$updateController$1.smali", main / "SettingsFragment$updateSettingsList$76.smali"):
        path.unlink()
    for dex in (smali, root / "smali_classes2"):
        shutil.rmtree(dex / "com/miauto/app/update")

    about = main / "AboutFragment.smali"
    edit_method(about, "public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
                cut("    .line 121\n", "    .line 141\n"))
    for signature in ("private final changelogAsset()Ljava/lang/String;",
                      "private final parseMarkdownToHtml(Ljava/lang/String;)Ljava/lang/String;"):
        edit_method(about, signature, lambda _: "")
    about.write_text(about.read_text().replace("MiAuto source and releases", "MiAuto · GitHub", 1))


def patch_carlink_headlight(root):
    reader = "Lcom/share/connect/ble/E01HeadlightMode;"
    edit_method(root / "smali/a1/q0.smali", "public final e(Landroid/content/Context;)I",
                cut("    invoke-static {p1, v0}, Lv3/l;->f(Ljava/lang/Object;Ljava/lang/String;)V\n",
                    "    :try_start_0\n", f"""
    invoke-static {{p1}}, {reader}->current(Landroid/content/Context;)I
    move-result v0
    if-ltz v0, :e01_legacy_car_mode
    return v0

    :e01_legacy_car_mode
"""))
    probe = root / "smali_classes2/com/miauto/app/DayNightProbe.smali"
    probe_type = "Lcom/miauto/app/DayNightProbe;"
    sample_interval = f"{probe_type}->e01SampleInterval()J"
    edit_method(probe, "private armSample()V", cut("    .line 12\n", "    .line 13\n", f"""
    invoke-virtual {{p0}}, {sample_interval}
    move-result-wide v2

"""))
    probe.write_text(probe.read_text() + f"""
.method final e01SampleInterval()J
    .locals 2

    invoke-direct {{p0}}, {probe_type}->currentNightModeOrdinal()I
    move-result v0
    invoke-static {{v0}}, {reader}->carLinkSampleInterval(I)J
    move-result-wide v0
    return-wide v0
.end method
""")
    edit_method(probe.with_name("DayNightProbe$7.smali"), "public run()V",
                cut("    .line 20\n", "    .line 21\n", f"""
    invoke-virtual {{v0}}, {sample_interval}
    move-result-wide v5

"""))


def patch_shared_launcher_settings(root):
    smali = root / "smali"
    main = smali / "com/andrerinas/openheadunit/main"
    settings_list = "private final updateSettingsList()V"
    settings = main / "SettingsFragment.smali"
    edit_method(settings, settings_list, cut("    .line 388\n", "    .line 393\n"))

    # Reuse the original settings row and save button with the CarLink boot preference.
    auto_start = main / "AutoStartFragment.smali"
    fragment = "Landroidx/fragment/app/Fragment;"
    context = "Landroid/content/Context;"

    def gate_boot_row(code):
        begin = code.index("    .line 56\n")
        end = code.index("    .line 93\n", begin)
        return code[:begin] + f"""    const/4 v15, 0x0
    invoke-static {{}}, {boot}->supported()Z
    move-result v4
    if-eqz v4, :e01_after_boot_row

""" + code[begin:end] + "    :e01_after_boot_row\n" + code[end:]

    edit_method(auto_start, settings_list, gate_boot_row)
    edit_method(auto_start, "public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
                cut("    const/4 v1, 0x0\n", "    .line 40\n", f"""
    invoke-virtual {{p0}}, {fragment}->requireContext(){context}
    move-result-object p2
    invoke-static {{p2}}, {boot}->enabled({context})Z

"""))
    edit_method(auto_start, "private final checkChanges()V", cut("    .line 2\n", "    .line 15\n", f"""    const/4 v2, 0x0
    const-string v3, "settings"
    invoke-virtual {{p0}}, {fragment}->requireContext(){context}
    move-result-object v1
    invoke-static {{v1}}, {boot}->enabled({context})Z

"""))
    save = "private final saveSettings()V"
    edit_method(auto_start, save, cut("    .line 13\n    move-result v0\n", "    :cond_1\n", f"""
    invoke-virtual {{p0}}, {fragment}->requireContext(){context}
    move-result-object v4
    invoke-static {{v4, v0}}, {boot}->setEnabled({context}Z)V

"""))
    # Other wake triggers still use the original overlay and foreground service checks.
    edit_method(auto_start, save, cut("    .line 410\n", "    .line 418\n"))
    edit_method(auto_start, save, cut("    .line 505\n", "    :cond_1e\n",
                                      "    if-eqz v0, :cond_1f\n\n"))
    edit_method(auto_start, "public onResume()V", cut("    if-nez v0, :cond_11\n", "    :goto_0\n", """
    const/4 v1, 0x0
    const-string v3, "settings"
    const/4 v4, 0x1
    const/4 v5, 0x0
    const/4 v0, 0x0

"""))

    edit_method(smali / "a1/b1.smali", "public final l()Z", lambda _: f""".method public final l()Z
    .locals 1
    iget-object v0, p0, La1/b1;->a:Landroid/content/Context;
    invoke-static {{v0}}, {boot}->requestsCarLinkDirect5Ghz(Landroid/content/Context;)Z
    move-result v0
    return v0
.end method
""")

    for qualifier, title, body in (
        ("values", "Wi-Fi Direct channel 149",
         "Request channel 149 instead of 36 for Wi-Fi Direct. Enable Request 5 GHz in E01 settings first."),
        ("values-zh-rCN", "Wi-Fi Direct 优先 149 信道",
         "Wi-Fi Direct 建组时请求 149 信道。关闭时请求 36。先在 E01 设置开启「请求 5 GHz」。"),
    ):
        path = root / "res" / qualifier / "strings.xml"
        resources = ET.parse(path)
        resources.find("./string[@name='ask_five_ghz_upper']").text = title
        resources.find("./string[@name='ask_five_ghz_upper_description']").text = body
        resources.write(path, encoding="utf-8", xml_declaration=True)

    boot_descriptions = {
        "values": "Prepare CarLink at startup and open projection when a paired phone connects.",
        "values-zh-rCN": "车机开机后在后台准备 CarLink，已配对手机连上后自动打开投屏。",
    }
    for path in (root / "res").glob("values*/strings.xml"):
        resources = ET.parse(path)
        description = resources.find("./string[@name='auto_start_on_boot_description']")
        if description is None:
            continue
        if path.parent.name in boot_descriptions:
            description.text = boot_descriptions[path.parent.name]
        else:
            resources.getroot().remove(description)
        resources.write(path, encoding="utf-8", xml_declaration=True)


def patch_carlink_touch(root, sdk):
    dispatch = "Lcom/share/connect/ble/E01CarLinkTouch;"
    sender = "Lcom/share/connect/ble/E01CarLinkTouch$Sender;"
    uibc = "Lcom/ucar/vehiclesdk/control/UibcManager;"
    adapter = "Lcom/ucar/vehiclesdk/UCarAdapter;"
    session_id = f"{uibc}->mSessionID:Ljava/lang/String;"
    signature = "sendTouchEvent(II[I[I[I)Z"
    enqueue = "enqueueTouchEvent(II[I[I[I)Z"
    send = "sendTouchForSession(II[I[I[ILjava/lang/String;)Z"
    reset = f"    invoke-static {{}}, {dispatch}->reset()V"

    uibc_path = sdk / "com/ucar/vehiclesdk/control/UibcManager.smali"
    text = uibc_path.read_text()
    start = text.index(f".method public {signature}\n")
    end = text.index(".end method\n", start) + len(".end method\n")
    direct = text[start:end].replace(signature, send, 1)
    direct = direct.replace('    const-string v0, ", "\n\n', "", 1)
    action_log = direct.index("    new-instance v1, Ljava/lang/StringBuilder;", direct.index("    :cond_2\n"))
    action_end = direct.index("    .line 121\n", action_log)
    direct = direct[:action_log] + direct[action_end:]
    coordinate_log = direct.index("    .line 141\n")
    coordinate_end = direct.index("    .line 129\n    .end local v5", coordinate_log)
    direct = direct[:coordinate_log] + direct[coordinate_end:]
    native_session = f"    iget-object v4, p0, {session_id}"
    assert direct.count(native_session) == 1
    # An in-flight write carries the ID captured before the SDK prepares the packet.
    direct = direct.replace(native_session, "    move-object/from16 v4, p6")
    text = text[:start] + f""".method public {signature}
    .locals 7
    move-object v0, p0
    move v1, p1
    move v2, p2
    move-object v3, p3
    move-object v4, p4
    move-object v5, p5
    iget-object v6, p0, {session_id}
    invoke-virtual/range {{v0 .. v6}}, {uibc}->{send}
    move-result v0
    return v0
.end method

.method public {enqueue}
    .locals 1
    invoke-static/range {{p0 .. p5}}, {dispatch}->enqueue({sender}II[I[I[I)Z
    move-result v0
    return v0
.end method

""" + direct + text[end:]
    text = text.replace('.source "UibcManager.java"\n', f'.source "UibcManager.java"\n\n.implements {sender}\n', 1)
    text = text.replace(".field private mSessionID:", ".field private volatile mSessionID:", 1)
    assign_session = f"    iput-object p1, p0, {session_id}"
    assert text.count(assign_session) == 1
    uibc_path.write_text(text.replace(assign_session, f"{assign_session}\n\n{reset}"))

    adapter_path = sdk / "com/ucar/vehiclesdk/UCarAdapter.smali"
    text = adapter_path.read_text()
    start = text.index(f".method public {signature}\n")
    end = text.index(".end method\n", start) + len(".end method\n")
    adapter_path.write_text(text[:end] + "\n" + text[start:end].replace(signature, enqueue) + text[end:])

    manager_path = root / "smali_classes2/com/miauto/app/IccoaManager.smali"
    text = manager_path.read_text()
    assert text.count(f"{adapter}->{signature}") == 1
    text = text.replace(f"{adapter}->{signature}", f"{adapter}->{enqueue}")
    for method in ("disconnectSession", "stop"):
        text = insert(text, f".method public {method}()V", reset)
    manager_path.write_text(text)


def patch_carlink_video_timing(sdk):
    vehiclesdk = sdk / "com/ucar/vehiclesdk"
    queue = "Lcom/ucar/vehiclesdk/player/VideoQueueManager;"
    frame = "Lcom/ucar/vehiclesdk/player/VideoBufferUnit;"
    timing = "Lcom/share/connect/ble/E01CarLinkVideoTiming;"
    received_at = f"{frame}->e01ReceivedAtNanos:J"
    stats = f"{queue}->e01VideoTiming:{timing}"
    clock = "    invoke-static {}, Ljava/lang/System;->nanoTime()J"
    listener = (".method public onVideoDataReceived(Ljava/lang/String;"
                "Lcom/ucar/vehiclesdk/UCarCommon$VideoType;I[BJ)V\n")
    offer = f"    invoke-virtual {{v0, v1, p5, p6}}, {queue}->putData(Ljava/nio/ByteBuffer;J)V"
    put = (".method public declared-synchronized putData(Ljava/nio/ByteBuffer;J)V\n"
           "    .locals 7\n"
           '    .param p1, "data"    # Ljava/nio/ByteBuffer;\n'
           '    .param p2, "presentationTimeUs"    # J\n')
    enqueue = "    invoke-interface {v3, v2}, Ljava/util/concurrent/BlockingQueue;->put(Ljava/lang/Object;)V"
    for path, changes in (
        ("cast/CastManager$1.smali", (
            (listener + "    .locals 2\n", listener + "    .locals 6\n"),
            ("    .line 47\n", f"{clock}\n    move-result-wide v4\n\n    .line 47\n"),
            (offer, f"""    move-wide v2, p5
    invoke-virtual/range {{v0 .. v5}}, {queue}->putData(Ljava/nio/ByteBuffer;JJ)V"""),
        )),
        ("player/VideoBufferUnit.smali", (
            (".field private presentationTimeUs:J\n",
             ".field private presentationTimeUs:J\n\n.field e01ReceivedAtNanos:J\n"),
        )),
        ("player/VideoQueueManager.smali", (
            ("# instance fields\n", f"# instance fields\n.field final e01VideoTiming:{timing}\n\n"),
            ("    invoke-direct {p0}, Ljava/lang/Object;-><init>()V", f"""    invoke-direct {{p0}}, Ljava/lang/Object;-><init>()V

    new-instance v0, {timing}
    invoke-direct {{v0}}, {timing}-><init>()V
    iput-object v0, p0, {stats}"""),
            (put, put.replace(";J)V", ";JJ)V", 1) + f"""    .param p4, "receivedAtNanos"    # J

    iget-object v0, p0, {stats}
    invoke-virtual {{p1}}, Ljava/nio/ByteBuffer;->remaining()I
    move-result v1
    iget-object v2, p0, {queue}->mBufferQueue:Ljava/util/concurrent/BlockingQueue;
    invoke-interface {{v2}}, Ljava/util/concurrent/BlockingQueue;->size()I
    move-result v2
    invoke-virtual {{v0, p4, p5, v1, v2}}, {timing}->onReceived(JII)V
"""),
            # Stamp pooled frames before the decoder can take them.
            (enqueue, f"    iput-wide p4, v2, {received_at}\n\n{enqueue}"),
            (".method public clearData()V\n    .locals 2\n", f""".method public clearData()V
    .locals 2

    iget-object v0, p0, {stats}
    invoke-virtual {{v0}}, {timing}->reset()V
"""),
        )),
    ):
        path = vehiclesdk / path
        code = path.read_text()
        for old, new in changes:
            assert code.count(old) == 1, (path, old)
            code = code.replace(old, new, 1)
        path.write_text(code)


def patch_carlink_low_latency(sdk):
    path = sdk / "com/ucar/vehiclesdk"
    decoder = "Lcom/share/connect/ble/E01CarLinkDecoder;"
    player = "Lcom/ucar/vehiclesdk/player/VideoPlayerV2;"
    codec = "Landroid/media/MediaCodec;"
    display = "Lcom/share/connect/ble/E01CarLinkDisplay;"
    # Only override the local playback request. Keep the capabilities sent to the phone intact.
    file = path / "UCarAdapter.smali"
    code = file.read_text()
    read_flag = ("    invoke-virtual {v0}, Lcom/ucar/vehiclesdk/UCarConfig;->isSupportLowLatencyDecodingMode()Z\n"
                 "\n    move-result v5")
    assert code.count(read_flag) == 1, file
    file.write_text(code.replace(read_flag, read_flag + f"""
    invoke-static {{}}, {display}->isLegacyE01()Z
    move-result v0
    if-eqz v0, :e01_latency_read
    iget-object v0, p0, Lcom/ucar/vehiclesdk/UCarAdapter;->mContext:Landroid/content/Context;
    invoke-static {{v0}}, Lcom/share/connect/ble/E01CarLinkSettings;->mtkLowLatencyEnabled(Landroid/content/Context;)Z
    move-result v5
    :e01_latency_read"""))

    file = path / "player/VideoPlayerV2.smali"
    code = file.read_text()
    new_format = "    .line 146\n"
    sdk_options = "    if-eqz p4, :cond_2"
    configure = (f"    invoke-virtual {{v3, v0, p1, v4, v1}}, {codec}->configure("
                 "Landroid/media/MediaFormat;Landroid/view/Surface;Landroid/media/MediaCrypto;I)V")
    for anchor in (new_format, sdk_options, configure):
        assert code.count(anchor) == 1, (file, anchor)
    code = code.replace(new_format, new_format + "    :e01_new_format\n", 1)
    code = code.replace(sdk_options, sdk_options + f"""
    invoke-static {{}}, {display}->isLegacyE01()Z
    move-result v3
    if-nez v3, :cond_2""", 1)
    file.write_text(code.replace(configure, f"""    invoke-static {{v3, v0, p1, p4}}, {decoder}->configure({codec}Landroid/media/MediaFormat;Landroid/view/Surface;Z)Z
    move-result v4
    if-nez v4, :e01_latency_configured
    invoke-static {{v3}}, {decoder}->recoverForRetry({codec}){codec}
    move-result-object v3
    iput-object v3, p0, {player}->mCodec:{codec}
    const/4 p4, 0x0
    goto/16 :e01_new_format
    :e01_latency_configured""", 1))


def patch_carlink_video_recovery(sdk):
    path = sdk / "com/ucar/vehiclesdk"
    player = "Lcom/ucar/vehiclesdk/player/VideoPlayerV2;"
    callback = "Lcom/ucar/vehiclesdk/player/VideoPlayerV2$1;"
    queue = "Lcom/ucar/vehiclesdk/player/VideoQueueManager;"
    unit = "Lcom/ucar/vehiclesdk/player/VideoBufferUnit;"
    manager = "Lcom/ucar/vehiclesdk/cast/CastManager;"
    input_type = "Lcom/share/connect/ble/E01CarLinkVideoInput;"
    timing = "Lcom/share/connect/ble/E01CarLinkVideoTiming;"
    input_field = f"{queue}->e01VideoInput:{input_type}"
    stats = f"{queue}->e01VideoTiming:{timing}"
    output_stats = f"{player}->e01OutputTiming:{timing}"
    replay_frame = "Lcom/share/connect/ble/E01CarLinkVideoInput$ReplayFrame;"
    replay_kind = f"{unit}->e01ReplayKind:I"
    disposable = f"{unit}->e01Disposable:Z"
    received_at = f"{unit}->e01ReceivedAtNanos:J"
    render_from = f"{player}->e01RenderFromPts:J"
    video_queue = f"{manager}->mVideoQueueManager:{queue}"
    pending = f"{queue}->mBufferQueue:Ljava/util/concurrent/BlockingQueue;"
    trim = f"{queue}->e01TrimBeforeKeyFrame(Z)V"
    set_paused = f"{queue}->e01SetPaused(Z)V"
    clear = f"    invoke-virtual {{p0}}, {queue}->clearData()V"

    file = path / "player/VideoQueueManager.smali"
    code = file.read_text()
    timing_field = f".field final e01VideoTiming:{timing}"
    timing_init = f"    iput-object v0, p0, {stats}"
    assert code.count(timing_field) == 1 and code.count(timing_init) == 1, file
    code = code.replace(timing_field, timing_field + f"\n.field final e01VideoInput:{input_type}", 1)
    file.write_text(code.replace(timing_init, f"""{timing_init}
    new-instance v0, {input_type}
    invoke-direct {{v0}}, {input_type}-><init>()V
    iput-object v0, p0, {input_field}"""))
    edit_method(file, "private isKeyFrame(Ljava/nio/ByteBuffer;)Z", lambda _: "")
    edit_method(file, "public setMimeType(Ljava/lang/String;)V", lambda _: f""".method public declared-synchronized setMimeType(Ljava/lang/String;)V
    .locals 1
    monitor-enter p0
    :try_start
{clear}
    iget-object v0, p0, {stats}
    invoke-virtual {{v0}}, {timing}->onNewStream()V
    iget-object v0, p0, {input_field}
    invoke-virtual {{v0, p1}}, {input_type}->beginStream(Ljava/lang/String;)V
    :try_end
    .catchall {{:try_start .. :try_end}} :failure
    monitor-exit p0
    return-void
    :failure
    move-exception v0
    monitor-exit p0
    throw v0
.end method
""")

    def clear_video(code):
        header = "    .locals 2\n"
        tail = "    return-void\n.end method"
        assert code.count(header) == 1 and code.count(tail) == 1
        return code.replace("public clearData", "public declared-synchronized clearData").replace(
            header, header + f"""
    monitor-enter p0
    :try_start
    iget-object v0, p0, {input_field}
    invoke-virtual {{v0}}, {input_type}->clearPlayback()V
""", 1).replace(tail, """    :try_end
    .catchall {:try_start .. :try_end} :failure
    monitor-exit p0
    return-void
    :failure
    move-exception v0
    monitor-exit p0
    throw v0
.end method""", 1)

    edit_method(file, "public clearData()V", clear_video)
    # A keyframe can replace stale encoded data without resetting the decoder.
    edit_method(file, "public declared-synchronized putData(Ljava/nio/ByteBuffer;JJ)V",
                cut("    :cond_2\n", "    .line 58\n", f"""
    iget-object v0, p0, {input_field}
    move-object v1, p1
    move-wide v2, p2
    move-wide v4, p4
    invoke-virtual/range {{v0 .. v5}}, {input_type}->prepare(Ljava/nio/ByteBuffer;JJ)Ljava/nio/ByteBuffer;
    move-result-object p1
    if-eqz p1, :goto_1
    iget-object v1, p0, {pending}
    invoke-interface {{v1}}, Ljava/util/concurrent/BlockingQueue;->size()I
    move-result v2
    const/16 v3, 0x30
    invoke-virtual {{v0}}, {input_type}->isKeyFrame()Z
    move-result v4
    if-eqz v4, :e01_video_delta
    invoke-virtual {{v0}}, {input_type}->replacedReplay()Z
    move-result v5
    if-nez v5, :e01_video_replace_backlog
    if-ge v2, v3, :e01_video_replace_backlog
    invoke-interface {{v1}}, Ljava/util/concurrent/BlockingQueue;->peek()Ljava/lang/Object;
    move-result-object v5
    if-eqz v5, :e01_video_enqueue
    check-cast v5, {unit}
    iget-wide v5, v5, {received_at}
    sub-long v5, p4, v5
    const-wide/32 v1, 0xbebc200    # 200 ms
    cmp-long v5, v5, v1
    if-ltz v5, :e01_video_enqueue

    :e01_video_replace_backlog
    const/4 v1, 0x0
    invoke-direct {{p0, v1}}, {trim}
    goto :e01_video_enqueue

    :e01_video_delta
    if-lt v2, v3, :e01_video_enqueue
    const/4 v2, 0x1
    invoke-direct {{p0, v2}}, {trim}
    invoke-interface {{v1}}, Ljava/util/concurrent/BlockingQueue;->size()I
    move-result v2
    if-lt v2, v3, :e01_video_enqueue
    invoke-virtual {{v0}}, {input_type}->isDisposable()Z
    move-result v2
    if-nez v2, :goto_1
    invoke-virtual {{v0}}, {input_type}->requireKeyFrame()V
    invoke-static {{}}, {timing}->backlogWaitingForKeyFrame()V
    goto/16 :goto_1

    :e01_video_enqueue
    move v0, v4
    .local v0, "isKeyFrame":Z

"""))
    code = file.read_text()
    enqueue = "    invoke-interface {v3, v2}, Ljava/util/concurrent/BlockingQueue;->put(Ljava/lang/Object;)V"
    assert code.count(enqueue) == 1, file
    code = code.replace(enqueue, f"""    iget-object v0, p0, {input_field}
    invoke-virtual {{v0}}, {input_type}->isDisposable()Z
    move-result v0
    iput-boolean v0, v2, {disposable}
    invoke-interface {{v3, v2}}, Ljava/util/concurrent/BlockingQueue;->offer(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :e01_video_offer_finished
    iget-object v0, p0, {stats}
    invoke-virtual {{v0, p4, p5}}, {timing}->onAccepted(J)V
    :e01_video_offer_finished""")
    code = insert(code, f".method public getData(){unit}", f"""    invoke-direct {{p0}}, {queue}->e01PollReplay(){unit}
    move-result-object v0
    if-eqz v0, :e01_video_live
    return-object v0
    :e01_video_live""")
    code = insert(code, f".method public declared-synchronized release({unit})V", f"""    iget v0, p1, {replay_kind}
    if-eqz v0, :e01_pool_live_frame
    return-void
    :e01_pool_live_frame""")
    file.write_text(code + f"""
.method private e01TrimBeforeKeyFrame(Z)V
    .locals 7
    .param p1, "keepQueuedKeyFrame"    # Z
    iget-object v0, p0, {pending}
    const/4 v6, 0x0
    if-eqz p1, :e01_trim_batch
    invoke-interface {{v0}}, Ljava/util/concurrent/BlockingQueue;->toArray()[Ljava/lang/Object;
    move-result-object v1
    array-length v2, v1
    add-int/lit8 v2, v2, -0x1
    :e01_find_keyframe
    if-lez v2, :e01_find_disposable
    aget-object v6, v1, v2
    check-cast v6, {unit}
    invoke-virtual {{v6}}, {unit}->isKeyFrame()Z
    move-result v3
    if-nez v3, :e01_trim_batch
    add-int/lit8 v2, v2, -0x1
    goto :e01_find_keyframe

    :e01_trim_batch
    # Drain atomically with take(). Restore the suffix in order while producers are locked out.
    new-instance v1, Ljava/util/ArrayList;
    invoke-direct {{v1}}, Ljava/util/ArrayList;-><init>()V
    invoke-interface {{v0, v1}}, Ljava/util/concurrent/BlockingQueue;->drainTo(Ljava/util/Collection;)I
    move-result v2
    move v3, v2
    if-eqz v6, :e01_trim_prefix
    invoke-virtual {{v1, v6}}, Ljava/util/ArrayList;->indexOf(Ljava/lang/Object;)I
    move-result v3
    if-gez v3, :e01_trim_prefix
    const/4 v3, 0x0

    :e01_trim_prefix
    const/4 v5, 0x0
    :e01_trim_next
    if-ge v5, v2, :e01_trim_report
    invoke-virtual {{v1, v5}}, Ljava/util/ArrayList;->get(I)Ljava/lang/Object;
    move-result-object v4
    if-ge v5, v3, :e01_trim_keep
    check-cast v4, {unit}
    invoke-virtual {{p0, v4}}, {queue}->release({unit})V
    goto :e01_trim_advance
    :e01_trim_keep
    invoke-interface {{v0, v4}}, Ljava/util/concurrent/BlockingQueue;->offer(Ljava/lang/Object;)Z
    :e01_trim_advance
    add-int/lit8 v5, v5, 0x1
    goto :e01_trim_next
    :e01_trim_report
    invoke-static {{v3}}, {timing}->backlogTrimmed(I)V
    return-void

    :e01_find_disposable
    array-length v2, v1
    const/4 v3, 0x0
    :e01_disposable_next
    if-ge v3, v2, :e01_trim_done
    aget-object v4, v1, v3
    check-cast v4, {unit}
    iget-boolean v5, v4, {disposable}
    if-eqz v5, :e01_disposable_advance
    invoke-interface {{v0, v4}}, Ljava/util/concurrent/BlockingQueue;->remove(Ljava/lang/Object;)Z
    move-result v5
    if-eqz v5, :e01_disposable_advance
    invoke-virtual {{p0, v4}}, {queue}->release({unit})V
    return-void
    :e01_disposable_advance
    add-int/lit8 v3, v3, 0x1
    goto :e01_disposable_next

    :e01_trim_done
    return-void
.end method

.method private declared-synchronized e01PollReplay(){unit}
    .locals 7
    monitor-enter p0
    :try_start
    const/4 v6, 0x0
    iget-object v1, p0, {input_field}
    invoke-virtual {{v1}}, {input_type}->pollReplay(){replay_frame}
    move-result-object v0
    if-eqz v0, :done
    invoke-virtual {{v0}}, {replay_frame}->data()Ljava/nio/ByteBuffer;
    move-result-object v2
    iget-wide v3, v0, {replay_frame}->presentationTimeUs:J
    iget-boolean v5, v0, {replay_frame}->keyFrame:Z
    new-instance v6, {unit}
    invoke-direct {{v6, v2, v3, v4, v5}}, {unit}-><init>(Ljava/nio/ByteBuffer;JZ)V
    iget-wide v2, v0, {replay_frame}->receivedAtNanos:J
    iput-wide v2, v6, {received_at}
    invoke-virtual {{v1}}, {input_type}->replayKind()I
    move-result v1
    iput v1, v6, {replay_kind}
    :done
    :try_end
    .catchall {{:try_start .. :try_end}} :failure
    monitor-exit p0
    return-object v6
    :failure
    move-exception v0
    monitor-exit p0
    throw v0
.end method

.method public declared-synchronized e01SetPaused(Z)V
    .locals 1
    monitor-enter p0
    :try_start
    iget-object v0, p0, {input_field}
    invoke-virtual {{v0, p1}}, {input_type}->setPaused(Z)V
    if-eqz p1, :done
{clear}
    :done
    :try_end
    .catchall {{:try_start .. :try_end}} :failure
    monitor-exit p0
    return-void
    :failure
    move-exception v0
    monitor-exit p0
    throw v0
.end method
""")

    file = path / "player/VideoBufferUnit.smali"
    code = file.read_text()
    anchor = ".field e01ReceivedAtNanos:J"
    assert code.count(anchor) == 1, file
    file.write_text(code.replace(anchor, anchor + "\n.field e01ReplayKind:I\n.field e01Disposable:Z", 1))

    file = path / "player/VideoPlayerV2.smali"
    configure = "    move-result-object v0\n\n    .line 148\n"
    code = file.read_text()
    queue_init = f"    iput-object p1, p0, {player}->mVideoQueueManager:{queue}"
    assert code.count(configure) == code.count(queue_init) == 1, file
    code = code.replace(".field private mMimeType:Ljava/lang/String;",
                        ".field private mMimeType:Ljava/lang/String;\n.field volatile e01RenderFromPts:J\n"
                        f".field final e01OutputTiming:{timing}", 1)
    code = code.replace(queue_init, f"""{queue_init}
    iget-object v1, p1, {stats}
    iput-object v1, p0, {output_stats}""", 1)
    code = code.replace(configure, f"""    move-result-object v0

    invoke-static {{p2, p3}}, {input_type}->preferredDecoderCapacity(II)I
    move-result v3
    const-string v4, "max-input-size"
    invoke-virtual {{v0, v4, v3}}, Landroid/media/MediaFormat;->setInteger(Ljava/lang/String;I)V
    iget-object v4, p0, {player}->mMimeType:Ljava/lang/String;
    invoke-static {{v4, p2, p3, v3}}, {timing}->configured(Ljava/lang/String;III)V

    .line 148
""")
    assert code.count("    .line 159\n    new-instance v3, Landroid/os/Bundle;") == 1, file
    code = code.replace("    .line 159\n    new-instance v3, Landroid/os/Bundle;",
                        """    sget v3, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v4, 0x17
    if-lt v3, v4, :e01_decoder_configured

    .line 159
    new-instance v3, Landroid/os/Bundle;""")
    configured = f"    iput-boolean v2, p0, {player}->mIsConfigured:Z"
    assert code.count(configured) == 1, file
    file.write_text(code.replace(configured, "    :e01_decoder_configured\n" + configured))

    file = path / "player/VideoPlayerV2$1.smali"
    edit_method(file, "public synthetic lambda$onInputBufferAvailable$0$VideoPlayerV2$1(Landroid/media/MediaCodec;I)V",
                cut('    .local v1, "inputBuffer":Ljava/nio/ByteBuffer;\n', "    .line 252\n", f"""
    invoke-virtual {{v0}}, {unit}->data()Ljava/nio/ByteBuffer;
    move-result-object v4
    invoke-static {{v4, v1}}, {input_type}->copyToDecoder(Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;)I
    move-result v4
    if-ltz v4, :e01_video_input_too_small

    .local v4, "dataLen":I
"""))
    code = insert(file.read_text(),
                  ".method public onOutputFormatChanged(Landroid/media/MediaCodec;Landroid/media/MediaFormat;)V",
                  f"    invoke-static {{p1, p2}}, {timing}->outputFormat(Landroid/media/MediaCodec;Landroid/media/MediaFormat;)V")
    code = insert(code,
                  ".method public onOutputBufferAvailable(Landroid/media/MediaCodec;ILandroid/media/MediaCodec$BufferInfo;)V",
                  f"""    iget-object v0, p0, {callback}->this$0:{player}
    invoke-static {{v0}}, {player}->access$000({player})Z
    move-result v1
    if-nez v1, :e01_output_active
    return-void
    :e01_output_active
    iget-object v0, v0, {output_stats}
    invoke-virtual {{v0, p1, p3}}, {timing}->onDecoderOutput(Landroid/media/MediaCodec;Landroid/media/MediaCodec$BufferInfo;)I
    move-result v11""")
    output = ".method public onOutputBufferAvailable(Landroid/media/MediaCodec;ILandroid/media/MediaCodec$BufferInfo;)V\n"
    output_start = code.index(output)
    output_end = code.index(".end method", output_start)
    method = code[output_start:output_end]
    discard = "    invoke-virtual {p1, p2, v2}, Landroid/media/MediaCodec;->releaseOutputBuffer(IZ)V"
    released = "    :goto_0\n    goto :goto_1"
    for anchor in ("    .locals 11\n", discard, released):
        assert method.count(anchor) == 1, (file, anchor)
    # Keep the timestamp already passed to the Surface as the frame's correlation key.
    method = (method.replace("    .locals 11\n", "    .locals 12\n", 1)
              .replace(discard, discard + "\n    const-wide/16 v4, 0x0", 1)
              .replace(released, f"""    :goto_0
    iget-object v0, p0, {callback}->this$0:{player}
    iget-object v0, v0, {output_stats}
    invoke-virtual {{v0, p1, v11, v4, v5}}, {timing}->onOutputReleased(Landroid/media/MediaCodec;IJ)V
    goto :goto_1""", 1))
    code = code[:output_start] + method + code[output_end:]
    release_and_return = "    .line 260\n    goto :goto_5"
    encode_pts = "    mul-long v9, v5, v2"
    submit = "    invoke-virtual/range {v5 .. v11}, Landroid/media/MediaCodec;->queueInputBuffer(IIIJI)V"
    choose_render = '    .local v0, "render":Z'
    for anchor in (release_and_return, encode_pts, submit, choose_render, "    .line 254\n"):
        assert code.count(anchor) == 1, (file, anchor)
    # Codec output can arrive on another thread as soon as the input is submitted.
    code = code.replace(encode_pts, encode_pts + f"""
    iget v1, v0, {replay_kind}
    const/4 v8, 0x2
    if-ne v1, v8, :e01_video_submit
    iget-object v8, p0, {callback}->this$0:{player}
    add-long v5, v9, v2
    iput-wide v5, v8, {render_from}
    :e01_video_submit""", 1)
    code = code.replace(submit, f"""    move v6, v8
    move-wide v7, v9
    iget-wide v9, v0, {received_at}
    iget v11, v0, {replay_kind}
    move-object v4, p1
    move v5, p2
    iget-object v3, p0, {callback}->this$0:{player}
    invoke-static {{v3}}, {player}->access$1400({player}){queue}
    move-result-object v3
    iget-object v3, v3, {stats}
    invoke-virtual/range {{v3 .. v11}}, {timing}->queueInput(Landroid/media/MediaCodec;IIJJI)V""", 1)
    code = code.replace(choose_render, f"""    if-eqz v0, :e01_video_render_checked
    iget-object v4, p0, {callback}->this$0:{player}
    iget-wide v4, v4, {render_from}
    iget-wide v6, p3, Landroid/media/MediaCodec$BufferInfo;->presentationTimeUs:J
    cmp-long v4, v6, v4
    if-gez v4, :e01_video_render_checked
    const/4 v0, 0x0
    :e01_video_render_checked
{choose_render}""", 1)
    first_output = "    if-gez v4, :cond_1\n\n    .line 284"
    assert code.count(first_output) == 1, file
    code = code.replace(first_output, first_output.replace("if-gez", "if-gtz"), 1)
    file.write_text(code.replace(release_and_return, f"""{release_and_return}

    :e01_video_input_too_small
    const/4 v5, -0x1
    if-eqz v1, :e01_video_input_checked
    invoke-virtual {{v1}}, Ljava/nio/ByteBuffer;->capacity()I
    move-result v5
    :e01_video_input_checked
    iget-object v2, p0, {callback}->this$0:{player}
    const/4 v3, 0x1
    invoke-static {{v2, v3}}, {player}->access$1502({player}Z)Z
    invoke-static {{v2}}, {player}->access$1400({player}){queue}
    move-result-object v2
    invoke-virtual {{v0}}, {unit}->data()Ljava/nio/ByteBuffer;
    move-result-object v4
    invoke-virtual {{v4}}, Ljava/nio/ByteBuffer;->remaining()I
    move-result v4
    iget-object v3, v2, {stats}
    invoke-virtual {{v3, v4, v5}}, {timing}->inputTooSmall(II)V
    invoke-virtual {{v2, v0}}, {queue}->release({unit})V
    const/4 v0, 0x0
    goto/16 :goto_0
"""))

    file = path / "cast/CastManager.smali"
    code = file.read_text()
    registration = "    .line 109\n    iget-object v2, v0, " + manager + "->mWfdListener:"
    unregistration = "    .line 119\n    const/4 v0, 0x0"
    decoder_start = f"    .line 141\n    iget-object v0, v1, {manager}->mVideoPlayer:{player}"
    for anchor in (registration, unregistration, decoder_start):
        assert code.count(anchor) == 1, file
    code = code.replace(registration, f"""    invoke-direct {{v0}}, {manager}->e01ClearVideoStream()V
    iget-object v2, v0, {video_queue}
    const/4 v3, 0x0
    invoke-virtual {{v2, v3}}, {set_paused}
{registration}""")
    code = code.replace(unregistration, f"""    invoke-direct {{p0}}, {manager}->e01ClearVideoStream()V
{unregistration}""")
    code = code.replace(decoder_start, f"""    # Seed replay before callbacks can block in getData().
    iget-object v0, v1, {video_queue}
    const/4 v3, 0x0
    invoke-virtual {{v0, v3}}, {set_paused}
{decoder_start}""")
    file.write_text(code)


def patch_carlink_video_lifecycle(root, sdk):
    path = sdk / "com/ucar/vehiclesdk"
    adapter = "Lcom/ucar/vehiclesdk/UCarAdapter;"
    manager = "Lcom/ucar/vehiclesdk/cast/CastManager;"
    player = "Lcom/ucar/vehiclesdk/player/VideoPlayerV2;"
    queue = "Lcom/ucar/vehiclesdk/player/VideoQueueManager;"
    timing = "Lcom/share/connect/ble/E01CarLinkVideoTiming;"
    listener = "Lcom/ucar/vehiclesdk/IAppSurfaceStateListener;"
    surface = "Landroid/view/Surface;"
    token = f"{manager}->e01VideoStartToken:Ljava/lang/Object;"
    get_token = f"{manager}->e01GetVideoStartToken()Ljava/lang/Object;"
    invalidate = f"{manager}->e01InvalidateVideoStarts()V"
    shown = f"{manager}->e01LastShownTime:J"
    set_shown = f"{manager}->e01SetLastShownTime(J)V"
    video_queue = f"{manager}->mVideoQueueManager:{queue}"
    set_paused = f"{queue}->e01SetPaused(Z)V"
    old_start = f"startCast({surface}IIZJ{listener})Z"
    start = f"startCast({surface}IIZ{listener}Ljava/lang/Object;)Z"

    file = path / "cast/CastManager.smali"
    code = file.read_text()
    field = f".field private final mVideoQueueManager:{queue}"
    init = f"    iput-object v0, p0, {video_queue}"
    assert code.count(field) == 1 and code.count(init) == 1, file
    code = code.replace(field, field + "\n.field private volatile e01VideoStartToken:Ljava/lang/Object;\n"
                        ".field private volatile e01LastShownTime:J", 1)
    file.write_text(code.replace(init, init + f"\n    invoke-direct {{p0}}, {invalidate}", 1))

    def pause(code):
        anchor = "    :try_start_0\n"
        assert code.count(anchor) == 1, file
        return code.replace(anchor, anchor + f"""    invoke-direct {{p0}}, {invalidate}
    sget v0, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v1, 0x17
    if-ge v0, v1, :e01_pause_modern
    iget-object v0, p0, {video_queue}
    const/4 v1, 0x1
    invoke-virtual {{v0, v1}}, {set_paused}
    invoke-direct {{p0}}, {manager}->stopCast()V
    goto :cond_0
    :e01_pause_modern
""", 1)

    edit_method(file, "public declared-synchronized pauseCast()V", pause)

    def start_video(code):
        code = code.replace(old_start, start, 1)
        code = re.sub(r"(?m)^    \.(?:param|end local|restart local) p5[^\n]*\n", "", code)
        code = re.sub(r"(?m)^    (\.(?:param|end local|restart local)) p7", r"    \1 p5", code)
        anchor = "    :try_start_0\n"
        stale = "    return v2\n\n    .line 132"
        shown_time = "    move-wide/from16 v8, p5"
        has_error = f"    invoke-virtual {{v0}}, {player}->hasError()Z"
        recreate = f"    .line 136\n    iget-object v0, v1, {manager}->mVideoPlayer:{player}"
        for match in (anchor, stale, shown_time, has_error, recreate, "    move-object/from16 v10, p7"):
            assert code.count(match) == 1, (file, match)
        code = code.replace(anchor, anchor + f"""    move-object/from16 v2, p6
    iget-object v3, v1, {token}
    if-ne v2, v3, :e01_stale_video_start
""", 1)
        code = code.replace(stale, """    return v2

    :e01_stale_video_start
    monitor-exit p0
    const/4 v2, 0x0
    return v2

    .line 132""", 1)
        code = code.replace(shown_time, f"    iget-wide v8, v1, {shown}", 1)
        code = code.replace("    move-object/from16 v10, p7", "    move-object/from16 v10, p5", 1)
        # API 22 needs a new codec to change the output surface.
        code = code.replace(has_error, """    sget v2, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v3, 0x17
    if-lt v2, v3, :e01_recreate_video_player
""" + has_error, 1)
        return code.replace(recreate, f"""    :e01_recreate_video_player
    iget-object v2, v1, {video_queue}
    const/4 v3, 0x1
    invoke-virtual {{v2, v3}}, {set_paused}
{recreate}""", 1)

    edit_method(file, "public declared-synchronized " + old_start, start_video)
    file.write_text(file.read_text() + f"""
.method private e01InvalidateVideoStarts()V
    .locals 1
    new-instance v0, Ljava/lang/Object;
    invoke-direct {{v0}}, Ljava/lang/Object;-><init>()V
    iput-object v0, p0, {token}
    return-void
.end method

.method public final e01GetVideoStartToken()Ljava/lang/Object;
    .locals 1
    iget-object v0, p0, {token}
    return-object v0
.end method

.method public final e01SetLastShownTime(J)V
    .locals 0
    iput-wide p1, p0, {shown}
    return-void
.end method

.method private declared-synchronized e01ClearVideoStream()V
    .locals 2
    monitor-enter p0
    :try_start
    invoke-direct {{p0}}, {invalidate}
    invoke-direct {{p0}}, {manager}->stopCast()V
    const-wide/16 v0, 0x0
    iput-wide v0, p0, {shown}
    const/4 v0, 0x0
    iput-object v0, p0, {manager}->mMimeType:Ljava/lang/String;
    iget-object v1, p0, {video_queue}
    invoke-virtual {{v1, v0}}, {queue}->setMimeType(Ljava/lang/String;)V
    :try_end
    .catchall {{:try_start .. :try_end}} :failure
    monitor-exit p0
    return-void
    :failure
    move-exception v0
    monitor-exit p0
    throw v0
.end method
""")

    task = "Lcom/ucar/vehiclesdk/-$$Lambda$UCarAdapter$-y0UWoUNLDafu5oZM0fzCWcLVDo;"
    task_token = f"{task}->e01VideoStartToken:Ljava/lang/Object;"
    old_constructor = f"<init>({adapter}II{surface}{listener})V"
    constructor = f"<init>({adapter}II{surface}{listener}Ljava/lang/Object;)V"
    old_run = f"lambda$startCast$25$UCarAdapter(II{surface}{listener})V"
    run = f"lambda$startCast$25$UCarAdapter(II{surface}{listener}Ljava/lang/Object;)V"
    adapter_manager = f"{adapter}->mCastManager:{manager}"
    file = path / "UCarAdapter.smali"
    code = file.read_text()
    init = f"    .line 179\n    const-wide/16 v2, 0x0\n\n    iput-wide v2, p0, {adapter}->mLastShownTime:J\n\n"
    update = f"    iput-wide v10, v7, {adapter}->mLastShownTime:J"
    field = ".field private mLastShownTime:J\n\n"
    for anchor in (init, update, field):
        assert code.count(anchor) == 1, (file, anchor)
    code = code.replace(init, "", 1).replace(field, "", 1)
    file.write_text(code.replace(update, f"""    iget-object v0, v7, {adapter_manager}
    if-eqz v0, :goto_1
    invoke-virtual {{v0, v10, v11}}, {set_shown}""", 1))

    def enqueue_start(code):
        construct = f"    invoke-direct/range {{v3 .. v8}}, {task}->{old_constructor}"
        create = f"    new-instance v1, {task}"
        assert code.count(construct) == 1 and code.count(create) == 1, file
        code = code.replace(create, f"""    iget-object v2, p0, {adapter_manager}
    if-eqz v2, :cond_1
    invoke-virtual {{v2}}, {get_token}
    move-result-object v9
{create}""", 1)
        return code.replace(".locals 9", ".locals 10", 1).replace(
            construct, f"    invoke-direct/range {{v3 .. v9}}, {task}->{constructor}", 1)

    edit_method(file, f"public startCast({surface}II{listener})Z", enqueue_start)

    def run_start(code):
        left = f"    iget-wide v6, p0, {adapter}->mLastShownTime:J"
        call = f"    invoke-virtual/range {{v1 .. v8}}, {manager}->{old_start}"
        code = cut(left + "\n", call, "\n    move-object v2, p3\n"
                   "    move-object v6, p4\n    move-object v7, p5\n\n")(code)
        return code.replace(old_run, run, 1).replace(left + "\n", "", 1).replace(
            call, f"    invoke-virtual/range {{v1 .. v7}}, {manager}->{start}", 1)

    edit_method(file, "public synthetic " + old_run, run_start)
    file = path / (task.rsplit("/", 1)[1][:-1] + ".smali")
    code = file.read_text()
    last_field = f".field public final synthetic f$4:{listener}"
    store_listener = f"    iput-object p5, p0, {task}->f$4:{listener}"
    invoke_start = f"    invoke-virtual {{v0, v1, v2, v3, v4}}, {adapter}->{old_run}"
    for anchor in (last_field, store_listener, invoke_start, old_constructor, "    .locals 5\n"):
        assert code.count(anchor) == 1, (file, anchor)
    code = code.replace(last_field, last_field + "\n.field private final e01VideoStartToken:Ljava/lang/Object;")
    code = code.replace(store_listener, store_listener + f"\n    iput-object p6, p0, {task_token}")
    code = code.replace(old_constructor, constructor).replace("    .locals 5\n", "    .locals 6\n")
    file.write_text(code.replace(invoke_start, f"""    iget-object v5, p0, {task_token}
    invoke-virtual/range {{v0 .. v5}}, {adapter}->{run}"""))

    for file, owner_type, field, owner_method, target_method in (
        ("player/VideoQueueManager.smali", queue, f"e01VideoTiming:{timing}",
         "e01TakeInputStall", f"{timing}->takeInputStall"),
        ("cast/CastManager.smali", manager, f"mVideoQueueManager:{queue}",
         "e01TakeInputStall", f"{queue}->e01TakeInputStall"),
        ("UCarAdapter.smali", adapter, f"mCastManager:{manager}",
         "e01TakeVideoStall", f"{manager}->e01TakeInputStall"),
    ):
        file = path / file
        file.write_text(file.read_text() + f"""
.method public final {owner_method}()Z
    .locals 1
    iget-object v0, p0, {owner_type}->{field}
    if-eqz v0, :no_stall
    invoke-virtual {{v0}}, {target_method}()Z
    move-result v0
    return v0
    :no_stall
    const/4 v0, 0x0
    return v0
.end method
""")

    # Use the existing heartbeat and Surface rebind without pausing the CarLink session.
    app = root / "smali_classes2/com/miauto/app"
    iccoa = "Lcom/miauto/app/IccoaManager;"
    projection = "Lcom/andrerinas/openheadunit/icoca/IcocaProjectionActivity"
    file = app / "IccoaManager$1.smali"
    code = file.read_text()
    heartbeat = f"    invoke-static {{v0}}, {iccoa}->access$300({iccoa})Ljava/lang/String;"
    assert code.count(heartbeat) == 1, file
    file.write_text(code.replace(heartbeat, f"    invoke-virtual {{v0}}, {iccoa}->e01CheckVideoStall()V\n"
                                            + heartbeat))
    file = app / "IccoaManager.smali"
    file.write_text(file.read_text() + f"""
.method final e01CheckVideoStall()V
    .locals 2
    sget v0, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v1, 0x17
    if-ge v0, v1, :done
    iget-boolean v0, p0, {iccoa}->sessionActive:Z
    if-eqz v0, :done
    iget-boolean v0, p0, {iccoa}->videoPaused:Z
    if-nez v0, :done
    sget-object v0, {projection};->Companion:{projection}$Companion;
    invoke-virtual {{v0}}, {projection}$Companion;->isForeground()Z
    move-result v0
    if-eqz v0, :done
    iget-object v0, p0, {iccoa}->castGate:Lcom/miauto/app/CastGate;
    invoke-virtual {{v0}}, Lcom/miauto/app/CastGate;->isStarted()Z
    move-result v0
    if-eqz v0, :done
    iget-object v0, p0, {iccoa}->surface:{surface}
    if-eqz v0, :done
    invoke-virtual {{v0}}, {surface}->isValid()Z
    move-result v0
    if-eqz v0, :done
    iget-object v0, p0, {iccoa}->adapter:{adapter}
    if-eqz v0, :done
    invoke-virtual {{v0}}, {adapter}->e01TakeVideoStall()Z
    move-result v0
    if-eqz v0, :done
    invoke-virtual {{p0}}, {iccoa}->forceRestartCast()Z
    :done
    return-void
.end method
""")


def patch_carlink_display(root, sdk):
    display = "Lcom/share/connect/ble/E01CarLinkDisplay;"
    app = root / "smali_classes2/com/miauto/app"
    manager = app / "IccoaManager.smali"

    # The boot path can build the SDK config before a projection Activity exists.
    edit_method(manager, "private buildConfig()Lcom/ucar/vehiclesdk/UCarConfig;",
                lambda code: code.replace("    move-object/from16 v0, p0\n", f"""    move-object/from16 v0, p0
    invoke-static {{}}, {display}->isLegacyE01()Z
    move-result v1
    if-eqz v1, :e01_display_measured
    invoke-virtual {{v0}}, Lcom/miauto/app/IccoaManager;->remeasureScreenSize()V
    :e01_display_measured
""", 1))
    edit_method(manager, "public remeasureScreenSize()V",
                lambda code: code.replace("    move-result-object v0\n", f"""    move-result-object v0
    invoke-static {{v0}}, {display}->physicalSize([I)[I
    move-result-object v0
""", 1))
    orientation = "public static reported(III)[I"
    edit_method(app / "ScreenSizePolicy.smali", orientation,
                lambda code: insert(code, ".method " + orientation, f"""
    invoke-static {{}}, {display}->isLegacyE01()Z
    move-result v0
    if-eqz v0, :e01_use_orientation_preference
    const/4 p2, 0x2
    :e01_use_orientation_preference
"""))

    # Surface dimensions remain the touch coordinate basis, even for a smaller viewport.
    bind = "static contradicts(IIII)Z"
    edit_method(app / "SurfaceBindPolicy.smali", bind,
                lambda code: insert(code, ".method " + bind, f"""
    invoke-static {{}}, {display}->sourceSize()[I
    move-result-object v0
    if-eqz v0, :e01_use_canvas_orientation
    const/4 v1, 0x0
    aget p2, v0, v1
    const/4 v1, 0x1
    aget p3, v0, v1
    :e01_use_canvas_orientation
"""))
    edit_method(manager, "private tryStartCast()V",
                lambda code: code.replace("    :cond_8\n", f"""    :cond_8
    invoke-static {{v6, v7}}, {display}->surfaceFitsSource(II)Z
    move-result v1
    if-eqz v1, :cond_e
""", 1))

    sdk_path = sdk / "com/ucar/vehiclesdk"
    cast = sdk_path / "cast/CastManager.smali"
    edit_method(cast, "public startWfdServer(IIIIZZZ)V",
                lambda code: code.replace("    move v5, p2\n", f"""    move v5, p2
    invoke-static {{v4, v5}}, {display}->logRequest(II)V
""", 1))
    clear = "private declared-synchronized e01ClearVideoStream()V"
    edit_method(cast, clear, lambda code: insert(code, ".method " + clear,
                                               f"    invoke-static {{}}, {display}->clearSourceSize()V"))
    ready = "public synthetic lambda$onWfdSinkReady$0$UCarAdapter$5(Ljava/lang/String;IIZ)V"
    update_source = "    invoke-static {v0, p2, p3}, Lcom/ucar/vehiclesdk/UCarAdapter;->access$3400(Lcom/ucar/vehiclesdk/UCarAdapter;II)V"
    edit_method(sdk_path / "UCarAdapter$5.smali", ready,
                lambda code: code.replace(update_source, f"""{update_source}
    invoke-static {{p2, p3}}, {display}->setSourceSize(II)V""", 1))

    layout = root / "res/layout/activity_icoca_projection.xml"
    view = display[1:-1].replace("/", ".")
    code = layout.read_text()
    assert code.count("<FrameLayout ") == code.count("</FrameLayout>") == 1, layout
    layout.write_text(code.replace("<FrameLayout ", f"<{view} ", 1)
                      .replace("</FrameLayout>", f"</{view}>", 1))
    projection = root / "smali/com/andrerinas/openheadunit/icoca/IcocaProjectionActivity.smali"
    focused = "    if-eqz p1, :cond_0\n"
    edit_method(projection, "public onWindowFocusChanged(Z)V",
                lambda code: code.replace(focused, focused +
                    "    invoke-static {}, Lcom/share/connect/ble/E01CarLinkDiagnostics;->projectionFocused()V\n", 1))


def patch_carlink_media(root):
    app = root / "smali_classes2/com/miauto/app"
    manager = app / "IccoaManager.smali"
    manager_type = "Lcom/miauto/app/IccoaManager;"
    music_info = "Lcom/ucar/vehiclesdk/UCarCommon$MusicInfo;"
    media = "Lcom/share/connect/ble/E01CarLinkMedia;"
    publish = f"publishE01MusicInfo(Ljava/lang/String;{music_info})V"
    callback = app / "IccoaManager$6.smali"
    callback.write_text(insert(
        callback.read_text(),
        f".method public onMusicInfoReceived(Ljava/lang/String;{music_info})V",
        f"""    iget-object v0, p0, Lcom/miauto/app/IccoaManager$6;->this$0:{manager_type}
    invoke-virtual {{v0, p1, p2}}, {manager_type}->{publish}""",
    ))
    code = insert(manager.read_text(), ".method public sendKeyToPhone(IZ)Z", f"""\
    invoke-static {{p1}}, {media}->blocksTrackKey(I)Z
    move-result v0
    if-eqz v0, :e01_forward_existing_key
    const/4 v0, 0x0
    return v0
    :e01_forward_existing_key""")
    manager.write_text(code + f"""
.method {publish}
    .locals 6
    if-eqz p2, :done
    iget-boolean v0, p0, {manager_type}->sessionActive:Z
    if-eqz v0, :done
    iget-object v0, p0, {manager_type}->lastDeviceId:Ljava/lang/String;
    if-eqz v0, :current_device
    if-eqz p1, :current_device
    invoke-virtual {{v0, p1}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :done

    :current_device
    invoke-virtual {{p2}}, {music_info}->getAppId()I
    move-result v4
    invoke-virtual {{p2}}, {music_info}->isDestroyed()Z
    move-result v0
    if-eqz v0, :read_music
    invoke-static {{v4}}, {media}->clearMusic(I)V
    return-void

    :read_music
    invoke-virtual {{p2}}, {music_info}->getTitle()Ljava/lang/String;
    move-result-object v0
    invoke-virtual {{p2}}, {music_info}->getArtistName()Ljava/lang/String;
    move-result-object v1
    invoke-virtual {{p2}}, {music_info}->getAlbumName()Ljava/lang/String;
    move-result-object v2
    invoke-virtual {{p2}}, {music_info}->isPlaying()Z
    move-result v3
    invoke-virtual {{p2}}, {music_info}->getCover()[B
    move-result-object v5
    invoke-static/range {{v0 .. v5}}, {media}->onMusic(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ZI[B)V
    :done
    return-void
.end method
""")
    host = root / "smali/com/andrerinas/openheadunit"
    projection = host / "icoca/IcocaProjectionActivity.smali"
    projection_type = "Lcom/andrerinas/openheadunit/icoca/IcocaProjectionActivity;"
    key_event = "Landroid/view/KeyEvent;"
    dispatch_key = f"public dispatchKeyEvent({key_event})Z"
    edit_method(projection, dispatch_key, lambda _: f""".method {dispatch_key}
    .locals 1
    invoke-static {{p1}}, {media}->onWheelKey({key_event})Z
    move-result v0
    if-nez v0, :done
    invoke-super {{p0, p1}}, Landroidx/appcompat/app/d;->dispatchKeyEvent({key_event})Z
    move-result v0
    :done
    return v0
.end method
""")
    edit_method(projection, "static constructor <clinit>()V", cut(
        f"    sput-object v0, {projection_type}->Companion:{projection_type[:-1]}$Companion;\n",
        "    return-void\n",
    ))
    projection.write_text(projection.read_text().replace(
        ".field private static final FORWARDED_KEY_CODES:Ljava/util/Set;\n\n", "", 1))
    code = insert(projection.read_text(), ".method protected onResume()V",
                  f"    invoke-static {{}}, {media}->onProjectionResumed()V")
    projection.write_text(insert(code, ".method protected onStop()V",
                                 f"    invoke-static {{}}, {media}->onProjectionExited()V"))

    broadcast = "Landroid/content/BroadcastReceiver;"
    context = "Landroid/content/Context;"
    intent = "Landroid/content/Intent;"
    receive = f"public onReceive({context}{intent})V"
    receiver = host / "connection/CarKeyReceiver.smali"
    edit_method(receiver, receive, cut(
        f"    invoke-virtual {{p1, v1}}, {context}->sendBroadcast({intent})V\n",
        "    const-string v2, \"MEDIA_BUTTON\"\n",
        # Retain the private parser's original argument without initializing ICCOA on an idle key.
        "    const/4 v1, 0x0\n\n",
    ))
    edit_method(receiver, receive, cut(
        "    if-eqz v0, :cond_15\n",
        "    :cond_15\n",
        f"""    invoke-static {{p0, p1, p2, v0}}, {media}->onWheelBroadcast({broadcast}{context}{intent}{key_event})V
    return-void

""",
    ))
    edit_method(receiver, f"private final b({context}Lv0/a;IZ)V", cut(
        f"    invoke-virtual {{p1, v0}}, {context}->sendBroadcast({intent})V\n",
        "    return-void\n",
        f"    invoke-static {{p0, p3, p4}}, {media}->onLegacyWheelKey({broadcast}IZ)V\n",
    ))
    edit_method(host / "a.smali", receive, cut(
        "    :goto_0\n", "    :cond_7\n", f"    invoke-static {{p2}}, {media}->onWheelKey({key_event})Z\n",
    ))

    # Every remaining call sends an already mapped command through the existing ICCOA router.
    edit_method(root / "smali/v0/a.smali", "public final i(IZLjava/lang/Long;Ljava/lang/String;)Z", cut(
        "    :cond_1\n", "    invoke-direct {v1, v0}, Lv0/a;->h(I)Z\n", "    move v0, v2\n",
    ))


def patch_carlink_microphone(sdk):
    path = sdk / "com/ucar/vehiclesdk/recorder/CarAudioRecorder.smali"
    code = path.read_text()
    recorder = "Lcom/ucar/vehiclesdk/recorder/CarAudioRecorder;"
    config = "Lcom/ucar/vehiclesdk/recorder/AudioConfig;"
    legacy = "Lcom/share/connect/ble/E01CarLinkRecorder;"
    builder_method = "createAudioRecordBuilder()Landroid/media/AudioRecord$Builder;"
    init_builder = f"    .line 66\n    invoke-direct {{p0}}, {recorder}->{builder_method}"
    init_buffer = f"""    .line 57
    invoke-direct {{p0}}, {recorder}->initBuffer()Z

    move-result v0

    if-eqz v0, :cond_0

"""
    for anchor in (init_buffer, init_builder):
        assert code.count(anchor) == 1, (path, anchor)

    # Legacy capture sizes its own buffer at the negotiated rate.
    code = code.replace(init_buffer, f"""    sget v0, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v1, 0x17
    if-lt v0, v1, :e01_init_recorder
{init_buffer}    :e01_init_recorder
""")
    code = code.replace(init_builder, f"""    sget v2, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v3, 0x17
    if-ge v2, v3, :e01_record_builder
    iget-object v0, p0, {recorder}->mAudioConfig:{config}
    invoke-virtual {{v0}}, {config}->getSource()I
    move-result v2
    invoke-virtual {{v0}}, {config}->getSampleRate()I
    move-result v3
    invoke-virtual {{v0}}, {config}->getChannel()I
    move-result v4
    invoke-virtual {{v0}}, {config}->getFormat()I
    move-result v5
    iget-boolean v0, p0, {recorder}->mSupportStereoRecord:Z
    invoke-static {{v2, v3, v4, v5, v0}}, {legacy}->create(IIIIZ){legacy}
    move-result-object v0
    if-eqz v0, :cond_0
    invoke-virtual {{v0}}, {legacy}->getPacketBufferBytes()I
    move-result v2
    iput v2, p0, {recorder}->mAudioBufSize:I
    iput-object v0, p0, {recorder}->mAudioRecord:Landroid/media/AudioRecord;
    invoke-virtual {{v0}}, Landroid/media/AudioRecord;->getAudioSessionId()I
    move-result v2
    invoke-virtual {{p0, v2}}, {recorder}->initAEC(I)Z
    const/4 v0, 0x1
    return v0

    :e01_record_builder
{init_builder}""")
    for field in ("mIsRunning:Z", "mAudioRecord:Landroid/media/AudioRecord;"):
        declaration = ".field private " + field
        assert code.count(declaration) == 1, (path, field)
        code = code.replace(declaration, ".field private volatile " + field)
    path.write_text(code)

    def capture_loop(method):
        stop_label = "    :cond_2\n"
        method = method[:method.index(stop_label)] + stop_label + "    return-void\n.end method\n"
        delay = method.index("    :try_start_0\n")
        recording = method.index("    :cond_0\n", delay)
        method = method[:delay] + """    invoke-static {v4, v5}, Landroid/os/SystemClock;->sleep(J)V
    move v0, v2
    goto :goto_0

""" + method[recording:]
        method = method.replace("    if-lez v4, :cond_1", f"""    if-ltz v4, :e01_read_failed
    iget-boolean v5, p0, {recorder}->mIsRunning:Z
    if-eqz v5, :cond_2
    if-nez v4, :e01_send_samples
    const-wide/16 v4, 0xa
    invoke-static {{v4, v5}}, Landroid/os/SystemClock;->sleep(J)V
    goto :goto_1

    :e01_read_failed
    iget-boolean v5, p0, {recorder}->mIsRunning:Z
    if-eqz v5, :cond_2
    invoke-static {{v4}}, {legacy}->readFailed(I)V
    goto :cond_2

    :e01_send_samples""")
        return method.replace(".method public run()V", ".method private e01CaptureLoop()V")

    edit_method(path, "public run()V", capture_loop)
    with path.open("a") as output:
        output.write(f"""
.method private e01ReleaseRecording()V
    .locals 3
    const/4 v2, 0x0
    iput-boolean v2, p0, {recorder}->mIsRunning:Z
    iget-object v0, p0, {recorder}->mAudioRecord:Landroid/media/AudioRecord;
    iget-object v1, p0, {recorder}->mCanceler:Landroid/media/audiofx/AcousticEchoCanceler;
    iput-object v2, p0, {recorder}->mAudioRecord:Landroid/media/AudioRecord;
    iput-object v2, p0, {recorder}->mCanceler:Landroid/media/audiofx/AcousticEchoCanceler;
    invoke-static {{v0, v1}}, {legacy}->releaseCapture(Landroid/media/AudioRecord;Landroid/media/audiofx/AcousticEchoCanceler;)V
    return-void
.end method

.method public run()V
    .locals 1
    :e01_capture
    invoke-direct {{p0}}, {recorder}->e01CaptureLoop()V
    :e01_capture_done
    .catch Ljava/lang/RuntimeException; {{:e01_capture .. :e01_capture_done}} :e01_capture_error
    .catchall {{:e01_capture .. :e01_capture_done}} :e01_capture_fatal
    goto :e01_release
    :e01_capture_error
    move-exception v0
    invoke-static {{v0}}, {legacy}->captureFailed(Ljava/lang/RuntimeException;)V
    :e01_release
    invoke-direct {{p0}}, {recorder}->e01ReleaseRecording()V
    return-void
    :e01_capture_fatal
    move-exception v0
    invoke-direct {{p0}}, {recorder}->e01ReleaseRecording()V
    throw v0
.end method
""")

    started = f"    invoke-virtual {{p0}}, {recorder}->start()V"
    release_recording = f"    invoke-direct {{p0}}, {recorder}->e01ReleaseRecording()V\n"
    edit_method(path, "public declared-synchronized startRecording()V", lambda method: method.replace(
        started, started + "\n    invoke-static {p0}, Lcom/share/connect/ble/E01CarLinkHandoff;->microphoneStarted(Ljava/lang/Thread;)V"
        "\n    goto :e01_started\n"
        "    :e01_init_failed\n" + release_recording + "    :e01_started"
    ).replace("if-eqz v0, :cond_0", "if-eqz v0, :e01_init_failed").replace(
        "    .catchall {:try_start_0", "    .catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :e01_start_error\n"
        "    .catchall {:try_start_0", 1
    ).replace("    :catchall_0\n", f"""    :e01_start_error
    move-exception v0
    monitor-exit p0
{release_recording}    invoke-static {{v0}}, {legacy}->captureFailed(Ljava/lang/RuntimeException;)V
    return-void

    :catchall_0
""").replace("    throw v0", release_recording + "    throw v0"))
    edit_method(path, "public declared-synchronized stopRecording()V", lambda method: method.replace(
        "    :try_start_0\n", f"""    :try_start_0
    iget-boolean v0, p0, {recorder}->mIsRunning:Z
    if-eqz v0, :e01_stopped
    const/4 v0, 0x0
"""
    ).replace("    :try_end_0\n", f"""    iget-object v0, p0, {recorder}->mAudioRecord:Landroid/media/AudioRecord;
    invoke-static {{v0}}, {legacy}->unblockRead(Landroid/media/AudioRecord;)V
    :e01_stopped
    :try_end_0
"""))

    audio = sdk / "com/ucar/vehiclesdk/audio/UCarAudioManager.smali"
    code = audio.read_text()
    write_pcm = "    invoke-virtual {v3, p2}, Ljava/nio/ShortBuffer;->put([S)Ljava/nio/ShortBuffer;"
    assert code.count(write_pcm) == 1, audio
    audio_manager = "Lcom/ucar/vehiclesdk/audio/UCarAudioManager;"
    audio_format = "Lcom/ucar/vehiclesdk/UCarCommon$AudioFormat;"
    starter = "Lcom/share/connect/ble/E01CarLinkRecorder$Restart;"
    pending = "Lcom/share/connect/ble/E01CarLinkRecorder$PendingStart;"
    pending_field = f"{audio_manager}->e01PendingMicrophone:{pending}"
    stop_recording = f"    invoke-virtual {{v0}}, {recorder}->stopRecording()V"
    source = re.search(r'^\.source [^\n]+$', code, re.M).group(0)
    code = code.replace(source, source + f"\n\n.implements {starter}", 1)
    code = code.replace("# direct methods", f".field private e01PendingMicrophone:{pending}\n\n# direct methods", 1)
    audio.write_text(code.replace(
        write_pcm, "    invoke-virtual {v3, p2, v1, p1}, Ljava/nio/ShortBuffer;->put([SII)Ljava/nio/ShortBuffer;"))

    def synchronized_audio(method):
        marker = method.index("    .line ")
        method = method[:marker] + f"""    monitor-enter p0
    :e01_audio_begin
    invoke-direct {{p0}}, {audio_manager}->e01CancelPendingMicrophone()V
""" + method[marker:]
        return method.replace(".method public ", ".method public declared-synchronized ", 1).replace(
            "    return-void\n", """    :e01_audio_end
    .catchall {:e01_audio_begin .. :e01_audio_end} :e01_audio_error
    monitor-exit p0
    return-void
    :e01_audio_error
    move-exception v0
    monitor-exit p0
    throw v0
""", 1)

    edit_method(audio, f"public startAudioRecord({audio_format}Z)V",
                lambda method: synchronized_audio(method.replace(stop_recording, stop_recording + f"""
    invoke-virtual {{v0}}, Ljava/lang/Thread;->isAlive()Z
    move-result v1
    if-eqz v1, :e01_mic_available
    invoke-static {{p0, v0, p1, p2}}, {legacy}->deferStart({starter}Ljava/lang/Thread;Ljava/lang/Object;Z){pending}
    move-result-object v1
    iput-object v1, p0, {pending_field}
    goto :e01_audio_end
    :e01_mic_available""")))
    edit_method(audio, "public stopAudioRecord()V", lambda method: synchronized_audio(cut(
        stop_recording, "    :cond_0\n", "\n\n"
    )(method)))
    with audio.open("a") as output:
        output.write(f"""
.method private e01CancelPendingMicrophone()V
    .locals 2
    iget-object v0, p0, {pending_field}
    if-eqz v0, :done
    const/4 v1, 0x0
    iput-object v1, p0, {pending_field}
    invoke-virtual {{v0}}, {pending}->cancel()V
    :done
    return-void
.end method

.method public declared-synchronized resumeMicrophone({pending}Ljava/lang/Object;Z)V
    .locals 1
    monitor-enter p0
    :try_start
    iget-object v0, p0, {pending_field}
    if-ne v0, p1, :done
    invoke-static {{}}, Lcom/share/connect/ble/E01CarLinkHandoff;->acceptsCarLinkWork()Z
    move-result v0
    if-eqz v0, :done
    check-cast p2, {audio_format}
    invoke-virtual {{p0, p2, p3}}, {audio_manager}->startAudioRecord({audio_format}Z)V
    :done
    :try_end
    .catchall {{:try_start .. :try_end}} :error
    monitor-exit p0
    return-void
    :error
    move-exception v0
    monitor-exit p0
    throw v0
.end method
""")

    # A queued start from a closing SDK session must not reopen the recorder.
    adapter = sdk / "com/ucar/vehiclesdk/UCarAdapter.smali"
    edit_method(adapter, "public synthetic lambda$onMicRecordRequest$9$UCarAdapter(Lcom/ucar/vehiclesdk/UCarCommon$AudioFormat;ZZ)V",
                lambda method: method.replace("    .line 620\n", """    if-eqz p2, :e01_mic_event
    invoke-static {}, Lcom/share/connect/ble/E01CarLinkHandoff;->acceptsCarLinkWork()Z
    move-result v0
    if-nez v0, :e01_mic_event
    return-void
    :e01_mic_event
    .line 620
"""))


def patch_carlink_handoff(root, sdk):
    handoff = "Lcom/share/connect/ble/E01CarLinkHandoff;"
    manager = "Lcom/miauto/app/IccoaManager;"
    app_context = f"{manager}->appCtx:Landroid/content/Context;"
    path = root / "smali_classes2/com/miauto/app/IccoaManager.smali"
    code = path.read_text()
    source_line = re.search(r'^\.source [^\n]+$', code, re.M).group(0)
    code = code.replace(source_line, source_line + "\n\n.implements Lcom/share/connect/ble/E01CarLinkHandoff$Start;", 1)
    code = insert(code, ".method public start()V", f"""    iget-object v0, p0, {app_context}
    invoke-static {{v0, p0}}, {handoff}->beginStart(Landroid/content/Context;Lcom/share/connect/ble/E01CarLinkHandoff$Start;)Z
    move-result v0
    if-nez v0, :e01_start_ready
    return-void
    :e01_start_ready""")
    code = insert(code, ".method private beginFreshLink()V", f"""    invoke-static {{}}, {handoff}->beginReconnect()Z
    move-result v0
    if-nez v0, :e01_init_ready
    return-void
    :e01_init_ready""")
    code = insert(code, ".method private doAdvertise()Z", f"""    invoke-static {{}}, {handoff}->beginReconnect()Z
    move-result v0
    if-nez v0, :e01_advertise_ready
    return v0
    :e01_advertise_ready""")
    code = insert(code, ".method public stop()V", f"""    invoke-static {{}}, {handoff}->beginStop()Z
    move-result v0
    if-nez v0, :e01_stop_ready
    return-void
    :e01_stop_ready
    iget-object v0, p0, {app_context}
    const/4 v1, 0x0
    invoke-static {{v0, v1}}, {boot}->onCarLinkPhase(Landroid/content/Context;Z)V""")
    start = code.index(".method public stop()V\n")
    end = code.index(".end method", start)
    tail = code.rindex(f"    iget-boolean v1, p0, {manager}->reinitPending:Z", start, end)
    assert code[start:tail].count(":cond_1") == 0, path
    code = code[:tail] + f"""    const/4 v0, 0x0
    iput-boolean v0, p0, {manager}->reinitPending:Z
    const-string v0, "stop()"
    invoke-direct {{p0, v0}}, {manager}->deinitAdapter(Ljava/lang/String;)V
    iget-object v0, p0, {app_context}
    invoke-static {{v0}}, {handoff}->stopped(Landroid/content/Context;)V
    return-void
""" + code[end:]
    adapter = "Lcom/ucar/vehiclesdk/UCarAdapter;"
    deinit = "Lcom/share/connect/ble/E01CarLinkHandoff$Deinit;"
    for original, replacement, result in (
        ("deInit", "deInit", "V"), ("abandonAudioFocus", "abandonAdapterAudio", "Z")
    ):
        call = f"    invoke-virtual {{v0}}, {adapter}->{original}(){result}"
        assert code.count(call) == 1, (path, original)
        code = code.replace(call, f"    invoke-static {{v0}}, {handoff}->{replacement}({deinit}){result}")
    path.write_text(code)

    step = "Lcom/share/connect/ble/E01CarLinkHandoff$ReleaseStep;"
    proxy = "Lcom/ucar/vehiclesdk/connect/UCarConnectProxy;"
    path = sdk / "com/ucar/vehiclesdk/UCarAdapter.smali"
    code = path.read_text()
    source_line = re.search(r'^\.source [^\n]+$', code, re.M).group(0)
    code = code.replace(source_line, source_line + f"\n\n.implements {deinit}", 1)
    post = "    invoke-virtual {v2, v3}, Landroid/os/Handler;->post(Ljava/lang/Runnable;)Z"
    start = code.index(".method public deInit()V\n")
    end = code.index(".end method", start)
    method = code[start:end]
    assert method.count(post) == 1 and method.count("    .line 1339\n") == 1, path
    method = method.replace(post, f"    invoke-static {{v2, v3}}, {handoff}->postDeInit(Landroid/os/Handler;Ljava/lang/Runnable;)Z")
    # The owner lock observes the SDK worker; skip its old 500 ms UI-thread wait only for this stop.
    method = method.replace("    .line 1339\n", f"""    invoke-static {{}}, {handoff}->isStopping()Z
    move-result v3
    if-eqz v3, :e01_default_deinit_wait
    invoke-direct {{p0}}, {adapter}->closeTestThread()V
    return-void
    :e01_default_deinit_wait
    .line 1339
""")
    code = code[:start] + method + code[end:]
    start = code.index(".method public synthetic lambda$deInit$24$UCarAdapter(")
    end = code.index(".end method", start)
    worker = code[start:end]
    count_down = "    invoke-virtual {p1}, Ljava/util/concurrent/CountDownLatch;->countDown()V"
    assert worker.count(count_down) == 1, path
    worker = worker.replace(count_down, f"""    invoke-static {{}}, {handoff}->isStopping()Z
    move-result v0
    if-eqz v0, :e01_deinit_complete
    iget-object v0, p0, {adapter}->mConnectProxy:{proxy}
    if-eqz v0, :e01_wait_usb_scan
    invoke-virtual {{v0}}, {proxy}->close()V
    :e01_wait_usb_scan
    invoke-static {{}}, Lcom/ucar/connect/aoa/AOAHostSetup;->getInstance()Lcom/ucar/connect/aoa/AOAHostSetup;
    move-result-object v0
    invoke-static {{v0}}, {handoff}->closeScannedUsb({step})V
    :e01_deinit_complete
{count_down}""")
    code = code[:start] + worker + code[end:]
    focus_release = f"    .line 1855\n    iget-object v0, p0, {adapter}->mUCarAudioManager:Lcom/ucar/vehiclesdk/audio/UCarAudioManager;\n"
    assert code.count(focus_release) == 1, path
    path.write_text(code.replace(focus_release, focus_release + """
    if-nez v0, :e01_has_audio_manager
    const/4 v0, 0x1
    return v0
    :e01_has_audio_manager
"""))
    path = sdk / "com/ucar/connect/aoa/AOAConnectManager.smali"
    code = path.read_text()
    start_scanner = "    invoke-virtual {v0}, Lcom/ucar/connect/aoa/AOAConnectManager$AOAConnectThread;->start()V"
    assert code.count(start_scanner) == 1, path
    path.write_text(code.replace(start_scanner, f"    invoke-static {{v0}}, {handoff}->startUsbScanner(Ljava/lang/Thread;)V"))
    path = path.with_name("AOAConnectManager$AOAConnectThread.smali")
    code = path.read_text()
    assert code.count(".field private mIsRunning:Z") == 1, path
    path.write_text(code.replace(".field private mIsRunning:Z", ".field private volatile mIsRunning:Z"))

    for name, cleanups in (
        ("com/ucar/vehiclesdk/connect/UCarConnectProxy",
         (("public close()V", "close RemoteException", "v0", "CarLink USB close", "virtual close"),)),
        ("com/share/connect/ShareLinkService",
         (("public close()V", "close failed", "v1", "CarLink transport", "virtual close"),
          ("private closeBluetooth()V", "closeBluetooth failed", "v0", "CarLink Bluetooth", "direct closeBluetooth"))),
        ("com/ucar/connect/aoa/AOAHostSetup",
         (("private deInitUsbDeviceInner()V", "deInitUsbDevice fail", "v1", "CarLink USB device", "virtual deInitUsbDevice"),)),
    ):
        path = sdk / f"{name}.smali"
        code = path.read_text()
        source_line = re.search(r'^\.source [^\n]+$', code, re.M).group(0)
        code = code.replace(source_line, source_line + f"\n\n.implements {step}", 1)
        retry = ["\n.method public e01RetryRelease(I)V", "    .locals 0"]
        for index, (signature, message, error, resource, method) in enumerate(cleanups):
            start = code.index(f".method {signature}\n")
            end = code.index(".end method", start)
            original = code[start:end]
            log = f'    const-string v2, "{message}"'
            assert original.count(log) == 1, (path, message)
            amended = original.replace("    .locals 3\n", "    .locals 4\n", 1)
            assert "    .locals 4\n" in amended, path
            amended = amended.replace(log, f"""    const-string v2, "{resource}"
    const/4 v3, 0x{index}
    invoke-static {{v2, {error}, p0, v3}}, {handoff}->releaseFailed(Ljava/lang/String;Ljava/lang/Throwable;{step}I)V
{log}""")
            code = code[:start] + amended + code[end:]
            if index == 0 and len(cleanups) > 1:
                retry.append("    if-nez p1, :e01_cleanup_alternate")
            if index == 1:
                retry.append("    :e01_cleanup_alternate")
            kind, target = method.split()
            retry.extend((f"    invoke-{kind} {{p0}}, L{name};->{target}()V", "    return-void"))
        path.write_text(code + "\n".join(retry) + "\n.end method\n")

    path = sdk / "com/ucar/connect/aoa/AOAHostSetup.smali"
    code = path.read_text()
    release_interface = "    invoke-virtual {v0, v1}, Landroid/hardware/usb/UsbDeviceConnection;->releaseInterface(Landroid/hardware/usb/UsbInterface;)Z"
    close_device = "    invoke-virtual {v0}, Landroid/hardware/usb/UsbDeviceConnection;->close()V"
    close_sequence = f"{release_interface}\n\n    .line 552\n    iget-object v0, p0, Lcom/ucar/connect/aoa/AOAHostSetup;->mUsbDeviceConnection:Landroid/hardware/usb/UsbDeviceConnection;\n\n{close_device}"
    assert code.count(close_sequence) == 1, path
    path.write_text(code.replace(close_sequence, f"""    if-eqz v1, :e01_close_usb_handle
{release_interface}
    :e01_close_usb_handle
{close_device}"""))

    path = sdk / "com/share/connect/ShareLinkService.smali"
    path.write_text(insert(path.read_text(), ".method private createWifiConnection(I)V", f"""    invoke-static {{}}, {handoff}->beginReconnect()Z
    move-result v0
    if-nez v0, :e01_wifi_connect_ready
    return-void
    :e01_wifi_connect_ready"""))

    path = sdk / "com/share/connect/wifip2p/WifiP2pService.smali"
    code = path.read_text()
    code = insert(code, ".method private resetP2pNetworks(Ljava/lang/Runnable;)V", f"""    invoke-static {{p1}}, {handoff}->guardCarLinkWork(Ljava/lang/Runnable;)Ljava/lang/Runnable;
    move-result-object p1""")
    p2p = "Lcom/share/connect/wifip2p/WifiP2pService;"
    code = insert(code, ".method private reset()V", f"""    iget-object v0, p0, {p2p}->mRescanRunner:Lcom/share/connect/wifip2p/WifiP2pService$RescanRunner;
    if-eqz v0, :e01_no_rescan
    iget-object v1, p0, {p2p}->mMainHandler:Landroid/os/Handler;
    invoke-virtual {{v1, v0}}, Landroid/os/Handler;->removeCallbacks(Ljava/lang/Runnable;)V
    :e01_no_rescan""")
    discover = "    invoke-direct {v1, p0}, Lcom/share/connect/wifip2p/WifiP2pService$8;-><init>(Lcom/share/connect/wifip2p/WifiP2pService;)V"
    assert code.count(discover) == 1, path
    code = code.replace(discover, discover + f"\n    invoke-static {{v1}}, {handoff}->guardCarLinkWork(Ljava/lang/Runnable;)Ljava/lang/Runnable;\n    move-result-object v1")
    thread_name = '    const-string v3, "Reset networks"'
    assert code.count(thread_name) == 1, path
    path.write_text(code.replace(thread_name, f"""    iget-object v3, p0, Lcom/share/connect/wifip2p/WifiP2pService;->mP2pManager:Landroid/net/wifi/p2p/WifiP2pManager;
    iget-object v4, p0, Lcom/share/connect/wifip2p/WifiP2pService;->mChannel:Landroid/net/wifi/p2p/WifiP2pManager$Channel;
    invoke-static {{v1, v3, v4}}, {handoff}->trackP2pReset(Ljava/lang/Runnable;Landroid/net/wifi/p2p/WifiP2pManager;Landroid/net/wifi/p2p/WifiP2pManager$Channel;)Ljava/lang/Runnable;
    move-result-object v1

{thread_name}"""))

    path = sdk / "com/ucar/vehiclesdk/player/AudioPlayerMgr.smali"
    code = path.read_text()
    start = code.index("    .line 178\n", code.index(".method public abandonAudioFocus()Z"))
    end = code.index("    .line 183\n", start)
    code = code[:start] + f"""    iget-object v1, p0, Lcom/ucar/vehiclesdk/player/AudioPlayerMgr;->mHandler:Landroid/os/Handler;
    invoke-static {{v1, v0}}, {handoff}->runAudioRelease(Landroid/os/Handler;Ljava/lang/Runnable;)V
""" + code[end:]
    for signature in ("abandonAudioFocusRequest(Landroid/media/AudioFocusRequest;)I",
                      "abandonAudioFocus(Landroid/media/AudioManager$OnAudioFocusChangeListener;)I"):
        result = f"    invoke-virtual {{v1, v2}}, Landroid/media/AudioManager;->{signature}"
        assert code.count(result) == 1, (path, signature)
        replacement = signature.replace("(", "(Landroid/media/AudioManager;", 1)
        replacement = replacement.replace("Landroid/media/AudioFocusRequest;", "Ljava/lang/Object;")
        code = code.replace(result, f"    invoke-static {{v1, v2}}, {handoff}->{replacement}")
    request = (".method private requestAudioFocus(Lcom/ucar/vehiclesdk/UCarCommon$AudioType;"
               "Lcom/ucar/vehiclesdk/player/AudioPlayerMgr$AudioFocusState;Lcom/ucar/vehiclesdk/UCarCommon$AudioAttributes;)V")
    path.write_text(insert(code, request, f"""    invoke-static {{}}, {handoff}->acceptsCarLinkWork()Z
    move-result v0
    if-nez v0, :e01_audio_focus_ready
    return-void
    :e01_audio_focus_ready"""))


def patch_p2p_and_credential_logs(sdk):
    wifi = "Lcom/share/connect/ble/E01WifiCompat;"
    p2p = "Lcom/share/connect/wifip2p/WifiP2pService;"
    manager = "Landroid/net/wifi/p2p/WifiP2pManager;"
    args = "Landroid/net/wifi/p2p/WifiP2pManager$Channel;"
    listener = "Landroid/net/wifi/p2p/WifiP2pManager$ActionListener;"
    path = sdk / "com/share/connect/wifip2p/WifiP2pService.smali"
    code = insert(path.read_text(), ".method private notifyOnGroupCreated(Landroid/net/wifi/p2p/WifiP2pGroup;I)V",
                  f"""    iget-object v0, p0, {p2p}->mChannel:{args}
    invoke-static {{v0, p1}}, {wifi}->rememberP2pGroup({args}Landroid/net/wifi/p2p/WifiP2pGroup;)V""")
    path.write_text(code)
    for suffix, expected in (("$13", 1), ("$13$2", 2)):
        create = path.with_name(f"WifiP2pService{suffix}.smali")
        code, count = re.subn(
            rf"invoke-virtual (\{{[^\n]+\}}), {re.escape(manager)}->createGroup\(([^\n]*)\)V",
            rf"invoke-static \1, {wifi}->createP2pGroup({manager}\2)V", create.read_text())
        assert count == expected, create
        create.write_text(code)
    reset = path.with_name("WifiP2pService$10.smali")
    code = reset.read_text()
    delete_all = f"    invoke-static {{v5, v6}}, Lcom/share/connect/wifip2p/proxy/WifiP2pManagerProxy;->deleteAllPersistentGroup({manager}{args})V\n"
    assert code.count(delete_all) == 1, reset
    code = code.replace(delete_all, "")
    for registers, operation, replacement in (("v8, v9, v10", "removeGroup", "removeP2pGroup"),
                                              ("v4, v9, v10", "cancelConnect", "cancelP2pCreation")):
        call = f"    invoke-virtual {{{registers}}}, {manager}->{operation}({args}{listener})V"
        assert code.count(call) == 1, reset
        code = code.replace(call, f"    invoke-static {{{registers}}}, {wifi}->{replacement}({manager}{args}{listener})V")
    reset.write_text(code)
    for suffix, begin, end in (("$8", '    const-string v3, ", pw:"', '    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()'),
                               ("$9", '    const-string v2, " password:"', '    const-string v2, " macAddress:"')):
        callback = sdk / f"com/share/connect/ShareLinkService{suffix}.smali"
        code = callback.read_text()
        start = code.index(begin)
        callback.write_text(code[:start] + code[code.index(end, start):])


# Keep the SDK's existing per-thread allocation functions without loading Java 8 Supplier.
thread_local_init = re.compile(
    r"(?P<load>    sget-object (?P<reg>v\d+), (?P<factory>L[^;\n ]+;)->INSTANCE:(?P=factory)\n)"
    r"\n    invoke-static \{(?P=reg)\}, Ljava/lang/ThreadLocal;->withInitial"
    r"\(Ljava/util/function/Supplier;\)Ljava/lang/ThreadLocal;\n\n"
    r"    move-result-object (?P=reg)\n"
)
sdk = root / "smali_classes3"
strip_byd_channels(root)
strip_carlink_updates(root)
patch_carlink_headlight(root)
patch_carlink_microphone(sdk)
patch_carlink_video_timing(sdk)
patch_carlink_video_recovery(sdk)
patch_carlink_low_latency(sdk)
patch_p2p_and_credential_logs(sdk)
patch_shared_launcher_settings(root)
patch_carlink_touch(root, sdk)
patch_carlink_media(root)
patch_carlink_handoff(root, sdk)
for owner_path, expected in (
    ("com/ucar/protocol/MessageHeader", 1),
    ("com/ucar/protocol/MemUtil", 2),
    ("com/ucar/vehiclesdk/player/AudioPlayerV2", 1),
):
    path = sdk / (owner_path + ".smali")
    source = path.read_text()
    initializers = list(thread_local_init.finditer(source))
    assert len(initializers) == expected, path
    for init in initializers:
        factory = sdk / (init["factory"][1:-1] + ".smali")
        code = factory.read_text()
        for old, new in (
            (".super Ljava/lang/Object;", ".super Ljava/lang/ThreadLocal;"),
            ("\n.implements Ljava/util/function/Supplier;\n", "\n"),
            ("Ljava/lang/Object;-><init>()V", "Ljava/lang/ThreadLocal;-><init>()V"),
            (".method public final get()Ljava/lang/Object;",
             ".method protected final initialValue()Ljava/lang/Object;"),
        ):
            assert code.count(old) == 1, factory
            code = code.replace(old, new, 1)
        factory.write_text(code)
    path.write_text(thread_local_init.sub(r"\g<load>", source))

protocol = sdk / "com/ucar/protocol/UCarProtocol.smali"
code = protocol.read_text()
registry_init = re.compile(
    r"    sget-object v1, Lcom/ucar/protocol/-\$\$Lambda\$UCarProtocol\$[^;]+;->INSTANCE:[^\n]+\n\n"
    r"    invoke-interface \{v0, p0, v1\}, Ljava/util/Map;->computeIfAbsent"
    r"\(Ljava/lang/Object;Ljava/util/function/Function;\)Ljava/lang/Object;\n\n    move-result-object v0"
)
code, count = registry_init.subn("""    invoke-interface {v0, p0}, Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;
    move-result-object v1
    if-nez v1, :e01_method_names_ready
    invoke-static {p0}, Lcom/ucar/protocol/UCarProtocol;->lambda$registerMethodIndexNames$0(Lcom/ucar/protocol/CmdCategory;)Ljava/util/Map;
    move-result-object v1
    invoke-interface {v0, p0, v1}, Ljava/util/Map;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
    :e01_method_names_ready
    move-object v0, v1""", code)
assert count == 1, protocol
protocol.write_text(code)

description = sdk / "com/ucar/protocol/CmdDescription.smali"
code = description.read_text()
identity_hash = "    invoke-static {v5}, Ljava/lang/Integer;->hashCode(I)I\n\n    move-result v5\n\n"
assert code.count(identity_hash) == 1, description
description.write_text(code.replace(identity_hash, ""))

socket = sdk / "com/ucar/protocol/channel/socket/SocketChannel.smali"
code = socket.read_text()
future_class = "Ljava/util/concurrent/CompletableFuture;"
immediate = f"    invoke-static {{v1}}, {future_class}->completedFuture(Ljava/lang/Object;){future_class}"
null_send = f"""    new-instance v0, Lcom/ucar/protocol/ProtocolException;

    const-string v2, "Can not send a null message"

    invoke-direct {{v0, v2}}, Lcom/ucar/protocol/ProtocolException;-><init>(Ljava/lang/String;)V

    invoke-virtual {{v1, v0}}, {future_class}->completeExceptionally(Ljava/lang/Throwable;)Z

"""
inactive_send = f"""    invoke-static {{v0}}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;

    move-result-object v0

    invoke-virtual {{v1, v0}}, {future_class}->complete(Ljava/lang/Object;)Z

"""
# The original future is already completed with false on both unsent paths.
for old, new in (
    (immediate, "    invoke-static {v1}, Lcom/google/common/util/concurrent/Futures;->immediateFuture(Ljava/lang/Object;)Lcom/google/common/util/concurrent/ListenableFuture;"),
    (null_send, ""),
    (inactive_send, ""),
    (f'.local v1, "future":{future_class}, "Ljava/util/concurrent/CompletableFuture<Ljava/lang/Boolean;>;"',
     '.local v1, "future":Ljava/util/concurrent/Future;, "Ljava/util/concurrent/Future<Ljava/lang/Boolean;>;"'),
):
    assert code.count(old) == 1, socket
    code = code.replace(old, new)
socket.write_text(code)

key_negotiator = sdk / "com/share/connect/security/KeyNegotiator.smali"
code = key_negotiator.read_text()
context_field = "e01Context:Landroid/content/Context;"
key_owner = "Lcom/share/connect/security/KeyNegotiator;"
for old, new in (
    (".field private mAgreementKeyPair:Ljava/security/KeyPair;",
     f".field private final {context_field}\n\n.field private mAgreementKeyPair:Ljava/security/KeyPair;"),
    ("    .line 328\n    invoke-static {p1},",
     f"    iput-object p1, p0, {key_owner}->{context_field}\n\n    .line 328\n    invoke-static {{p1}},"),
    ('    .line 143\n    const-string v0, "EC"\n\n', f'''    .line 143
    const-string v0, "EC"

    sget v1, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v2, 0x17
    if-ge v1, v2, :e01_modern_curve_spec
    invoke-virtual {{p0}}, {key_owner}->getAgreementPk()Ljava/security/interfaces/ECPublicKey;
    move-result-object v1
    invoke-interface {{v1}}, Ljava/security/interfaces/ECPublicKey;->getParams()Ljava/security/spec/ECParameterSpec;
    move-result-object v2
    goto :e01_decode_curve_ready

    :e01_modern_curve_spec
'''),
    ('    .local v2, "spec":Ljava/security/spec/ECParameterSpec;\n',
     '    .local v2, "spec":Ljava/security/spec/ECParameterSpec;\n    :e01_decode_curve_ready\n'),
    ('    .line 198\n    const-string v0, "EC"', f'''    sget v0, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v1, 0x17
    if-ge v0, v1, :e01_modern_key_spec
    iget-object v0, p0, {key_owner}->{context_field}
    invoke-static {{v0, p1}}, Lcom/share/connect/security/E01AuthKeyCompat;->generate(Landroid/content/Context;Ljava/lang/String;)Ljava/security/interfaces/ECPublicKey;
    move-result-object v0
    return-object v0

    :e01_modern_key_spec
    .line 198
    const-string v0, "EC"'''),
):
    assert code.count(old) == 1, key_negotiator
    code = code.replace(old, new)
key_negotiator.write_text(code)

audio_thread = sdk / "com/ucar/vehiclesdk/player/AudioPlayerV2$PlayThread.smali"
code = audio_thread.read_text()
audio_player = "Lcom/ucar/vehiclesdk/player/AudioPlayerV2$PlayThread;"
fixed_music_rate = f"{audio_player}->e01KeepMusicAtNormalSpeed:Z"
for old, new in (
    (".field private mFastBufferingBytes:I", ".field private mFastBufferingBytes:I\n"
     ".field private e01KeepMusicAtNormalSpeed:Z"),
    ("    if-ne v10, v2, :cond_0\n\n    .line 181", f"""    if-ne v10, v2, :cond_0

    sget v2, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v3, 0x17
    if-ge v2, v3, :e01_music_buffering
    const/4 v2, 0x1
    iput-boolean v2, v7, {fixed_music_rate}

    :e01_music_buffering
    .line 181"""),
    # The legacy playback-rate API speeds up the PCM itself. Keep the SDK's one-second backlog limit.
    ("    if-le v3, v4, :cond_7\n\n    .line 363", f"""    if-le v3, v4, :cond_7
    iget-boolean v4, p0, {fixed_music_rate}
    if-nez v4, :cond_7

    .line 363"""),
    ("createTrack(IIIILandroid/media/AudioAttributes;I)Landroid/media/AudioTrack;\n    .locals 4",
     "createTrack(IIIILandroid/media/AudioAttributes;I)Landroid/media/AudioTrack;\n    .locals 6"),
    ("    .line 261\n    new-instance v1, Landroid/media/AudioTrack$Builder;", """    sget v1, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v2, 0x17
    if-ge v1, v2, :e01_modern_audio_track
    move-object v2, v0
    new-instance v0, Landroid/media/AudioTrack;
    move-object v1, p5
    move v3, p4
    const/4 v4, 0x1
    move v5, p6
    invoke-direct/range {v0 .. v5}, Landroid/media/AudioTrack;-><init>(Landroid/media/AudioAttributes;Landroid/media/AudioFormat;III)V
    return-object v0

    :e01_modern_audio_track
    .line 261
    new-instance v1, Landroid/media/AudioTrack$Builder;"""),
    ("{v3, v4, v5, v6, v2}, Landroid/media/AudioTrack;->write([BIII)I",
     "{v3, v4, v5, v6}, Landroid/media/AudioTrack;->write([BII)I"),
    ("{v4, v3, v2, v5, v2}, Landroid/media/AudioTrack;->write([BIII)I",
     "{v4, v3, v2, v5}, Landroid/media/AudioTrack;->write([BII)I"),
    ("    .line 285\n    invoke-virtual {v0}, Landroid/media/AudioTrack;->getPlaybackParams()Landroid/media/PlaybackParams;",
     """    sget v1, Landroid/os/Build$VERSION;->SDK_INT:I
    const/16 v2, 0x17
    if-ge v1, v2, :e01_modern_playback_speed
    invoke-virtual {v0}, Landroid/media/AudioTrack;->getSampleRate()I
    move-result v1
    int-to-float v1, v1
    mul-float/2addr v1, p1
    invoke-static {v1}, Ljava/lang/Math;->round(F)I
    move-result v1
    invoke-virtual {v0, v1}, Landroid/media/AudioTrack;->setPlaybackRate(I)I
    move-result v1
    if-nez v1, :cond_1
    goto :e01_playback_speed_applied

    :e01_modern_playback_speed
    .line 285
    invoke-virtual {v0}, Landroid/media/AudioTrack;->getPlaybackParams()Landroid/media/PlaybackParams;"""),
    ("    .line 288\n    iput p1, p0,",
     "    :e01_playback_speed_applied\n    .line 288\n    iput p1, p0,"),
):
    assert code.count(old) == 1, (audio_thread, old)
    code = code.replace(old, new)
audio_thread.write_text(code)

audio_manager = sdk / "com/ucar/vehiclesdk/player/AudioPlayerMgr.smali"
code = audio_manager.read_text()
# GKUI 19 queues transient media focus behind music. Request the stream used by navigation playback.
legacy_focus = ("    invoke-virtual {v1, v2, v3, v4}, Landroid/media/AudioManager;"
                "->requestAudioFocus(Landroid/media/AudioManager$OnAudioFocusChangeListener;II)I")
assert code.count(legacy_focus) == 1, audio_manager
code = code.replace(legacy_focus, f"""    sget-object v0, Lcom/ucar/vehiclesdk/UCarCommon$AudioType;->STREAM_TTS:Lcom/ucar/vehiclesdk/UCarCommon$AudioType;
    if-ne p1, v0, :e01_legacy_focus_stream
    invoke-static {{v3}}, Lcom/share/connect/ble/E01CarLinkAudioFocus;->legacyNavigationStream(I)I
    move-result v3

    :e01_legacy_focus_stream
{legacy_focus}""")
focus_state = "    invoke-interface {v3, v4, v5}, Ljava/util/Map;->putIfAbsent(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"
assert code.count(focus_state) == 1, audio_manager
code = code.replace(focus_state, """    invoke-interface {v3, v4}, Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;
    move-result-object v6
    if-nez v6, :e01_focus_state_ready
    invoke-interface {v3, v4, v5}, Ljava/util/Map;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
    :e01_focus_state_ready""")

# Dispatch the existing focus callback in order without the Java 8 Consumer.
focus_lambda = "Lcom/ucar/vehiclesdk/player/-$$Lambda$AudioPlayerMgr$SawQuM8swHgyrqVwnWp1ek3ERK0;"
focus_dispatch = f"""    new-instance v0, {focus_lambda}

    invoke-direct {{v0, p0, p2}}, {focus_lambda}-><init>(Lcom/ucar/vehiclesdk/player/AudioPlayerMgr;I)V

    invoke-interface {{p1, v0}}, Ljava/util/List;->forEach(Ljava/util/function/Consumer;)V"""
focus_annotation = f"        {focus_lambda},\n"
assert code.count(focus_dispatch) == 1 and code.count(focus_annotation) == 1, audio_manager
code = code.replace(focus_dispatch, """    invoke-interface {p1}, Ljava/util/List;->iterator()Ljava/util/Iterator;
    move-result-object v0

    :e01_next_focus_type
    invoke-interface {v0}, Ljava/util/Iterator;->hasNext()Z
    move-result v1
    if-eqz v1, :cond_0

    invoke-interface {v0}, Ljava/util/Iterator;->next()Ljava/lang/Object;
    move-result-object v1
    check-cast v1, Lcom/ucar/vehiclesdk/UCarCommon$AudioType;
    invoke-virtual {p0, p2, v1}, Lcom/ucar/vehiclesdk/player/AudioPlayerMgr;->lambda$notifyAudioFocusChanged$3$AudioPlayerMgr(ILcom/ucar/vehiclesdk/UCarCommon$AudioType;)V
    goto :e01_next_focus_type""")
audio_manager.write_text(code.replace(focus_annotation, ""))
(sdk / (focus_lambda[1:-1] + ".smali")).unlink()

patch_carlink_video_lifecycle(root, sdk)
patch_carlink_display(root, sdk)

codec_callback = sdk / "com/ucar/vehiclesdk/player/VideoPlayerV2$1.smali"
code = codec_callback.read_text()
error_code = """    invoke-virtual {p2}, Landroid/media/MediaCodec$CodecException;->getErrorCode()I

    move-result v1

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;"""
assert code.count(error_code) == 1, codec_callback
codec_callback.write_text(code.replace('"onError: when decode data. errorCode: "', '"onError: when decode data. diagnostic: "').replace(error_code, """    invoke-virtual {p2}, Landroid/media/MediaCodec$CodecException;->getDiagnosticInfo()Ljava/lang/String;

    move-result-object v1

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;"""))

assert usb not in service
service = service.replace('.source "BluetoothLeService.java"', '.source "BluetoothLeService.java"\n\n.implements Lcom/share/connect/ble/E01UsbBle$Owner;',1)
service = insert(service, ".method private checkBtState(I)V", f"""    invoke-static {{p0}}, {usb}->select(Landroid/content/Context;)Z
    move-result v0
    if-eqz v0, :e01_usb_original_check
    invoke-virtual {{p0}}, {owner}->startBleServer()V
    return-void
    :e01_usb_original_check""")
# Guard SDK callbacks that arrive after CarLink stops.
service = insert(service, ".method private checkBtState(I)V", f"""    invoke-static {{}}, Lcom/share/connect/ble/E01CarLinkHandoff;->acceptsCarLinkWork()Z
    move-result v0
    if-nez v0, :e01_can_check_bt
    return-void
    :e01_can_check_bt""")
adapter_state = f"    .line 193\n    iget-object v3, p0, {owner}->mBluetoothAdapter:Landroid/bluetooth/BluetoothAdapter;\n\n"
assert service.count(adapter_state) == 1, service_path
service = service.replace(adapter_state, adapter_state + "    if-eqz v3, :cond_5\n\n")
for signature, method in [
    (".method public startBleServer()V", "start"),
    (".method private declared-synchronized stopAdvertising()V", "stopAdvertising"),
    (".method public startScan()V", "select"),
    (".method public stopScan()V", "select"),
]:
    service = insert(service, signature, f"""    invoke-static {{p0}}, {usb}->{method}(Landroid/content/Context;)Z
    move-result v0
    if-eqz v0, :e01_usb_original
    return-void
    :e01_usb_original""")
service = insert(service, ".method public startBleServer()V", f"""    invoke-static {{}}, Lcom/share/connect/ble/E01CarLinkHandoff;->acceptsCarLinkWork()Z
    move-result v0
    if-nez v0, :e01_can_start_ble
    return-void
    :e01_can_start_ble""")
service = insert(service, ".method private writeLocalCharacteristic(Ljava/util/UUID;[B)V", f"""    invoke-static {{p0, p1, p2}}, {usb}->write(Landroid/content/Context;Ljava/util/UUID;[B)Z
    move-result v0
    if-eqz v0, :e01_usb_original
    return-void
    :e01_usb_original""")

# Use the external adapter's name in the ICCOA scan response and GATT connection replies.
bluetooth_name = f"{usb}->carLinkBluetoothName(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;"
scan_builder = "    invoke-static {v0}, Lcom/share/connect/ble/BleAdvertisementBuilder;->buildScanResponse"
assert service.count(scan_builder) == 1, service_path
service = service.replace(scan_builder, f"""    invoke-static {{p0, v0}}, {bluetooth_name}
    move-result-object v0

{scan_builder}""")
client_name = f'    const-string v2, "name"\n\n    iget-object v3, p0, {owner}->mCarName:Ljava/lang/String;'
assert service.count(client_name) == 1, service_path
service = service.replace(client_name, f"""{client_name}

    invoke-static {{p0, v3}}, {bluetooth_name}
    move-result-object v3""")
server_name = '    const-string v1, "name"\n\n    invoke-virtual {v0, v1, p5}, Lorg/json/JSONObject;->put'
assert service.count(server_name) == 1, service_path
service = service.replace(server_name, f'''    const-string v1, "name"

    invoke-static {{p0, p5}}, {bluetooth_name}
    move-result-object v2
    invoke-virtual {{v0, v1, v2}}, Lorg/json/JSONObject;->put''')

# Use the same port definition as the AUTH listener when preparing the legacy USB BLE hotspot reply.
channel_type = "Lcom/ucar/protocol/channel/ChannelType;"
port_field = '    const-string v1, "port"\n\n    const/4 v2, 0x0\n'
assert service.count(port_field) == 1
service = service.replace(port_field, f'''    const-string v1, "port"

    sget-object v2, {channel_type}->AUTH:{channel_type}
    invoke-virtual {{v2}}, {channel_type}->getPort()I
    move-result v2
    invoke-static {{p0, p6, v2}}, {usb}->apReplyPort(Landroid/content/Context;II)I
    move-result v2
''')

# Keep the active AP query when the optional build-time frequency fallback is disabled.
json_put_int = "Lorg/json/JSONObject;->put(Ljava/lang/String;I)Lorg/json/JSONObject;"
frequency_field = '    const-string v1, "freq"\n\n' + f"    invoke-virtual {{v0, v1, p4}}, {json_put_int}"
assert service.count(frequency_field) == 1
service = service.replace(frequency_field, f'''    const-string v1, "freq"

    const/16 v2, {fallback_frequency:#x}
    invoke-static {{p0, p6, p4, v2}}, {usb}->apReplyFrequency(Landroid/content/Context;III)I
    move-result v2
    if-gez v2, :e01_frequency_known
    const/4 v0, 0x0
    return-object v0
    :e01_frequency_known
    invoke-virtual {{v0, v1, v2}}, {json_put_int}''')

ble_stub = service_path.with_name("BluetoothLeService$BleServiceStub.smali")
edit_method(ble_stub, "public notifyServerInfo(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;II)V",
            lambda method: method.replace("    invoke-virtual {v0}, Lorg/json/JSONObject;->toString()Ljava/lang/String;",
                "    if-eqz v0, :cond_0\n\n    invoke-virtual {v0}, Lorg/json/JSONObject;->toString()Ljava/lang/String;"))

for signature, method in [
    (".method public declared-synchronized disconnect()V","disconnect"),
    (".method public declared-synchronized close()V","destroy"),
]:
    service = insert(service,signature,f"    invoke-static {{p0}}, {usb}->{method}(Landroid/content/Context;)V")
original = "    invoke-super {p0}, Landroid/app/Service;->onCreate()V"
assert service.count(original)==1
service = service.replace(original, original+f"\n    invoke-static {{p0}}, {usb}->attach(Landroid/content/Context;)V",1)
service += f"""
.method public usbAdvertisement()Landroid/bluetooth/le/AdvertiseData;
    .locals 1
    invoke-direct {{p0}}, {owner}->buildUnionAdvertiseData()Landroid/bluetooth/le/AdvertiseData;
    move-result-object v0
    return-object v0
.end method

.method public usbScanResponse()Landroid/bluetooth/le/AdvertiseData;
    .locals 1
    invoke-direct {{p0}}, {owner}->buildUnionScanResponse()Landroid/bluetooth/le/AdvertiseData;
    move-result-object v0
    return-object v0
.end method

.method public usbGattService()Landroid/bluetooth/BluetoothGattService;
    .locals 1
    invoke-direct {{p0}}, {owner}->buildUnionShareService()Landroid/bluetooth/BluetoothGattService;
    move-result-object v0
    return-object v0
.end method

.method public usbGattCallback()Landroid/bluetooth/BluetoothGattServerCallback;
    .locals 1
    iget-object v0, p0, {owner}->mGattServerCallback:Lcom/share/connect/ble/BluetoothLeService$GattServerCallback;
    return-object v0
.end method

.method public usbResetState()V
    .locals 2
    iget-object v0, p0, {owner}->mGattServerCallback:Lcom/share/connect/ble/BluetoothLeService$GattServerCallback;
    invoke-virtual {{v0}}, Lcom/share/connect/ble/BluetoothLeService$GattServerCallback;->resetState()V
    const/4 v1, 0x0
    invoke-virtual {{v0, v1}}, Lcom/share/connect/ble/BluetoothLeService$GattServerCallback;->setPositive(Z)V
    return-void
.end method

.method public usbResult(Z)V
    .locals 0
    invoke-virtual {{p0, p1}}, {owner}->e01LegacyResult(Z)V
    return-void
.end method
"""
service_path.write_text(service)
callback_path = service_path.with_name("BluetoothLeService$GattServerCallback.smali")
callback=callback_path.read_text()
callback,count=re.subn(
    r"invoke-virtual \{(\w+), (\w+)\}, Landroid/bluetooth/BluetoothGattServer;->cancelConnection\(Landroid/bluetooth/BluetoothDevice;\)V",
    lambda m: f"invoke-static {{{m[1]}, {m[2]}}}, {usb}->cancel(Landroid/bluetooth/BluetoothGattServer;Landroid/bluetooth/BluetoothDevice;)V",
    callback)
assert count == 2, count
callback_path.write_text(callback)

aoa_path = root/"smali_classes3/com/ucar/connect/aoa/AOAHostSetup.smali"
aoa = aoa_path.read_text()
aoa = insert(aoa, ".method private isPotentialMobileDevice(Landroid/hardware/usb/UsbDevice;)Z", f"""    invoke-static {{p1}}, {usb}->isBluetoothDevice(Landroid/hardware/usb/UsbDevice;)Z
    move-result v0
    if-eqz v0, :e01_usb_original
    const/4 v0, 0x0
    return v0
    :e01_usb_original""")
aoa_path.write_text(aoa)

wifi = "Lcom/share/connect/ble/E01WifiCompat;"
p2p_path = root/"smali_classes3/com/share/connect/wifip2p/WifiP2pService.smali"
p2p = p2p_path.read_text()
original = "invoke-virtual {v0}, Landroid/net/wifi/p2p/WifiP2pManager$Channel;->close()V"
assert p2p.count(original) == 1
p2p_path.write_text(p2p.replace(original,
    f"invoke-static {{v0}}, {wifi}->close(Landroid/net/wifi/p2p/WifiP2pManager$Channel;)V"))

ap_config = root/"smali_classes3/com/share/connect/wifiap/WifiApConfigHelper.smali"
ap_config.write_text(insert(ap_config.read_text(), ".method public getChannel()I",
    f"""    iget-object v0, p0, Lcom/share/connect/wifiap/WifiApConfigHelper;->mConfig:Ljava/lang/Object;
    invoke-static {{v0}}, {wifi}->legacyApConfigChannel(Ljava/lang/Object;)I
    move-result v0
    if-ltz v0, :e01_original_channel
    return v0
    :e01_original_channel"""))

app_package = root/"smali_classes2/com/miauto/app"
maintenance = app_package/"ApReuseMaintenance.smali"
maintenance.write_text(insert(maintenance.read_text(), ".method private final currentApChannel()I",
    f"""    iget-object v0, p0, Lcom/miauto/app/ApReuseMaintenance;->context:Landroid/content/Context;
    invoke-static {{v0}}, {wifi}->legacyApChannel(Landroid/content/Context;)I
    move-result v0
    if-ltz v0, :e01_original_ap_channel
    return v0
    :e01_original_ap_channel"""))

# Only use the live AP credentials in the connection path. The settings UI still reads its
# saved values so that inspecting or editing a hotspot profile behaves as before.
prefs_path = app_package/"ApReusePrefs.smali"
prefs_owner = "Lcom/miauto/app/ApReusePrefs;"
prefs = prefs_path.read_text()
signature = "(Landroid/content/Context;)Ljava/lang/String;"
for saved, active in (("ssid", "legacyApSsid"), ("password", "legacyApPassphrase")):
    connect = saved + "ForConnection"
    prefs += f"""
.method public static {connect}{signature}
    .locals 1
    invoke-static {{p0}}, {wifi}->{active}{signature}
    move-result-object v0
    if-nez v0, :e01_ap_credentials
    invoke-static {{p0}}, {prefs_owner}->{saved}{signature}
    move-result-object v0
    :e01_ap_credentials
    return-object v0
.end method
"""
    for path in (maintenance, app_package/"IccoaManager.smali"):
        text = path.read_text()
        original_call = f"{prefs_owner}->{saved}{signature}"
        assert original_call in text, path
        path.write_text(text.replace(original_call, f"{prefs_owner}->{connect}{signature}"))
prefs_path.write_text(prefs)

bootstrap=root/"smali_classes4/com/miauto/e01/E01Bootstrap.smali"
text=bootstrap.read_text()
assert "E01 Android 5.1 test 4" in text
text = text.replace("E01 Android 5.1 test 4", "E01 Android 5.1 MiAuto test 1")
bootstrap.write_text(text)
launcher = root / "smali_classes4/com/miauto/e01/E01Bootstrap$Launcher.smali"
launcher_type = "Lcom/miauto/e01/E01Bootstrap$Launcher;"
edit_method(launcher, "public onCreate(Landroid/os/Bundle;)V", lambda _: f""".method public onCreate(Landroid/os/Bundle;)V
    .locals 1

    invoke-super {{p0, p1}}, Landroid/app/Activity;->onCreate(Landroid/os/Bundle;)V
    invoke-static {{p0}}, {boot}->prepareForeground(Landroid/content/Context;)Z
    move-result v0
    if-eqz v0, :finish
    invoke-virtual {{p0}}, {launcher_type}->lambda$onCreate$1$com-miauto-e01-E01Bootstrap$Launcher()V
    :finish
    invoke-virtual {{p0}}, Landroid/app/Activity;->finish()V
    return-void
.end method
""")

def show_launch_error(code):
    refresh = f"    invoke-direct {{p0}}, {launcher_type}->refresh()V"
    assert code.count(refresh) == 1
    return code.replace(refresh, """    const-string v0, "MiAuto 启动失败，请查看系统日志"
    const/4 v1, 0x1
    invoke-static {p0, v0, v1}, Landroid/widget/Toast;->makeText(Landroid/content/Context;Ljava/lang/CharSequence;I)Landroid/widget/Toast;
    move-result-object v0
    invoke-virtual {v0}, Landroid/widget/Toast;->show()V""")

edit_method(launcher, "synthetic lambda$onCreate$1$com-miauto-e01-E01Bootstrap$Launcher()V", show_launch_error)

boot_receiver = root / "smali/com/andrerinas/openheadunit/app/BootCompleteReceiver.smali"
edit_method(boot_receiver, "public onReceive(Landroid/content/Context;Landroid/content/Intent;)V",
            lambda _: f""".method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V
    .locals 0
    invoke-static {{p1, p2}}, {boot}->handleBoot(Landroid/content/Context;Landroid/content/Intent;)V
    return-void
.end method
""")

app_smali = root / "smali/com/andrerinas/openheadunit"
background_start = f"{boot}->allowsBackgroundStart(Landroid/content/Context;)Z"
for name, signature in (
    ("AutoStartReceiver", ".method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V"),
    ("WifiAutoStartReceiver$a", ".method public final a(Landroid/content/Context;)V"),
    ("RemoteControlReceiver", ".method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V"),
):
    path = app_smali / "app" / (name + ".smali")
    path.write_text(insert(path.read_text(), signature, f"""    invoke-static {{p1}}, {background_start}
    move-result v0
    if-nez v0, :e01_background_allowed
    return-void
    :e01_background_allowed"""))

aap_service = app_smali / "aap/AapService.smali"
aap_code = insert(aap_service.read_text(), ".method public onTaskRemoved(Landroid/content/Intent;)V", f"""    invoke-static {{p0}}, {background_start}
    move-result v0
    if-nez v0, :e01_restart_allowed
    invoke-super {{p0, p1}}, Landroid/app/Service;->onTaskRemoved(Landroid/content/Intent;)V
    return-void
    :e01_restart_allowed""")
aap_service.write_text(insert(aap_code, ".method public onStartCommand(Landroid/content/Intent;II)I", f"""    invoke-static {{p0}}, {background_start}
    move-result v0
    if-nez v0, :e01_start_allowed
    invoke-virtual {{p0, p3}}, Landroid/app/Service;->stopSelf(I)V
    const/4 v0, 0x2
    return v0
    :e01_start_allowed"""))

backup = root / "smali/a1/c1.smali"
boot_map = f"{boot}->backupSettings(Landroid/content/Context;Ljava/util/Map;)Ljava/util/Map;"
get_all = "    invoke-interface {v0}, Landroid/content/SharedPreferences;->getAll()Ljava/util/Map;"

def add_boot_to_backup(method, result):
    move = f"    move-result-object {result}\n"
    end = method.index(move, method.index(get_all)) + len(move)
    return method[:end] + f"\n    invoke-static {{p1, {result}}}, {boot_map}\n{move}" + method[end:]

edit_method(backup, "public final g(Landroid/content/Context;)Ljava/lang/String;",
            lambda method: add_boot_to_backup(method, "v0"))
edit_method(backup, "public final o(Landroid/content/Context;Ljava/lang/String;)La1/c1$b;",
            lambda method: add_boot_to_backup(method, "v1").replace(
                "    invoke-direct {p0, v0, v2}, La1/c1;->a(Landroid/content/SharedPreferences;Ljava/util/Map;)V",
                f"""    invoke-static {{v2}}, {boot}->withoutBootSetting(Ljava/util/Map;)Ljava/util/Map;
    move-result-object v6
    invoke-direct {{p0, v0, v6}}, La1/c1;->a(Landroid/content/SharedPreferences;Ljava/util/Map;)V
    invoke-static {{p1, v2}}, {boot}->importBootSetting(Landroid/content/Context;Ljava/util/Map;)V"""))
edit_method(backup, "public final w(Landroid/content/Context;)La1/c1$c;", lambda method: method.replace(
    "    .locals 4\n", "    .locals 5\n"
).replace("    .line 27\n", f"""    invoke-static {{p1}}, {boot}->enabled(Landroid/content/Context;)Z
    move-result v4
    .line 27
""").replace("    .line 33\n", f"""    const/4 v3, 0x0
    invoke-static {{p1, v3}}, {boot}->setEnabled(Landroid/content/Context;Z)V
    .line 33
""").replace("    .line 45\n", f"""    invoke-static {{p1, v4}}, {boot}->bootResetKeys(Ljava/util/Set;Z)Ljava/util/Set;
    move-result-object p1
    .line 45
"""))

bridge = root / "smali/com/andrerinas/openheadunit/connection/IcocaBridge.smali"
bridge_owner = "Lcom/andrerinas/openheadunit/connection/IcocaBridge;"
bridge_context = f"{bridge_owner}->appContext:Landroid/content/Context;"
bridge_text = insert(bridge.read_text(), ".method public final start()V", f"""\
    iget-object v0, p0, {bridge_context}
    invoke-static {{v0}}, Lcom/share/connect/ble/E01CarLinkHandoff;->reserve(Landroid/content/Context;)V""")
bridge_text = insert(bridge_text,
    ".method private final updatePhase(Lcom/andrerinas/openheadunit/connection/IcocaBridge$b;)V",
    f"""    sget-object v0, Lcom/andrerinas/openheadunit/connection/IcocaBridge$b;->j:Lcom/andrerinas/openheadunit/connection/IcocaBridge$b;
    if-ne p1, v0, :e01_other_phase
    const/4 v1, 0x1
    goto :e01_report_phase
    :e01_other_phase
    const/4 v1, 0x0
    :e01_report_phase
    iget-object v0, p0, {bridge_context}
    invoke-static {{v0, v1}}, {boot}->onCarLinkPhase(Landroid/content/Context;Z)V""")
report_disconnected = f"""    iget-object v0, p0, {bridge_context}
    const/4 v1, 0x0
    invoke-static {{v0, v1}}, {boot}->onCarLinkPhase(Landroid/content/Context;Z)V"""
bridge_text = insert(bridge_text, ".method public onConnectionState(I)V", f"""    const/4 v0, 0x6
    if-eq p1, v0, :e01_disconnected
    const/4 v0, 0x7
    if-ne p1, v0, :e01_connection_state
    :e01_disconnected
{report_disconnected}
    :e01_connection_state""")
bridge.write_text(insert(bridge_text, ".method public final stop()V", report_disconnected))
bootstrap_app = root / "smali_classes4/com/miauto/e01/E01Bootstrap$App.smali"
application = bootstrap_app.read_text().replace(
    ".super Lcom/andrerinas/openheadunit/App;\n",
    ".super Lcom/andrerinas/openheadunit/App;\n"
    ".implements Lcom/share/connect/ble/E01ProjectionBoot$CarLinkHost;\n", 1)
bootstrap_app.write_text(application + """
.method public forwardCarLinkMediaKey(IZJ)Z
    .locals 3
    invoke-virtual {p0}, Lcom/miauto/e01/E01Bootstrap$App;->hasInitialized()Z
    move-result v0
    if-eqz v0, :done
    sget-object v0, Lcom/andrerinas/openheadunit/App;->e:Lcom/andrerinas/openheadunit/App$a;
    invoke-virtual {v0, p0}, Lcom/andrerinas/openheadunit/App$a;->d(Landroid/content/Context;)Ls0/h;
    move-result-object v0
    invoke-virtual {v0}, Ls0/h;->a()Lv0/a;
    move-result-object v0
    invoke-static {p3, p4}, Ljava/lang/Long;->valueOf(J)Ljava/lang/Long;
    move-result-object v1
    const-string v2, "e01-carlink-media"
    invoke-virtual {v0, p1, p2, v1, v2}, Lv0/a;->i(IZLjava/lang/Long;Ljava/lang/String;)Z
    move-result v0
    return v0
    :done
    const/4 v0, 0x0
    return v0
.end method

.method public hasInitialized()Z
    .locals 1
    iget-boolean v0, p0, Lcom/miauto/e01/E01Bootstrap$App;->initialized:Z
    return v0
.end method

.method public startCarLinkAtBoot()V
    .locals 1
    invoke-virtual {p0}, Lcom/miauto/e01/E01Bootstrap$App;->initializeOriginal()V
    sget-object v0, Lcom/andrerinas/openheadunit/App;->e:Lcom/andrerinas/openheadunit/App$a;
    invoke-virtual {v0, p0}, Lcom/andrerinas/openheadunit/App$a;->d(Landroid/content/Context;)Ls0/h;
    move-result-object v0
    invoke-virtual {v0}, Ls0/h;->b()Lcom/andrerinas/openheadunit/connection/IcocaBridge;
    move-result-object v0
    invoke-virtual {v0}, Lcom/andrerinas/openheadunit/connection/IcocaBridge;->start()V
    return-void
.end method

.method public stopCarLink()V
    .locals 1
    invoke-virtual {p0}, Lcom/miauto/e01/E01Bootstrap$App;->hasInitialized()Z
    move-result v0
    if-eqz v0, :done
    sget-object v0, Lcom/andrerinas/openheadunit/App;->e:Lcom/andrerinas/openheadunit/App$a;
    invoke-virtual {v0, p0}, Lcom/andrerinas/openheadunit/App$a;->d(Landroid/content/Context;)Ls0/h;
    move-result-object v0
    invoke-virtual {v0}, Ls0/h;->b()Lcom/andrerinas/openheadunit/connection/IcocaBridge;
    move-result-object v0
    invoke-virtual {v0}, Lcom/andrerinas/openheadunit/connection/IcocaBridge;->stop()V
    :done
    return-void
.end method

.method public showCarLinkProjection()V
    .locals 2
    sget-object v0, Lcom/andrerinas/openheadunit/icoca/IcocaProjectionActivity;->Companion:Lcom/andrerinas/openheadunit/icoca/IcocaProjectionActivity$Companion;
    invoke-virtual {v0}, Lcom/andrerinas/openheadunit/icoca/IcocaProjectionActivity$Companion;->isForeground()Z
    move-result v1
    if-eqz v1, :e01_launch_projection
    invoke-static {}, Lcom/share/connect/ble/E01CarLinkDiagnostics;->alreadyForeground()V
    return-void
    :e01_launch_projection
    invoke-virtual {v0, p0}, Lcom/andrerinas/openheadunit/icoca/IcocaProjectionActivity$Companion;->intent(Landroid/content/Context;)Landroid/content/Intent;
    move-result-object v0
    const v1, 0x10000000
    invoke-virtual {v0, v1}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
    invoke-virtual {p0, v0}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V
    invoke-static {}, Lcom/share/connect/ble/E01CarLinkDiagnostics;->autoLaunchRequested()V
    return-void
.end method
""")

manifest=root/"AndroidManifest.xml"
ET.register_namespace("android","http://schemas.android.com/apk/res/android")
tree=ET.parse(manifest)
ns="{http://schemas.android.com/apk/res/android}"
for queries in tree.getroot().findall("queries"):
    for package in queries.findall("package"):
        if package.get(ns + "name") in {"com.byd.clusterdebug", "com.byd.amapservice", "com.ts.car.someip.service"}:
            queries.remove(package)
app=tree.getroot().find("application")
assert app is not None
automation = app.find(f"activity[@{ns}name='com.andrerinas.openheadunit.main.AutomationActivity']")
assert automation is not None
automation_permission = tree.getroot().get("package") + ".permission.AUTOMATE"
tree.getroot().insert(0, ET.Element("permission", {
    ns + "name": automation_permission,
    ns + "protectionLevel": "signature",
}))
automation.set(ns + "permission", automation_permission)
app.set(ns + "label", "@string/app_name")
for name in ("connection.CarKeyReceiver", "app.RemoteControlReceiver"):
    receiver = app.find(f"receiver[@{ns}name='com.andrerinas.openheadunit.{name}']")
    assert receiver is not None, name
    receiver.set(ns + "permission", "android.permission.INJECT_EVENTS")
wake_receiver = app.find(f"receiver[@{ns}name='com.andrerinas.openheadunit.app.BootCompleteReceiver']")
assert wake_receiver is not None
wake_receiver.set(ns + "permission", "android.permission.DEVICE_POWER")
wake_receiver.set(ns + "directBootAware", "false")
cold_receiver = deepcopy(wake_receiver)
cold_receiver.set(ns + "name", "com.share.connect.ble.E01ColdBootReceiver")
wake_actions = {
    "android.intent.action.QUICKBOOT_POWERON", "com.mediatek.intent.action.QUICKBOOT_POWERON",
    "com.mediatek.intent.action.BOOT_IPO", "android.intent.action.ACTION_MT_COMMAND_SLEEP_OUT",
}
for receiver, allowed in ((wake_receiver, wake_actions), (cold_receiver, {"android.intent.action.BOOT_COMPLETED"})):
    for action_filter in receiver.findall("intent-filter"):
        for action in action_filter.findall("action"):
            if action.get(ns + "name") not in allowed:
                action_filter.remove(action)
        if not action_filter.findall("action"):
            receiver.remove(action_filter)
app.append(cold_receiver)
launcher_activity = app.find(f"activity[@{ns}name='com.miauto.e01.E01Bootstrap$Launcher']")
assert launcher_activity is not None
launcher_activity.set(ns + "theme", "@android:style/Theme.NoDisplay")
ET.SubElement(app, "activity", {
    ns + "name": "com.share.connect.ble.E01CarLinkSettings",
    ns + "label": "@string/e01_launcher_settings_title",
    ns + "theme": "@style/E01DiPlayLauncher",
    ns + "exported": "false",
})
widget = ET.SubElement(app, "receiver", {
    ns + "name": "com.share.connect.ble.E01ProjectionWidget",
    ns + "label": "@string/app_name",
    ns + "exported": "false",
})
widget_actions = ET.SubElement(widget, "intent-filter")
ET.SubElement(widget_actions, "action", {
    ns + "name": "android.appwidget.action.APPWIDGET_UPDATE",
})
ET.SubElement(widget_actions, "action", {
    ns + "name": "android.intent.action.MY_PACKAGE_REPLACED",
})
ET.SubElement(widget, "meta-data", {
    ns + "name": "android.appwidget.provider",
    ns + "resource": "@xml/e01_projection_widget_info",
})
ET.SubElement(app, "activity", {
    ns+"name":"com.share.connect.ble.E01UsbBle$Diagnostics",
    ns+"exported":"false",
    ns+"label":"CarLink 连接诊断",
    ns+"theme":"@style/E01DiPlayLauncher",
})
ET.SubElement(app, "service", {
    ns+"name":"com.share.connect.ble.E01UsbBluetoothService",
    ns+"exported":"false",
})
if not any(f.get(ns+"name")=="android.hardware.usb.host" for f in tree.getroot().findall("uses-feature")):
    ET.SubElement(tree.getroot(),"uses-feature",{ns+"name":"android.hardware.usb.host",ns+"required":"false"})
tree.write(manifest,encoding="utf-8",xml_declaration=True)

app_ns = "{http://schemas.android.com/apk/res-auto}"
ET.register_namespace("app", app_ns[1:-1])
res = root / "res"
byd_string_ids = []
for path in [res / "values/public.xml", *res.glob("values*/strings.xml")]:
    resources = ET.parse(path)
    byd_strings = [
        entry for entry in resources.getroot() if entry.get("name", "").startswith(("byd_diag_", "byd_navigation_"))
    ]
    for entry in byd_strings:
        if entry.tag == "public":
            byd_string_ids.append(entry.attrib["id"])
        resources.getroot().remove(entry)
    if byd_strings:
        resources.write(path, encoding="utf-8", xml_declaration=True)
r_strings = root / "smali/s0/p.smali"
byd_string_fields = re.compile(r"^\.field public static \w+:I = (?:" + "|".join(byd_string_ids) + r")\n\n", re.M)
r_strings.write_text(byd_string_fields.sub("", r_strings.read_text()))
# Keep the original MiAuto launcher resources from the base APK.
shutil.copytree(Path(__file__).with_name("ui"), res, dirs_exist_ok=True,
                ignore=shutil.ignore_patterns("ic_launcher.png"))

# DiPlay-Geely-E01 CockpitThemeManager's default day and night palettes.
palette = {
    "background": ("#f4f6fa", "#0b0e14"),
    "surface": ("#ffffff", "#141923"),
    "button_surface": ("#f8fafc", "#1a202c"),
    "border": ("#0f000000", "#12ffffff"),
    "selected": ("#1fff5e00", "#2dff5e00"),
    "text": ("#0f172a", "#f8fafc"),
    "muted": ("#64748b", "#94a3b8"),
    "accent": ("#ff5e00", "#ff5e00"),
    "primary": ("#0f172a", "#ffffff"),
    "on_primary": ("#ffffff", "#000000"),
    "ok": ("#10b981", "#26d07c"),
}
for mode, qualifier in enumerate(("values", "values-night")):
    colors = res / qualifier / "colors.xml"
    page = ET.parse(colors)
    for role, values in palette.items():
        name = f"da_{role}"
        color = page.find(f"./color[@name='{name}']")
        if color is None:
            color = ET.SubElement(page.getroot(), "color", {"name": name})
        color.text = values[mode]
    page.write(colors, encoding="utf-8", xml_declaration=True)

card_drawable = res / "drawable/da_card.xml"
page = ET.parse(card_drawable)
page.find("./corners").set(ns + "radius", "20dp")
page.write(card_drawable, encoding="utf-8", xml_declaration=True)

styles = res / "values/styles.xml"
page = ET.parse(styles)
for theme in ("AppTheme", "ThemeOverlay.DiAutoSettings", "DiAutoQuickSettings", "DarkAlertDialog"):
    style = page.find(f"./style[@name='{theme}']")
    assert style is not None, theme
    for attribute, role in {
        "android:colorBackground": "background",
        "android:textColorPrimary": "text",
        "android:textColorSecondary": "muted",
        "android:colorAccent": "accent",
        "colorAccent": "accent",
        "colorPrimary": "primary",
        "colorOnPrimary": "on_primary",
        "colorPrimaryContainer": "selected",
        "colorOnPrimaryContainer": "text",
        "colorSecondary": "primary",
        "colorOnSecondary": "on_primary",
        "colorSecondaryContainer": "selected",
        "colorOnSecondaryContainer": "text",
        "colorSurface": "surface",
        "colorOnSurface": "text",
        "colorSurfaceVariant": "button_surface",
        "colorOnSurfaceVariant": "muted",
        "colorOutline": "border",
    }.items():
        item = style.find(f"./item[@name='{attribute}']")
        if item is None:
            item = ET.SubElement(style, "item", {"name": attribute})
        item.text = f"@color/da_{role}"
page.find("./style[@name='AppTheme']/item[@name='android:windowBackground']").text = "@color/da_background"
for bar in ("statusBarColor", "navigationBarColor"):
    page.find(f"./style[@name='SplashTheme']/item[@name='android:{bar}']").text = "#0b0e14"
page.write(styles, encoding="utf-8", xml_declaration=True)

settings_layout = res / "layout/fragment_settings.xml"
page = ET.parse(settings_layout)
toolbar = page.find(f".//*[@{ns}id='@id/toolbar']")
toolbar.set(app_ns + "titleTextAppearance", "@style/E01DiPlayHeading")
for tab_id in ("tabBasic", "tabAdvanced"):
    tab = page.find(f".//*[@{ns}id='@id/{tab_id}']")
    tab.set("style", "@style/E01DiPlayButton")
    tab.set(app_ns + "backgroundTint", "@color/e01_diplay_tab_surface")
    tab.attrib.pop(app_ns + "cornerRadius")
page.write(settings_layout, encoding="utf-8", xml_declaration=True)

drive_settings_layout = res / "layout/fragment_drive_settings.xml"
page = ET.parse(drive_settings_layout)
settings_list = page.find("./LinearLayout")
settings_list.remove(settings_list.find(f"./LinearLayout[@{ns}id='@id/da_update']"))
connection_card = settings_list.find(f"./LinearLayout[@{ns}id='@id/da_connection_setup']")
wheel_card = deepcopy(connection_card)
wheel_card.set(ns + "id", "@+id/e01_carlink_wheel_setting")
wheel_card.find("./ImageView").set(ns + "src", "@drawable/ic_keyboard")
title, value = wheel_card.findall("./LinearLayout/TextView")
title.set(ns + "text", "@string/e01_carlink_wheel_title")
value.set(ns + "text", "@string/e01_carlink_wheel_summary")
settings_list.insert(list(settings_list).index(connection_card) + 1, wheel_card)

e01_card = deepcopy(connection_card)
e01_card.set(ns + "id", "@+id/e01_carlink_settings")
title, value = e01_card.findall("./LinearLayout/TextView")
title.set(ns + "text", "@string/e01_launcher_settings_title")
value.set(ns + "text", "@string/e01_settings_summary")
settings_list.insert(list(settings_list).index(connection_card) + 1, e01_card)

drive_settings_fragment = root / "smali/com/andrerinas/openheadunit/main/DriveSettingsFragment.smali"
drive_settings_fragment.write_text(insert(
    drive_settings_fragment.read_text(),
    ".method public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
    """    invoke-virtual {p0}, Landroidx/fragment/app/Fragment;->requireActivity()Landroidx/fragment/app/s;
    move-result-object v0
    invoke-static {v0, p1}, Lcom/share/connect/ble/E01CarLinkKeys;->bindSetting(Landroid/app/Activity;Landroid/view/View;)V
    invoke-static {v0, p1}, Lcom/share/connect/ble/E01CarLinkSettings;->bindSetting(Landroid/app/Activity;Landroid/view/View;)V""",
))
page.write(drive_settings_layout, encoding="utf-8", xml_declaration=True)

home_fragment = root / "smali/com/andrerinas/openheadunit/main/HomeFragment.smali"
home_fragment.write_text(insert(
    home_fragment.read_text(),
    ".method public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
    """    invoke-virtual {p0}, Landroidx/fragment/app/Fragment;->requireActivity()Landroidx/fragment/app/s;
    move-result-object v0
    invoke-static {v0, p1}, Lcom/share/connect/ble/E01AppExit;->bindHomeButton(Landroid/app/Activity;Landroid/view/View;)V""",
))

for qualifier in ("layout", "layout-port"):
    layout = res / qualifier / "fragment_home.xml"
    page = ET.parse(layout)
    screen = page.find("./LinearLayout")
    header = page.find("./LinearLayout/LinearLayout")
    vehicle_home = page.find(f".//*[@{ns}id='@id/exit_button']")
    settings = page.find(f".//*[@{ns}id='@id/settings_button']")
    disconnect = page.find(f".//*[@{ns}id='@id/disconnect_button']")
    card = page.find(f".//LinearLayout[@{ns}background='@drawable/da_card']")
    pin = page.find(f".//*[@{ns}id='@id/pairing_code']")
    status = page.find(f".//*[@{ns}id='@id/connection_status']")
    assert all(view is not None for view in (screen, header, vehicle_home, settings, disconnect, card, pin, status))

    for attr in (ns + "layout_marginTop", app_ns + "icon", app_ns + "iconGravity",
                 app_ns + "iconPadding", app_ns + "iconTint"):
        settings.attrib.pop(attr, None)

    for button, primary in (
        (settings, False), (disconnect, False),
        (card.find(f".//*[@{ns}id='@id/refresh_pin_button']"), False),
        (card.find(f".//*[@{ns}id='@id/connect_button']"), True),
        (card.find(f".//*[@{ns}id='@id/wifi_button']"), True),
    ):
        button.set("style", "@style/E01DiPlayButton" + (".Primary" if primary else ""))
        for attr in (ns + "textSize", ns + "textColor", app_ns + "backgroundTint", app_ns + "cornerRadius"):
            button.attrib.pop(attr, None)
    settings.attrib.update({
        ns + "layout_width": "wrap_content",
        ns + "layout_height": "wrap_content",
        ns + "textSize": "16sp",
        ns + "minWidth": "0dp",
        ns + "singleLine": "false",
        ns + "maxLines": "2",
    })
    header.set(ns + "gravity", "end|center_vertical")
    title = ET.Element("TextView", {
        "style": "@style/E01DiPlayHeading",
        ns + "text": "CarLink",
        ns + "gravity": "start|center_vertical",
        ns + "layout_width": "0dp",
        ns + "layout_weight": "1",
        ns + "layout_height": "wrap_content",
        ns + "maxLines": "1",
        ns + "ellipsize": "end",
    })
    close = deepcopy(settings)
    close.set(ns + "id", "@+id/e01_carlink_close_app")
    close.set(ns + "text", "@string/e01_carlink_close_app")
    close.set(ns + "layout_marginStart", "8dp")
    header[:] = [title, settings, close]

    card.attrib.update({
        ns + "layout_width": "match_parent",
        ns + "layout_height": "wrap_content",
        ns + "layout_weight": "1",
        ns + "layout_marginTop": "@dimen/e01_diplay_section_gap",
        ns + "padding": "@dimen/e01_diplay_card_inset",
    })
    card.remove(card.find(f"./TextView[@{ns}text='@string/da_wireless']"))
    status.attrib.pop(ns + "layout_marginTop", None)
    status.set(ns + "fontFamily", "sans-serif-medium")
    pin.attrib.update({
        ns + "maxLines": "1",
        app_ns + "autoSizeTextType": "uniform",
        app_ns + "autoSizeMinTextSize": "24sp",
        app_ns + "autoSizeMaxTextSize": "52sp",
        app_ns + "autoSizeStepGranularity": "1sp",
    })
    screen.set(ns + "padding", "@dimen/e01_diplay_page_inset")
    screen[:] = [header, card, disconnect, vehicle_home]
    page.write(layout, encoding="utf-8", xml_declaration=True)

metadata=root/"apktool.yml"
text=metadata.read_text()
assert "versionCode: 40" in text and "0.2.0-e01-test4" in text
version_code = 62
version_name = "1.0"
metadata.write_text(text.replace("versionCode: 40", f"versionCode: {version_code}").replace("0.2.0-e01-test4", version_name))
print("Patched the SDK USB transport, Android 5.1 hotspot reuse and SDK thread-local buffers.")
