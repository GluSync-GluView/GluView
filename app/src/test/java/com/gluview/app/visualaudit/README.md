🌐 **English** · [Português](README.pt-BR.md)

# GluView visual harness

It is the Android equivalent of the portal's `apps/web/visual-audit/`: deterministic mock, screen capture and audit. It was created in Phase 0 of the
visual redesign.

Everything here is a JVM test (Robolectric with native graphics + Roborazzi). **Nothing goes into the APK.** Never run an instrumented test on the
patient's S23 FE: `am instrument` kills the process and stops the sensor's collection.

## Parts

| File | What |
|---|---|
| `GlucoseFixtures` | Deterministic glucose, without Random and without a clock. `FIXED_NOW` = 2026-10-02 14:37 −03:00. |
| `Scenarios` | Screen states built with the fixtures: Home, follower, followed patient and History. |
| `ScreenHarness` | Profiles (S23 FE, 360dp and Pixel 6), matrix of font, theme and language, fixed clock (`LocalClock`), real bottom bar (`MainBottomBar`) and capture. |
| `VisualAudit` | Audit per capture: cut-off text, ellipsis, broken word, off-screen, small target, no label and text after the chart (the Moto rule). |
| `VisualAuditSelfTest` | Positive control: a screen with each defect on purpose must be flagged. |
| `ScreensCaptureTest` | The captures. It is slow, so it only runs with `-Pgluview.visualaudit.screens=true`. |
| `RendererOracleTest` + `oracle/` | Pixel-by-pixel gate of the chart engine against the frozen copy of the renderer. |
| `GraphGeometryCharacterizationTest` | Today's numbers for the chart geometry. |
| `StringsAuditTest` | check-strings: pt keys without an en translation and pt literals in interface code. It can only improve. |
| `HarnessProbeTest` | Probe test: the environment works (RNG, determinism and 450dpi). |

## Commands

PowerShell, with Android Studio's JDK:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
cd GluView

# Normal suite (includes oracle, characterization, check-strings and control audit; no captures):
.\gradlew.bat :app:testDebugUnitTest --rerun

# Captures + audit of one round (e.g., "before", "phase3"):
.\gradlew.bat :app:testDebugUnitTest --tests "*ScreensCaptureTest*" --rerun `
  "-Pgluview.visualaudit.screens=true" "-Pgluview.visualaudit.run=phase3" "-Proborazzi.test.record=true"

# Oracle bitmaps for inspection:
.\gradlew.bat :app:testDebugUnitTest --tests "*RendererOracleTest*" --rerun "-Pgluview.visualaudit.dump=true"

# Record an i18n improvement in the baseline:
.\gradlew.bat :app:testDebugUnitTest --tests "*StringsAuditTest*" "-Pgluview.visualaudit.updateBaseline=true"
```

The output goes to `app/build/visual-audit/`: captures to `screens/<run>/<screen>/` and the audit to `audit-<part>.md` and `.tsv`. Rounds that count as
evidence are copied to a folder outside git.

## Rules we learned

- **Always use `--rerun`.** A cached test compares old code with old code. It is the equivalent of the portal's "restart Vite".
- **The `TextLayoutResult` that comes from semantics is no good under Robolectric**: the paragraph width comes out equal to the maximum constraint. That
  is why the audit measures the text again with `TextMeasurer`.
- **Compose extends the touch area to 48dp** by itself. That is why "small target" measures the real touch area (< 48dp) and the visible size (< 32dp).
- **M3's Scaffold puts the TopAppBar after the content in the semantics tree.** That is why the "text after the chart" rule only looks at what is level
  with the chart or below it.
- **Insets are approximate.** The status and gesture bars are in `Profiles` until they are measured on the device with `adb shell dumpsys window`.
- **The font is Roboto from android-all, not Samsung's.** The real device is still the final proof, with `adb exec-out screencap`.
