# SmartHommy: Product & Architecture Plan

An Android app for controlling a smart home, backed by a self-hosted server on a VPS.
It starts with **Tuya** and **Google Home**, and any other platform can be added later as a plugin.

UI mockups: https://claude.ai/artifact/WfgKjS1wycbxo6tmcR91v3
(Home dashboard, Light control, Climate, Integrations, Automations)

---

## 1. Goals

| Goal | What it means |
|---|---|
| One home, many ecosystems | Tuya, Google and future integrations all map to **one device model**, so the app never needs to know which vendor a device comes from. |
| Self-hosted | Everything (API, automations, credentials) runs on your own VPS in Docker. |
| Pluggable | A new integration is a backend plugin. The app picks it up without an update. |
| Real-time | State changes reach the app in under about a second over WebSocket. |
| Ready to grow | Energy, cameras, voice, widgets, multi-user and a web dashboard can be added without a rewrite. |

---

## 2. High-level architecture

```
┌──────────────────────┐        HTTPS / WSS         ┌────────────────────────────── VPS (Docker Compose) ──────────────────────────────┐
│  Android app          │ ─────────────────────────▶ │  Caddy (TLS, reverse proxy)                                                       │
│  Kotlin + Compose     │ ◀───── live updates ────── │     │                                                                             │
│  (later: web UI)      │                            │     ▼                                                                             │
└──────────────────────┘                             │  API service ──── REST + WebSocket, auth, OAuth server for Google               │
                                                     │     │                                                                             │
        Google Assistant / Home ─── fulfillment ───▶ │     ├── Device registry (canonical devices, rooms, state)                        │
                                                     │     ├── Automation engine (triggers → conditions → actions, scheduler)          │
                                                     │     └── Event bus (in-process; Redis/NATS later if needed)                       │
                                                     │            │                                                                      │
                                                     │  Integration workers (one per plugin)                                            │
                                                     │     ├── tuya        ──▶ Tuya Cloud OpenAPI + message queue                       │
                                                     │     ├── google      ──▶ HomeGraph (Report State) / SDM API (Nest)                │
                                                     │     └── <future>    ──▶ MQTT, Home Assistant, Matter, Shelly, Hue …              │
                                                     │                                                                                   │
                                                     │  PostgreSQL (config, devices, history, audit log)                                │
                                                     └───────────────────────────────────────────────────────────────────────────────────┘
```

### Recommended stack

| Layer | Choice | Why |
|---|---|---|
| Android app | **Kotlin, Jetpack Compose, Material 3**, Hilt, Retrofit/OkHttp (REST and WebSocket), Room (offline cache), DataStore | Native, modern, and supports widgets, quick-settings tiles and Wear OS later |
| Backend | **TypeScript on Node.js (Fastify or NestJS)** | Strong typing for the plugin contract; types can be shared with a future web UI |
| | *Alternative: Kotlin + Ktor* | One language for app and server |
| Database | **PostgreSQL** (TimescaleDB extension later for sensor and energy history) | |
| Event bus | **In-process** event bus (single process, single home) | Redis or NATS only if it ever needs several processes |
| Edge | **Caddy** | Automatic HTTPS with Let's Encrypt |
| Deploy | **Docker Compose** on the VPS (Caddy + API + Postgres), CI on GitHub Actions | |
| Web dashboard (phase 3) | React + Vite, using the same API | |

---

## 3. The core idea: one canonical device model

Every integration translates its vendor devices into the same shape.
The **capabilities** deliberately match Google's smart-home *traits*, which makes Google fulfillment almost free.

```ts
type Capability =
  | { type: 'OnOff';            state: { on: boolean } }
  | { type: 'Brightness';       state: { brightness: number } }          // 0–100
  | { type: 'ColorTemperature'; state: { kelvin: number }, range: [number, number] }
  | { type: 'ColorRgb';         state: { hex: string } }
  | { type: 'Thermostat';       state: { mode: 'heat'|'cool'|'auto'|'off'; target: number; ambient: number } }
  | { type: 'OpenClose';        state: { percent: number } }             // blinds, curtains
  | { type: 'Lock';             state: { locked: boolean } }
  | { type: 'Sensor';           state: { kind: 'temperature'|'humidity'|'pm25'|'power'|'motion'|'contact'; value: number|boolean } }
  | { type: 'Camera';           state: { streamUrl?: string } };

interface Device {
  id: string;                 // our UUID
  integrationId: string;      // 'tuya' | 'google' | …
  externalId: string;         // vendor's ID
  name: string;
  roomId?: string;
  kind: 'light'|'switch'|'plug'|'thermostat'|'lock'|'blinds'|'sensor'|'camera'|'speaker'|'purifier';
  capabilities: Capability[];
  online: boolean;
  updatedAt: string;
}

type Command = { deviceId: string; capability: Capability['type']; params: Record<string, unknown> };
```

