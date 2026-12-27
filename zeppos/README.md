🌐 **English** · [Português](README.pt-BR.md)

# F7.3 — Zepp OS (mini app + side service)

- **Goal:** show GluView's glucose on a Zepp OS 3.0+ watch (Amazfit Balance, Active and others) by reading the phone's local web server
  (F2), without the cloud. **Mi Band 7 and Amazfit Band 7 run Zepp OS 1.0:** they are in the sibling project `../zeppos-band7`, which
  imports the logic from here (`utils/glucose.js`).
- **Alert (plan 21, F7.1, 2026-11-22):** the side service requests `&app=zepp`; an alert with a new id in `/watch.json` → vibrates in the
  pattern chosen on the phone (Zepp OS scenes, `vibePlan`) and shows the red banner with the title for 2 min. Two alerts between two
  fetches arrive together (`alert.more`), and the phone only says "delivered" after the fetch. In follower mode the watch shows
  "Follower mode" instead of the value.
- **Source:** `http://127.0.0.1:17580/watch.json?minutes=180&step=3` (`LocalHttpServer`, port 17580).
- **Architecture (official "fetch-api" template from the Zeus CLI, `@zeppos/zml`):**
  - `app-side/index.js` — side service, runs in the Zepp app on the PHONE: fetches GluView's `/watch.json` (last formatted reading, limits,
    3 h of points with ages based on the phone's clock);
  - `page/index.js` — watch page: **3 styles** (Classic, Glucose in focus, Complete) with the **chart identical to the Mi Band's**, drawn on a
    CANVAS + TEXT widgets; tapping changes the style (saved); requests every 60 s, redraws every 30 s;
  - `utils/glucose.js` — pure logic (data, range colors, chart drawing commands, layout of the styles, arrow as a polygon), tested with Node
    (10 tests);
  - arrow drawn with `drawPoly` (the watch font may not have →↗↘; on Garmin it came out as "◆?").
- **Safety rule:** a reading 20 min old or more, or a failed fetch → "No signal" (the value disappears).
- **appId 1100921** (Zepp developer account created by Felipe on 2026-11-21). Not published in a store.

## How to build and test

You need [Node.js](https://nodejs.org) 22 or newer and the Zeus CLI (`npm install -g @zeppos/zeus-cli`). From the root of the repository:

```powershell
cd zeppos
npm install            # first time only
node --test            # logic (12 tests)
zeus build             # generates dist/*.zab
zeus dev               # sends to the simulator (needs the simulator signed in and with a watch downloaded)
```

## Status on 2026-11-21 (Claude)
- `zeus build` builds (page with CANVAS, side service with the module).
- `node --test test/`: 10/10 (layout of the 3 styles without overlap on 480 round, 390×450 square and 454 round; colors; a gap breaks the
  line; age from the clock difference).
- Preview of the 3 styles generated from the SAME drawing commands (without the simulator).
- **Zepp watch face:** the documentation lists `app-side` in a watch face's `app.json` too, but with no example of a watch face receiving
  data from the phone; to be tested when the simulator is signed in.
- **The simulator is missing:** Zepp OS Simulator 2.1.2 is installed, but it needs Felipe's sign-in (password, not typed by Claude) and a
  virtual watch to be downloaded (e.g., Amazfit Balance or Active 2); on opening, Windows asks about the Firewall, which is Felipe's decision.
  After that: `zeus dev`.
- Missing: a real Zepp watch.
