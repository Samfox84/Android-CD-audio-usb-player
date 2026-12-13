# Fiesta Home

A deliberately tiny home screen for a 2015 Ford Fiesta (K2401 / NWD Android head unit).

```
[logo / ⚙ Settings]        12:34        Sun 13 Dec
┌──────────────────┐  ┌──────────────────┐
│     CarPlay      │  │      Radio       │
└──────────────────┘  └──────────────────┘
```

- **CarPlay** opens ZLink (com.zjinnova.zlink), **Radio** opens com.nwd.radio. Long-press either to pick another app.
- **The logo** (top left) opens the unit's original launcher, which has all the settings. Long-press it to choose your
  own logo picture.
- Nothing runs in the background: no services, no USB handling, no overlays. It only opens other apps.
- Drawn in software (`hardwareAccelerated=false`) because the unit's PowerVR graphics driver crashed the first version.

The earlier version with a built-in USB CD player lives in this repo's history (and in the MG CD module on its branch).

By Sam Fox. GPL-3.0.
