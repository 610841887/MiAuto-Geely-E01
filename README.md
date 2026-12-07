# MiAuto E01

[English](README.en.md) · [下载 E01 1.0](https://github.com/610841887/MiAuto-Geely-E01/releases/tag/v1.0) · [通用版原项目](https://github.com/PiggyBackBayonet/MiAuto)

MiAuto E01 面向 GKUI 19、Android 5.1（API 22）、ARM64 和 1920×720 横屏。车机通过 ICCOA CarLink 接收小米 CarWith、OPPO Car+ 车联和 vivo Jovi InCar 的无线投屏。外置 USB BLE 适配器负责发现和配对，连接后通过 Wi-Fi 投屏。

![MiAuto E01 1.0 原版配对页，Android 5.1 模拟器](docs/assets/e01-pairing.png)

## 连接手机

停车后，把 USB 蓝牙适配器插到车机的数据口，打开 MiAuto 并允许访问 USB。手机开启蓝牙和 Wi-Fi，在 CarWith、Car+ 或 Jovi InCar 里选择车机并核对六位配对码。E01 的「连接诊断」可以查看 USB 状态、热点准备和投屏首帧。

## E01 适配项

| 项目 | E01 实现 |
| --- | --- |
| **Android 5.1 兼容** | 适配 API 22 的配对、Wi-Fi P2P 通道释放、音频焦点、音频播放和录音。 |
| **外置 USB 蓝牙** | 通过 Android USB Host 授权使用外置适配器完成 BLE 广播、发现和 GATT 配对。 |
| **车载热点与重连** | 复用车机热点，确认就绪后读取实际频率再发送连接信息。支持按设置请求 5 GHz，热点准备失败后限次重试。 |
| **横屏投屏与触摸** | 按 E01 的 1920×720 横屏协商，按手机回传尺寸等比显示。联发科 AVC 解码支持可选低延迟模式，触摸队列合并高频移动事件。 |
| **音乐、导航播报和麦克风** | 适配 Android 5.1 音轨与录音，导航播报优先使用原车导航音频焦点，麦克风按手机协商的采样率工作。 |
| **开机、后台和退出** | 支持开机待命、连上手机后自动拉起、桌面小部件入口。返回桌面时维持连接和音乐，再进投屏恢复最新画面。彻底退出会停止重连并释放会话资源。 |
| **方向盘与仪表** | CarLink 在线时接管上一首和下一首，断开后交回车机。可输出歌名、歌手和封面，显示效果取决于仪表和系统媒体界面。 |
| **大灯跟随** | 可以用 GKUI 19 原厂示宽灯信号切换 CarLink 的日间和夜间模式。 |
| **连接诊断** | 显示 USB 蓝牙状态、热点就绪、自动拉起、首帧和分辨率。视频日志包含收帧、队列深度与解码耗时。 |

仪表导航仍处于采集验证阶段。[大灯跟随实测](docs/E01_HEADLIGHT_NIGHT_MODE.md)

## 让 AI 识别并适配你的 USB 蓝牙

[**打开完整教程**](docs/E01_USB_BLUETOOTH_AI.md)。里面有 Windows、macOS、Linux 和 ADB 的采集方法、可直接复制的提问模板，以及改完后的验证步骤。

1. 插拔适配器，记录设备的 USB `VID:PID`。再读取**接口描述符**和端点，提供接口号、类别、子类、协议，以及端点类型与方向。包装上的芯片名称只作参考。
2. 把这些信息连同车机版本、MiAuto 版本和简短的 `MiAuto/USBBLE` 日志交给 AI，让它先对照 [USB 接口匹配代码](scripts/e01-usb-ble/java/com/share/connect/ble/UsbBluetoothProtocol.java) 判断卡在识别、USB 授权、HCI 初始化、BLE 广播还是手机连接。
3. 标准 `E0 / 01 / 01` 接口已有通用识别，要求同一个接口包含中断 IN、批量 IN 和批量 OUT。代码另识别 Broadcom `0A5C:21EC` 的接口 0（`FF / 01 / 01`），它在 Mac 上通过过 HCI 和 LE 广播检查。其他厂商接口要有对应设备的描述符和 HCI 证据后再考虑加兼容。

BLE 外置适配器承担配对引导。仅作为 USB 声卡出现的蓝牙音频发射器、只支持传统蓝牙的适配器，以及需要额外厂商固件才能启动的控制器，当前无法直接作为这个入口使用。

## E01 源码检查与打包

E01 单独使用 [`scripts/e01-usb-ble/`](scripts/e01-usb-ble/) 的工具链。验证 Java、D8 和主机侧逻辑无需底包。

```sh
python3 -B scripts/e01-usb-ble/verify_source.py \
  --android-jar "$ANDROID_HOME/platforms/android-36/android.jar" \
  --d8 "$ANDROID_HOME/build-tools/36.0.0/d8"
```

增加 `--btstack /path/to/btstack` 可运行原生 BLE 主机测试。增加 `--serial` 可在选定的 Android 5.1 测试设备上验证 API 22 路径。实际打包需要本地持有的 E01 Android 5.1 test4 底包，脚本会核对 SHA-256。完整的工具、签名和检查参数见 [E01 构建说明](scripts/e01-usb-ble/README.txt)。

## 仓库目录

| 路径 | 内容 |
| --- | --- |
| [`app/`](app/) | Android 应用、资源和原生集成 |
| [`contract/`](contract/) | 共用 Android 接口 |
| [`scripts/e01-usb-ble/`](scripts/e01-usb-ble/) | E01 补丁、USB BLE 桥接、诊断和测试 |
| [`docs/`](docs/) | 安装、硬件诊断和适配说明 |
| [`site/`](site/) | 项目网站，由 [`scripts/build_site.py`](scripts/build_site.py) 生成 |

反馈时请带上 MiAuto 版本、车机和手机型号、Android 版本、最后成功的连接步骤及对应日志。上传 USB 或连接日志前，删掉序列号、配对码、蓝牙地址和 Wi-Fi 凭据。底包、独立 SDK 文件、签名文件、测试 APK 和原始采集留在本地。

## 致谢与许可

MiAuto 以 [DiAuto Pro](https://github.com/zutaozhong-hash/DiAuto-Pro) 为基座，继承 [DiAuto](https://github.com/shihabal3amri/DiAuto) 和 [Open Headunit](https://github.com/andreknieriem/open-headunit) 的工作。感谢各项目的贡献者和 [Michael Reid](https://github.com/mikereidis/headunit)。E01 热点与仪表适配参考 [DiPlay Geely E01](https://github.com/MarioZero99/DiPlay-Geely-E01)。

仓库源码按 [AGPL-3.0](LICENSE) 许可发布。第三方依赖与素材沿用各自许可，E01 的 BTstack 依赖也有单独条款。详见 [第三方声明](docs/THIRD_PARTY.md)、[E01 依赖说明](scripts/e01-usb-ble/README.txt) 与 [原始版权声明](COPYRIGHT_MICHAEL_REID_GPLv3AFFERO.txt)。

MiAuto 是独立社区项目，产品和公司名称归各自权利人所有。[隐私说明](PRIVACY.md)
