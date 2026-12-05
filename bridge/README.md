# SmartHommy home bridge

Some devices can only be reached from inside your home network. Google Cast
speakers (Nest Mini, Nest Audio, Nest Hub, speaker groups, and other Cast
speakers) are like that. Your SmartHommy server runs on a VPS, so it can't reach
them directly. The bridge runs on a small always-on machine at home, such as a
Raspberry Pi. It finds the speakers and connects **out** to your server, so you
don't need to open any ports or set up port forwarding.

With the bridge, SmartHommy can:

- show each speaker and speaker group with its volume and what it's playing
- set the volume, mute, and play / pause / stop what's playing (Spotify,
  YouTube Music, radio apps, and so on)
- **announce**: speak a message on one or more speakers, from an automation
  ("The washing machine has finished") or from the app. Announcements stop
  whatever was playing and play at the volume you choose. The previous volume
  is restored afterwards.

The bridge sends your server only the speakers' names, volume and playback state.
Nothing else from your network leaves your home.

## Set up on a Raspberry Pi

You need a Raspberry Pi 3, 4 or 5 (or any Linux machine) on the same Wi-Fi or
network as the speakers, running Raspberry Pi OS 64-bit or another distro with
Docker.

1. Install Docker if it isn't installed yet:

   ```sh
   curl -fsSL https://get.docker.com | sh
   sudo usermod -aG docker $USER   # then log out and back in
   ```

2. Get the code and set the server address:

   ```sh
   git clone https://github.com/andreyshindler/SmartHommy.git
   cd SmartHommy/bridge
   cp .env.example .env
   nano .env        # set SERVER_URL to your SmartHommy address
   ```

3. Start it, and read the token it prints:

   ```sh
   docker compose up -d --build
   docker compose logs bridge
   ```

   The log shows the speakers it found and a line like:

   ```
   Not paired yet. In the SmartHommy app: Integrations → Add → Google Cast speakers, and paste this token:
       q3Jx…
   ```

4. In the SmartHommy app, open **Integrations → Add → Google Cast speakers** and
   paste the token. Your speakers then appear under **Home**.

The token is kept in the bridge's Docker volume, so it stays the same across
restarts and updates. To update the bridge later:
`git pull && docker compose up -d --build`.

## Announcements

Announcements use Google Translate's voice by default. It needs no key and works
in many languages; set `TTS_LANGUAGE` in `.env`. The bridge fetches the speech,
then the speakers play it from the bridge's own small web server on port 8099.
That port is reachable only on your home network.

To work without the internet, or to use another voice, run any speech server
that returns audio from a URL, such as [Piper](https://github.com/rhasspy/piper).
Then point `TTS_URL` at it.

## Troubleshooting

- **No speakers found.** The Pi must be on the same network as the speakers,
  not a guest network. Some routers block multicast between Wi-Fi and Ethernet,
  or between the 2.4 GHz and 5 GHz bands. Try `LOG_LEVEL=debug`.
- **Speakers show, but announcements are silent or fail.** The speakers couldn't
  reach the bridge's address. Set `ADVERTISE_HOST` to the Pi's address on the
  home network (`hostname -I` shows it).
- **"The server refused the bridge token".** The token is shorter than 32
  characters. Remove `BRIDGE_TOKEN` from `.env` to let the bridge make its own.
- **Not connecting to the server.** Check `SERVER_URL`. The bridge connects to
  `wss://<server>/api/v1/bridge`, which the standard SmartHommy deploy already
  serves.

## Development

```sh
npm install
npm test           # protocol, a fake Cast speaker, the server link
npm run typecheck
SERVER_URL=http://localhost:8080 DATA_DIR=./data npm run dev
```

How it fits together:

- `src/discovery.ts`: finds Cast devices with mDNS (`_googlecast._tcp`).
- `src/cast/`: the Cast v2 protocol. Messages are protobuf over TLS on port
  8009; the codec is written by hand.
- `src/speakers.ts`: keeps each speaker connected and following its state.
- `src/link.ts`: the WebSocket to the server (see `src/protocol.ts`).
- `src/tts.ts` and `src/audio.ts`: speech, and serving it to the speakers.