### Integration plugin contract

```ts
interface Integration {
  id: string;                                 // 'tuya'
  displayName: string;                        // 'Tuya Cloud'
  configSchema: JSONSchema;                   // the app builds the "connect" form from this
  authFlow?: 'credentials' | 'oauth2';

  setup(config: unknown, ctx: IntegrationContext): Promise<void>;
  discover(): Promise<Device[]>;              // full sync
  execute(cmd: Command): Promise<void>;       // control a device
  subscribe(onChange: (deviceId: string, patch: Partial<Device>) => void): Unsubscribe;   // push or poll
  health(): Promise<{ ok: boolean; message?: string }>;
  teardown(): Promise<void>;
}
```

Adding a new platform (Home Assistant, MQTT, Shelly, Hue, Matter…) means implementing this interface in `backend/src/integrations/<name>/`.
The **Integrations** screen lists whatever the backend reports through `GET /integrations/available`.

---

## 4. Integrations: how each one works

### 4.1 Tuya (phase 1)
- Create a **Cloud project** on the Tuya IoT Platform and link your *Smart Life / Tuya Smart* app account to it. This gives an Access ID, an Access Secret and a data-center region.
- **Control:** Tuya Cloud OpenAPI (signed HTTPS requests). Device commands are sent as *data points*, for example `switch_led`, `bright_value_v2` or `temp_value_v2`.
- **Real-time state:** Tuya's cloud **message service** (Pulsar, consumed over its WebSocket API) delivers changes made in other apps or by physical switches instantly. SmartHommy polls every 15 minutes as a safety net, and falls back to normal polling if the connection is down.
- **Mapping:** a per-category table converts Tuya *category + data points* into canonical capabilities (`dj` light → OnOff/Brightness/ColorTemperature/ColorRgb, `cz` plug → OnOff + power Sensor, and so on).
- Note: Tuya *local* (LAN) control isn't possible from a VPS because the server isn't on your home network. It could come later through an optional small **home agent** (see section 9).

### 4.2 Google (phase 2): two separate directions

**A. Control SmartHommy devices *from* Google Assistant / Google Home ("Hey Google, turn on the ceiling light")**
- Build a **Cloud-to-cloud smart home integration** in the Google Home Developer Console.
- The backend becomes an **OAuth 2.0 provider** for account linking, and exposes one fulfillment endpoint that handles the `SYNC`, `QUERY`, `EXECUTE` and `DISCONNECT` intents.
- Use the **HomeGraph API** for *Report State* (pushing changes) and *Request Sync* (after devices are added).
- Because the canonical model mirrors Google traits, this is mostly a thin translation layer. It exposes **all** devices, including Tuya ones, to Google.

**B. Control Google / Nest devices *from* SmartHommy**
- **Nest speakers, Nest Hubs and Chromecasts** (built): Google has no cloud API for them, so a small **home bridge** on a Raspberry Pi talks Google Cast to them on the LAN and connects out to the VPS over a WebSocket. It handles volume, playback and spoken announcements.
- **Nest devices** (thermostats, cameras, doorbells): use the **Smart Device Management (SDM) API**. It requires registering for Google's Device Access program, which has a one-time fee, and uses Pub/Sub for events.
- **Other devices in your Google Home** (Matter and third-party): Google's **Home APIs for Android** let an Android app control devices in the user's Google Home **from the phone**. These calls run on the device rather than on the VPS, so the app needs a small "on-device integration" bridge that reports state back to the backend.
- Confirm current availability and terms for both before you build, because Google changes these programs often.

### 4.3 Future integrations (examples)
Home Assistant (REST/WebSocket API), MQTT / Zigbee2MQTT, Shelly, Philips Hue, Matter (through a home agent), Sonoff/eWeLink, weather and sun-time providers for automations.

> **Shortcut worth considering:** Home Assistant could run as one "integration" behind SmartHommy and give you 2,000+ integrations at once. SmartHommy would stay your own app, UX and automation layer.

---

## 5. Backend API (first cut)

