🌐 **English** · [Português](faq.pt-BR.md) · [Español](faq.es.md)

# Frequently asked questions

**Do I need an account to use the app?**
Yes, but it is **free**, with no ads and no exploitation of your data. With the account, the whole app works on the device;
your readings only go to the cloud if you ask and the cloud is approved. See [Getting started](getting-started.md).

**Why do the cloud and following need approval?**
Because they have a server cost and the project is free and non-profit. The request is made in **Settings › Account › Cloud
and follower access**. People who only follow someone else don't need to request it.

**Do I need approval to use a sensor?**
**No.** All sensors on the list are open to any account. The label of each one ("Works", "In testing", "Not tested with a real
sensor") tells you how far it has been validated. Only the cloud and following are on request.

**Does GluView replace the sensor's official app or my fingerstick meter?**
**No.** GluView is an independent complement. Use the official app and equipment as your reference. See the
[medical notice](medical-notice.md).

**Is GluView made by my sensor's manufacturer?**
No. It is an independent, open-source, non-profit project, not affiliated with any manufacturer.

**Which option do I choose on the sensor list?**
The model and the **region where the sensor was sold** (e.g., FreeStyle Libre 2 Plus SA for a sensor bought in Brazil). See
[Set up the sensor](sensor.md). The FreeStyle Libre corrects the region by itself on activation.

**What is the AGP report?**
It is the international standard report for continuous monitoring (Ambulatory Glucose Profile): glucose percentiles by time of
day, mean glucose, GMI, variability (CV), time with the sensor active and time in each range (very low < 54, low 54–69, target
70–180, high 181–250, very high > 250 mg/dL). It is in **Settings › Diagnostics & Support › Medical report › AGP report**, for 7,
14 or 30 days or for the dates you choose, and exports to PDF to take to your doctor. The consensus asks for at least 14 days and
70% of active sensor time; with less, the app shows the AGP with a warning. It is calculated on the device, without the cloud, and
**is not a diagnosis**.

**Can I take day-by-day glucose to my doctor?**
Yes. In **Settings › Diagnostics & Support › Medical report › Glucose by time of day**, choose from 1 to 12 months. The PDF has
one sheet per month, with days in rows and 8 times in columns; each value is the average from 1 hour before to 1 hour after. It
works without an account and without internet.

**Can I try the app without creating an account?**
Yes. On the sign-in screen, tap **Try it with sample data**: the app opens with 45 days of made-up glucose, without a sensor and
without sending anything, and erases everything when you leave.

**Do alarms sound with Do Not Disturb on?**
It depends on what you choose in **Configure alerts**, range by range:
- **Overrides Do Not Disturb**: the alert sounds anyway, like an alarm. With **Do Not Disturb access** granted to GluView, it
  always gets through (except in Total silence). Without that access, it only gets through if your Do Not Disturb lets alarms
  through (Android's default); the app tells you on screen and has a button to allow the access.
- **Vibrates in Do Not Disturb**: the alert respects Do Not Disturb, but vibrates instead of staying mute.
- Neither: the alert respects Do Not Disturb and stays silent.

Urgent low glucose comes already set to override Do Not Disturb; if you turn that off, the app shows a permanent warning. In
**Total silence** mode Android does not let any app make a sound. The alert history records when an alert was silenced, only
vibrated or could not override Do Not Disturb.

**I don't want any alarm. How do I turn everything off?**
In **Configure alerts**, turn off the alert types of each range (including **No signal**) and **Anticipate lows**. **Alert when
the snooze ends** and **Keep the low alarm when signal is lost** do not override that: they only use the types you left on.

**What happens when a snooze ends?**
If glucose is still out of range, the alert sounds. If you do not want that, turn off **Alert when the snooze ends** in
**Configure alerts**.

**The automatic call or SMS does not go out. Why?**
Android only lets GluView call or send SMS with your permission. The app asks for it when you turn the feature on in
**Configure alerts**; if you decline, **Alarm health** shows what is missing and has the button to allow it.

**How do I know the alarms will really sound?**
In **Configure alerts › Alarm health** the app lists what on this phone could keep an alert from being heard: notifications turned
off, a muted channel, low alarm volume, Do Not Disturb, battery optimization, a stopped service. Each item has a button that opens
the right setting, and the serious ones also appear on the home screen. If you turned the urgent low alerts off
on purpose, tap **I understand** and the notice leaves the home screen; it stays in this list and comes back if you turn the alert
on and off again. **Test alarm in 10 seconds** plays a test alarm: turn the screen off and wait. An empty list is not a guarantee,
so run the test and keep the alerts of the sensor's official app on.

**Can I see glucose in the status bar (Android 16 / Samsung's Now Bar)?**
Yes, on Android 16: turn on **Settings › General › Glucose in the status bar**. The persistent notification becomes a "live
notification": glucose appears in a chip in the status bar and on the lock screen (on Samsung with One UI 8, in the Now Bar), with
its position in the ranges. In this mode the notification has no chart. Without a recent reading, the chip shows `--`. On older
Android, or if Android does not allow it, the notification stays as it always was.

**Does the app work without internet?**
Reading the sensor and everything local (charts, alerts, notification, Mi Band) works without internet. Sending data to the cloud
and receiving it needs a connection.

**Why does the reading sometimes take a while to update on mobile data?**
To save mobile data, in this mode the app sends only the most recent reading every few minutes. The full history is synced at once
when you connect to Wi-Fi. You can adjust the interval in **Settings › Sync**.

**Android said the app is from an "unverified developer". Is it safe?**
If the file came from the [GitHub Releases](https://github.com/GluSync-GluView/GluView/releases/latest), it is the official app: the
warning appears because GluView's registration in Google's developer verification is still in progress. See
[Installation](installation.md#google-developer-verification).

**How do I check that the APK came from the public code?**
Build the same version and compare it with the APK in the Release: see [Verify the APK](verify-apk.md).

**Version 1.0.11 changed the signing key. Do I need to do anything?**
No. The update installs over the old version, as always, and keeps data, account and pairing. The new key is in
[Installation](installation.md#signing-key).

**Can I be a patient and a follower at the same time?**
Yes, choose both profiles when you create the account.

**Is my data safe?**
See the [privacy policy](privacy.md). Another person only sees your data if you accept a following link with them, and you can
revoke it whenever you want.

**How do I report a problem?**
Open an issue on GitHub, without including your glucose, email or serial number, or use **Settings › Diagnostics & Support › View and
export logs**. Security problems: follow [`SECURITY.md`](../SECURITY.md), never a public issue.
