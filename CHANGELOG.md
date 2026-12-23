🌐 **English** · [Português](CHANGELOG.pt-BR.md)

# Changelog

What changed in each version of GluView, from newest to oldest. The full text of each one, in Portuguese,
English and Spanish, is in [`release-notes/`](release-notes) and in the
[Releases](https://github.com/GluSync-GluView/GluView/releases).

"Not tested for real" means the feature was tested only in a simulator, never with the actual device.

## 1.8.11 (2026-12-23)

**New**
- The "Urgent low has no alert" notice on the home screen has an **I understand** button, for people who turned
  those alerts off on purpose. The notice leaves the home screen, stays in Configure alerts › Alarm health and
  comes back if you turn the alert on and off again. The notices about notifications being off and the alarm
  being blocked cannot be dismissed.

## 1.8.10 (2026-12-22)

**New**
- Alarm health, in Configure alerts: shows what on the phone could keep an alert from sounding and has a test
  alarm.
- The "No signal" alert says why when the app knows, such as Bluetooth off or the phone offline.
- The Wear OS watch can warn on its own when readings stop and, with the phone away, about lows and highs (beta,
  off by default; not tested for real).
- Bedside mode can come back by itself after the phone restarts (off by default) and read straight from
  Nightscout, Juggluco or xDrip+ (not tested for real).
- Warning 24 hours and 2 hours before the sensor ends, and at the end of its period.
- You can check that the published APK came from the public code.

**Fixed**
- AGP report PDF: texts no longer overlap.
- Calendar, chart, time in range, daily pattern, AGP report and medical report no longer show a false
  error when you switch periods or change a setting while they load.
- While the sensor is warming up, the bolus calculator no longer uses the glucose to correct the dose and shows
  the warning. Low glucose still means no insulin is suggested.
- Smart 2.0 Medlevensohn: the first hour now counts as warm-up on the home screen, in the "No signal" alert
  and in the bolus calculator.
- A sensor that stops sending data in its first hour no longer stays "warming up" forever: the "No signal"
  alert goes off again.

## 1.8.9 (2026-12-20)

**New**
- The sensor history moves to the Sensor tab and works for any sensor.
- Reading mode and Reused transmitter (GS2) move to the sensor's advanced settings.

**Fixed**
- In the "All, with confirmed ones marked in the chart" mode, the large glucose value and its time follow the
  last full point on the chart, no longer the provisional reading.

## 1.8.8 (2026-12-20)

**Fixed**
- In the mode that shows only confirmed readings (every 5 min), the time under the glucose value is that of
  the last reading on the chart. Before, it could look more recent than it was.

## 1.8.7 (2026-12-12)

**New**
- Reading of the European Libre 2 and Libre 2 Plus, with optional fingerstick calibration (not tested for
  real).

## 1.8.6 (2026-12-12)

**Fixed**
- When the sensor stops sending readings, the large glucose value appears struck through and gray, with the
  "Sensor signal lost" notice. Before, the last value could be mistaken for the current one.

## 1.8.5 (2026-12-07)

**Fixed**
- The update installs over the previous version again, which failed in 1.8.4.

## 1.8.4 (2026-12-07)

**New**
- Glucose by time of day report: 1 to 12 months in PDF, one sheet per month.
- AGP report with the dates you choose.

**Heads-up**
- This version did not install over the previous one. Use 1.8.5 or newer.

## 1.8.2 (2026-12-06)

**New**
- AAPS tab in place of the Pump tab: status sent by AndroidAPS, shortcuts, cannula, insulin and battery
  changes, and usage guides.
- Watch faces show the AAPS data received in the last 15 minutes.

## 1.8.1 (2026-12-06)

**New**
- Spanish throughout the app and on watches. A device in any other language opens the app in English.

**Fixed**
- The No signal alert sounds in every mode, not only with the cloud.
- The re-alarm repeats while glucose stays in the zone, and the predicted low gives fewer false warnings.
- Cloud mode no longer saves the same reading several times with the wrong time.
- The app no longer closes on opening after you switch phones.
- Text cut off with large fonts, and dozens of corrections in Portuguese and English.

## 1.8.0 (2026-12-04)

**New**
- Your own Nightscout: glucose and diary straight to your server, also without an account.
- Reading from the notification of the sensor's official app, or from what Juggluco and xDrip+ send.
- Bedside mode, with a continuous alarm.
- LBGI, HBGI and MAGE statistics, and the week with its 7 days overlaid.
- Carbs and rapid insulin from the diary go to AndroidAPS as a record, after you confirm.

**Fixed**
- Medlevensohn: high glucose is no longer rejected, and the connection restores itself.
- "Log meal" no longer gets stuck on the New meal screen.

**Heads-up**
- Donating through the app was turned off.

## 1.7.0 (2026-12-03)

**New**
- Integration with AndroidAPS on the same phone, without internet: sends the readings and shows IOB, COB,
  basal, pump and predictions.

**Fixed**
- Changing a meal or insulin entry that already went to the cloud no longer leaves a duplicate.

**Heads-up**
- GluView never commands a dose. With the integration on, the bolus calculator stays locked.

## 1.6.2 (2026-11-29)

**New**
- Demo mode: 45 days of made-up glucose, without an account or a sensor.

## 1.6.1 (2026-11-28)

**New**
- Accu-Chek SmartGuide validated with a real sensor: it now appears as "Works".

## 1.6.0 (2026-11-28)

**New**
- Profile with diabetes type, target range and usual times.
- Calendar with the average of each day, times of day and a summary compared with the previous period.

## 1.5.1 (2026-11-22)

**New**
- Search in settings, which opens the screen and highlights the item found.
- The sensor card shows the serial number, and charts remember the period you chose.

## 1.5.0 (2026-11-22)

**New**
- Vibration configurable per device and alerts on the Wear OS watch.
- Watch face on more Mi Band and Amazfit models, and on Mi Band 8, 9 and 9 Active (not tested for real).
- Libre 3 and 3 Plus, European Libre 2 and MiaoMiao, Bubble and Atom readers (not tested for real).
- Sending to Dexcom Share and mirroring between phones over the internet, without a server.

## 1.4.2 (2026-11-21)

**New**
- Accu-Chek SmartGuide: fingerstick calibration directly in the app.

**Fixed**
- Accu-Chek SmartGuide: no more false fault during warm-up.
- The app no longer closes by itself when the phone starts with a widget on the screen.

## 1.4.1 (2026-11-15)

**New**
- You can hide the 24 h summary and the diary on the home screen.

**Fixed**
- The chart no longer changes size when dragged.

## 1.4.0 (2026-11-15)

**New**
- All sensors open to any account, each with its test status.
- Dexcom G6 and G7 (not tested for real).
- AGP report in PDF.
- Alerts that override Do Not Disturb and a live notification on Android 16.
- Sending readings to other apps on the phone.

## 1.3.0 (2026-11-15)

**New**
- Health Connect and the Patterns screen, which compares glucose with exercise, sleep and cycle.
- Diary entries from the Wear OS watch.
- Home screen with a larger chart that you drag to go back in time.

**Fixed**
- Widgets that did not load on some phones.

**Heads-up**
- Terms of use updated (version 4).

## 1.2.0 (2026-11-11)

**New**
- Complete diary, with food search, and reminders to measure, take insulin and take medication.

## 1.1.2 (2026-11-11)

**New**
- Wear OS watch: gets glucose from the cloud for up to 30 days away from the phone.

## 1.1.1 (2026-11-08)

**New**
- The sensor choice is in a single place, on the Sensor tab.

## 1.1.0 (2026-11-08)

**New**
- App for Wear OS watches, in beta (tested only on an emulator).
- Statistics calculated on the phone when the cloud is not approved.

**Fixed**
- Accu-Chek SmartGuide, watch face preview and file sharing.

## 1.0.12 (2026-11-07)

**New**
- Reading of the Accu-Chek SmartGuide for those approved in the test.

## 1.0.11 (2026-11-01)

**Heads-up**
- First version signed with the new key. It installs over the old one, without losing data.

## 1.0.10 (2026-11-01)

**Heads-up**
- The app now requires Android 9 or newer.
- Prepares the change of signing key.

## 1.0.9 (2026-11-01)

**Heads-up**
- Terms of use and privacy policy updated (version 3), to be accepted again.

## 1.0.8 (2026-10-31)

**New**
- Sensors organized by model and region, with the Libre region detected on activation.
- People who only follow someone else no longer need to request the cloud.

## 1.0.7 (2026-10-31)

**New**
- Open source, under the GPLv3 license.

**Heads-up**
- The free account becomes mandatory. Those who already used the app without an account can postpone it.
- The cloud and following now depend on approval.
