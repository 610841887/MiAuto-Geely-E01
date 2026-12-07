E01 Android 5.1 USB 蓝牙测试补丁

识别新适配器、采集 USB 描述符和向 AI 提问的步骤见 docs/E01_USB_BLUETOOTH_AI.md。

用途
给 MiAuto 0.2.0 E01 Android51 test4 APK 增加独立 USB BLE 外设入口。
识别标准 USB HCI 接口 E0/01/01 及中断 IN、批量 IN/OUT 端点，不限制 VID/PID。
测试6另支持已检测的 Broadcom BCM20702A0（0A5C:21EC）接口0的 FF/01/01 描述符，
仍要求完整 HCI 端点，不放开其他厂商自定义接口。
通过 Android USB Host 授权和占用外置接口，不修改原厂蓝牙进程或系统分区。
未插入适配器时保留 test4 的系统蓝牙路径。

原生 BLE 主机复用 BTstack 的 HCI、L2CAP、ATT、GATT 和 SM。
广播内容、服务 UUID、手机身份检查和连接信息仍由原 APK 的 CarWith SDK 提供。
原生主机与 Java USB Host 使用带长度的二进制管道，限制 GATT 数据为 1024 字节。
没有广播成功的 HCI 确认就不报告 SDK 启动成功。
准备写入检查连续区间与长度，断开时清除上一台手机的连接信息。

使用
覆盖安装 MiAuto E01，打开应用即进入 CarLink 配对。插入 USB 蓝牙适配器并允许 USB 访问。
在 CarLink 的「设置 → E01 设置」管理外置蓝牙、热点频段和仪表媒体信息。
「连接诊断」显示连接时间、视频协商和 USB 蓝牙状态。
授权被拒绝或初始化失败时可在状态页重新检测。

边界
仅支持能以标准 USB HCI 命令直接启动、具备 BLE 外设广播功能的控制器。
未实现 Realtek、Intel、Broadcom 等型号所需的额外厂商固件下载及专属初始化。
不支持只有音频收发功能的 USB 设备或仅有经典蓝牙的旧控制器。
不提供经典蓝牙音频、电话、SPP 或车机原厂蓝牙的替代功能。
本补丁实现 BLE 发现与 GATT 引导；Wi-Fi、投屏和鉴权沿用原 MiAuto SDK。
手机必须协商足以容纳 SDK 连接信息的 ATT MTU，长度不足会报告失败，不截断数据。
2026-11-20 已在 Mac 上检测 0A5C:21EC，未加载额外固件便能完成 HCI 版本/LE 能力查询，
以及 LE 广播参数、广播数据、扫描应答和广播开关命令；结束时关闭广播并恢复 USB 配置。
该次 Mac 测试止于控制器命令。每种适配器的车机 USB 授权、手机发现、GATT 和投屏均需实车验证。

测试7修复实车启动报告中的 WifiP2pManager.Channel.close() NoSuchMethodError。
有 public close() 的系统继续调用原方法；Android 5.1 使用旧通道的 AsyncChannel.disconnect()，
释放连接后由 SDK 按原流程重新初始化，而非跳过清理或改动 Wi-Fi 开关。

测试8在 Android 5.1 上复用已开启的车机热点。配对时优先使用系统返回的热点名称和密码，
系统返回掩码或读不到配置时使用已保存的连接配置。信道读取 E01 厂商覆盖值或热点配置，
自动选信道时下发 0。车机热点开启时的 Wi-Fi 客户端频率与热点频率属于不同接口。

测试9恢复原 SDK 对手机连接请求的 GATT indication 回复。手机明确订阅时使用订阅的方式，
未设置订阅时仅对当前连接中已经发来请求的手机回复，明确取消订阅后暂停发送。诊断页会显示手机是否确认了回复。

测试10在 Android 5.1 的 USB 蓝牙热点模式中，将 SDK 认证服务使用的端口写入蓝牙连接回复。实车日志中该服务监听 57209，测试9的回复中端口字段为 0。

测试11可用 --ap-frequency-mhz 构建实车对照包。信道 11（2462 MHz）是当时的 E01 实测值。

Android 5.1 使用外置 USB 蓝牙连接 CarLink 的车机热点模式时，蓝牙回复中的 freq 优先采用 ap0 驱动报告的频率。
驱动读不到时，依次使用本次热点的 hostapd 启动日志、SDK 提供的正数频率、显式传入的 --ap-frequency-mhz。
省略 --ap-frequency-mhz 或传 0 时仍会自动读取热点频率。没有可用频率时，CarLink 会跳过本次回包并重试。
MiAuto/USBBLE 日志中的 CarWith hotspot reply frequency 是本次实际用于回包的频率。