```
POST   /auth/login                 → access + refresh token
POST   /auth/refresh
GET    /home                       → rooms, summary (temp, humidity, energy)
GET    /devices?room=…             → canonical devices
GET    /devices/:id
POST   /devices/:id/commands       → { capability, params }
PATCH  /devices/:id                → rename, move room, favourite
GET    /rooms   POST /rooms   PATCH /rooms/:id
GET    /scenes  POST /scenes  PATCH|DELETE /scenes/:id  POST /scenes/:id/run
GET    /automations  POST /automations  GET|PATCH|DELETE /automations/:id
POST   /automations/:id/run        GET /automations/:id/runs
GET    /settings  PATCH /settings  → home time zone + location (for sunrise/sunset)
GET    /integrations               → connected, with health
GET    /integrations/available     → plugins + configSchema
POST   /integrations/:id/connect   → credentials or start OAuth
POST   /integrations/:id/sync
DELETE /integrations/:id
GET    /history/:deviceId?metric=…&from=…&to=…
WS     /ws                         → device.state, device.added, scene.ran, automation.ran, integration.status
POST   /google/fulfillment         → Google smart home intents
GET    /oauth/authorize, POST /oauth/token   → account linking for Google
```

### Database tables (PostgreSQL)
`users`, `homes`, `rooms`, `integrations` (type, encrypted config, status), `devices`, `device_state` (latest), `state_history` (time series), `scenes`, `scene_actions`, `automations` (JSON trigger/condition/action), `automation_runs`, `oauth_clients`, `oauth_tokens`, `audit_log`.

### Automation engine
- **Triggers:** device state change (optionally held for N minutes), time of day + week days, sunrise/sunset with an offset. *Later:* geofence (reported by the app), webhook.
- **Conditions:** device state, time window (can wrap midnight), week days, sun up/down. *Later:* someone home or away.
- **Actions:** device commands, run a scene, delay. *Later:* notification (FCM push), webhook.
- Stored as JSON in Postgres and run in the API process: a once-a-minute tick for schedules and "held for" triggers, and the event bus for device changes. Device triggers fire on the change *into* the matching state, not on every report while it matches. Sunrise and sunset are computed locally (NOAA formulas) from the home's location; times follow the home's time zone, DST included. A loop guard pauses an automation that runs 20 times in 10 minutes, and the last 50 runs of each are kept.

---

## 6. Android app

| Area | Plan |
|---|---|
| Architecture | MVVM + unidirectional data flow, modules `:app`, `:core:network`, `:core:data`, `:core:designsystem`, `:feature:home`, `:feature:device`, `:feature:automations`, `:feature:integrations` |
| Screens (mocked) | Home dashboard, device detail (light, climate, …), Automations & Scenes, Integrations, then Settings, Rooms editor, Energy |
| Device detail | **Rendered from capabilities**: a device with Brightness gets the slider, one with Thermostat gets the dial. New device types need no new screen. |
| Real-time | One WebSocket in a foreground-aware repository; Room cache means the app opens instantly and works offline (read-only). |
| Notifications | Firebase Cloud Messaging, sent by the backend |
| Android extras (later) | Home-screen widgets (Glance), Quick Settings tiles, the Android device-controls panel (`ControlsProviderService`), Wear OS |
| Security | Server URL + login; tokens in EncryptedSharedPreferences / Keystore; optional biometric lock for locks and doors |

Design language (from the mockups): dark ground `#0D1015`, surfaces `#161A21` / `#1E232C`, amber accent `#F7B538` for "on" and actions, blue `#5B9BFF` for climate, Space Grotesk headings, Inter body text, large rounded tiles with toggles that are easy to hit.

---

## 7. Security checklist
- HTTPS only (Caddy), HSTS, and a firewall that opens only ports 80 and 443.
- Argon2 password hashing, short-lived JWT plus rotating refresh tokens, rate-limited login.
- Integration secrets (Tuya keys, Google tokens) **encrypted at rest** with a key from an environment variable or a secrets file, never stored in plain text.
- Verify the Google fulfillment requests' bearer tokens; keep the OAuth server scopes minimal.
- Audit log for every command (who, what, when, from where).
- Nightly `pg_dump` backups to off-VPS storage.

---

## 8. Deployment on the VPS

```
smarthommy/
├── docker-compose.yml   # caddy, api, worker, postgres, redis
├── Caddyfile            # home.example.com → api:8080
└── .env                 # DB password, encryption key, JWT secret (not committed)
```
- 1 vCPU / 1–2 GB RAM is enough to start.
- CI: GitHub Actions builds the backend image and the Android APK/AAB. Deploying is `docker compose pull && up -d`.

---

## 9. Roadmap

