# MiAuto E01 1.0 — 2026-12-07

- 构建 63 恢复 MiAuto 原版配对页和配色，右上角保留「设置」和「关闭程序」。
- 面向 GKUI 19、Android 5.1 和 ARM64 的独立 CarLink 接收端，使用外置 USB BLE 配对、Wi-Fi 投屏。
- 自动读取车机热点的实际频率，支持开机待命、重连、连接后拉起投屏和彻底退出。
- 包含 Android 5.1 音视频与麦克风兼容、触摸事件合并、E01 方控切歌和大灯跟随。
- 补齐 USB 蓝牙识别、AI 适配和验证步骤。[蓝牙适配指南](docs/E01_USB_BLUETOOTH_AI.md)

# MiAuto 0.1.1 — 2026-10-13

- 仅文案修正，行为与 0.1.0 完全一致。ICCOA CarLink 是小米、OPPO、vivo 联合发起的标准，因此首页、「关于」「支持」页面、法务声明与文档统一改为并列书写「小米 CarWith / OPPO Car+ 车联 / vivo Jovi InCar」，不再只提小米。
- 首页法务声明补充了 ICCOA CarLink 的说明：它是由三家联合发起的车内互联标准，手机侧前端分别是 CarWith、Car+ 与 Jovi InCar。
- 新增繁体中文首页文案。此前该语言下没有对应文案，会显示英文。

# MiAuto 0.1.0 — 2026-10-13

- MiAuto 首个版本：把小米 CarWith、OPPO Car+ 车联与 vivo Jovi InCar 带上车的车机端应用，以 DiAuto Pro 与 Open Headunit 为基座。
- 手机侧协议改用 ICCOA CarLink，不再依赖 Android Auto。车机通过蓝牙与 Wi-Fi（Wi-Fi Direct 或本地热点）与手机配对，也支持 USB。
- 以独立包名 com.miauto.app 安装，可与 DiAuto 在同一台车机上共存。
- 全面采用 MiAuto 品牌：毛玻璃风格 MA 启动图标与开屏、自有应用名、自有「关于」与「支持」页面。
- 面向车机的首页会显示 CarLink 配对码，并提供连接、诊断、自动连接、显示与性能、权限等设置。
- 支持诊断报告导出与自动重连；沿用 DiAuto 与 Open Headunit 的界面与主题。
- 继承全部多语言支持，含简体中文与繁体中文。

其他车机与持续性能不作保证。
