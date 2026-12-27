🌐 **English** · [Português](wearables.pt-BR.md)

# Wearables

## Mi Band 6

GluView generates and sends a custom watch face straight to the Mi Band 6 (without needing the Zepp/Mi Fitness app
open). It shows the glucose, the trend arrow and a mini chart.

1. **Wearables › Mi Band 6 › Configure** tab.
2. Pair it: enter the band's MAC and authentication key (or use the pair button, if your Android has it).
3. Tap **Send the default watch face with the current glucose** to test it.
4. Turn on **Automatic update** to keep the watch face up to date, and set the interval (e.g., every 5 min during the
   day, every 30 min at night).

### Other Mi Band and Amazfit models

> **Not tested with a real band.** Only the Mi Band 6 was tested for real; the other models ran on a virtual band. If
> you have one of them, [tell us how it went](https://github.com/GluSync-GluView/GluView/issues/new?template=device.yml).

- **Watch face with glucose:** Mi Band 4 and 5; Amazfit Band 5, Bip, Bip Lite, Bip S, GTR, GTR 2, GTS 2, GTS 2 mini and
  T-Rex Pro. Choose the model on the same Mi Band screen.
- **Watch face and alerts:** Mi Band 8, 9 and 9 Active.

## Watch face builder

In **Wearables › Edit watch face**, you can customize the position, size, color and font of each element (glucose, chart,
arrow, time). It includes ready-made designs to start quickly.

On the Mi Band 5 and 6 a face that shows glucose needs **Automatic update** on: the face is a picture, and the app sends it
again with each new reading. When readings stop, "--" replaces the glucose.

## Wear OS watches (beta)

> **Beta, tested on an emulator.** It has not been validated on a real watch yet. If you use a Galaxy Watch or a Pixel
> Watch and can test it, tell us what worked.

It works on watches with **Wear OS 3 or newer**: Galaxy Watch 4 and later, Pixel Watch and others. It does not work on
the Galaxy Watch 3 or earlier (Tizen system), Apple Watch, Garmin or Xiaomi watches with their own system (Watch S1/S3).

**Installation:** the watch app comes in the same Release as the phone app, as `GluView-Wear-<version>.apk`. Install it
from a computer (`adb install GluView-Wear-<version>.apk` with the watch in developer mode and Wi-Fi debugging) or with a
watch installer app. The watch app must be of the **same version and from the same source** as the phone app, otherwise
the two do not talk to each other.

**What appears on the watch:**

- **Complication** "Glucose (GluView)": put it on any watch face, including Samsung's (touch and hold the watch face →
  Customize → choose a slot → GluView). It shows the value and the arrow; in the larger types, the change, the time of the
  measurement or the mini chart.
- **Tile**: large value in the color of the range, arrow, change, mini chart and time of the measurement.
- **App**: the same information, with the **Sync now** button (fetches from the cloud right away).

**How the data arrives:** the phone sends each new reading to the watch over Bluetooth. If the phone disappears, the watch
fetches it by itself from GluSync (requires a cloud account) with its own **read-only** credential, valid for 30 days and
renewed by the phone automatically. It appears in your list of keys as "Wear OS watch" and can be revoked there; requesting a
new one (when changing watches, for example) cancels the previous one. In local-only mode, the watch depends on the phone.

**Changing accounts:** when you sign out, sign in to another account or start following someone else, the watch erases the
previous glucose, cloud access and day summary. If it is far away or off, it erases them as soon as it reaches the phone
again. In **follower mode**, the watch shows the name of the person you follow and depends on the phone: it does not fetch
from the cloud by itself.

**Alerts:** GluView's glucose alerts reach the watch as a phone notification, mirrored by the system itself (Pixel Watch or
Galaxy Wearable app), and vibrate on your wrist. In Galaxy Wearable, check under **Notifications** that GluView is on. The
alarm sound keeps playing on the phone; the watch vibrates according to its own settings. Not yet tested on a real watch.

**The watch warns on its own (beta):** the alerts above depend on the phone. If it runs out of battery, freezes or is far
away, the watch can warn by itself. Both warnings are **off** by default; turn them on in **Configure alerts › Wrist and
watch alerts › The watch warns on its own**:

