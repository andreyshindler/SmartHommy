# SmartHommy backend

TypeScript (Node 22, Fastify) server that connects to your smart-home clouds and gives the
Android app one REST and WebSocket API. Single home, single user.

```
src/
  core/            device model (capabilities and commands), event bus, crypto, colour helpers
  db/              Postgres access (pg in production, embedded PGlite for dev/tests), migrations runner
  integrations/
    types.ts       the plugin contract every integration implements
    registry.ts    list of built-in integrations
    tuya/          Tuya Cloud: signed API client, data-point ⇄ capability mapping, polling
  services/        devices and rooms, integration lifecycle, auth
  routes/          REST endpoints and the WebSocket
migrations/        SQL migrations, applied automatically at startup
test/              unit tests and end-to-end API tests against a fake Tuya cloud
```

## Run locally

No database to install: local dev uses embedded Postgres stored in `./data/db`.

```bash
cd backend
npm install
cp .env.example .env
npm run gen-secrets      # paste JWT_SECRET and SECRETS_KEY into .env
npm run hash-password    # paste ADMIN_PASSWORD_HASH into .env
npm run dev              # loads .env, restarts on change → http://localhost:8080
```

```bash
npm test                 # all tests (embedded Postgres)
TEST_DATABASE_URL=postgres://user@localhost:5432/db npx vitest run test/api.test.ts   # against real Postgres (wipes that DB's public schema)
npm run typecheck
npm run build && npm start
```

## Connect Tuya

1. Sign in at the **Tuya Developer Platform** (platform.tuya.com) with a developer account. This is separate from your Smart Life login.
2. **Cloud → Development → Create Cloud Project.** Choose the *Smart Home* industry and development method. Pick the **data center your Smart Life / Tuya Smart app account uses**; if it doesn't match, no devices appear.
3. Under the project's **Service API**, make sure *IoT Core* and *Authorization Token Management* are subscribed. The free IoT Core plan has to be renewed from the console from time to time. When it lapses, API calls fail.
4. **For instant updates:** open the project's **Message Service** tab and turn it on, and make sure the *Device Status Notification* service is subscribed. SmartHommy listens on the **production** channel by default. If your project only sends to the test channel, set `"messageEnvironment": "test"` when connecting.
5. **Devices → Link Tuya App Account → Add App Account.** Scan the QR code with the Smart Life app (Me → scan icon). Your devices appear in the project.
6. From the project **Overview**, copy the **Access ID / Client ID** and **Access Secret / Client Secret**.
7. Connect from the app, or with curl:

```bash
TOKEN=$(curl -s -X POST https://home.example.com/api/v1/auth/login \
  -H 'content-type: application/json' -d '{"username":"admin","password":"…"}' | jq -r .accessToken)

curl -X POST https://home.example.com/api/v1/integrations/tuya/connect \
  -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d '{"accessId":"…","accessSecret":"…","region":"eu"}'
```

| Data center in the Tuya console | `region` |
|---|---|
| Central Europe | `eu` |
| Western Europe | `eu-west` |
| Western America | `us` |
| Eastern America | `us-east` |
| China | `cn` |
| India | `in` |

The connect call checks the credentials (by listing your devices) before it saves anything. The secret is stored encrypted with `SECRETS_KEY` and is never returned by the API.

**How state stays fresh**

- **Instant updates (default):** SmartHommy keeps a connection open to Tuya's message service. Changes made in the Smart Life app, by a wall switch, or by the device itself reach SmartHommy and your phone within about a second. Online/offline changes arrive the same way. Renaming, adding or removing a device in Smart Life triggers an automatic re-import.
- **Safety net:** while instant updates are connected, SmartHommy still re-reads everything every 15 minutes to catch anything missed. It also re-reads right after every reconnect. This uses far fewer API calls than polling.
- **Fallback:** if the message service can't be reached (not enabled, network problem), SmartHommy polls every `pollIntervalSeconds` (default 60) and retries the connection in the background with increasing delays, up to one minute. Tuya cloud plans have API-call quotas, so keep this interval modest.
- `GET /api/v1/integrations` shows which mode is active: `health.details.realtime` is `connected`, `connecting`, `disconnected` or `disabled`. When it isn't connected, `realtimeError` gives the reason, for example *"Is Message Service enabled for this cloud project?"*.

