🌐 **English** · [Português](privacy.pt-BR.md)

# Privacy policy

In short: the account is free, with no ads, and your data is **not sold, shared or used for marketing**. Unless you
request the cloud, your readings stay only on your device. This text starts from section 8 of the Terms of Use
inside the app (version 4) and details features added later.

## Controller

The maintainer of the GluView/GluSync project (an individual). Contact for any privacy matter:
`glusync.gluview@gmail.com`.

## What data we process

- **Account:** email, display name and password (stored only as a cryptographic hash).
- **Health:** glucose, trend, sensor information and, if you use them, insulin pump data and the therapy profile of
  the bolus calculator. Under Brazil's data protection law (LGPD), this is **sensitive data** (art. 11).
- **Technical:** sensor and device identifiers and status, and diagnostic logs.

## Where it is stored

- Readings **always stay on your device**.
- They only go to the **cloud** (GluSync server) if cloud access is approved for your account (Settings › Account ›
  Cloud and follower access).
- Diagnostic logs only leave the device when you tap **Send log to support**.

## Diary, reminders and Health Connect

Addition to this policy for the features of GluView 1.2 and later:

- **Diary and reminders** (meals, insulin, fingersticks, ketones, medications, exercise, notes and reminder times)
  stay **only on your device**. The diary only goes to GluSync if cloud access is approved for your account; reminders
  never leave the device.
- **Health Connect** (off by default; each type is turned on separately in Settings › Health Connect):
  - GluView can **write** to Health Connect the sensor readings, the fingersticks and the meals (carbs and calories)
    from the diary, so other health apps on your phone can see them;
  - GluView can **read** from Health Connect exercise, sleep, menstrual cycle, meals and glucose recorded by other
    apps. This data stays **only on the device**, is used for the diary and the Patterns screen, and is **never sent to
    GluSync** or to third parties;
  - if you turn on "Today's steps and calories", GluView reads from Health Connect, only while the app is open, the
    day's total steps and active calories to show them in the glucose card; these numbers are not saved in GluView or
    sent anywhere;
  - Patterns are only an observation of what already happened and do not recommend doses or treatment;
  - you can turn off each type at any time, delete in the app what was read (Settings › Health Connect › Delete what was
    read) and revoke the permissions in Health Connect itself.

## Bolus calculator

Addition for GluView 1.5 and later. **Off by default** (Settings › Bolus calculator). How to use it safely is in the
[medical notice](medical-notice.md#bolus-calculator).

- To suggest a dose, it uses your recent glucose, the meals and insulin from the last 12 hours of the diary, and the
  **therapy profile** you fill in: person type (which may indicate pregnancy), insulin used, sensitivity, carb ratio,
  target and limits.
- The calculation is done **on the device**. The profile stays only there and is not sent to GluSync, followers,
  Nightscout or other apps.
- If you tap **Save to diary**, the meal and the dose become diary entries and follow its rules, including those of the
  cloud, Health Connect (the meal only) and your own Nightscout, if they are on.
- The **backup** you export in Settings › Diagnostics & Support includes the profile and the diary. The file is not
  encrypted and goes wherever you choose: keep it somewhere safe. The copy GluView makes in order to share it (and the
  ones of reports and logs) is deleted from the app after 24 hours or when you sign out.
- **Turn off dose features** and signing out do not delete the profile. It stays on the device until you change the
  values, clear the app's data or uninstall it.

## Your own Nightscout

Addition for GluView 1.8 and later. **Off by default** (Settings › Integrations › Your own Nightscout):

- if you turn it on, GluView sends, straight from the phone, this device's sensor readings and the diary of the last
  30 days to the **Nightscout server you enter**. That server is yours (or belongs to whoever you chose); GluView and
  GluSync have no access to it and are not responsible for what it does with the data;
- the secret (API_SECRET) or the token stays **only on the device**, stored encrypted, and is used only with the address
  you entered; only `https://` addresses are accepted;
- turning it off stops the sending immediately. What already went to your Nightscout stays there; delete it on the
  server itself if you want.

## Other services and apps you can turn on

All **off by default**. Each one only receives data while it is on, and turning it off stops the sending immediately;
what was already sent stays with whoever received it, under their rules.

| What you turn on | What it receives | Where to turn it off |
|---|---|---|
| **Dexcom Share** | the sensor readings, in the Dexcom account you enter | Integrations |
| **IFTTT** | the alert type, the glucose, the trend and, for someone you follow, their name | Configure alerts |
| **Pushover** (through GluSync) | the alert text, with the glucose | Configure alerts |
| **Emergency SMS and call** | the contact you choose gets the message with the glucose, through your carrier | Configure alerts |
| **AndroidAPS, xDrip+ and other apps on the phone** | the readings and, in AndroidAPS, the carbs and insulin you confirm | Integrations |
| **Mirroring** and **local web server** | the other GluView you pair; for the web server, the apps on this phone and, if you allow the Wi-Fi network, anyone on it who has the password (not encrypted) | Mirroring |
| **Watches and bands** | the glucose, the trend and the alerts; for Garmin and Zepp OS they go through the maker's app | Wearables |

## What we use it for

To display your readings, generate alerts and reports, suggest a dose if you turn on the bolus calculator, sync across
devices and allow following by people you authorize. Health data is processed based on your **specific consent**, given
by accepting the terms in the app. The acceptance is recorded (version, date and accepted text). You can withdraw it at
any time.

## What we do not do

We do not sell, rent or share your data with third parties for advertising or marketing; we show no ads; we do not use
your data to build commercial profiles.

## Who may hold the data

- **People you authorize:** only those with a following link accepted by you, which can be revoked at any time.
- **Infrastructure providers:** the cloud uses hosting, database and email services, which may store the data outside
  Brazil, under the LGPD safeguards for international transfer (art. 33).

## For how long

- In the cloud: readings for up to **400 days**.
- On the device: for the period you choose in Settings (**100 days** by default).
- Diagnostic logs: **7 days**.

## Security

Communication with the server is encrypted (HTTPS) and passwords are stored only as a cryptographic hash. On the device,
the access to your account, the passwords and keys of the services you turn on (Dexcom Share, Nightscout, IFTTT,
Pushover) and the band keys are encrypted. Readings, the diary, settings and the sensor connection codes stay in the
app's private area, which other apps cannot read, without an encryption of their own. You are responsible for keeping
your password and your device secure.

## Your rights

You can request **access, correction, a copy or deletion** of your data and **withdraw consent** by writing to
`glusync.gluview@gmail.com`.

## Minors

People under 18 may only use GluView with the supervision and consent of a legal guardian.
