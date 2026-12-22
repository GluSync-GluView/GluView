🌐 **English** · [Português](README.pt-BR.md)

# GluView Visor — Zepp OS 3+ watch face

- Watch face with the SAME drawing as the page of the `../zeppos` app (glucose, arrow and 3 h chart, 3 styles on tap), with a side service
  (ZML) reading `/watch.json?app=zepp` from the phone's local server.
- appId 1100922 (the app is 1100921). Targets round 480 and square 390 (Balance, Active and other Zepp OS 3+).
- `zeus dev -t "Amazfit Balance"` (without `-t`, Zeus built for another device, sources 414/415).

## Status on 2026-11-22 (Claude)
- `zeus build` builds; installed in the simulator on the Amazfit Balance v2.0.0 (it appears in the app list with the watch face icon). NOT
  verified: the Balance's watch face picker (long press) only showed the system watch face, so it was not possible to activate it and see
  whether the side service delivers data to a watch face (Zepp's documentation lists `app-side` in a watch face's app.json, with no example).
  Pending with the simulator: finding the watch face in the picker.
