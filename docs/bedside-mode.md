🌐 **English** · [Português](bedside-mode.pt-BR.md)

# Bedside mode

Leave a phone on the charger by the bed (it can be an old one sitting in a drawer). Glucose appears in large
type that can be read from afar, and an alarm wakes you up when needed. It works both for the person wearing the
sensor and for someone who follows them (parent, caregiver).

Bedside mode **does not replace** the alerts of the sensor's official app nor GluView's normal alerts, which stay
on. Read the [medical and good-faith notice](medical-notice.md).

## How to open it

- **Settings › App › Bedside mode › Open bedside mode**.
- On the home screen of someone who follows another person, there is also a **moon** icon at the top.
- Shortcut: touch and hold the GluView icon on the phone's home screen and choose **Bedside**.
- **Open by itself** (off by default): within the night hours, plugging in the charger opens bedside mode. Android
  requires GluView to be allowed to "display over other apps". The settings screen shows an **Allow** button while
  that is missing.
- **Come back after a restart** (off by default): if the phone restarts or the app updates while bedside mode is open, it
  comes back. It only does so if you had not left it, with the phone on the charger and with permission to "display over
  other apps". When it cannot come back, GluView shows the notification **Bedside mode stopped**; one tap opens it again.

To leave, tap the screen and choose **Leave bedside mode**.

## What it shows

- The time.
- The large reading with its arrow, how long ago it arrived and how much it changed.
- A chart of the last 3 hours with the low and high limit lines.
- Where the reading comes from (this phone's sensor, internet through GluSync or home Wi-Fi) and whether the
  connection dropped.
- This phone's battery and whether it is on the charger.

With no new reading, the number becomes "--" and the screen says what the last reading was and how many minutes
ago.

One tap on the screen shows the buttons for a few seconds: **Silence 15 min**, **Silence 30 min** (or **Turn alarms
back on**, if they are already silenced) and the button to leave.

## At night

- The night hours come from the profile (bedtime and wake-up time) or from a separate schedule, in Settings ›
  Bedside mode › Night.
- At night the screen stays at minimum brightness. When an alarm sounds, it lights up fully.
- **Red tones at night** (optional): everything in dark red, with less light in the room. Since color no longer
  shows the range, the range is written below the number ("Low", "High"…).
- The screen is always on. To avoid burn-in, the content moves a few pixels every 5 minutes.

## The alarm

The bedside alarm sounds at the **volume chosen in this mode's settings** (not the phone's ringer volume), vibrates
and repeats until someone taps the screen.

- **Tapping outside the buttons** quiets that alarm for 5 minutes. If a more serious one appears, it sounds anyway.
- **Silence 15 min / 30 min** also quiets GluView's normal alerts for the same time: it is the same silence as on
  the Alerts screen.
- While an alarm is quieted, the reason stays written on the screen.

What makes it sound (each item can be turned off):

| Alarm | When |
|---|---|
| Glucose out of range | Only in the ranges that have an alert turned on in **Alerts**, and only with a recent reading |
| No new reading | After the time you choose (10 to 60 min, default 20) |
| No connection to the patient | Internet or home Wi-Fi down for more than 2 min. Does not apply to a sensor read by this phone |
| Charger and battery | Charger unplugged during the night, or this phone's battery at 15% or less while unplugged |

If there is more than one at the same time, the most important one sounds: low glucose first, then rapid fall, no
connection, no reading, high glucose and, last, battery and charger.

## Where the reading comes from

In **Automatic**, bedside mode uses this phone's reading (its sensor, GluSync or the person it follows). If this
phone also mirrors someone over **home Wi-Fi** (no server), you can choose that person in Settings › Bedside mode ›
Where the reading comes from. In Automatic, home Wi-Fi is used only when the phone has no reading of its own.

### Straight from Nightscout, Juggluco or xDrip+

On a spare phone, bedside mode can also read glucose without going through GluSync. In Settings › Bedside mode, tap **Read
straight from Nightscout, Juggluco or xDrip+**:

- **Nightscout:** the address you open in the browser, with `https://`, and the token or password, if there is one.
- **Juggluco or xDrip+:** the IP of the phone reading the sensor, on the same Wi-Fi (e.g., `192.168.0.20`). First turn on
  the web server in that app. The default port is 17580.

Use **Test connection** before saving: it tells you whether it connected, the password was refused or there is no reading.

- **It is only for viewing.** These readings stay in bedside mode: they do not go into history or reports, nor to GluSync.
- **The alarm limits are the spare phone's.** Check that they are the ones you want.
- Outside your home network only `https://` works. Inside it, the reading from Juggluco and xDrip+ is not encrypted: use
  it only on a Wi-Fi you trust.
- If the connection drops for more than 2 minutes, the **No connection** alarm sounds.
- Give the other phone a **fixed IP** in the router, otherwise its address may change.

> **Not tested with real Juggluco, xDrip+ and Nightscout.** So far it was tested only with simulated servers. Compare with
> the source app before trusting it.
> LibreLinkUp is not on the list: GluView does not sign in to the Abbott account.

## Old phone

- Keep it on the charger at all times.
- Exempt GluView from **battery optimization**: otherwise Android may stop the app in the middle of the night. The
  settings screen shows an **Exempt** button while that is missing.
- So that nobody leaves the screen by accident, use Android's **App pinning** (Settings › Security).
- If the screen says GluView stopped receiving data, open the app once.
- For bedside mode to come back after a power cut, turn on **Come back after a restart** and leave the spare phone
  **without a password** on the lock screen. With a password or PIN, Android only lets GluView run after the first unlock.
- If the battery runs out completely, most phones do not turn on by themselves when the power returns.