Connect options: `accessId`, `accessSecret`, `region` (required); `realtime` (default `true`), `pollIntervalSeconds` (default `60`), `messageEnvironment` (`production` or `test`, default `production`).

**Supported so far:** lights (on/off, brightness, white temperature, colour, white/colour modes), plugs and switches (including power metering), curtains and blinds (position, open/stop/close), thermostats (target temperature, heat/off), and sensors (temperature, humidity, PM2.5, motion, door contact, battery). Locks are imported but cannot be controlled yet, because Tuya's cloud lock control needs a separate password-ticket API. Multi-gang switches only expose their first channel for now.

## API (v1)

All endpoints except `/health` and `/auth/*` need `Authorization: Bearer <accessToken>`.
Access tokens last 15 minutes. Refresh tokens last 30 days, can be used once, and are replaced on every refresh.

| Method & path | Purpose |
|---|---|
| `POST /api/v1/auth/login` `{username, password}` | → `{accessToken, refreshToken}` (rate-limited) |
| `POST /api/v1/auth/refresh` `{refreshToken}` | → new pair |
| `POST /api/v1/auth/logout` `{refreshToken}` | revoke |
| `GET /api/v1/home` | summary (temperature, humidity, power), rooms, devices, integration status. Everything the dashboard needs |
| `GET /api/v1/devices?room=<id>` | devices |
| `GET /api/v1/devices/:id` | one device |
| `PATCH /api/v1/devices/:id` `{name?, roomId?, favourite?}` | rename (`null` restores the vendor name), move, favourite |
| `POST /api/v1/devices/:id/commands` | e.g. `{"capability":"Brightness","params":{"brightness":40}}` → updated device. If the device itself refuses or can't be reached, 502 with the reason |
| `POST /api/v1/devices/announce` `{deviceIds, message, volume?}` | speak a message on one or more speakers (up to 300 characters; `volume` 0–100 just for the announcement) → 204, or 502 with what went wrong |
| `GET/POST /api/v1/rooms`, `PATCH/DELETE /api/v1/rooms/:id` | rooms (new ones go last; deleting one leaves its devices without a room) |
| `PUT /api/v1/rooms/order` `{ids}` | put the rooms in this order (every room, once each) |
| `GET /api/v1/integrations` | connected integrations (secrets masked), with live `health` (e.g. whether instant updates are connected) |
| `GET /api/v1/integrations/available` | plugins and the JSON Schema for each one's connect form |
| `POST /api/v1/integrations/:id/connect` | connect, or update credentials |
| `POST /api/v1/integrations/:id/sync` | re-import devices now |
| `DELETE /api/v1/integrations/:id` | disconnect and remove its devices |
| `GET/POST /api/v1/scenes`, `PATCH/DELETE /api/v1/scenes/:id` | scenes: a name, an optional icon and device commands (see below). A scene used by an automation can't be deleted |
| `POST /api/v1/scenes/:id/run` | run it now → `{sceneId, ok, results: [{deviceId, ok, error?}]}` |
| `GET/POST /api/v1/automations`, `GET/PATCH/DELETE /api/v1/automations/:id` | automations, each with its `nextRunAt` and any `problems` (e.g. no home location for a sunset trigger) |
| `POST /api/v1/automations/:id/run` | run its actions now, without waiting for the trigger → the run |
| `GET /api/v1/automations/:id/runs` | the last 50 runs, newest first, with each step's result |
| `GET/PATCH /api/v1/settings` `{timeZone?, latitude?, longitude?}` | home time zone (schedules) and location (sunrise/sunset). Defaults to the `TZ` environment variable, then the server's zone |
| `GET /api/v1/google` | Google link: whether it's configured and linked, the URLs to enter in Google's console, whether instant updates and unlocking by voice are on, hidden devices and scenes, devices Google can't use |
| `PATCH /api/v1/google` `{hiddenDeviceIds?, hiddenSceneIds?}` | choose what Google sees (Google re-reads the list) |
| `POST /api/v1/google/sync` | ask Google to re-read the device list now |
| `DELETE /api/v1/google/link` | unlink Google |
| `GET/POST /oauth/authorize`, `POST /oauth/token`, `POST /google/fulfillment` | called by Google, not the app (see "Google Assistant") |
| `GET /api/v1/push` | whether push notifications are set up, the app's Firebase settings, the phones that get them |
| `POST /api/v1/push/devices` `{token, name}`, `POST /api/v1/push/devices/unregister` `{token}`, `DELETE /api/v1/push/devices/:id` | a phone turns notifications on or off; remove another phone |
| `POST /api/v1/push/test` | send a test notification to every phone |
| `GET /api/v1/presence` | who's home: `anyoneHome` (null while no phone reports) and each phone |
| `PUT /api/v1/presence/phones/:id` `{name, home}`, `DELETE /api/v1/presence/phones/:id` | a phone (its own UUID) reports arriving or leaving; stop counting a phone |
| `GET /api/v1/bridge` (WebSocket) | the home bridge connects here with `Authorization: Bearer <bridge token>` (see "Home bridge & Google Cast speakers") |
| `GET /api/v1/ws` (WebSocket) | live events: `device.state`, `device.added`, `device.updated`, `device.removed`, `rooms.changed`, `presence.changed`, `integration.status`, `scene.ran`, `automation.ran` |

