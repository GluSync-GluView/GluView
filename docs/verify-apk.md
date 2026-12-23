🌐 **English** · [Português](verify-apk.pt-BR.md)

# Check that the APK came from the public code

Each GluView Release includes the SHA-256 of the APK. It proves that the file did not change on the way, but not which code
it came from. To check that, build the same version yourself and compare its contents with the published APK.

## What you need

- The tools in [Building GluView](building.md), in the exact versions listed in the `build` field of the Release's
  `manifest.json` (JDK, NDK and CMake; Gradle and the Android plugin are already pinned in the repository).
- The Abbott and Sibionics libraries, which you extract from the official APKs, as in
  [Native sensor libraries](build-native-libs.md). GluView cannot redistribute them.
- Python 3.

## Step by step

1. From the [Release](https://github.com/GluSync-GluView/GluView/releases/latest), download `GluView-<version>.apk` and
   `manifest.json`. Write down the `commit` and the `versionCode` in the manifest.
2. Download the code of that commit:

   ```bash
   git clone https://github.com/GluSync-GluView/GluView
   cd GluView
   git checkout <commit>
   ```

3. Extract the manufacturers' libraries (`tools/extract_native_libs.py`).
4. Build with the `versionCode` from the manifest. It is the time the build was made; without setting it, yours would come
   out different:

   ```bash
   ./gradlew :app:assembleRelease -Pgluview.versionCode=<versionCode>
   ```

   Do not configure signing: your APK comes out as `app-release-unsigned.apk`.
5. Compare:

   ```bash
   python tools/compare_apks.py GluView-<version>.apk app/build/outputs/apk/release/app-release-unsigned.apk
   ```

`IGUAIS` (equal) means that every file inside the two APKs is identical, except for the signature, which only the publisher
can make. If `DIFERENTES` (different) appears, the list shows which files changed.

For the watch, use `:wear:assembleRelease` and compare with `GluView-Wear-<version>.apk`.

## Without the manufacturers' libraries

You can compare with `--sem-bibliotecas`, which ignores those files and lists which ones they were. In that case
`classes*.dex` may also come out different, because the app records whether the libraries existed at build time. The
complete check needs them.

## Limits

- **It applies to versions after 1.8.9.** Up to that one, the build stored data about the folder of whoever built it, and
  the comparison reports differences that are not in the code.
- **Build in a fresh clone.** Kotlin's incremental compilation generates equivalent code, but not identical.
- **Startup profile.** The files `assets/dexopt/baseline.prof` and `.profm` may vary from build to build. They are a list
  of methods that Android prepares in advance, with no code. The comparison tool says so and moves on.
- **What has been checked:** on December 22, 2026, the same code built from scratch in two folders of the same PC (Windows)
  gave identical APKs for the phone (3,609 files) and the watch (444), except for the profile above. Between different PCs,
  and between Windows and Linux, it has not been checked yet.
- This proves that the APK matches the public code. It does not prove that the code is right: read the
  [medical notice](medical-notice.md).
