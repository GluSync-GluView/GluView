🌐 **English** · [Português](medical-notice.pt-BR.md)

# Medical and good-faith notice

## It is not a medical device

GluView is a personal tool for **viewing and tracking** glucose data. It:

- **Is not a medical device** and holds no certification or registration with any regulatory body (ANVISA, FDA
  or equivalent).
- **Does not replace the official app of your sensor's manufacturer**, the official reader, a fingerstick glucose
  meter or professional medical advice. Use the official app and equipment as your main reference; GluView is a
  complement.
- Depends on external hardware (glucose sensor, smartwatch) and does not work on its own.
- Shows estimates generated from the sensor signal, subject to delay, gaps and inaccuracy. Values may differ from
  the official app and from your meter.
- Has an **optional bolus calculator**, off by default, that suggests an insulin dose. Read
  [its section](#bolus-calculator) before turning it on.

**Never make treatment decisions (insulin, food, medication) based on GluView alone.** Confirm with a fingerstick
measurement or with the official app and follow your doctor's guidance. In an emergency, seek medical care
immediately: the app does not guarantee real-time alerts.

## Bolus calculator

GluView has a calculator that **suggests** a dose of rapid-acting insulin. It only works after you accept the
notice and fill in the therapy profile, in Settings › Bolus calculator.

- **Agree on the profile with your doctor.** Sensitivity, carb ratio, target, insulin duration and maximum bolus
  change the dose. If a value is wrong, the suggestion will be wrong too.
- **Confirm before injecting.** Measure with a fingerstick or check the official app. You are the one who decides
  on and injects the dose.
- **It only does the math.** It does not inject insulin or send a dose to a pen or pump. "Save to diary" only
  records it.
- **It does not know everything.** Miscounted carbs, insulin missing from the diary and a wrong sensor reading
  change the result. Exercise, illness and alcohol are not part of the calculation.
- **Its safeguards have limits.** If the last measurement of the past 60 minutes, from the sensor or a fingerstick, was
  70 mg/dL or less, it does not suggest insulin until you measure again. But without a reading from the last
  15 minutes and with no known low, the calculation goes on with only the carbs and the active insulin,
  without knowing whether you are low. The suggestion never goes over the maximum bolus in the profile, which does
  not mean it is safe for you.
- **The prediction for the next 3 hours and the carbs it indicates are also estimates.**

**Do not use the calculator** if you suspect a low, if the sensor is warming up, if the reading does not match how
you feel, or if you use an insulin pump: GluView may not know what the pump has already delivered. With the
AndroidAPS integration on, or with AndroidAPS active in the last 12 hours, it does not suggest a dose; use the
AndroidAPS calculator.

## Independent, good-faith project

- GluView is **independent, non-profit and open source** (GPLv3). It is not affiliated with, sponsored, authorized
  or approved by Abbott, Sibionics, Dexcom, Roche, Xiaomi or any other manufacturer. The trademarks mentioned belong
  to their owners and appear only to indicate compatibility.
- Direct reading of some sensors uses the **manufacturers' own libraries**, which are not part of GluView's source
  code, with the sole purpose of letting each person access the data of their **own** sensor (interoperability).
  GluView does not modify the sensor's firmware.
- Follow the manufacturer's instructions for use, including how long the sensor may be worn, and use the
  manufacturer's official support for sensor defects.
- **Manufacturers or rights holders** with any objection can write to `glusync.gluview@gmail.com`. Every message will
  be handled in good faith and with priority.

By using GluView, you acknowledge and accept these conditions (see also the Terms of Use inside the app and the
[privacy policy](privacy.md)).
