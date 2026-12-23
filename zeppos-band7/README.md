🌐 **English** · [Português](README.pt-BR.md)

# GluView on Zepp OS 1.0 — Mi Band 7 and Amazfit Band 7

- **Goal:** GluView's glucose on the Xiaomi Mi Band 7 (192×490) and the Amazfit Band 7 (194×368), bar-screen bands with **Zepp OS 1.0**,
  reading the phone's local web server, without the cloud. The `../zeppos` app is Zepp OS 3 (Amazfit Balance, Active etc.) and does not
  install on them.
- **Devices (`deviceSource`, checked in Gadgetbridge's coordinators):** Amazfit Band 7 = 252, 253, 254; Mi Band 7 = 260, 262, 263, 264, 265.
  Zepp's simulator only has the **Amazfit Band 7** (there is no Xiaomi Mi Band 7 in its catalog), so the Mi Band 7 uses the same package and
  the same code, without a test in a simulator of its own.
- **What it reuses:** the tested logic from `../zeppos/utils/glucose.js` (data, colors, chart, `layoutBar` for bar screens, F7.1 alert),
  imported directly by relative path.
- **What changes in Zepp OS 1.0** (found in the Band 7 simulator, 2026-11-22):
  - ZML (`@zeppos/zml`) breaks (`cannot read property 'EventBus' of undefined`): messages are exchanged as in the official `fetch-api` template
    from the Zeus CLI (`shared/`, ISC license, see [`shared/README.md`](shared/README.md));
  - there is no CANVAS: the chart becomes FILL_RECT/CIRCLE/TEXT (`utils/widgets.js`, tested);
  - `GRADKIENT_POLYLINE` exists but draws nothing: the arrow is made of touching discs (`dotsAlong`);
  - there is no `hmUI.deleteWidget`: widgets are reused (`setProperty(MORE)` + `VISIBLE`);
  - the system bar covers the top: `hmUI.setStatusBarVisible(false)`;
  - time from the TIME sensor (`timeAdapter`), style and last alert in `hmFS.SysPro*`.
- **Alert (plan 21, F7.1):** requests `/watch.json?…&app=zepp`; an alert with a new id → vibrates in the pattern chosen on the phone (scenes 27
  = 600 ms and 28 = 1000 ms of the VIBRATE sensor, according to the Zepp OS 1.0 documentation; the simulator does not vibrate, so the scene was
  not checked) and shows the red banner for 2 min.
- **appId 1100921**, the same as the Zepp OS 3 app. Not published in a store.

## How to build and test

You need [Node.js](https://nodejs.org) 22 or newer and the Zeus CLI (`npm install -g @zeppos/zeus-cli`). From the root of the repository:

```powershell
cd zeppos-band7
node --test            # conversion to widgets, arrows, time (5 tests)
zeus build             # generates dist/*.zab
zeus dev               # sends to the simulator (Band 7 downloaded and the emulator turned on in the simulator)
```

`zeus dev` does not notice changes made from outside (editor/script): stop it and run it again. Clicking the emulator window captures the
mouse (Ctrl+Alt+G releases it; with the focus on another window, that shortcut opens Google Drive's search).

## Status on 2026-11-22 (Claude)
- Simulator (Amazfit Band 7 v1.0.2): all 3 styles draw with data from the phone through the side service (test server with a synthetic curve):
  Classic, Glucose in focus, Complete with the date; tapping changes the style and it is saved; the alert banner appeared; the time advances and
  the redraws (30 s) no longer crash the app.
- After many reinstalls in a row by `zeus dev`, the side service's `fetch` started failing (DevTools:
  `ws://localhost:7833 … ERR_CONNECTION_RESET`, the simulator's bridge down) and the watch showed "No data", although the same path had delivered
  the data before. To resume: restart the simulator.
- "TypeError: not a function" without a stack: the main suspect is the `setTimeout` of the official template's polyfill, which creates the timer
  with a period of `Number.MAX_SAFE_INTEGER` (used by the message exchange for each request's timeout and by taps). Since 2026-11-22 (afternoon) the
  app installs its own timers before the polyfill (`utils/timers.js`, `timers-first.js`, period = wait, tested in Node). NOT checked in the
  simulator: after restarting it (to recover the bridge), even the version that had already worked (`9b9f129`) started crashing in a loop on
  opening, which points to the simulator's environment, not the code. In the next round with a healthy simulator, check whether the error is gone.
- Missing: a real Mi Band 7 and Band 7 (vibration and the 490 px height were only checked in the layout test).