Commands per capability:

```jsonc
{"capability":"OnOff","params":{"on":true}}
{"capability":"Brightness","params":{"brightness":0-100}}
{"capability":"ColorTemperature","params":{"kelvin":2700-6500}}
{"capability":"ColorRgb","params":{"hex":"#FF7A59"}}
{"capability":"Thermostat","params":{"target":21.5,"mode":"heat"|"off"}}
{"capability":"OpenClose","params":{"percent":0-100}}   // or {"action":"open"|"close"|"stop"}
{"capability":"Lock","params":{"locked":true}}
{"capability":"Volume","params":{"level":0-100}}          // or {"muted":true}; raising the level unmutes
{"capability":"Media","params":{"action":"play"|"pause"|"stop"}}
```

## Scenes and automations

A scene sets several devices at once. Different devices change in parallel; several commands for the same device run in order:

```json
{"name": "Movie night", "icon": "film", "actions": [
  {"deviceId": "<uuid>", "command": {"capability": "Brightness", "params": {"brightness": 20}}},
  {"deviceId": "<uuid>", "command": {"capability": "OpenClose", "params": {"percent": 0}}}
]}
```

An automation has one trigger, optional conditions (all must hold) and actions that run in order:

```jsonc
{
  "name": "Hall light at night",
  "enabled": true,
  "trigger": {"type": "device", "deviceId": "<uuid>", "attribute": "motion", "op": "eq", "value": true, "forMinutes": 0},
  //  or {"type": "time", "at": "07:00", "days": [1,2,3,4,5]}            days: 0 = Sunday … 6 = Saturday; omit for every day
  //  or {"type": "sun", "event": "sunset", "offsetMinutes": -15, "days": [...]}
  //  or {"type": "presence", "event": "arrive"}                         first person home; "leave": last person out
  "conditions": [
    {"type": "sun", "is": "down"},
    {"type": "time", "after": "22:00", "before": "06:00"}           // wraps past midnight
    //  {"type": "days", "days": [0,6]}
    //  {"type": "state", "deviceId": "<uuid>", "attribute": "ambient", "op": "lt", "value": 18}
    //  {"type": "presence", "is": "away"}                            nobody home ("home": someone is)
  ],
  "actions": [
    {"type": "device", "deviceId": "<uuid>", "command": {"capability": "Brightness", "params": {"brightness": 30}}},
    {"type": "delay", "seconds": 300},
    {"type": "scene", "sceneId": "<uuid>"},
    {"type": "notify", "title": "Hall", "message": "Someone's in the hall"},  // push notification; title defaults to the name
    {"type": "announce", "deviceIds": ["<uuid>"], "message": "Someone's in the hall", "volume": 60}  // speak on speakers; volume optional
  ]
}
```