- **Warn when readings stop:** vibrates once, 2 minutes after the "no signal" time, if the phone has not warned. It does
  not need the internet.
- **Warn about lows and highs when the phone is away:** the watch gets the glucose from GluSync every 5 minutes and uses
  the same limits as the phone. It needs the cloud account and Wi-Fi or mobile data on the watch, and uses more battery.
  If GluSync has no new reading (for example, because the phone that turned off was the one reading the sensor), the watch
  cannot know about the low: it then warns that there is **no reading**.

The phone's snooze and quiet hours also apply on the watch. The watch app's screen shows whether the warnings are active.

> **Do not rely on it alone.** This was tested in simulation, not yet on a real watch. Wear OS may delay or block a
> warning, and the watch may be out of battery or off your wrist. Keep the alerts of the sensor's official app on.

**Old data never appears as current:** with no new reading for the "no signal" time set in the phone app (default 20 min),
the watch shows **--** in the complication, the tile and the app.

**Status on the phone:** **Wearables › Wear OS watch** shows whether the watch is connected and whether GluView is installed
on it. Tapping there sends the current reading again.

### Custom watch face on Wear OS 6

On watches with **Wear OS 6** (Galaxy Watch 5, 6, 7, Ultra and FE already updated; Watch 4 to be confirmed), the watch face
builder also sends **your** watch face to the watch:

1. In **Wearables › Create watch face**, choose the watch under *Wearable and compatibility* (e.g., Galaxy Watch6) and build
   the watch face or use a ready-made design. Components that do not exist on Wear OS appear as *Not available on Wear OS*.
2. Save it and tap **Send to the watch**. The phone builds the watch face, checks it with Google's official validator and
   sends it.
3. On the watch, open GluView and tap **Use the GluView watch face** (the watch asks for permission once). If you decline,
   you can choose it by hand: touch and hold the watch face and choose *GluView*.

Wear OS 6 stores one watch face per app: sending another one replaces the previous one. Time and date are drawn by the watch
itself; glucose, change, time of the measurement and mini chart come from GluView's complication.

## Other apps on the phone (no cloud)

In **Settings › Integrations › Send to other apps on this phone**, GluView can send each reading to apps on this phone that
understand the **xDrip+** format (the `com.eveningoutpost.dexdrip.BgEstimate` broadcast), for example **AndroidAPS** ("xDrip+"
source). Nothing goes through the internet. Only the apps you select on the list receive it: glucose does not go to just any
app. Old readings ("no signal") and repeated readings are not sent.

**WatchDrip+** (Mi Band 2–6, Amazfit GTR/GTS/Bip and Zepp OS) does not use this broadcast: it talks to xDrip+ through another
interface (the "Broadcast Service API"), which GluView does not have yet. For now, for these watches, use the direct Mi Band 6
watch face or the cloud (Nightscout/GluSync).

## Other wearables

**Garmin and Zepp OS.** There are GluView apps for these watches, but they are **not in any store or in Releases**: for now,
only people who build the app themselves can install it, and none was tested on a real watch.

| Watch | Code and instructions |
|---|---|
| Garmin (Venu 3, vívoactive 5, fēnix 7, Forerunner 965) | [`garmin/`](../garmin/README.md) |
| Amazfit with Zepp OS 3 (Balance, Active and others) | [`zeppos/`](../zeppos/README.md) and the watch face [`zeppos-face/`](../zeppos-face/README.md) |
| Mi Band 7 and Amazfit Band 7 | [`zeppos-band7/`](../zeppos-band7/README.md) |

They get the glucose from the phone itself, without the cloud. For that, turn on **Settings › App › Mirroring › Local web
server**. The alert on the wrist only vibrates with the GluView app open on the watch, and the Garmin watch face never
vibrates. **Wrist and watch alerts** shows whether the watch asked the phone for data in the last 10 minutes, and the test only
says "delivered" when the watch fetches the alert. In follower mode, Garmin and Zepp OS do not get the glucose.

**Huawei** has no direct support. If the watch's app mirrors notifications, it can show GluView's persistent notification.
Nightscout-compatible apps pointed at GluSync also work.