测试12补齐 Android 5.1 的 SDK 报文读取和发送兼容。首次配对仍使用 AndroidKeyStore 保存 P-256 私钥，Android 5.1 通过旧版 KeyPairGeneratorSpec 生成。

测试13在 Android 5.1 上复用协商公钥的 P-256 曲线参数，用原 SDK 的长度检查和 EC KeyFactory 解码对端公钥。

测试14在 Android 5.1 上用旧版 AudioTrack 创建和播放 PCM。更换视频 Surface 时沿用 SDK 的释放和重建流程。

测试15修复 Android 5.1 音频焦点分发时的 NoClassDefFoundError，保留原有回调顺序和焦点值。
测试14升到测试15的 ADB 差分包以已安装的测试14为基线，校验 SHA-256 后覆盖安装。

MiAuto E01 独立版沿用自适应 CarLink 配对页、低延迟触摸、麦克风、音频及视频补丁。
在「设置 → 自动连接」开启「开机时启动」并保存。系统冷启动时准备 CarLink，已配对的手机建立会话后自动打开投屏。
USB 蓝牙请先在应用里完成授权。车机热点模式在后台准备原有热点并保留名称和密码。
仪表媒体信息显示歌名和歌手。封面供支持的系统媒体界面读取。
方向盘上一首和下一首仅在 CarLink 会话在线时接管，退出或断开后释放。
「请求 5 GHz」在车载热点模式建连前尝试 149 信道。失败时恢复原信道并启动普通热点。
关闭后，下次进入热点模式时恢复应用改动过的信道。用 adb logcat -s MiAuto/E01HotspotBand:I 查看结果。
自动重连会重新核对频段设置和热点状态。热点准备失败后最多自动重试六次，关闭待命或断开能取消相应重试。
Wi-Fi Direct 建组沿用此开关，协议内设置保留 Wi-Fi Direct 优先 149 信道选项。
Android 5.1 录音沿用 SDK 选定的音源，按手机协商的采样率采集。手机请求双声道而车机只采单声道时，同一份 PCM 填入左右声道。
logcat 的 MiAuto/E01CarLinkMic 标签显示录音格式、采样数量、峰值和错误。
使用 adb logcat -s MiAuto/E01CarLinkVideo:I 查看 CarLink 视频计时。有视频事件时约每秒一行，
received 和 submitted 分别是窗口内的收帧数和送入解码器的帧数，receiveGapMaxMs 是相邻收帧的最长间隔。
recvToCodecAvgUs 和 recvToCodecMaxUs 记录从 SDK 收帧回调到 MediaCodec.queueInputBuffer 成功返回的平均和最大耗时，单位为微秒。
窗口内没有成功提交时，两个耗时字段为 -1。
queueDepth 和 queueDepthMax 分别是收帧入队前实时队列的最近深度和窗口峰值。decoded 是匹配到输出回调的实时帧数。
codecToOutputAvgUs 和 codecToOutputMaxUs 记录从送入 MediaCodec 到解码输出回调的耗时，单位为微秒。窗口内无匹配输出时为 -1。
configure 日志记录手机协商出的编码、分辨率和请求的输入缓冲大小。
E01 设置里的「低延迟解码」默认开启，重连 CarLink 后生效。对原厂 E01 联发科 AVC 解码器，mtkLowLatency=requested 表示已携带 vdec-lowlatency=1 完成配置，off 表示省略该参数，rejected 表示准备重试普通配置。对比时固定分辨率和帧率。
output 日志记录实际解码器和输出格式（包括解码器报告的 color-format）。receivedKbps 是当前日志窗口内收到的视频码率。
「连接诊断」显示 CarLink 热点就绪、连上手机、自动拉起及首帧送显的时间，以及请求和回传分辨率。
时间从本次连接准备开始计算。首帧送显表示解码器成功把帧提交给 Surface。缓存画面作为首帧时会标明。热点自动重试耗尽时显示准备失败。
recvToSurfaceAvgUs 和 recvToSurfaceMaxUs 记录收帧到送显的平均和最长耗时。
拖地图时，可在已连接 ADB 的 Mac 上运行 capture_connection.py --serial <车机序列号> --video --seconds 20，将输出重定向到 CSV。
逐帧以车机 Surface 的纳秒时间戳匹配 SurfaceFlinger。CSV 同一行包含收帧间隔、入队前队列深度、送显和上屏耗时。
SurfaceFlinger 回报缺失或时间倒序时，上屏耗时留空，present_status 标明原因。present_gap_us 只记录相邻且有效的上屏时间之差。
ADB 中断或收到正常终止信号时，CSV 保留已采数据，脚本提示采样提前结束并尝试恢复日志开关。恢复后回读确认。
出现 dropped frameBytes 时，可比较该帧大小和 inputCapacity。应用丢弃超大帧并等待可解码的关键帧恢复画面。
Android 5.1 返回桌面时停止视频解码，音乐继续由 CarLink 音频通道播放。回到投屏页时只显示新解码出的最新缓存画面并接续实时视频。
压缩视频缓存最多 6 MiB 和 180 个单元。超过上限时先显示缓存中最后一帧可解码画面，收到下一张关键帧后继续实时播放。
停止 CarLink 时关闭 SDK（deInit），等待蓝牙、USB、Wi-Fi P2P 和音频焦点释放后可重连。
查 MiAuto/E01Handoff 看释放结果。GKUI 19 的 MiAuto 小部件直接打开 CarLink。