Attributes for device triggers and state conditions: `on`, `brightness`, `kelvin`, `position`, `locked`, `mode`, `target`, `ambient`, `online`, and the sensor kinds `temperature` (falls back to a thermostat's `ambient`), `humidity`, `pm25`, `power`, `motion`, `contact`, `battery`. `op` is `eq`, `ne`, `gt` or `lt`.

**Arrive and leave** come from the phones: the app watches a circle around the home location (Android geofencing) and reports crossing it to `PUT /presence/phones/:id`. "Arrive" runs when the first person gets home, "leave" when the last one goes. Neither runs when presence first becomes known, nor when a phone is removed. Presence conditions don't hold while no phone reports.

A device trigger fires when the device changes *into* the matching state (with `forMinutes`, once it has stayed there that long), not on every report while it matches. Sunrise and sunset need the home location (`PATCH /settings`). An automation that has run 20 times in the last 10 minutes is skipped (and the skip logged once) until older runs age out, so one whose actions trigger it again can't loop.

## Home bridge & Google Cast speakers

Google doesn't offer a cloud API for Nest speakers, but every Google / Nest speaker, Nest Hub and Chromecast speaks Google Cast on your home network. The **home bridge** (`../bridge/`) is a small service for a Raspberry Pi (or any always-on computer) at home: it finds the speakers on the LAN, controls them, and keeps one outgoing WebSocket open to this server, so nothing at home is exposed to the internet and no port forwarding is needed.

1. On the Pi, follow `bridge/README.md` (`docker compose up -d --build`). The first start prints a **bridge token**.
2. In the app, **Integrations → Add → Google Cast speakers**, paste the token. The server waits a few seconds for the bridge to connect and imports the speakers it found (speaker groups too).

Speakers get `Volume` and `Media` capabilities: volume and mute, play / pause / stop, and what's playing. **Announcements** (`POST /devices/announce`, or an automation's announce step) turn the text into speech, play it on each speaker at once and put the volume back afterwards. An announcement interrupts whatever the speaker was playing; it doesn't resume it.

While the bridge is disconnected its speakers show as offline and commands return 502. The bridge reconnects by itself; `GET /integrations` shows whether it's connected under `health`.

## Google Assistant

With this set up, "Hey Google, turn on the floor lamp", "set the bedroom to 21 degrees" or "activate Movie night" work, and your devices and scenes appear in the Google Home app. That covers everything SmartHommy controls, Tuya devices included. SmartHommy is the sign-in server Google links to (OAuth 2.0) and answers Google's smart-home requests at `/google/fulfillment`.

Your project stays in test mode, available only to your Google account, so there is nothing to publish or have reviewed. Google renames console pages from time to time, so the labels below may differ slightly.

