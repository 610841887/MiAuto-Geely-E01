# MiAuto E01 1.0 — 2026-12-07

- Build 63 restores MiAuto's original pairing screen and colors, with Settings and Close in the top right.
- Standalone CarLink receiver for GKUI 19, Android 5.1 and ARM64, with USB BLE pairing and Wi-Fi projection.
- Uses the head unit's actual hotspot frequency. Includes boot standby, reconnect, projection launch on connect and a full-exit action.
- Includes Android 5.1 video, audio and microphone compatibility, touch event coalescing, and E01 steering-wheel and illumination integration.
- Documents how to collect USB adapter descriptors and use them to implement and verify adapter support. [USB adapter guide](docs/E01_USB_BLUETOOTH_AI.md)

# MiAuto 0.1.1 — 2026-10-13

- Wording only; behaviour is identical to 0.1.0. ICCOA CarLink is a standard jointly initiated by Xiaomi, OPPO and vivo, so the home screen, the About and Support screens, the legal notice and the documentation now name Xiaomi CarWith, OPPO Car+ and vivo Jovi InCar together instead of Xiaomi alone.
- The legal notice on the home screen now also explains what ICCOA CarLink is: a jointly initiated in-car connectivity standard whose phone-side front ends are CarWith, Car+ and Jovi InCar.
- Added Traditional Chinese home-screen strings, which did not exist before, so a zh-TW device used to show the English ones.

# MiAuto 0.1.0 — 2026-10-13

- First MiAuto release: a head unit app that brings Xiaomi CarWith, OPPO Car+ and vivo Jovi InCar to the car, built on DiAuto Pro and Open Headunit.
- The phone protocol is ICCOA CarLink instead of Android Auto. The car pairs with a phone over Bluetooth and Wi-Fi (Wi-Fi Direct or a local hotspot), or over USB.
- Installs as its own package (com.miauto.app), so it can sit side by side with DiAuto on the same head unit.
- MiAuto branding throughout: a glass-style MA launcher icon and splash screen, its own app name, and its own About and Support screens.
- Car-friendly home screen showing the CarLink pairing code, with connection, diagnostics, auto-connect, display and performance, and permission settings.
- Diagnostic report export, automatic reconnect, and the inherited DiAuto and Open Headunit UI and theme.
- All inherited translations are available, including Simplified and Traditional Chinese.

Other head units and sustained performance are not guaranteed.
