🌐 **English** · [Português](building.pt-BR.md)

# Building GluView

## Requirements

| What | Version |
|---|---|
| JDK | 17 (comes with Android Studio) |
| Android SDK Platform | 36 (the app compiles with 36 and targets 35) |
| NDK | 27.0.12077973 |
| CMake | 3.22.1 |

The easiest way is to open the folder in Android Studio and accept what it offers to install. From the command line, create a
`local.properties` in the root with the SDK path (`sdk.dir=...`).

## Phone app

```bash
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

**Without the manufacturers' libraries**, which are not in this repository, the app builds and works, but the FreeStyle Libre 2
Plus and the Sibionics GS1 appear as unavailable. To include them, see [Native sensor libraries](build-native-libs.md).

### Options

| Option | What for |
|---|---|
| `-Pgluview.serverUrl=https://your-server` | Use another GluSync server instead of the official one |
| `-Pgluview.applicationIdSuffix=.myfork` | Change the package name. Required to distribute a modified version (see the [NOTICE](../NOTICE.md#using-the-gluview-name)) |

## Demo app

```bash
./gradlew :app:assembleDemo
```

It builds "GluView Demo" (`com.gluview.app.demo`), which installs next to the normal app. The glucose is made up and comes from an
embedded fake server, with no sensor and no network. Sign in with any email and password. It is meant for recording screens and
testing the interface.

People who only want to try the app don't need it: the normal version has the **Try it with sample data** option on the sign-in
screen.

## Wear OS watch app

```bash
./gradlew :wear:assembleDebug
```

The Garmin and Zepp OS apps use their own tools: see [`garmin/`](../garmin/README.md), [`zeppos/`](../zeppos/README.md),
[`zeppos-band7/`](../zeppos-band7/README.md) and [`zeppos-face/`](../zeppos-face/README.md).

## Tests

```bash
./gradlew :app:testDebugUnitTest                  # the main one
./gradlew :app:testDebugUnitTest --tests "*Agp*"  # only a part
```

CI also runs the tests of the other modules, lint, the unsigned release build, the tests of the Zepp apps (`node --test`) and
the secret scan. The full list is in [`ci.yml`](../.github/workflows/ci.yml).
