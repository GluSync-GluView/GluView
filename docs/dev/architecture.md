🌐 **English** · [Português](architecture.pt-BR.md)

# Architecture

Overview for people who are going to work on the code. To set up your environment, see [Building GluView](../building.md).

## The path of a reading

```mermaid
flowchart LR
    S[Sensor<br>Bluetooth or NFC] --> G[GlucoseSource<br>one per sensor]
    O[Official app, Juggluco<br>or xDrip+] --> G
    N[GluSync cloud<br>follower] --> R
    G --> R[GlucoseRepository<br>Room database]
    R --> V[GluSyncService]
    V --> A[Alerts]
    V --> T[Notification and widgets]
    V --> W[Watches and bands]
    V --> I[Cloud and integrations<br>if turned on]
    R --> U[Screens]
```

1. `GluSyncService` runs in the foreground and asks `SensorSourceRegistry` which `GlucoseSource` to use. Each sensor is an
   implementation of this interface, which only has `start` and `stop`.
2. The source hands the reading to `GlucoseRepository`, which saves it in the database and publishes the current reading.
3. The service observes the current reading and triggers alerts, notification, watches and, if they are on, the cloud and the
   integrations.
4. Screens read from the repository. No screen talks directly to the sensor to show glucose.

**A rule that applies everywhere:** an old reading never appears as current. When in doubt, the app shows that there is no reading.

## Repository folders

### In the Gradle build

| Folder | What it is |
|---|---|
| `app/` | The phone app: screens, service, sensors, database and integrations |
| `wear/` | The Wear OS watch app |
| `wear-contract/` | The format of the messages between phone and watch, used by both sides |
| `therapy-core/` | Insulin, carbs, prediction, calibration and variability calculations, without Android |
| `mirror-core/` | Mirroring between phones and the local web server read by watches |
| `wearables-core/` | What bands have in common: command queue, alerts, vibration and reconnection |
| `wearables-xiaomi/` | Newer Xiaomi bands. **AGPL-3.0 license**, because it uses Gadgetbridge code |
| `keks/` | Dexcom G7 authentication, in Java, from xDrip+ |
| `compiler-cli/` | Builds watch faces on the server from the same sources as `app/` |

### Outside Gradle

| Folder | What it is |
|---|---|
| `garmin/` | App and watch face for Garmin (Monkey C) |
| `zeppos/`, `zeppos-face/`, `zeppos-band7/` | App and watch face for Zepp OS 3, and app for Mi Band 7 and Amazfit Band 7 |
| `docs/` | User guide; `docs/dev/` is for developers |
| `release-notes/` | The text the app shows on each update, in three languages |
| `tools/` | Publishing, extraction of the libraries and [virtual sensors](../../tools/virtual-sensors/README.md) for testing without a device |
| `signing/` | Public proof of the signing key change. **There is no private key here** |

## Inside `app/`

Base path: `app/src/main/java/com/gluview/app/`.

| Package | What it has |
|---|---|
| `ui/screen/` | One folder per screen, in Jetpack Compose with a ViewModel |
| `ui/navigation/` | The routes between screens |
| `service/` | The foreground service and the scheduled tasks |
| `data/source/` | `GlucoseSource`, `SensorSourceRegistry` and the sensor list (`SensorVariantCatalog`) |
| `data/libre2/`, `data/sibionics/`, `data/dexcom/`… | One package per sensor, with its protocol |
| `data/repository/` | Reads and writes data for the rest of the app |
| `data/local/`, `data/datastore/` | Room database and preferences |
| `data/remote/` | The GluSync API and sign-in |
| `data/integration/`, `data/aaps/`, `data/ownnightscout/`, `data/health/` | Dexcom Share, AndroidAPS, your own Nightscout and Health Connect |
| `domain/` | Calculations without Android: AGP, times of day, summary, ranges |
| `alert/`, `notification/`, `widget/`, `bedside/` | Alerts, notifications, widgets and bedside mode |
| `watchface/`, `wearables/`, `wear/` | Watch face drawing and sending to bands and watches |
| `demo/` | Demo mode, separate from the real data |

The C++ code is in `app/src/main/cpp/` and bridges to the FreeStyle Libre libraries.

## Common tasks

**Adding a sensor**

1. Create the package in `data/<sensor>/`, keeping the protocol separate from Bluetooth so it can be tested.
2. Implement `GlucoseSource` and register it in `SensorSourceRegistry`.
3. Add the sensor to `DataSourceType` and to `SensorVariantCatalog`, with the status `UNTESTED`. It only changes to `WORKS` after a
   test with a real sensor.
4. Write tests with sample messages and, if possible, a virtual sensor in `tools/virtual-sensors/`.

**Changing a text:** edit all three languages in the same pull request. The rules and the vocabulary are in
[CONTRIBUTING](../../CONTRIBUTING.md#text-and-languages).

**Changing a screen:** there are tests that generate images of the screens in `app/src/test/.../visualaudit/`. Use them to compare
before and after.