1. **Client ID and secret.** Run `npm run gen-secrets` and copy the `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` lines into `deploy/.env`. You make these up; Google just needs the same values.
2. **Google Cloud project.** In the [Google Cloud console](https://console.cloud.google.com), create a project and put its *project ID* (not the name or number) in `GOOGLE_PROJECT_ID`.
3. **Smart home integration.** In the [Google Home Developer Console](https://console.home.google.com), create a project for that Cloud project and add a **cloud-to-cloud** integration:
   - Fulfillment URL: `https://home.example.com/google/fulfillment`
   - OAuth client ID / secret: the two values from step 1
   - Authorization URL: `https://home.example.com/oauth/authorize`
   - Token URL: `https://home.example.com/oauth/token`
   - Pick the device types you have (lights, outlets, switches, thermostats, blinds, locks, sensors, scenes).

   The SmartHommy app shows these URLs for your server under **Settings → Google Assistant**.
4. **Instant updates (recommended).** In the Cloud console, enable the **HomeGraph API**, create a **service account** and a **JSON key** for it, and put the key in `.env` base64-encoded: `GOOGLE_SERVICE_ACCOUNT_JSON=$(base64 -w0 key.json)`. With it, changes from switches, other apps and automations show up in Google Home at once, and new or renamed devices reach Google without re-linking. Without it, Google asks for state when it needs it.
5. **Locks (optional).** Google can always lock. To also unlock by voice, set `GOOGLE_UNLOCK_PIN` to 4–12 digits; Google asks you to say it first.
6. **Restart and link.** `docker compose up -d`, then in the Google Home app: **+ → Set up device → Works with Google**, find your integration (it has a `[test]` prefix) and sign in with your SmartHommy username and password.

To unlink, remove it in the Google Home app, or use **Unlink** in the SmartHommy app. Choose which devices and scenes Google sees in the app too; hidden ones disappear from Google and can't be controlled through it.

What Google can do with each device:

| SmartHommy | Google |
|---|---|
| Light, switch, plug, fan, purifier, speaker | On/off (type follows the device kind) |
| Brightness, white temperature, colour | Brightness, ColorSetting |
| Thermostat | TemperatureSetting: target, mode (`off`/`heat`/`cool`/`auto` as the device supports), room temperature; "turn off" sets mode off |
| Blinds | OpenClose with any percentage |
| Lock | LockUnlock (unlocking needs the PIN) |
| Temperature, humidity, PM2.5 sensors | Read-only TemperatureControl, HumiditySetting, SensorState; a door/window sensor reads as open/closed |
| Scene | Scene ("activate …") |

Not exposed: cameras, motion sensors, power and battery readings.

## Push notifications

Automations can send a notification to your phone ("The front door is still open", "Washing machine finished"). Notifications go through Firebase Cloud Messaging (FCM), Google's free push service for Android. The app picks up its Firebase settings from your server, so you don't rebuild it. As with Google Assistant, console labels may differ slightly.

1. **Firebase project.** In the [Firebase console](https://console.firebase.google.com), add Firebase to a Google Cloud project. The one you use for Google Assistant is fine.
2. **Android app.** In the project settings, add an Android app with package name `com.smarthommy.app` and download its `google-services.json`. Put it in `deploy/.env` base64-encoded: `FIREBASE_CONFIG_JSON=$(base64 -w0 google-services.json)`. Its values are public app identifiers, not secrets.
3. **Permission to send.** Make sure the **Firebase Cloud Messaging API (V1)** is enabled. Sending uses a service account with the **Firebase Cloud Messaging API Admin** role:
   - If you set `GOOGLE_SERVICE_ACCOUNT_JSON` for Google Assistant in the same project, give that service account the role in **IAM**, and you're done.
   - Otherwise create a service account with the role, make a JSON key and set `FIREBASE_SERVICE_ACCOUNT_JSON=$(base64 -w0 key.json)`.
4. **Restart and allow.** `docker compose up -d`, then in the app: **Settings → Notifications**, allow notifications and tap **Send a test**.

Each phone registers itself when the app starts; a phone that uninstalls the app is forgotten the next time something is sent. In an automation, add a **Notify** step; its title defaults to the automation's name.

## Adding an integration

Implement `IntegrationDefinition` (see `src/integrations/types.ts`) in `src/integrations/<name>/`:
a config schema, `discover()` returning canonical devices, `execute()` for commands, and
`start()`/`stop()` for polling or a push connection that calls `ctx.reportState()`. Then add it to
`src/integrations/registry.ts`. `src/integrations/tuya/` is the reference implementation, and
`test/fakeTuyaCloud.ts` shows how to test against a fake vendor API.
