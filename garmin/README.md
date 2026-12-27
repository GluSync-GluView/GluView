🌐 **English** · [Português](README.pt-BR.md)

# F7.5 — Garmin Connect IQ (app + watch face)

**2026-11-21 (requested by Felipe): chart identical to the Mi Band's and 3 styles drawn in code.**
- `common/GluDraw.mc` — shared drawing: the chart from the Mi Band watch face (black background, urgent range, dashed low/high
  thresholds with their value, 100/150 band, gray line, points colored by range, 40–300 mg/dL, last 3 h) and 3 styles: **Classic**
  (large chart), **Glucose in focus** and **Complete** (day/date, time, glucose, chart, change/age, steps and battery). Positions
  follow the font heights and the usable width of the round screen.
- App (this folder): fetches every 60 s; tapping the screen changes the style (it is saved).
- **Watch face** (`face/`, watchface type, its own id): fetches in the background every 5 min (Garmin's minimum for watch faces);
  style chosen in the app settings in Garmin Connect (`FaceStyle`). **The watch face does not alert:** Garmin does not let a watch
  face vibrate, so it requests `app=garminface` and gets no alert.
- **Alert:** the app requests `app=garmin`; an alert with a new id vibrates in the pattern chosen on the phone and shows the red banner
  for 2 min. Only while the app is open. Two alerts between two fetches arrive together (`alert.more`). The phone only says "delivered"
  after the watch fetches the alert.
- Data: GluView's `/watch.json` (new route in `LocalHttpServer`): last reading formatted in the chosen unit, the patient's limits and
  3 h of points with ages based on the phone's clock.

- **Goal:** an app on the Garmin watch that reads glucose from GluView's local web server (F2), without the cloud.
- **Endpoint:** `http://127.0.0.1:17580/watch.json` (`LocalHttpServer`, port 17580). The root is an object, which is what Connect IQ's
  `makeWebRequest` accepts (`/sgv.json` has a list as its root and never reached the app). Ages are based on the PHONE's clock, so a wrong
  time on the watch does not mislead.
- **Project:** `manifest.xml` (`iq:manifest` format), `monkey.jungle`, `source/GluViewView.mc`, `resources/`. Products: venu3, venu3s,
  vivoactive5, fenix7, fr965. `Communications` permission.
- **Behavior:** value + drawn arrow (the watch fonts have no →↗↘) + age; fetches every 60 s; a reading 20 min old or more, or a failed
  fetch → "No signal" (the value disappears).
- **Do not publish in a store** without Felipe's decision (Garmin developer registration pending).

## How to build and test (SDK 9.3.0, 2026-11-21)

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; $env:Path = "$env:JAVA_HOME\bin;$env:Path"
$sdk = (Get-ChildItem "$env:APPDATA\Garmin\ConnectIQ\Sdks" -Directory | Sort-Object LastWriteTime | Select-Object -Last 1).FullName   # newest installed SDK
$key = "C:\path\to\developer_key.der"
& "$sdk\bin\monkeyc.bat" -f monkey.jungle -o bin\GluView-fenix7.prg -d fenix7 -y $key
& "$sdk\bin\connectiq.bat"      # opens the simulator
& "$sdk\bin\monkeydo.bat" bin\GluView-fenix7.prg fenix7
```

- In the simulator, uncheck **Settings → Use Device HTTPS Requirements** (otherwise fetching over `http://` returns -1001; on an Android
  phone, Garmin Connect allows 127.0.0.1).
- Real data: `adb -s emulator-5554 forward tcp:17580 tcp:17580` with GluView running in the emulator.
- The developer key (`developer_key.der`) is yours: create it with the Connect IQ tools and keep it OUTSIDE the repository.

Watch face: `cd face` and the same `monkeyc` with `-o bin\GluFace-fenix7.prg`.

## Tests of the 3 styles (2026-11-21, Claude)
- `/watch.json` test server with a synthetic 3 h curve (low, high, 20 min gap): app in all 3 styles on the fēnix 7 and the Venu 3; watch
  face on the fēnix 7 with the background fetch bringing the data right away and styles 1 and 2 through `FaceStyle`; age advancing with
  the saved data (3 → 5 min).
- Defects found and fixed: in "Glucose in focus" the change was hidden behind the chart, and in "Complete" the last line went off the round
  screen.
- The simulator's settings editor ("App Settings Editor") said it could not find the settings file, although `GluFace-*-settings.json` is
  generated and the simulator creates the `.SET`; the style was tested by changing the default. On the phone, Garmin Connect is what shows
  the settings (not tested).

## Tests in the simulator (2026-11-21, Claude, before the styles)
- fēnix 7 with GluView from the emulator: `115 →`, age running (response 200).
- Test server in the `/pebble` format: `210 ↑↑` (3 min), `72 ↘` (1 min), reading 25 min old → "No signal".
- Venu 3, Forerunner 965 and fēnix 7 with `48 ↓↓`: correct layout on all three.
- Defects found and fixed in the test: the text arrow came out as "◆?" (now drawn); on the Venu 3 the lines overlapped (now positioned by
  the font heights).
- Missing: a real Garmin watch paired with Garmin Connect on the phone.
