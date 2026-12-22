🌐 **English** · [Português](build-native-libs.pt-BR.md)

# Native sensor libraries

> Page for people who build the app. If you only want to use GluView, see [Installation](installation.md).

The FreeStyle Libre 2 Plus and the Sibionics only work with proprietary libraries from their manufacturers. They belong to Abbott
and Sibionics, **are not in this repository** and are not covered by its license. Without them GluView builds and works, but these
two sensors appear as unavailable. The APK published in Releases already includes them.

To include them in your build, download the official APKs below yourself (exact version, arm64-v8a architecture) and run the
extraction script.

| Sensor | Required APK | Libraries |
|---|---|---|
| FreeStyle Libre 2 Plus | FreeStyle LibreLink **2.5.2** (package `com.freestylelibre.app.cn`, versionCode 6349) | `libDataProcessing.so`, `libSecureKeyBoxJava.so`, `libMathRuntimeChecks.so` |
| Sibionics | SIBIONICS / SiJoy **01.01.00.00** (package `com.sisensing.sijoy`) | 7 × `libnative-*.so` |

```bash
python tools/extract_native_libs.py --librelink LibreLink-2.5.2.apk --sibionics SiJoy-01.01.00.00.apk
```

The script writes to `app/src/main/jniLibs/arm64-v8a/` (a folder ignored by Git) and checks the SHA-256 of each file. With another
version of the APK it stops and writes nothing from that group: a different library would break the sensor reading without any
warning.

## Why `libDataProcessing.so` is not copied as is

At run time, Abbott's library checks the signature of the APK it is in. As Juggluco does, the script writes the original library
followed by the signature block of the official APK itself and a fixed 101-byte ending. That is why the build must **not** strip
symbols from these libraries (`keepDebugSymbols` in `app/build.gradle.kts`).

## Limitations

- arm64-v8a only: on 32-bit devices the native sensors are unavailable.
- GluView's GPLv3 license does not apply to these libraries, which still belong to their manufacturers. Use them only with your own
  sensors.
