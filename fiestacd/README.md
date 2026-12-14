# Fiesta CD

The Fiesta head unit's own USB CD player, opened from Fiesta Home's **CD** panel.
Forked from MG CD (which stays untouched for the MG4) and changed for the Fiesta's NWD unit:

- **Keeps hold of the drive.** On this unit the kernel's USB-storage driver grabs the drive the moment
  an app lets go, then both fight over it (the "no drive / no disc", slow-motion behaviour). Fiesta CD
  claims the drive firmly (retrying the forced claim), and when the drive is slow to answer it clears
  the stuck command and keeps going instead of letting go. It only gives up after ~6 failed checks in a row,
  then waits 5 s before taking it back.
- **Never hangs the screen.** Drive commands time out after 4-8 s instead of 30 s.
- **Patient with spin-up.** "Becoming ready" shows "Reading disc…" or "CD drive is waking up…", not "No disc".
- **⌂ Home** button (and Back) returns to Fiesta Home; the music keeps playing.

Credit: Sam Fox (Samfox84). The USB/SCSI CD code is adapted from UCRT (GPL-3.0), so this module is GPL-3.0.
