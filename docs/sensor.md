🌐 **English** · [Português](sensor.pt-BR.md)

# Set up the sensor (patient)

GluView reads some glucose sensors directly over Bluetooth/NFC. It **does not replace the manufacturer's
official app**: use it as a complement, keep the official app or reader as your reference and follow the
manufacturer's instructions for use, including how long the sensor may be worn. See the
[medical notice](medical-notice.md).

## Sensors, by model and region of purchase

**No sensor needs approval**: any account can choose any sensor on the list, with no request. Only the cloud
and following are on request (see [Getting started](getting-started.md)).

The region is where the sensor was **sold**, not where it was made. It matters because the same model uses
different protocols depending on the market.

Each sensor appears on the list with an honest label:

- **Works**: validated with a real sensor in GluView.
- **In testing**: being tested with a real sensor, no conclusion yet.
- **Not tested with a real sensor**: implemented and tested only on a computer/simulator. The app warns you
  when you choose it; check the readings with your meter before trusting them.

| On the app's list | Status |
|---|---|
| FreeStyle Libre 2 Plus **SA** (South America) | Works: tested with a sensor sold in Brazil |
| FreeStyle Libre 2 Plus **NA** / Libre 2 **NA** (North America) | Not tested with a real sensor: same protocol as the Brazilian one, not yet tested with a sensor from the US |
| FreeStyle Libre 2 / 2 Plus **EU** (Europe) | Not tested with a real sensor: read the way Juggluco does; see [below](#european-freestyle-libre) |
| FreeStyle Libre 3 / 3 Plus and Lingo | Not tested with a real sensor |
| Sibionics GS1 **CN** (China) | Works: Chinese box 硅基动感 |
| Sibionics GS1 **SA** (South America) | In testing |
| Sibionics GS3 | Not tested with a real sensor |
| Sibionics GS1 Eco | Not tested with a real sensor: starts it, reads it and works out the glucose without the official app, **still under test**; see [below](#sibionics-gs1-eco) |
| Accu-Chek SmartGuide | Works: tested with a real sensor |
| Smart 2.0 Medlevensohn | Not tested with a real sensor |
| Dexcom G6 | Not tested with a real sensor: asks for the transmitter ID (6 characters) |
| Dexcom G7 | Not tested with a real sensor: requires the G7 already paired by the official Dexcom app on the same phone and the 4-digit pairing code |
| MiaoMiao, Bubble and Atom readers (with a Libre sensor) | Coming soon — never tested with a real reader |
| Official sensor app (notification) | In testing: reads the number the manufacturer's app shows; see [below](#through-the-sensors-official-app) |
| Juggluco / xDrip+ (broadcast) | Not tested with a real sensor: receives the reading these apps broadcast on the phone |

When a FreeStyle Libre is activated over NFC, the app reads the region stored in the sensor and corrects the
choice by itself.

Reading the FreeStyle Libre and the Sibionics directly requires a 64-bit device. It uses the manufacturers'
own libraries, which are not part of GluView's source code, only so that you can access the data of **your**
sensor. The APK in Releases already includes them. In an app built without them, the sensor appears as "Not
available on this device".

## Pairing

1. On the **Sensor** tab, tap **Change sensor** (or **Set up sensor**, the first time).
2. Choose your sensor by model and region of purchase and follow the wizard: Sibionics reads the code on the
   box and connects over Bluetooth; FreeStyle Libre is activated by holding the phone to the sensor (NFC);
   Accu-Chek SmartGuide asks for the serial number and the PIN on the lid; Dexcom G6 asks for the transmitter
   ID and Dexcom G7 asks for the 4-digit pairing code on the applicator.
3. Once paired, the home screen shows live glucose and the sensor status (connected, days in use, battery).

**Sensor already in use:** you can connect a Sibionics that was already applied. The app downloads the history stored
in the sensor, gives each reading its right time and only then shows the current glucose; this can take a few minutes.

**LO and HI:** when glucose is below or above what the sensor can measure, the app shows **LO** or **HI** instead of
the number and treats it as an urgent low or high. Check with your meter.

**Warn before the sensor ends** (on the Sensor tab, on by default): one notification 24 hours before, another 2 hours
before and another at the end of the period set by the manufacturer. It works for sensors whose period GluView knows.
When reading through the official app, Juggluco/xDrip+ or the cloud there is no warning, because GluView does not know
when the sensor was applied.

## European FreeStyle Libre

Since version 1.8.7 GluView reads the Libre 2 and Libre 2 Plus sold in Europe, the way Juggluco does. **It has
not been tested with a real sensor yet**: check the readings with your meter.

1. Hold the phone to the sensor. GluView activates a new sensor, shows the warm-up or the glucose and turns on
   its Bluetooth.
2. After that, glucose arrives every minute over Bluetooth.

There is an **optional calibration**, off by default, on the Libre 2 screen: each fingerstick you log in the
Diary becomes a calibration, and its effect fades over the days. It exists only for European sensors.

## Sibionics GS1 Eco

GluView starts the sensor, reads it and works out the glucose on its own, **without the official app at any step**.

> **GS1 Eco glucose is under test.** It has never been checked on a real sensor or against a fingerstick. Confirm with
> your glucose meter before acting on it. It is not sent to AndroidAPS, your own Nightscout, Dexcom Share, Health Connect or apps that
> read GluView's web server in the Nightscout or xDrip format. The dose calculator leaves it out of the correction and
> the prediction, but a low value still holds back the insulin suggestion. In GluSync it looks like
> glucose from any other sensor: **do not use GluSync as the AndroidAPS glucose source with the Eco**.

1. New sensor: apply it and **snap the transmitter on before starting**. The transmitter cannot tell when it is loose.
2. In GluView, choose **Sibionics GS1 Eco** and scan the two codes, in any order: the sensor's (14 characters) and
   the transmitter's (10 characters, starts with P).
3. Say whether the sensor is new or already in use:
   - **It is new: start now.** GluView starts the sensor. The warm-up takes 60 minutes.
   - **Already in use: just read.** Nothing changes on the sensor. GluView downloads the history and carries on from
     there. The scanned code must belong to the sensor on your body: with another one, the glucose will be wrong.
4. If the transmitter still has the previous sensor, GluView shows when it started and asks whether it may end it.
   **Ending a sensor cannot be undone.** Nothing is ended without your confirmation.

Your confirmation lasts 15 minutes and works once. After that, GluView sends nothing else to the transmitter and goes
back to reading the sensor that was set up before.

After that you get one glucose value every 5 minutes. The Sensor tab shows the status, the stored records and the
latest record.

**When glucose does not appear.** The calculation needs the sensor's history from its first minute:

- **Part of the history is missing:** once more than 30 minutes in total are lost, GluView stops showing glucose for
  that sensor, because the error would be large. Time away from the phone does not count: the transmitter keeps the
  records. Time with the transmitter loose does. The first record must also be from the first 5 minutes.
- **The sensor code is missing:** the sensor was changed without scanning the new box, or the scanned box belongs to an
  earlier sensor. Scan the code of the sensor on your body.

**Brand-new transmitter:** it is not known yet whether its first activation works without the official app. If GluView
says the transmitter refused to start, this may be why.

While GluView is connected, **the official app does not receive readings or alert you**. To go back to it, tap
**Stop using this sensor** in GluView and open the official app.

## Through the sensor's official app

If your sensor only works with the manufacturer's app (or if you prefer to keep using it), GluView can read
the glucose **from the persistent notification** of that app. In the wizard, choose **Through the official app
› Official sensor app**:

1. Tap **Allow notification access** and turn on GluView in Android's list.
2. Choose, among the installed apps, the one for your sensor.
3. Tap **Finish**. Keep using the official app as usual.

**Is the option blocked or greyed out?** Android 13 and newer block this access for apps installed outside the
Play Store. Open App info for GluView, tap ⋮ (top corner) and **Allow restricted settings**; then go back to
the wizard and allow the access.

Recognized apps: Dexcom (G6, G7, ONE, ONE+, Stelo), FreeStyle Libre (including the Brazilian LibreLink),
CamAPS FX, Medtronic, Eversense, AiDEX/LinX, Juggluco, xDrip+, Diabox, Ottai, Sinocare/iCan, SiSensing, Kakao
Healthcare, Suswel, Glucotech, Diabeloop, Medtrum, Signos, Gluroo, CareSens Air and Omnipod 5. The list is
fixed and comes from three open projects that already do this kind of reading (xDrip+, GlucoDataHandler and
Strimma); GluView does not guess apps outside it. LibreLinkUp was left out (it shows **someone else's**
glucose), and so was AndroidAPS (GluView already sends to it).

What changes compared with direct reading:

- **No history.** GluView only knows what the app showed while the phone was on; if the notification stopped,
  there is no way to fetch the missed readings.
- **The official app's alerts still count.** GluView does not silence or replace that app's alerts. In apps
  that show glucose in a persistent notification, the other notifications (alerts) do not become readings.
- **A value repeated too often is ignored.** If the app shows the same number in more than 7 readings in a row
  (10 on Medtronic), GluView stops saving until the number changes: it is a sign of a stuck notification.
- **Check the first values** against the official app: the notification format changes from app to app, and not
  all of them were tested on a real device.

Without notification access, the home screen and the **Sensor** tab show a warning with a button to allow it.

## Juggluco or xDrip+ (broadcast)

Juggluco and xDrip+ can broadcast each reading to other apps on the phone. Choose **Through the official app ›
Juggluco / xDrip+ (broadcast)** and turn on sending in one of them:

- **Juggluco:** in its settings, turn on "xDrip broadcast" and select GluView among the apps that receive it.
- **xDrip+:** in Settings › Inter-app settings, turn on "Broadcast locally" and add `com.gluview.app` to
  "Identify receiver".

Not yet tested on a real phone: check the first values against the app that sends them.

## Dexcom

GluView **does not replace the official Dexcom app**, which remains the reference. On the **G7**, the sensor's
first pairing must be done by the official app on this same phone (the initial pairing uses credentials from the
official app, which GluView does not have). After that GluView reads the sensor with the 4-digit pairing code,
shows the warm-up (30 min), the end of life (10 days + 12 h grace period) and faults as sensor status, never as
glucose, and fetches from the sensor the readings missed while the phone was away (up to 24 h).

## Sensor warnings

In **Sensor › Sensor health warning**, you can set warnings for "no signal" and "sensor beyond its nominal
life". They are only informative and **never interrupt the reading**. Using the sensor beyond the period
indicated by the manufacturer goes against its guidance and is at your own risk.

If a Sibionics, SmartGuide or MedLevensohn sensor moves out of range, GluView keeps trying to reconnect, with no time limit.

## Sensor history

The **Sensor** tab shows the last sensors used (up to 3 months), useful to know when to change the next one.