| Phase | Scope |
|---|---|
| **0. Foundations** | Repo layout (`backend/`, `android/`, `docs/`), Docker Compose, auth, canonical model, WebSocket |
| **1. Tuya MVP** | Tuya plugin (discover, control, live state), Home dashboard, rooms, device detail for lights, plugs and climate |
| **2. Google** | **Voice control first:** Google Assistant fulfillment + OAuth account linking + Report State (scenes too). Then Nest through SDM; evaluate Home APIs for Android |
| **3. Automations & scenes** | Engine, scheduler, sunrise/sunset, geofence, push notifications, Automations UI |
| **4. Polish & reach** | Widgets, Quick Settings tiles, device-controls panel, web dashboard, multi-user / roles |
| **5. Grow** | Energy dashboard (TimescaleDB), cameras (WebRTC/HLS), more plugins (Home Assistant, MQTT, Shelly, Hue), optional **home agent** (small Docker container on a Raspberry Pi at home that connects out to the VPS for LAN/Matter/Zigbee control), Wear OS, AI natural-language commands |

---

## 10. Decisions

| Decision | Choice |
|---|---|
| Backend language | **TypeScript** (Node 22, Fastify) |
| Users | **Single user** (one admin account configured in the environment) |
| First integration | **Tuya** |
| Android structure | **One `:app` module, manual DI** (an `AppContainer`) while it's a one-person app; split into modules and add Hilt/Room when features or the offline cache need them |
| Local control / home agent | Open: decide before phase 5 |
| Google order | **Voice control first**: "Hey Google" and the Google Home app control SmartHommy devices (4.2 A: cloud-to-cloud fulfillment, OAuth account linking, Report State). That covers every device, Tuya included, for one piece of work. Controlling Google / Nest devices *from* SmartHommy (4.2 B) follows |
| Automations before Google | Scenes and automations (phase 3) are built before phase 2, so voice control can run scenes from the start |

## 11. Progress

- [x] Phase 0: backend foundations: device model, plugin contract, Postgres + migrations, single-user JWT auth with rotating refresh tokens, encrypted integration secrets, REST + WebSocket, Docker Compose + Caddy, CI
- [x] Phase 1 (backend): Tuya plugin: signed OpenAPI client, device import with specs, light/plug/switch/curtain/thermostat/sensor mapping, commands, polling + confirm-after-command
- [x] Phase 1: Tuya instant updates through the message service (AES-GCM/ECB, auto-reconnect, 15-minute safety poll, polling fallback)
- [x] Phase 1: Android app: sign-in (refresh token encrypted with the Android Keystore), Home dashboard with room filter and live summary, capability-driven device screen (power, brightness, white/colour, thermostat dial, position, sensors, rename/room/favourite), Integrations list + connect form generated from each integration's JSON Schema, Settings, WebSocket live updates while the app is open, optimistic commands, unit + screenshot tests, CI debug APK
- [x] Phase 3 (first part): scenes and automations: engine (time, sunrise/sunset, device-state triggers; state, time-window, day and sun conditions; device, scene and delay actions), run history, home time zone + location; Android Automations tab (automations and scenes, on/off, one-tap scenes) with scene and automation editors, location and time zone in Settings
- [x] Phase 2 (first part): Google voice control: OAuth 2.0 account linking (sign-in page, single-use codes, hashed tokens), SYNC / QUERY / EXECUTE / DISCONNECT fulfillment for every device and scene (rooms as room hints), PIN for unlocking by voice, Report State and Request Sync through HomeGraph with a service account, choose what Google sees; Android Google Assistant screen (link status, setup steps with the console addresses, what Google sees, sync / unlink)
- [x] Rooms editor: add, rename, pick an icon, reorder and delete rooms, tick the devices in each; changes reach live clients and Google's room hints
- [x] Push notifications: Firebase Cloud Messaging set up from the server (no google-services.json in the app), phones register themselves, Notify step in automations, Notifications screen with a test
- [x] Arrive / leave home: each phone that turns it on watches a geofence around the home location and reports only home or away; triggers fire when the first person gets home and when the last one leaves, plus a someone home / nobody home condition
- [x] Offline cache: the last confirmed home is saved on the phone, shown at once on start and kept on screen (marked "as of") while the server can't be reached
- [x] Home-screen widget (favourite devices, tap to switch) and three Quick Settings tiles, each switching a device or running a scene
- [x] Google / Nest speakers through a home bridge on a Raspberry Pi: Google Cast over the LAN (discovery, volume, mute, play/pause/stop, what's playing), spoken announcements from automations and the API, one outgoing WebSocket to the server
- [x] Android speaker controls: what's playing, play / pause / stop, volume and mute, announce from the device screen; Announce step in automations; volume and playback in scenes and automation steps
