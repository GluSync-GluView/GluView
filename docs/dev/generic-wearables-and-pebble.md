🌐 **English** · [Português](generic-wearables-and-pebble.pt-BR.md)

# F7.8 — Generic wearables, notification mirroring and Pebble

## Any band through Android's notification mirroring

GluView keeps a **persistent notification** with the current glucose, trend/arrow and age of the reading (`NotificationHelper.buildPersistentNotification` / `updatePersistentNotification`, content in `notification/buildPersistentNotificationContent.kt`, updated by `GluSyncService`). Watches and bands without a native driver can show this data when the manufacturer's app (or a bridge app) **mirrors notifications** from GluView.

**Usage:** turn on mirroring of GluView's notification in the device's app; avoid aggressive battery optimization for GluView.

**Limitations/privacy:** it exposes the notification text on a third-party device; no snooze or fine control of vibration by GluView beyond the notification; it depends on continuous updates from the service. **Not systematically tested by model**.

## Pebble

There is no PebbleKit in the build and no hardware: **native support is not implemented**. Current path: notification mirroring (if supported by the Rebble/Pebble companion app). A dedicated app consuming `/sgv.json` (port 17580, `:mirror-core`) is possible in the Rebble ecosystem, but it still needs an SDK/project and is **untested**.
