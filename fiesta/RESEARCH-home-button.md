# Why the home button ignored Fiesta Home (NWD K2401 head unit)

Research by Sam Fox, 14 Dec 2026. Taken from the unit's own `services.jar`, `framework.jar` and NWD apps,
pulled off the head unit by Fiesta Toolkit and decompiled with jadx.

## The short version

The firmware doesn't use Android's normal "default home app" when the Home key is pressed. It picks
the home screen from the system property **`persist.nwd.launcher.default`**, which is set to
`com.android.launcher` (the original NWD launcher). Android's own "Default apps → Home" setting is
only consulted if that property is empty.

Any app can change that property: NWD's framework sets properties on request.

## The chain, step by step

1. **Home buttons.** The keypad and steering-wheel Home (an MCU key, code 20) and the launcher's side-bar
   Home both end up in `com.nwd.kernel` → `MCUKeyReceiver`. That turns them into a normal Android
   `KEYCODE_HOME` (3) and injects it.
2. **Android's key handler.** `PhoneWindowManager.launchHomeFromHotKey` → `startDockOrHome` → the usual
   "start home" path, with the standard `MAIN` + `HOME` intent. So far, nothing NWD-specific.
3. **The override.** `PackageManagerService.chooseBestActivity` has an NWD addition. For a HOME intent,
   *before* looking at the user's preferred/default home, it reads `persist.nwd.launcher.default`. If any
   installed home screen has that package name, it wins outright.
4. **Its value on this unit:** `[persist.nwd.launcher.default]: [com.android.launcher]`
   (also `ro.nwd.start.launcher.by.fw = true`).
5. **Who sets it.** Factory settings → Style setting (`StyleSettingFragment.writeFile`) calls
   `KernelUtils.setSystemProp(... "persist.nwd.launcher.default", "com.android.launcher")`. That just sends
   the broadcast **`com.nwd.action.ACTION_SET_SYSTEM_PROP`** with the extras `extra_prop_name` and
   `extra_prop_value`.
6. **Who obeys it.** `framework.jar` → `com.nwd.app.NwdSendKeyManager$SetPropReceiver` registers for that
   broadcast with **no permission check** and calls `SystemProperties.set(name, value)` for each
   `;`-separated pair (value up to 91 characters).

## The fix

Send the same broadcast with value `uk.samfox.fiestahome`:

```
am broadcast -a com.nwd.action.ACTION_SET_SYSTEM_PROP \
  --es extra_prop_name persist.nwd.launcher.default \
  --es extra_prop_value uk.samfox.fiestahome
```

- **Fiesta Home** does this itself every time it opens, so if Factory settings ever puts the old launcher
  back, the next start fixes it.
- **Fiesta Toolkit** has "Make it the home screen" (sets it) and "Original launcher back" (sets
  `com.android.launcher`).
- **If Fiesta Home is uninstalled,** step 3 finds no matching package and Android falls back to normal
  behaviour, so the unit can't end up with no home screen.

## Other things found

- The original launcher (`com.android.launcher`, "Launcher 1.1.1.5") also hosts:
  - the NWD side navigation bar (`NwdNaviBarService`)
  - the floating assistive-touch button
  - a weather service and a skin/theme service
- The NWD settings route car data (door view, car info) to `com.android.launcher`
  (`can_send_info_package_name`).
- `NwdManagerService.backToHomeAtFullScreenStack` opens `com.android.launcher/.home_horizontalActivity`
  directly. It's used for split-screen, not by the Home key.
- Fiesta Home's accessibility "home-button fix" (HomeWatcher) stays as a back-up, for any NWD code that
  opens the old launcher by name.
- **Security note:** because `ACTION_SET_SYSTEM_PROP` is unprotected, any app on this firmware can set
  system properties that `system_server` is allowed to set.
