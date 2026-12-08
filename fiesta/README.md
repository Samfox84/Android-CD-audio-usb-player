# Fiesta Home

A calm, three-button car launcher for an Android head unit, with a built-in USB CD player.
Made by Sam Fox. Free and open source (GPL-3.0).

```
[logo]            12:34            Thu 3 Dec
┌──────────┐  ┌──────────┐  ┌──────────┐
│          │  │          │  │  Radio   │
│ CarPlay  │  │    CD    │  └──────────┘
│          │  │ Track 3  │  ┌──────────┐
│          │  │          │  │Ford SatNav│
└──────────┘  └──────────┘  └──────────┘
```

- **CarPlay / Radio / Ford SatNav**: tap to open; the first tap (or a long-press) asks which installed app to use.
- **CD**: plays music CDs from a USB slot-loading drive, in the background, so CarPlay stays on screen.
  A disc starts playing as soon as it goes in and resumes where it left off. Sat-nav voices dip the music;
  calls pause it. Steering-wheel media buttons work through Android's media controls.
  If the unit hides Android's "Allow USB access?" pop-up, a platform-signed build grants itself access (same fix as MG CD).
- **Logo**: tap for the Settings screen with two big buttons:
  **Head unit** (the unit's original launcher/settings) and **Car** (the unit's own car settings page, e.g. TPMS,
  until Fiesta Home has its own). Long-press either to choose what it opens. Long-press the logo to pick the picture.
- **Floating Home button**: whenever another app is on screen (CarPlay, Radio, Ford SatNav, the original
  launcher) a draggable round Home button sits on top; tap it to come back. If it was the original launcher or
  Ford SatNav, that gets force-closed so it isn't left running. CarPlay and the radio keep going.
- **Setup menu**: long-press the clock (choose apps and the car settings screen, auto-open CarPlay at start-up,
  CD auto-play, all apps, Android settings, logo picture).
- **Logo picture**: your own image (not included here), chosen from the unit's picture picker.

The USB/SCSI CD code is adapted from [UCRT](https://github.com/uyatame/Uyatame-CD-Ripping-Tool-UCRT) (GPL-3.0).

Build: `./gradlew :fiesta:assembleDebug` (the "Fiesta Home" GitHub Action publishes each build as a pre-release).
