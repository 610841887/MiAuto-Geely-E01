# 用 AI 识别和适配 MiAuto E01 的 USB 蓝牙

MiAuto E01 通过 Android USB Host 访问适配器，用 BLE 广播和 GATT 完成 CarLink 的发现与配对。手机配对后的投屏走 Wi-Fi。判断一只适配器能否使用，要分别验证 **USB 接口能识别、HCI 控制器能启动、手机实际能连接**。

## 1. 在电脑上采集适配器信息

插拔适配器，对照新增设备。先记下产品名、`VID:PID`（两组十六进制数字）和硬件版本 `bcdDevice`。同名产品可能更换芯片或固件，AI 应以实测设备为准。

**Linux** 可同时看到设备 ID 和完整的 USB 接口、端点。把示例 ID 换成你的设备。

```sh
lsusb
lsusb -v -d 0a5c:21ec
```

**macOS** 在「系统信息 → USB」选中适配器，也可以运行以下命令。若只看到设备 ID，用 Linux 的 `lsusb -v` 或读取完整描述符的工具补齐接口和端点。

```sh
system_profiler SPUSBDataType
```

**Windows** 在设备管理器找到新增设备，打开「属性 → 详细信息 → 硬件 ID」，记下 `VID_xxxx&PID_yyyy`。完整的接口和端点可用 [Microsoft USBView](https://learn.microsoft.com/en-us/windows-hardware/drivers/debugger/usbview) 查看。

给 AI 的有效字段如下。端点要归到同一个接口和备用设置，保留实际端点地址。

| 字段 | 示例或含义 |
| --- | --- |
| 设备 ID、版本 | `0A5C:21EC`、`bcdDevice` |
| 接口号和备用设置 | `bInterfaceNumber`、`bAlternateSetting` |
| 接口类型 | `bInterfaceClass`、`bInterfaceSubClass`、`bInterfaceProtocol`。以接口一级的三项为准 |
| 每个端点 | `bEndpointAddress`、传输类型（Interrupt 或 Bulk）、方向（IN 或 OUT）、`wMaxPacketSize` |
| HCI 与 BLE 结果 | 有日志时保留初始化结果、LE 能力、广播启用结果和对应状态码 |

当前匹配规则是标准接口 **`E0 / 01 / 01`**（Linux 输出可能显示十进制 `224 / 1 / 1`），且接口上同时有 **Interrupt IN、Bulk IN、Bulk OUT**。标准接口无需逐个登记 VID/PID。已测试的 Broadcom `0A5C:21EC` 是厂商类例外，只允许接口 0 的 `FF / 01 / 01`，同样检查三种端点。它在 Mac 上通过过 HCI 与 LE 广播命令检查。 [当前 USB 接口匹配](../scripts/e01-usb-ble/java/com/share/connect/ble/UsbBluetoothProtocol.java) · [历史测试说明](../scripts/e01-usb-ble/README.txt)

## 2. 在车机上确认卡在哪一步

在停车状态下，把适配器插到车机的数据口。打开 MiAuto E01，根据提示允许访问 USB，等手机搜索一次，然后记录「连接诊断」里最后成功的步骤。有 ADB 时，选中车机后采以下信息。把 `<车机序列号>` 换成 `adb devices -l` 中车机对应的序列号。

```sh
adb devices -l
mkdir -p outputs/usb-bluetooth
E01_ADB_SERIAL='<车机序列号>'
adb -s "$E01_ADB_SERIAL" shell getprop ro.build.version.sdk
adb -s "$E01_ADB_SERIAL" shell dumpsys usb > outputs/usb-bluetooth/car-usb.txt
adb -s "$E01_ADB_SERIAL" logcat -d -v brief -s 'MiAuto/USBBLE:I' '*:S' > outputs/usb-bluetooth/car-ble.log
```

只分享所测适配器相关的字段和刚复现那段日志。公开提交前删掉 USB 序列号、设备蓝牙地址、配对码、热点名称和密码等本机信息。设备 VID/PID、接口与端点字段可以保留。有些车机的 `dumpsys usb` 只列出设备时，回到电脑补完整描述符。

| 最后看到的现象 | 下一步 |
| --- | --- |
| 车机 USB 列表里没有设备 | 检查是否接在数据口、供电是否足够，再用电脑确认同一适配器能枚举 |
| 系统看到 USB，MiAuto 未识别 | 先对照接口三元组和端点。未知厂商接口需要设备级的 HCI 证据 |
| 等待授权、授权被拒绝，或提示无法占用 HCI 接口 | 在车机授权并重试，记录是否发生接口占用；以 Android USB Host 的日志定位 |
| 已识别、已授权，但 HCI 初始化失败或广播被控制器拒绝 | 检查控制器是否支持 BLE 广播、是否依赖主机加载厂商固件。当前桥接器按普通 USB HCI 启动 |
| 日志已报「USB BLE 广播已开启」但手机找不到 | 查手机是否打开正确的 CarLink 入口、是否已开始搜索。记录同一手机能否扫到已知可用的适配器 |
| 手机已经连接 USB GATT，之后卡在启动投屏 | 继续查 CarLink 的 GATT 回复、热点就绪、实际频率和投屏协商 |

[Android USB 权限、接口占用和状态日志](../scripts/e01-usb-ble/java/com/share/connect/ble/E01UsbBle.java) · [原生 HCI / BLE 主机](../scripts/e01-usb-ble/native/usb_ble.c)

## 3. 把这段直接发给 AI

让 AI 在 MiAuto 仓库里工作，并附上上一节采到的有效字段。

```text
请判断这只 USB 蓝牙适配器能否用于 MiAuto E01 的 CarLink 配对，必要时修改仓库中的适配代码。

车机型号、Android 版本和 MiAuto 版本：
手机型号和互联入口：
适配器产品名、VID:PID、bcdDevice：
完整接口描述符和各端点地址、类型、方向：
车机是否能看到 USB、是否已授权、连接诊断和复现日志：
已确认的 HCI 结果和 BLE 广播能力：

先读 scripts/e01-usb-ble/java/com/share/connect/ble/UsbBluetoothProtocol.java、
E01UsbBle.java 和 scripts/e01-usb-ble/native/usb_ble.c。说明故障在哪一层，并列出还缺的证据。
如果标准 HCI 规则已经能匹配，请沿 USB 授权、HCI、广播和手机连接逐步排查。
如果确认是厂商类接口，再按实际 VID/PID、接口号和端点给出最小适配，
保留标准接口规则和既有适配器。兼容分支的测试应覆盖相似但错误的接口和不完整端点。
保留原车蓝牙和现有 CarLink 回包逻辑。若硬件需要额外固件或初始化，请注明依赖和依据。
请区分静态匹配、模拟测试与实体设备的结果，并列出需要我停车后实测的步骤。
```

## 4. 验证改动

1. 仅补描述符匹配时，优先维护 [`UsbBleSelfTest.java`](../scripts/e01-usb-ble/tests/com/share/connect/ble/UsbBleSelfTest.java)。正例覆盖完整的新接口，反例覆盖相邻型号及缺少端点。保留标准 HCI 和 `0A5C:21EC` 的原测试。
2. 用 [E01 源码检查](../scripts/e01-usb-ble/README.txt) 编译 Java 和 DEX。带 `--serial` 的检查可在 Android 5.1 模拟器上执行 USB 描述符自测。改了原生传输时，加 `--btstack` 运行模拟 HCI 主机测试。这些检查都可以在没有 E01 底包的情况下执行。
3. 实车从 USB 授权开始，观察 HCI 初始化与 BLE 广播，再用手机完成配对、Wi-Fi 投屏和一次断开重连。把最远走通的步骤写进兼容报告。若某个固件版本有特别要求，记下该版本和实测证据。
