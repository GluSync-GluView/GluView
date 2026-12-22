🌐 **English** · [Português](installation.pt-BR.md)

# Installation

GluView is free, open source and not on the Google Play Store. The official app is published in the
[GitHub Releases](https://github.com/GluSync-GluView/GluView/releases/latest); once installed, it updates
itself, with no cable and no manual download.

It requires Android 9 (API 28) or newer. Reading the FreeStyle Libre 2 Plus and the Sibionics GS1 directly
requires a 64-bit device; on 32-bit devices the app works as a follower and with the cloud.

## 1. Download the official app

On your phone, open the
[latest version](https://github.com/GluSync-GluView/GluView/releases/latest) and tap the file
`GluView-<version>.apk`.

Always download from this address. Versions modified by third parties, even with the same name, are not the
official GluView. If you want to check the file, its SHA-256 is next to it, in the `.sha256` file.

### Signing key

Since version 1.0.11, the official GluView is signed with this key (certificate SHA-256):

```
EC:EB:6C:6B:D9:12:89:59:48:3C:DF:9D:CB:56:28:EF:C3:51:3B:EA:73:DB:86:13:02:47:69:BB:01:B5:E0:34
```

Up to 1.0.10 it used another key. Version 1.0.11 carries the old key's authorization for the new one, so
anyone with 1.0.10 or earlier updates over it as usual, without losing data, account or sensor pairing. If
Android refuses the update because of a "different signature", the installed app is not the official one:
export what you need, uninstall it and install the official one.

## 2. Allow the installation

When you open the file, Android asks for permission to "install unknown apps". This is normal for apps
from outside the Play Store. Allow it only for the app you used to open the file (browser or file manager).
Play Protect may show a warning about an unknown app; to install, tap **More details › Install anyway**.

### Google developer verification

Since September 30, 2026, in Brazil, Google requires Android apps to come from registered developers
([Google's page](https://developer.android.com/developer-verification)). For now the rule applies to the
participating stores (Google Play, Galaxy Store, Xiaomi GetApps and others); in 2027 it will apply to all
apps, worldwide. GluView's registration is in progress. If your device says the app is from an **unverified
developer**, the file is still the official one as long as it came from the address above; check the SHA-256
if you want to be sure.

## 3. Open the app and create your free account

The first time you open it, read the medical notice and the terms and create your account (see
[Getting started](getting-started.md)). The account is **free**, with no ads and no exploitation of your
data. With it, the whole app works on the device; you request the cloud and following later.

## 4. Updates inside the app

**Settings › Updates** shows the installed version and the new one, when there is one. The app also checks
by itself every 6 hours and tells you with a discreet notification (never in the middle of the night). It
**never installs by itself**: the update starts when you tap **Update**.

- **First time:** Android asks you to allow GluView to "install unknown apps". It is a one-time
  authorization, only for GluView.
- **Time to install:** if there is a reason to wait (low or falling glucose, active alarm, snoozed alarms,
  sensor being set up, no recent reading, or the middle of the night), the app shows the reason and asks:
  **Update now** or **Later**. Leaving it for later has no consequence; the new version remains available.
- **During installation**, monitoring (sensor, alarms and sending to the cloud) stops for a few seconds to a
  few minutes and comes back by itself. About 10 minutes later the app checks whether monitoring is back and
  whether any permission (such as SMS or alert calls) was lost, and tells you if so.
- **Android 9 and earlier:** the system always asks for a final confirmation ("Install"). Newer versions
  normally stop asking after the first update made by the app.
- **If Android blocks it:** on Samsung devices, check **Auto Blocker** (Settings › Security and privacy); on
  Android 16, **Advanced Protection** also prevents updating apps installed from outside a store.

## Why not the Play Store?

Google Play policy requires health apps to be published by an **Organization** developer account, with a
D-U-N-S number
([Play Console policy](https://support.google.com/googleplay/android-developer/answer/10788890)). GluView is
an individual, non-profit project, so it is distributed directly, through GitHub, and the app updates itself.

For those who publish versions: see `tools/publish-release.ps1` (signing with key B: `-Signer B`) and, for
proving ownership of the package in Google's registration, `tools/prova-registro-google.ps1`.
