🌐 **English** · [Português](README.pt-BR.md)

# Virtual sensors (plan 14_simulacao_sensores_virtuais.md)

Bluetooth LE peripheral made with [Bumble](https://github.com/google/bumble), connected to the virtual Bluetooth (netsim) of the Android Studio
emulator. GluView in the emulator talks to it as if it were the real sensor. Synthetic data only.

## Setup (once)

```bash
cd tools/virtual-sensors
python -m venv .venv
./.venv/Scripts/python.exe -m pip install bumble grpcio protobuf
```

Emulator with Google APIs (x86_64) already open. GluView `debug` build: the "Coming soon" sensors are unlocked (`DEV_SENSOR_UNLOCK`), without beta.

## Accu-Chek SmartGuide

```bash
./.venv/Scripts/python.exe -u smartguide.py --live-every 60
```

Name `AC-1R009999990`, PIN `123456`. In the app: Sensor → Accu-Chek SmartGuide → serial number `1R009999990` → PIN `123456`. One reading per minute
(`--live-every`). The sensor start is saved in `smartguide-<serial>-inicio.txt` (the clock does not go back); `--novo` starts a new sensor. The pairing
is saved in `AC-<serial>-pareamentos.json`.

Scenarios: write one command per line in `control.txt` (with the simulator running):

| Command | Effect |
|---|---|
| `val 100 95` | the next live readings are 100 and then 95 mg/dL |
| `lo` / `hi` | next reading "below"/"above range" (with the fault bit, like the real one). The app only saves 39/401 if the previous reading came 5 to 29 min before: use `--live-every 300` (real pace) with `val 100` before `lo` or `val 300` before `hi` |
| `error N` | N readings in a row with a fault (NaN) |
| `temp` / `battery` / `calib` | next reading with a temperature / low battery / calibration warning |
| `crcbad` | next reading with a wrong CRC |
| `multi` | history with 2 records per notification (only if the MTU allows; ignored with MTU 23) |
| `end` | session ended |
| `away N` | disappears for N minutes (stops advertising); when it returns, the app must request the history |
| `drop` | drops the connection |
| `forget` | the sensor forgets the pairing (and asks for another) |
| `refuse` / `accept` | the sensor forgets and starts refusing / accepts pairing again |
| `restart` | sensor replaced: the count restarts from minute 0 |
| `normal` | everything back to normal |

## Dexcom G6 (plan 14_, Phase V3b)

```
./.venv/Scripts/python.exe -u dexcomg6.py --novo --cycle 60 --window 20
```

Transmitter `8G1A2B` (advertises as `Dexcom2B`, service 0xFEBC). In the app: Sensor → Dexcom G6 → Transmitter ID `8G1A2B` (with another ID ending in `2B`
the transmitter refuses: wrong ID scenario). The real G6 advertises every 5 min (`--cycle 300`); `--cycle 60` only speeds up the test, and readings are
still 5 min apart. The session starts 72 h earlier (`--session-hours`); the transmitter clock, session and "paired" state are saved in
`dexcom-<ID>-estado.json`. Another transmitter at the same time: `--id 8H3C4D --address F0:A1:B2:C3:D4:A7 --control control-dexcom2.txt`.

Limitation: Bumble's SMP does not work on netsim, so Android's pairing does not finish. The `BondRequest` (0x07) makes the virtual transmitter consider
itself paired, and the app goes by the status it reports, the same way xDrip does. A real G6 requires actual pairing to open Control.

Scenarios in `control-dexcom.txt`:

| Command | Effect |
|---|---|
| `away N` | disappears for N minutes; on return the app has a gap and requests a backfill |
| `newsession` | new session now: 2 h of warm-up (state 0x02) |
| `end` / `fail` | session ended (0x0F) / sensor failed (0x0B) |
| `nosession` | no session (state 0x01) |
| `badcrc` | next glucose with a wrong CRC |
| `unbond` | the transmitter forgets the pairing (the app redoes KeepAlive + BondRequest) |
| `normal` | session in progress again (3 days) |

## Sibionics GS1 Eco — `eco.py`

```
./.venv/Scripts/python.exe -u eco.py --novo
```

Transmitter `P225043KMM` at `F0:A1:B2:C3:D4:EC`, sensor already in use for 2500 min (`--start-minute`). Written from the protocol notes, not from the
app's code, and **not yet compared with a real GS1 Eco**. It accepts the introduction even with the wrong key (it just sends no data and disconnects after
30 s), drops the connection on every history page (`--page 1000`) and stops advertising while connected. It starts a sensor only if
none is running and ends one when the connection drops; `INICIAR` and `ENCERRAR` show up in the log. The sensor start is saved in `eco-<name>-inicio.txt`; `--novo` starts over.

