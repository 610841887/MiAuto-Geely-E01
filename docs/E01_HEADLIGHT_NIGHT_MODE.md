# GKUI 19 示宽灯跟随实测

2026 年 11 月 28 日在吉利 E01（GKUI 19，Android 5.1 / API 22）实测。原厂日夜接口可以读取随示宽灯变化的状态，供 MiAuto E01 的 CarLink 使用。

## 原厂信号

GKUI 19 镜像的 `/system/app/Navi/Navi.apk` 是高德车机版 3.2.9.24430。高德的吉利适配通过亿咖通 `DeviceAPI.getDayNightMode()` 获取接口，用 `getDayNight()` 读当前状态，用 `registerDayNightModeCallBack()` 监听变化。

原厂设备适配层根据 `getPositionLightSts` 返回的示宽灯状态判断日夜。日夜接口返回 `1` 表示白天、`2` 表示夜间、`0` 表示读数不可用。

## 实车读数

按「关灯 → 小灯 → 近光 → 关灯」拨动灯光。用 ADB Shell 读取原厂接口时，记录到以下变化。时间为车机当地时间（UTC+8）。

| 时间 | `getDayNight()` | 日夜状态 |
| --- | ---: | --- |
| 18:20:14 | 1 | 白天 |
| 18:20:30 | 2 | 夜间 |
| 18:20:41 | 1 | 白天 |

此前一轮拨灯共采样 28 次，`Settings.System.car_mode`、`headlight_state` 和 `illum` 始终为空，Android 系统 `uiMode` 始终为 `0x11`（白天）。

## 接入与验证

CarLink 选择「车辆大灯信号（ILL+）」时，复用现有日夜采样和投屏通知。MiAuto E01 在后台线程查询原厂状态，读数不可用时沿用原有日夜来源。

上表来自 ADB Shell（UID 2000）。还需在实车上确认安装后的应用能读取这个接口，以及手机投屏是否随灯光切换。
