# SmartHommy for Android

Kotlin + Jetpack Compose app for the SmartHommy server. It talks to the server's REST API and WebSocket only, never to Tuya or Google directly, so the app needs no changes when integrations are added.

<table>
  <tr>
    <td><img src="../docs/screenshots/home.png" width="200" alt="Home dashboard"></td>
    <td><img src="../docs/screenshots/device-light.png" width="200" alt="Light controls"></td>
    <td><img src="../docs/screenshots/device-thermostat.png" width="200" alt="Thermostat controls"></td>
  </tr>
  <tr>
    <td><img src="../docs/screenshots/integrations.png" width="200" alt="Integrations"></td>
    <td><img src="../docs/screenshots/connect-tuya.png" width="200" alt="Connect Tuya form"></td>
    <td><img src="../docs/screenshots/login.png" width="200" alt="Sign in"></td>
  </tr>
  <tr>
    <td><img src="../docs/screenshots/automations.png" width="200" alt="Automations"></td>
    <td><img src="../docs/screenshots/automation-editor.png" width="200" alt="Automation editor"></td>
    <td><img src="../docs/screenshots/scenes.png" width="200" alt="Scenes"></td>
  </tr>
  <tr>
    <td><img src="../docs/screenshots/google.png" width="200" alt="Google Assistant, linked"></td>
    <td><img src="../docs/screenshots/google-setup.png" width="200" alt="Google Assistant setup steps"></td>
    <td><img src="../docs/screenshots/settings.png" width="200" alt="Settings"></td>
  </tr>
  <tr>
    <td><img src="../docs/screenshots/rooms.png" width="200" alt="Rooms"></td>
    <td><img src="../docs/screenshots/room-editor.png" width="200" alt="Room editor"></td>
    <td><img src="../docs/screenshots/notifications.png" width="200" alt="Notifications"></td>
  </tr>
  <tr>
    <td><img src="../docs/screenshots/presence.png" width="200" alt="Arrive and leave"></td>
    <td><img src="../docs/screenshots/presence-permission.png" width="200" alt="Arrive and leave, asking for location all the time"></td>
    <td><img src="../docs/screenshots/quick-controls.png" width="200" alt="Widget and Quick Settings tiles"></td>
  </tr>
  <tr>
    <td><img src="../docs/screenshots/device-speaker.png" width="200" alt="Speaker controls and announcements"></td>
    <td><img src="../docs/screenshots/automation-announce.png" width="200" alt="Automation with an Announce step"></td>
  </tr>
</table>

More in [docs/screenshots](../docs/screenshots). They're rendered from the real screens with sample data by `./gradlew :app:recordRoborazziDebug`, and CI uploads a fresh set on every run.

## Install

Every push builds a debug APK in GitHub Actions: open the latest **android** workflow run and download `smarthommy-debug-apk`. Install it on your phone (allow "install unknown apps" for your browser or file manager), or with `adb install app-debug.apk`.

## Sign in

