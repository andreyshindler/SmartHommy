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
4. **Devices → Link Tuya App Account → Add App Account.** Scan the QR code with the Smart Life app (Me → scan icon). Your devices appear in the project.
5. From the project **Overview**, copy the **Access ID / Client ID** and **Access Secret / Client Secret**.
6. Connect from the app, or with curl:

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

**How state stays fresh:** SmartHommy polls Tuya every `pollIntervalSeconds` (default 60; each poll is one API call per 100 devices). It also re-reads a device about 2 s after every command, so the app sees the real state quickly. Tuya's push message service, which delivers changes made in the Smart Life app or at a wall switch instantly, is the next planned step. Keep the poll interval modest, because Tuya cloud plans have API-call quotas.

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
| `POST /api/v1/devices/:id/commands` | e.g. `{"capability":"Brightness","params":{"brightness":40}}` → updated device |
| `GET/POST /api/v1/rooms`, `PATCH/DELETE /api/v1/rooms/:id` | rooms |
| `GET /api/v1/integrations` | connected integrations (secrets masked) |
| `GET /api/v1/integrations/available` | plugins and the JSON Schema for each one's connect form |
| `POST /api/v1/integrations/:id/connect` | connect, or update credentials |
| `POST /api/v1/integrations/:id/sync` | re-import devices now |
| `DELETE /api/v1/integrations/:id` | disconnect and remove its devices |
| `GET /api/v1/ws` (WebSocket) | live events: `device.state`, `device.added`, `device.updated`, `device.removed`, `integration.status` |

Commands per capability:

```jsonc
{"capability":"OnOff","params":{"on":true}}
{"capability":"Brightness","params":{"brightness":0-100}}
{"capability":"ColorTemperature","params":{"kelvin":2700-6500}}
{"capability":"ColorRgb","params":{"hex":"#FF7A59"}}
{"capability":"Thermostat","params":{"target":21.5,"mode":"heat"|"off"}}
{"capability":"OpenClose","params":{"percent":0-100}}   // or {"action":"open"|"close"|"stop"}
```

## Adding an integration

Implement `IntegrationDefinition` (see `src/integrations/types.ts`) in `src/integrations/<name>/`:
a config schema, `discover()` returning canonical devices, `execute()` for commands, and
`start()`/`stop()` for polling or a push connection that calls `ctx.reportState()`. Then add it to
`src/integrations/registry.ts`. `src/integrations/tuya/` is the reference implementation, and
`test/fakeTuyaCloud.ts` shows how to test against a fake vendor API.
