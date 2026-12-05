import { mkdtemp, readFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { WebSocketServer, type WebSocket } from 'ws';
import { AudioServer } from '../src/audio.js';
import { ServerLink } from '../src/link.js';
import { silentLog } from '../src/log.js';
import type { BridgeMessage } from '../src/protocol.js';
import { Speakers } from '../src/speakers.js';
import type { Tts } from '../src/tts.js';
import { FakeCastDevice, tcpConnector } from './fakeCastDevice.js';

const until = async (check: () => boolean, what = 'condition') => {
  for (let i = 0; i < 300; i++) {
    if (check()) return;
    await new Promise((r) => setTimeout(r, 10));
  }
  throw new Error(`Timed out waiting for ${what}`);
};

const TOKEN = 't'.repeat(43);

describe('the link to the SmartHommy server', () => {
  let wss: WebSocketServer;
  let server: WebSocket | null;
  let auth: string | undefined;
  const fromBridge: BridgeMessage[] = [];
  let kitchen: FakeCastDevice;
  let bedroom: FakeCastDevice;
  let speakers: Speakers;
  let audio: AudioServer;
  let link: ServerLink;
  let file: string;
  const paired: boolean[] = [];
  const spoken: string[] = [];
  const tts: Tts = {
    speak: async (text) => {
      spoken.push(text);
      if (text === 'fail') throw new Error('Couldn’t make the speech (Google answered 503)');
      return { audio: Buffer.from('mp3'), contentType: 'audio/mpeg' };
    },
  };
  const results = () => fromBridge.filter((m): m is Extract<BridgeMessage, { type: 'result' }> => m.type === 'result');
  const ask = (m: object) => server!.send(JSON.stringify(m));

  beforeEach(async () => {
    fromBridge.length = 0;
    paired.length = 0;
    spoken.length = 0;
    server = null;
    wss = new WebSocketServer({ port: 0, host: '127.0.0.1' });
    wss.on('connection', (ws, req) => {
      server = ws;
      auth = req.headers.authorization;
      ws.on('message', (raw) => fromBridge.push(JSON.parse(String(raw))));
      ws.send(JSON.stringify({ type: 'paired', paired: false }));
    });
    await new Promise((r) => wss.once('listening', r));
    kitchen = new FakeCastDevice();
    bedroom = new FakeCastDevice();
    await kitchen.start();
    await bedroom.start();
    file = join(await mkdtemp(join(tmpdir(), 'bridge-')), 'speakers.json');
    speakers = new Speakers({ log: silentLog, file, connector: tcpConnector, retryMs: 20, heartbeatMs: 1_000, announceTimeoutMs: 2_000 });
    audio = new AudioServer(0, '127.0.0.1');
    await audio.start();
    link = new ServerLink({
      serverUrl: `http://127.0.0.1:${(wss.address() as { port: number }).port}`,
      token: TOKEN,
      name: 'raspberrypi',
      version: '0.1.0',
      speakers,
      tts,
      audio,
      log: silentLog,
      onPaired: (p) => paired.push(p),
      retryMs: 20,
    });
    link.start();
    await until(() => server !== null, 'connection');
  });

  afterEach(async () => {
    link.stop();
    speakers.stop();
    audio.stop();
    await kitchen.stop();
    await bedroom.stop();
    await new Promise((r) => wss.close(r));
  });

  const addSpeakers = async () => {
    speakers.found({ id: 'k', name: 'Kitchen speaker', group: false, host: '127.0.0.1', port: kitchen.port });
    speakers.found({ id: 'b', name: 'Bedroom speaker', group: false, host: '127.0.0.1', port: bedroom.port });
    await until(() => speakers.list().every((s) => s.online && s.volume?.level === 40), 'speakers online');
  };

  it('introduces itself with its token and reports pairing', async () => {
    expect(auth).toBe(`Bearer ${TOKEN}`);
    await until(() => fromBridge.length >= 2, 'hello');
    expect(fromBridge[0]).toEqual({ type: 'hello', name: 'raspberrypi', version: '0.1.0', protocol: 1 });
    expect(fromBridge[1]).toEqual({ type: 'devices', devices: [] });
    await until(() => paired.length === 1, 'paired');
    ask({ type: 'paired', paired: false });
    ask({ type: 'paired', paired: true });
    await until(() => paired.length === 2, 'paired again');
    expect(paired).toEqual([false, true]);
  });

  it('reports speakers as they appear and change, and remembers them', async () => {
    await addSpeakers();
    const lists = fromBridge.filter((m) => m.type === 'devices');
    expect(lists.at(-1)).toMatchObject({ devices: [{ id: 'b' }, { id: 'k' }] });
    await until(() => fromBridge.some((m) => m.type === 'state' && m.device.id === 'k' && m.device.online), 'state');
    const saved = JSON.parse(await readFile(file, 'utf8'));
    expect(saved.map((s: { id: string }) => s.id).sort()).toEqual(['b', 'k']);

    // After a restart they're back from the file at once.
    const again = new Speakers({ log: silentLog, file, connector: tcpConnector, retryMs: 20 });
    await again.load();
    expect(again.list().map((s) => s.name)).toEqual(['Bedroom speaker', 'Kitchen speaker']);
    again.stop();
  });

  it('carries out commands and answers', async () => {
    await addSpeakers();
    ask({ type: 'command', id: 'r1', deviceId: 'k', command: { capability: 'Volume', params: { level: 20 } } });
    await until(() => results().some((r) => r.id === 'r1'), 'result');
    expect(results().find((r) => r.id === 'r1')).toEqual({ type: 'result', id: 'r1', ok: true });
    expect(kitchen.volume.level).toBe(0.2);

    ask({ type: 'command', id: 'r2', deviceId: 'nope', command: { capability: 'Media', params: { action: 'play' } } });
    ask({ type: 'command', id: 'r3', deviceId: 'b', command: { capability: 'Media', params: { action: 'play' } } });
    await until(() => results().length === 3, 'results');
    expect(results().find((r) => r.id === 'r2')).toMatchObject({ ok: false, error: 'The bridge doesn’t know that speaker' });
    expect(results().find((r) => r.id === 'r3')).toMatchObject({ ok: false, error: 'Nothing is playing on Bedroom speaker' });
  });

  it('announces on several speakers and says where it failed', async () => {
    await addSpeakers();
    ask({ type: 'announce', id: 'a1', deviceIds: ['k', 'b'], message: 'Dinner is ready', volume: 60 });
    await until(() => results().some((r) => r.id === 'a1'), 'announce');
    expect(results().find((r) => r.id === 'a1')).toEqual({ type: 'result', id: 'a1', ok: true });
    expect(spoken).toEqual(['Dinner is ready']);
    // Each speaker fetched the clip from the bridge's own server.
    const url = kitchen.sent('LOAD')[0]!.payload.media.contentId as string;
    expect(await (await fetch(url)).text()).toBe('mp3');
    expect(bedroom.sent('LOAD')).toHaveLength(1);

    bedroom.failLoad = true;
    ask({ type: 'announce', id: 'a2', deviceIds: ['k', 'b'], message: 'Again' });
    await until(() => results().some((r) => r.id === 'a2'), 'partial');
    expect(results().find((r) => r.id === 'a2')).toMatchObject({
      ok: false,
      error: 'Not heard everywhere. Bedroom speaker: The speaker couldn’t play the sound',
    });

    ask({ type: 'announce', id: 'a3', deviceIds: ['k'], message: 'fail' });
    await until(() => results().some((r) => r.id === 'a3'), 'tts failure');
    expect(results().find((r) => r.id === 'a3')).toMatchObject({ ok: false, error: 'Couldn’t make the speech (Google answered 503)' });
  });

  it('reconnects when the server goes away', async () => {
    const first = server!;
    first.terminate();
    await until(() => server !== first && server !== null, 'reconnect');
    await until(() => fromBridge.filter((m) => m.type === 'hello').length === 2, 'second hello');
  });
});
