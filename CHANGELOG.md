🌐 **English** · [Português](CHANGELOG.pt-BR.md)

# Changelog

What changed in each version of GluView, from newest to oldest. The full text of each one, in Portuguese,
English and Spanish, is in [`release-notes/`](release-notes) and in the
[Releases](https://github.com/GluSync-GluView/GluView/releases).

"Not tested for real" means the feature was tested only in a simulator, never with the actual device.

## Next version

**New**
- Two settings in Configure alerts, on by default and which you can turn off: **Alert when the snooze ends** and
  **Keep the low alarm when signal is lost**. Both use only the alert types you left on for each range: with alerts
  off, nothing sounds.
- When the sensor shows **LO** or **HI** (below or above what it can measure), GluView shows LO or HI and treats
  it as an urgent low or high. The reading used to be discarded.
- Follower mode: the notification, widgets, alerts, watch and bands say whose glucose it is.
- **Sibionics GS1 Eco, in testing** (not tested on real hardware): GluView starts the sensor, reads it and works out
  the glucose without the official app. Before ending a sensor that is still on the transmitter, it asks you to
  confirm. This glucose has never been checked against a fingerstick, so it is not sent to AndroidAPS, your own
  Nightscout or Dexcom Share, and the dose calculator leaves it out of the correction. Do not use GluSync as the
  AndroidAPS glucose source with this sensor. While GluView is connected, the official app does not receive readings.

**Fixed**
- **Alarms with the phone storage full:** the low alarm, its repeats, the call and the SMS no longer depend on the reading
  being saved. The app used to stay silent or close. A silent notice says the history is not being saved (it follows **Warn
  about the sensor**).
- **Automatic call:** a glucose moving around the urgent limit (54, 56, 54…) kept pushing the call back, and it never
  happened. Now the countdown holds while it is low. In the same low, another call only after 30 minutes.
- **Alert SMS:** it says the time of the reading, goes out at most every 15 minutes (plus one if the low becomes urgent) and
  long messages are no longer refused. If Android cannot send it, the home screen and Alarm health say so.
- "No signal" that starts during a low is repeated too, if you left the repeats on. The voice says how old the low is.
- **Sibionics:** a low that arrives when the signal comes back sounds right away. It could stay silent until the number changed.
- **Fingerstick calibration:** it can no longer hide a low. The low alarm uses the lower of the calibrated value and the
  sensor value, and a calibration that raises 55 or 70 by more than 20 mg/dL is not applied. Measurements from the previous
  sensor do not count on the new one, even with the same transmitter, and turning it on no longer looks like a fast drop.
  Sensors whose start GluView does not know say that they do not accept it.
- A low that starts during a snooze alerts when the snooze ends, if glucose is still out of range.
- Follower mode: each person's readings are kept apart. Switching people no longer mixes history, change, chart
  or alerts.
- Follower mode: following continues with the app closed, and "No signal" works for the person you follow.
- A low with a rapid drop (↓↓) is treated as a low: it uses the alarm, call and SMS set for the low range.
- Sibionics: connecting a sensor already in use no longer shifts the readings in time. The history gets the right
  time and only the current reading appears as current.
- Sibionics GS1 SA (in testing): the calibration code comes from the right part of the serial number. If it is
  not accepted, the app warns you and shows no glucose.
- Sibionics GS3 (not tested with a real sensor): the value and the arrow were wrong.
- Therapy profile: typing 2.5 stores 2.5. It could store 2.0 and increase the correction dose. With an incomplete
  value or a repeated time, the app marks the field and does not save. **If you use decimals in the profile,
  check the values.**
- Wear OS watch: when you change accounts, sign out or follow someone else, the watch erases the previous glucose,
  cloud access and day summary. The watch app must be updated too (not tested for real).
- Xiaomi band watch face: with no new reading, the old glucose is replaced by "--".
- Alarms: repeats, the automatic call and "No signal" sound on time with the phone asleep, and a slow upload to the
  cloud no longer delays the next alarm.
- Alarms: forgetting the sensor cancels what was scheduled, and turning off repeats or the call takes effect at once, even
  with the low in progress. A low that goes on after more than two hours without signal sounds again.
- Alarms: opening the app no longer sounds for a glucose from hours ago, which now shows as "No signal". A low still sounds if
  it is less than two hours old and **Keep the low alarm when signal is lost** is on.
- Alarms: with that same option on, a low that arrives late, after the app has already warned "No signal", sounds too. It
  used to stay silent.
- Alarms: if Android closes the app in the middle of a low, the alarm sounds again when it comes back, with the repeats and
  the call you left on.
- Automatic call and SMS: the app now asks for permission when you turn them on, and Alarm health shows when it is missing.
- **Bolus calculator:** a low in the last 60 minutes blocks the insulin suggestion until a better measurement (it was
  15 minutes). If AndroidAPS was active in the last 12 hours it does not suggest a dose. Insulin logged with the phone's
  clock ahead still counts.
- **Calibration:** the Sibionics fine-tuning and the fingerstick calibration no longer add up. Each fingerstick counts only
  with the fine-tuning that was on when it was taken: if you change it, calibrate again.
- Sensors: Sibionics, SmartGuide and MedLevensohn keep trying to reconnect, without giving up. SmartGuide fetches the hours it
  missed. Losing the Bluetooth permission no longer closes the app, and readings come back on their own when you give the
  permission back (G6, G7, SmartGuide and MedLevensohn) or turn Bluetooth on again (Libre 3, G7 and attached readers).
- Changing or activating a sensor: leaving the screen halfway no longer leaves the app stopped, with no readings.
- Sibionics fine-tuning: it only accepts a small correction (factor from 0.7 to 1.4), with a reading less than 10 minutes old,
  a sensor with more than 2 hours of use and stable glucose. Before saving, it shows how 55, 70 and 180 will appear. The meter
  value is read in the unit you chose. **If you already use an adjustment, check it in Advanced sensor settings.**
- Sibionics fine-tuning: restoring the factory value now also counts for the copy in your account, and reinstalling the app with
  the same sensor brings the adjustment back and tells you (not tested for real).
- SmartGuide: the calibration fingerstick is read in the unit you chose, with comma or point, and shown in mg/dL and mmol/L
  for you to check before sending. "6.5" used to become 65 mg/dL. If the sensor does not confirm, the app says so instead
  of "accepted", and leaving the screen no longer loses the result (not tested for real).
- SmartGuide: an **LO** that arrives after a time without signal, or after the app restarts, now counts and sounds the urgent
  low. If it repeats for 15 minutes with no recent reading to check it against, it counts too, and the sensor notice
  asks for a fingerstick (not tested for real).
- **Libre 2 Plus and Libre 3** ask for the Bluetooth permission before activating the sensor. Without it the sensor was
  activated and no reading came in, and with Libre 2 the app closed. If you refuse, the screen says what is missing and has
  a button to allow it, and so does the Sensor tab (not tested for real).
- Setting up a sensor: with Bluetooth off or without the permission, Dexcom G7 says so instead of asking you to pair again.
  On Android 9 to 11, the app asks you to turn on the phone's location, which the sensor search needs.
- Sibionics China: a wrong calibration code is refused with a warning and shows no glucose. One that was too long closed the app.
- Dexcom G7: a refused key is no longer repeated forever, and the app does not go back to the previous sensor or show
  the new one as expired.
- MiaoMiao, Bubble and Atom: glucose is calculated by the sensor's own library and a rapid drop is recognized (not tested
  for real).