The emulator has no camera for the box codes, so the debug build takes them over adb:

```
adb -s emulator-5554 shell am broadcast -n com.gluview.app.eco/com.gluview.app.debug.Libre3SelfTestReceiver \
  --es op ecobox --es transmitter P225043KMM --es sensor <14-character code> --es mode new
```

`mode`: `new` starts the sensor, `inuse` only reads, and without it the app stops at the question. If the transmitter is busy, answer with
`--es op ecoanswer --es action end` (ends the previous sensor) or `cancel`.

Scenarios in `control-eco.txt`: `drop`, `away N` (minutes), `badsum N` and `lose N` (packets), `wrongkey`, `newsensor N` (in use for N
minutes), `nosensor` (transmitter without a sensor), `loose` (transmitter off the sensor), `refusestart`, `normal`.

## Virtual Huami band (Mi Band 6 and family) — `huami.py` (plan 21, F7.1/F7.2, 2026-11-21)

The band's side of the path GluView uses with the real Mi Band 6 (`MiBandUploader`, ported from WatchDrip): Huami authentication with a key (Mi Band 6
flags) and sending of the watch face in chunks (d0/d2/d3, d4 acks, d5 with CRC32, d6). MTU 247 like the real band. The received watch face goes to
`huami-recebido-<n>.bin` (`UIHH` header = Mi Band 4/5/6). TEST key, never that of a real band.

```
./.venv/Scripts/python.exe -u huami.py            # advertises "Mi Smart Band 6" at F3:22:33:44:66:06
adb -s emulator-5554 shell am broadcast -n com.gluview.app.l3test/com.gluview.app.debug.Libre3SelfTestReceiver \
  --es op miband --es mac F3:22:33:44:66:06 --es key 00112233445566778899aabbccddeeff --es synthetic 1
```
(debug app side by side: `assembleDebug -Pgluview.applicationIdSuffix=.l3test`; without `synthetic` it uses the reading from the database through
`MiBandWatchFacePusher`.) Scenarios in `control-huami.txt`: `wrongkey`, `dropmid`, `slow`.

Result on 11/21: complete transfer (92,584 bytes, CRC32 matches); wrong key refused with a clear message; a drop midway fails and the new attempt
installs. Found and fixed in `MiBandUploader`: response queues reused between transfers (now emptied on each one) and a 15 s wait after the connection
drops (now gives up right away).

## Newer virtual Xiaomi band (Mi Band 8, encrypted BLE V1) — `xiaomi.py` (plan 21, F7.4, 2026-11-22)

The band's side, written here independently of the app's code (which comes from Gadgetbridge, AGPL module `:wearables-xiaomi`): service FE95, commands from
the app on 0052 and from the band on 0051, handshake with HMAC "miwear-auth", AES-CCM (tag 4) and notification (Command type 7). TEST key.

```
./.venv/Scripts/python.exe -u xiaomi.py          # advertises "Smart Band 8 S" at F3:22:33:44:77:08
adb -s emulator-5554 shell "am broadcast -n com.gluview.app.l3test/com.gluview.app.debug.Libre3SelfTestReceiver \
  --es op xiaomi --es mac F3:22:33:44:77:08 --es key 00112233445566778899aabbccddeeff --es title 'Glicose baixa' --es body '62 mg/dL'"
```
Scenarios (`control-xiaomi.txt`): `wrongkey`, `refuse`, `drop`. Result on 11/22: handshake accepted (the band decrypts the phone's data), notification
decrypted and shown; wrong key and refusal give a clear message. The advertised name is short because the advertisement must fit in 31 bytes.