构建
打包用 macOS、JDK、Python 3、apktool 3.0.3、Android SDK build-tools 36.0.0、android.jar API 37 和 NDK r25c（25.2.9519653）。
输入为本地持有且可合法使用的 MiAuto E01 Android51 test4 底包，SHA-256 由脚本校验。
从仓库根目录运行，把下列变量设为本机对应路径：

python3 -B scripts/e01-usb-ble/build_apk.py \
  --base-apk "$E01_BASE_APK" \
  --work "$(mktemp -d)" \
  --android-jar "$E01_ANDROID_JAR" \
  --build-tools "$ANDROID_HOME/build-tools/36.0.0" \
  --apktool "$E01_APKTOOL_JAR" \
  --ndk "$ANDROID_HOME/ndk/25.2.9519653" \
  --btstack "$E01_BTSTACK_DIR" \
  --keystore "$E01_KEYSTORE" \
  --password-file "$E01_KEYSTORE_PASSWORD_FILE" \
  --output "$PWD/outputs/MiAuto-E01-1.0-build63.apk"

build_apk.py --help 列出所有参数。默认从车机取热点频率。
应用版本为 1.0（versionCode 63）。覆盖安装须沿用车机上已安装的 E01 APK 签名，保留应用数据。
签名密码通过 --password-file 单独读取，构建脚本不把签名密钥或密码文件写入 APK。
输出新增 classes7.dex、arm64-v8a 原生主机和依赖许可证。
SDK 没有公开源码，patch_apk.py 在 test4 已有的 SDK 方法中加入 USB 分支。
E01 热点与仪表逻辑参照 MarioZero99/DiPlay-Geely-E01。
本目录用于构建 MiAuto E01。

BTstack 源码依赖
https://github.com/bluekitchen/btstack
固定提交 9edb5d82ea6ec4466a393415d65030929330acdf
build_native.py 校验提交，并可在 Mac 上编译协议测试程序，或用 --ndk 编译 API21 arm64 程序。
BTstack 的免费许可限个人、非商业使用；其他用途需要遵守原许可证。
BTstack 和 micro-ecc 许可证随 APK 存放于 assets/usb-ble/。

检查
verify_source.py 可在源码阶段验证 Java、D8、热点日志回放和视频采样脚本。
传入 --btstack 检查原生 BLE，传入 --serial 指定本地 Android 5.1 模拟器。
同时传入 --base-apk 及 --apktool 可校验固定底包的 Smali 补丁和资源编译。验证过程无 APK 输出。

python3 -B scripts/e01-usb-ble/verify_source.py \
  --android-jar "$ANDROID_HOME/platforms/android-36/android.jar" \
  --d8 "$ANDROID_HOME/build-tools/36.0.0/d8"

python3 build_native.py --btstack /path/to/btstack --output /tmp/e01-usb-ble
python3 test_host.py /tmp/e01-usb-ble
该检查使用模拟 HCI 控制器驱动真实原生代码，覆盖广播、GATT 发现、普通/准备写入、
越界与缺口拒绝、订阅前后通知、读取、重连清除旧数据、非 BLE 控制器拒绝。
tests/com/share/connect/ble/UsbBleSelfTest.java 可与 java/ 一起经 javac、D8 编译，
放入 Android 5.1 设备并通过 app_process 运行，验证真实 API22 的 USB 描述符、
HCI 分包重组、广播字节、GATT 配置和长度限制。该检查不需要实体 USB 硬件。
WifiCompatSelfTest.java 在 API22 的真实框架上创建独立通道，以进程内 Messenger 验证关闭通知。
直接调用旧逻辑时复现同一 NoSuchMethodError，兼容处理后必须收到断开通知；不改变实际 Wi-Fi 网络。
AuthReaderSelfTest.java 在 API22 上通过 app_process 加载实际 APK，检查认证读线程和 SDK 线程缓冲区。传入 keystore 可在 E01 上单独测试一个临时密钥的签名和验签。
传入 media 可验证旧版系统上的音频焦点分发、音轨创建、PCM 写入和视频 Surface 重建。