- **Brazilian Libre 2 Plus** (not tested with a real sensor):
  - touching another sensor that does not activate no longer disturbs the one in use;
  - after a restart, the app uses the right time of the last NFC reading. This applies from the next time you hold the
    phone against the sensor;
  - the calibration on the sensor's screen did not change glucose and was removed. This sensor does not accept fingerstick
    calibration.
- After a gap in the readings no arrow is shown, and a new sensor does not inherit the age of the previous one (Libre 3, G7,
  European Libre 2 and attached readers). On MedLevensohn and SmartGuide the false arrow and change are gone too.
- Reading from another app's notification: times, limits, ranges and forecasts ("expires in 72 hours") no longer become glucose,
  and the measurement next to them is still read.
- Phones with 16 KB memory pages: Libre can now load, and so can Sibionics from Android 16 on, through the system's
  compatibility mode (not tested for real).
- **Privacy:** exercise read from Health Connect stays on the phone, as the policy says. What had already been sent to the
  cloud stays there until you delete it.
- Changing accounts: Pushover, the list of notified followers and the sensor history of the previous person do not go to the
  next one. Alarms and limits belong to the phone and stay as they are.
- Backup: restoring no longer changes the server address, and keeping fewer days waits the 7 days in which you can change
  your mind.
- Cloud and your own Nightscout: readings recovered from the sensor are sent too, none are skipped, and the local history goes
  up when cloud access is approved. A busy server no longer signs you out.
- Passkey sign-in: if it fails at the end, the phone no longer keeps one account's access with another's e-mail.
- Diary: corrections made during an upload are kept, deleted entries do not come back and one refused entry does not block
  the others.
- Home: the 24 h card covers only the last 24 hours.
- Reports: 70 and 180 count as in range in every report, as in the AGP. Your time in range may go up slightly.
- Bands: an alert goes ahead of a watch face being sent (not tested for real).
- Local server set to "this phone only": watches and apps that use `127.0.0.1` can now connect (not tested for real).
- Mirror: the "link down" alarm still works after the phone restarts, and the link no longer drops because of messages out
  of order or whenever a new reading arrives.
- IFTTT: the test says when the key is wrong or there is no internet.
- **Diary, logging insulin:** no insulin is selected for you; you choose before saving. The basal could be logged instead of
  the rapid one, and the dose was left out of the calculator's insulin on board. Tapping a reminder opens with its insulin.
  **Check your recent insulin entries.**
- **The diary and history no longer delete themselves.** An empty answer from the cloud erased the diary entries on this phone.
  Now an entry only goes away when the server confirms it was deleted on another device. An old reading only leaves the phone
  after GluSync confirms that it has it; without cloud access, nothing is deleted. If the phone's clock jumps by days, the
  cleanup waits.
- Diary: a correction made on another phone to an old entry arrives within a day.
- **Mi Band 5 and 6, faces you designed:** the face was a picture, so the glucose stayed frozen on the band. It is now sent again
  with each new reading, at the **Automatic update** interval; with that off, the app refuses a face that shows glucose and says
  why. Without a new reading it shows "--", and so does the default face. Send again the face that is already on the band. (Not
  tested on a real device.)
- Faces you designed: glucose, change and target range follow your unit, and LO and HI show as LO and HI.
- Mi Band 5: faces from the editor and from the store use its own protocol instead of the Mi Band 6 one (not tested on a real
  device).
- Mi Band: "Update on every new reading" no longer resends the face when there is no new reading.

**Security**
- Local server: web pages opened on the phone can no longer read your glucose, and a dropped connection does not close the app.
  Without a password, other apps on the phone still can: set one if you do not want that.
- A link on a web page can no longer make the phone speak your glucose. The assistant and the icon shortcut still work.
- Copies of reports, backups and logs you exported are deleted from the app's cache after 24 hours and when you sign out.
- Libraries with published flaws were updated.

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
