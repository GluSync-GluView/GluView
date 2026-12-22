🌐 **English** · [Português](README.pt-BR.md)

# shared/

Watch ↔ phone messaging for Zepp OS 1.0, copied without changes from the official `fetch-api` template of the Zeus CLI (`@zeppos/zeus-cli`, ISC
license — `private-modules/zeppos-app-utils/dist/public/template/os1.0/app/fetch-api/shared`).

ZML (`@zeppos/zml`, used in the Zepp OS 3 app in `../zeppos`) breaks on Zepp OS 1.0 (Band 7, tested in the simulator on 2026-11-22:
`cannot read property 'EventBus' of undefined`), so this project uses the `MessageBuilder` from the official template.
