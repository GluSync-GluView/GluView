<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="88" alt="">

# GluView

**Free, open-source Android app that reads glucose sensors directly over Bluetooth and NFC.**

[![CI](https://github.com/GluSync-GluView/GluView/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/GluSync-GluView/GluView/actions/workflows/ci.yml)
[![Latest version](https://img.shields.io/github/v/release/GluSync-GluView/GluView?label=version)](https://github.com/GluSync-GluView/GluView/releases/latest)
[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue)](LICENSE)

🌐 **English** · [Português](README.pt-BR.md)

### [⬇ Download for Android](https://github.com/GluSync-GluView/GluView/releases/latest)

Android 9 or newer · in English, Portuguese and Spanish

<img src="docs/images/en/home.png" width="290" alt="GluView home screen: current glucose with the trend arrow, 24-hour summary and the chart of the last 3 hours">

</div>

> [!WARNING]
> GluView is **not a medical device** and does **not replace the official app of your sensor**, your
> meter or medical advice. Keep the official app as your reference.
> Read the [medical notice](docs/medical-notice.md) before using it.

## What it does

- **Reads the sensor on your phone** and keeps the readings there, without needing the internet.
- **Alerts** for lows, highs, predicted lows and lost signal, with an option to break through Do Not
  Disturb.
- **Reports for your doctor**: AGP profile and glucose by time of day, both as PDF.
- **Calendar, diary and reminders** for meals, insulin, fingersticks and medication.
- **Glucose at a glance**: widgets, persistent notification, bedside mode, Android Auto and watches.
- **Connects to** Nightscout, AndroidAPS and Health Connect, if you turn them on.
- **Followers**: family and caregivers can see the readings live, if you invite them.

| Calendar | One day | Summary | AGP report |
|:---:|:---:|:---:|:---:|
| <img src="docs/images/en/calendar.png" width="190" alt="Month calendar colored by time in range"> | <img src="docs/images/en/day.png" width="190" alt="One day with its chart and the glucose at each moment"> | <img src="docs/images/en/summary.png" width="190" alt="Seven-day summary compared with the previous period"> | <img src="docs/images/en/agp.png" width="190" alt="AGP report with percentiles by time of day"> |

All images show made-up data.

## Try it without an account or a sensor

Install the app and, on the sign-in screen, tap **Try it with sample data**. It opens 45 days of
made-up glucose, sends nothing, and erases everything when you leave.

To use it for real, the app asks for a **free account**. There are no ads and your data is not sold or
shared. Your readings stay on your phone unless you request the cloud and it is approved.

<div align="center">

<img src="docs/images/en/demo.gif" width="270" alt="GluView in demo mode: home screen, calendar and summary">

</div>

## Sensors

The region is where the sensor was **sold**. The app shows the same status when you pick a sensor.

| Status | Sensors |
|---|---|
| ✅ **Works**: tested with a real sensor | FreeStyle Libre 2 Plus (South America) · Sibionics GS1 (China) · Accu-Chek SmartGuide |
| 🧪 **In testing** | Sibionics GS1 (South America) · reading from the notification of the sensor's official app |
| ⚠️ **Not tested with a real sensor** | FreeStyle Libre 2 and 2 Plus (Europe and North America) · FreeStyle Libre 3, 3 Plus and Lingo · Sibionics GS3 · Sibionics GS1 Eco (glucose under test) · Dexcom G6 and G7 · Smart 2.0 Medlevensohn · readings sent by Juggluco or xDrip+ |
| 🔜 **Coming soon** | MiaoMiao, Bubble and Atom readers (never tested with a real reader) |

Do you have one from the "In testing" or "Not tested with a real sensor" rows? [Tell us how it went](https://github.com/GluSync-GluView/GluView/issues/new?template=device.yml),
even if it just worked. More details in the [sensor guide](docs/sensor.md).

## Watches and bands

| Status | Devices |
|---|---|
| ✅ **Works**: tested with a real device | Mi Band 6 |
| 🧪 **Beta**: tested only on an emulator | Wear OS 3 or newer (Galaxy Watch 4 and later, Pixel Watch) |
| ⚠️ **Not tested with a real device** | Mi Band 4, 5, 8, 9 and 9 Active · several Amazfit models |
| 🛠 **For developers**: you build it yourself | [Garmin](garmin/README.md) · [Zepp OS](zeppos/README.md) · [Mi Band 7 and Amazfit Band 7](zeppos-band7/README.md) |

Setup steps are in the [wearables guide](docs/wearables.md).

## Documentation

- **Using it:** [installation](docs/installation.md), [getting started](docs/getting-started.md),
  [sensor](docs/sensor.md), [following](docs/following.md), [wearables](docs/wearables.md),
  [bedside mode](docs/bedside-mode.md) and [FAQ](docs/faq.md)
- **Your data:** [privacy policy](docs/privacy.md)
- **What changed in each version:** [changelog](CHANGELOG.md)

Every page has a link at the top to read it in Portuguese.

## Build

```bash
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

Requirements, tests and the optional sensor libraries are in
[Building GluView](docs/building.md). The code layout is in [Architecture](docs/dev/architecture.md).
You can also [check that the published APK came from this code](docs/verify-apk.md).

## Contributing

Code, translations and reports from real devices are all welcome, in Portuguese, English or Spanish.
Start with [CONTRIBUTING.md](CONTRIBUTING.md) and the
[good first issues](https://github.com/GluSync-GluView/GluView/labels/good%20first%20issue).

- Questions and ideas: [Discussions](https://github.com/GluSync-GluView/GluView/discussions)
- Security problems: **never in a public issue**, see [SECURITY.md](SECURITY.md)

If GluView helps you, a ⭐ helps other people find it.

## License and trademarks

Licensed under [GPL-3.0-or-later](LICENSE), except the `wearables-xiaomi` module, which is AGPL-3.0.
Third-party credits and the rules for using the name are in [NOTICE.md](NOTICE.md).

GluView is independent and non-profit. It is not affiliated with, sponsored by or approved by Abbott,
Sibionics, Dexcom, Roche, Xiaomi or any other manufacturer. Brand names only indicate compatibility.

Reading the Libre 2 Plus and the Sibionics GS1 depends on libraries that belong to their manufacturers.
They are not in this repository and are not covered by its license; the APK in Releases includes them.
Rights holders can write to `glusync.gluview@gmail.com`, and every message is handled with priority.
