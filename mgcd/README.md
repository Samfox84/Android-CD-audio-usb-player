# MG CD

A small USB-CD player for the MG4 head unit, with a controls bar that floats on top of every
screen. Made by Sam Fox. Free and open source (GPL-3.0).

It is a normal app, not a home screen — the MG4 keeps its own launcher (and Calm Launcher).

- **Plays music CDs** from a USB slot/tray drive, in the background, so CarPlay or the map can
  stay on screen. A disc starts playing as soon as it goes in and resumes where it left off.
  Sat-nav voices dip the music; calls pause it.
- **Floating controls**: a small draggable bar (previous · play/pause · next · eject) that sits
  on top of any screen. Drag it anywhere — it remembers where. ✕ tucks it away; turn it back on
  in the MG CD screen. Needs the "draw over other apps" permission (asked once, or granted
  automatically for a platform-signed build).
- **Joystick / wheel**: the player runs a MediaSession and holds audio focus, so it is the active
  music source and the car's joystick/wheel media buttons (play, pause, skip) control it — even
  when MG CD isn't the screen in front.

**Plug the CD drive into the USB-A port.** On the MG4, USB-A is the host port; USB-C is in
device/MTP mode and won't read a drive.

The USB/SCSI CD code is adapted from [UCRT](https://github.com/uyatame/Uyatame-CD-Ripping-Tool-UCRT)
(GPL-3.0), the same engine used by the Fiesta Home module in this repo.

Build: `./gradlew :mgcd:assembleDebug` (the "MG CD" GitHub Action publishes each build as a pre-release).