1. Deploy the server ([deploy/README.md](../deploy/README.md)), so it runs at e.g. `https://home.example.com`.
2. Open the app and enter that address, plus `ADMIN_USERNAME` and the password you hashed into `ADMIN_PASSWORD_HASH`.
3. If you have no devices yet, go to **Integrations → Tuya Cloud** and enter the Access ID, Access Secret and data center from your Tuya IoT project ([backend/README.md](../backend/README.md#connect-tuya)).

You only sign in once. The app keeps a rotating refresh token, encrypted with an Android Keystore key, and gets short-lived access tokens with it. **Sign out** in Settings revokes it on the server.

For a server on your computer during development: debug builds allow plain `http://`, and the emulator reaches your computer at `http://10.0.2.2:8080`.

## What's in it

| Screen | What it does |
|---|---|
| Home | Greeting, live connection badge, inside temperature / humidity / power now, room filter, device tiles with quick on/off |
| Device | Controls generated from the device's capabilities: power, brightness pill, white presets + slider, colours, thermostat dial and modes, blinds position, lock state, sensor readings; for speakers, what's playing with play / pause / stop, volume and mute, and an Announce box that speaks what you type. The menu renames the device, picks or creates its room, and marks favourites |
| Automations | Automations with their WHEN / THEN, last and next run, problems and an on/off switch; scenes as tiles you tap to run. The automation editor picks a trigger (time and days, sunrise/sunset with an offset, a device state held for some minutes, or the first person getting home / the last one leaving), optional conditions (time window, days, dark/light, someone home / nobody home, device state) and steps (control a device, run a scene, wait, send a notification, announce on speakers), and shows recent runs. The scene editor picks devices and what each should do |
| Integrations | Connected integrations with status, device count, last sync and instant-update state, plus Sync / Settings / Remove. The connect form is generated from the JSON Schema each integration publishes, so a new backend integration shows up here without an app update |
| Settings | Rooms, home time zone and location (for schedules and sunrise/sunset; search a town or type coordinates), widget & tiles, Google Assistant, notifications, arrive & leave, server, account, live-update status, sign out, version |
| Rooms | Rooms in Home-tab order with their device counts; move one up or down, or open it to rename it, pick an icon, tick the devices in it (devices from another room move over) or delete it |
| Notifications | Whether push notifications are on for this phone (with the permission prompt or a link to the system settings), Send a test, and the phones that get them, with a way to remove an old one. Firebase starts with settings from your server, so nothing Firebase-specific is built into the app |
| Arrive & leave | Turns this phone on for arrive / leave automations, with the location prompts (Android asks for "while using the app" first, then "all the time" on a separate screen). Shows whether you're home or away and every phone that reports, with a way to remove an old one. Android geofencing watches a 150 m circle around the home location from Settings; the phone only sends "home" or "away" to your server, never where it is. The circle is put back after a reboot, an app update or location being switched off and on |
| Widget & tiles | Three Quick Settings tiles (SmartHommy 1–3), each set to switch a device or run a scene, with an Add button on Android 13+. The tile shows the device's name and On / Off and flips at once when tapped. And the home-screen widget: up to six favourite devices (or the first switchable ones) with their state; tap one to switch it, or the refresh button. Both read the home saved on the phone, so they draw instantly, and work with the app closed. The widget fetches fresh states every 30 minutes if they're older than 15 |
| Google Assistant | Whether Google is linked (and when it was last used), whether instant updates and unlocking by voice are on, Sync now / Unlink, and a switch per device and scene for what Google sees. Before linking, it walks through setup and shows the addresses to paste into Google's console, with copy buttons |

Changes show up immediately: commands are applied optimistically and confirmed (or rolled back with a message) by the server's reply. While the app is open, a WebSocket streams device, integration and automation-run changes. It disconnects in the background and catches up with a refresh when it reconnects.

The last home the server confirmed (rooms, devices and their states) is kept in a file in the app's private storage, written after each load and when the app goes to the background. The app opens straight onto it, and if the server can't be reached the Home tab keeps showing it with a "Can't reach your server · as of 18:52" banner and a Retry button. Signing out deletes it.

## Develop

Requirements: JDK 21 and an Android SDK with platform `android-37.2` (Android Studio installs it on first sync).

```bash
cd android
./gradlew :app:assembleDebug            # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest        # unit tests + screen rendering (Robolectric)
./gradlew :app:recordRoborazziDebug     # also save screen captures to docs/screenshots
```

Layout (`app/src/main/java/com/smarthommy/app`):

```
AppContainer.kt         manual dependency wiring (one per process)
SmartHommyApp.kt        session restore; live updates only while visible
MainActivity.kt         sign-in gate, bottom navigation, routes
data/model/             API models; capabilities mirror backend/src/core/model.ts
data/session/           sign-in, token refresh, Keystore-encrypted storage
data/network/           Retrofit API with auto-refresh, WebSocket live updates
data/*Repository.kt     state for Home and Integrations, optimistic commands, live events
ui/                     Compose screens: home, device, integrations, login, settings, theme
```

Adding a capability: add it to `data/model/Models.kt` (and `CapabilitySerializer`), the command to `Commands.kt` with its optimistic rule, and a control in `ui/device/DeviceScreen.kt`. Older app versions show unknown capabilities as "can't control yet" instead of failing.
