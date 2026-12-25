🌐 **English** · [Português](NOTICE.pt-BR.md)

# Notices and credits

GluView — Copyright (C) 2026 the GluView authors.

This program is free software: you can redistribute it and/or modify it under the terms of the GNU
General Public License as published by the Free Software Foundation, either version 3 of the License, or
(at your option) any later version. It is distributed in the hope that it will be useful, but **WITHOUT
ANY WARRANTY**, without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR
PURPOSE. See the [`LICENSE`](LICENSE) file.

## Code derived from other projects (GPLv3 or compatible)

| Project | What came from it | Where it is in GluView |
|---|---|---|
| [Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes | Native bridge to the Abbott library (Libre 2 Plus), JNI subenv, stream processing, assembly of the signed library; Sibionics GS3 V2 (RC4) and V3 (AES-OFB) protocol and GS2 reset (commit `Common/src/main/cpp/sibionics3/`, `handleData.cpp`); European Libre 2 / 2 Plus: activation and reading over NFC, Bluetooth unlock and reading, algorithm state and the optional fingerstick calibration (`Common/src/main/cpp/calibrate/`, version 11.5.7) | `app/src/main/cpp/` (`jnisub.cpp`, `libre2_stream.cpp`, `libre2_bridge.cpp`, `libre2_hooks.cpp`), `tools/extract_native_libs.py`, `app/src/main/java/com/gluview/app/data/sibionics/` (`SibionicsGS3Protocol.kt`, `SibionicsV112Protocol.kt`), `app/src/main/java/com/gluview/app/data/libre2/` (`Libre2EuScanner.kt`, `Libre2EuBleManager.kt`, `Libre2EuSource.kt`, `Libre2EuCalibration.kt`, `Libre2EuCalibrator.kt`) |
| [Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes | FreeStyle Libre 3 / 3 Plus and Lingo: sensor authorization (`Common/src/main/cpp/libre3/process/`, with the app's fixed keys and the tables that Juggluco publishes under the GPLv3), Bluetooth protocol, NFC activation and history recovery (versions 11.5.x) | `app/src/main/cpp/libre3/`, `app/src/main/java/com/gluview/app/data/libre3/` |
| [xDrip+](https://github.com/NightscoutFoundation/xDrip) — Nightscout Foundation and contributors | Dexcom G6 protocol and handshake; Dexcom G7 flow (authentication, record 0x4E, history 0x59, sensor states) ported from `g5model/Ob1G5StateMachine`, `EGlucoseRxMessage2`, `BackFillTxMessage2`, `BackFillStream`, `CalibrationState` (commit `7c14016d5f1c05e4b1687e955c644431a496e9a2`) | `app/src/main/java/com/gluview/app/data/dexcom/` |
| [libkeks from xDrip+](https://github.com/NightscoutFoundation/xDrip/tree/master/libkeks) — JamOrHam | EC-JPAKE authentication for the Dexcom G7 (copied without logic changes; only `Umbilical` and `@Keep` were removed), same commit as above; `IPluginDA` interface from the `ipluginda` module | `keks/` |
| [WatchDrip](https://github.com/bigdigital/watchdrip) — bigdigital | Watch face generator and encoder for Mi Band 5/6 | `app/src/main/java/com/gluview/app/watchface/miband/`, `compiler-cli/` |
| [iglu](https://github.com/irinagain/iglu) — Irina Gaynanova and contributors (GPL-2 or later) | MAGE by moving averages (`mage_ma_single.R`, Fernandes et al. 2022) and interpolation on the 5-min grid (`CGMS2DayByDay`), ported to Kotlin; LBGI/HBGI/ADRR formulas; sample data `example_data_5_subject` and reference outputs `mage_ground_truth.csv`, used only in tests | `therapy-core/src/main/kotlin/com/gluview/therapy/Variability.kt`, `therapy-core/src/test/resources/iglu/` |
| [Strimma](https://github.com/psjostrom/strimma) — psjostrom (GPL-3) | Notification reader: package lists `CGM_PACKAGES`/`ONGOING_NOT_REQUIRED`, order of the texts (TextViews of the `contentView` → title → text → ticker), reading time (`when` → `postTime` → now) and the `GlucoseParser` rules; cases from `GlucoseParserTest`/`AttemptingNotificationTest` used as fixtures. Rewritten in Kotlin, no literal copy | `app/src/main/java/com/gluview/app/data/notificationsource/` |
| [xDrip+](https://github.com/NightscoutFoundation/xDrip) — Nightscout Foundation and contributors | Notification reader: list `UiBasedCollector.coOptedPackages`/`coOptedPackagesAll`, the repeated-value lock (`isJammed`: 6 identical, Medtronic 9) and the format of the `BgEstimate` broadcast received from Juggluco/xDrip+. Rewritten in Kotlin | `data/notificationsource/`, `data/broadcast/XdripBroadcastIn.kt` |
| [T1DMDROID](https://github.com/0xdeadf1sh/T1DMDROID) — 0xdeadf1sh (GPL-3) | Second opinion on the AiDEX X/LinX protocol (Smart 2.0): vectors from `aidex_session.rs`/`AidexSessionCodec` (IV, key request, session key, encrypted frame, command table, responses 0x110–0x123), used only in tests, and the rule of never reactivating a sensor in use (0x31/0x20). No code copied | `app/src/test/java/com/gluview/app/data/medlevensohn/MedLevensohnCrossCheckTest.kt`, `app/src/main/java/com/gluview/app/data/medlevensohn/MedLevensohnSession.kt` |
| [Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes | Sibionics GS1 Eco (V120): frame format, commands, order of the conversation and authentication keys (`Common/src/main/cpp/sibionics/`). Rewritten in Kotlin | `app/src/main/java/com/gluview/app/data/sibionics/SibionicsV120Frames.kt`, `SibionicsV120Session.kt` |
| [JugglucoNG / Glucy](https://github.com/ctqvva/JugglucoNG) — ctqvva (GPL-3) | Sibionics GS1 Eco: decoding the sensitivity in the 14-character sensor code (`SibionicsProbeSensitivity.kt`) and the glucose calculation, a Kotlin translation of Sibionics’ V1.1.6A algorithm (`SibionicsExactV116A.kt`), with 130 reference rows used in the tests; commit `62afd53`. The original algorithm belongs to Sibionics; its translator published the translation under the GPL-3 | `app/src/main/java/com/gluview/app/data/sibionics/EcoSensorCode.kt`, `v116a/SibionicsV116A.kt`, `app/src/test/resources/sibionics/v116a_startup.csv` |

Also based on [GlucoDataHandler](https://github.com/pachi81/GlucoDataHandler) — Michael Pach (MIT): the
package list by prefix from `PackageUtils.getReceiverFilter()`, the interval of each app, the minimum
50 s difference between readings and the IOB/COB rejection from `NotificationReceiver`, rewritten in
Kotlin in `data/notificationsource/`. MIT license copyright notice: "Copyright (c) 2023 Michael Pach".

The key of the international Sibionics GS1 Eco and the transmitter name format come from
[SibionicsKit](https://github.com/ETolboom/SibionicsKit) (MIT, commit `4c64138`), as does the order of the commands that
start and end a sensor. Part of the box codes and the multiplication by 1.035 after the calculation come from
[gs1-p2-bridge](https://github.com/igorsatsyuk/gs1-p2-bridge) (MIT, commit `76ca138`). MIT license copyright
notices: "Copyright (c) 2026 Nightscout Foundation" and "Copyright (c) 2026 igorsatsyuk".

Projects used as a protocol reference, with no code copied: Gadgetbridge (Mi Band), DiaBLE
(identification of Libre sensors).

## Other components

- Roboto fonts (`app/src/main/assets/fonts/`): Apache License 2.0.
- Third-party build libraries (AndroidX, Retrofit, OkHttp, SignalR, RxAndroidBle etc.): each under its
  own license, listed in `gradle/libs.versions.toml`.

## Proprietary libraries and trademarks

The native libraries from Abbott and Sibionics **are not part of this repository nor of this license**:
they belong to their manufacturers. The APK published in Releases includes them; anyone building it
themselves extracts them from the official apps (see
[Native sensor libraries](docs/build-native-libs.md)). The packages `com.abbottdiabetescare…`,
`com.algorithm…` and `com.no.sisense…` exist only because the JNI interface of those libraries requires
these names.

FreeStyle Libre and LibreLink are trademarks of Abbott. SIBIONICS is a trademark of Sibionics. Dexcom,
Accu-Chek, Mi Band and other names belong to their owners. GluView is not affiliated with, sponsored by
or approved by any of these manufacturers.

## Using the GluView name

The license covers the code, not the name or the icon. Modified versions distributed by third parties
must use **another name, another icon and another package name** (`com.gluview.app` belongs to the
official GluView and is being registered in Google's developer verification; in the build, for example,
`-Pgluview.applicationIdSuffix=.myfork`) and make it clear that they are not the official GluView.
GluView is a non-profit project; the name may not be used to sell the app or to suggest a paid official
version.

## :wearables-xiaomi module (AGPL-3.0, separate)

The `wearables-xiaomi/` module (support for Mi Band 7/8/9 and newer Xiaomi devices, plan 21 F7.4) is
licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)**, so that it can include code
derived from [Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge) (AGPL-3.0). Files copied or
adapted from Gadgetbridge keep their original copyright and license headers, and the module has its own
LICENSE file (AGPL-3.0). No AGPL code is placed outside this module; the rest of GluView remains GPLv3
under the main license.
