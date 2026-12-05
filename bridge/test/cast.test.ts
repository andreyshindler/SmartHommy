import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { NS } from '../src/cast/connection.js';
import { decode, encode, FrameReader, MAX_MESSAGE_BYTES } from '../src/cast/message.js';
import { DEFAULT_MEDIA_RECEIVER, Speaker } from '../src/cast/speaker.js';
import { silentLog } from '../src/log.js';
import type { BridgeDevice } from '../src/protocol.js';
import { FakeCastDevice, tcpConnector } from './fakeCastDevice.js';

const until = async (check: () => boolean, what = 'condition') => {
  for (let i = 0; i < 200; i++) {
    if (check()) return;
    await new Promise((r) => setTimeout(r, 10));
  }
  throw new Error(`Timed out waiting for ${what}`);
};

describe('Cast message format', () => {
  const m = { sourceId: 'sender-0', destinationId: 'receiver-0', namespace: NS.receiver, data: JSON.stringify({ type: 'GET_STATUS', note: 'héllo ✓' }) };

  it('encodes and decodes', () => {
    const frame = encode(m);
    expect(frame.readUInt32BE(0)).toBe(frame.length - 4);
    expect(decode(frame.subarray(4))).toEqual(m);
  });

  it('matches the protobuf bytes a real sender writes', () => {
    const body = encode({ sourceId: 'a', destinationId: 'b', namespace: 'c', data: '{}' }).subarray(4);
    // field 1 = 0, field 2 = "a", field 3 = "b", field 4 = "c", field 5 = 0, field 6 = "{}"
    expect([...body]).toEqual([0x08, 0, 0x12, 1, 0x61, 0x1a, 1, 0x62, 0x22, 1, 0x63, 0x28, 0, 0x32, 2, 0x7b, 0x7d]);
  });

  it('reassembles messages split across reads, and several in one read', () => {
    const r = new FrameReader();
    const two = Buffer.concat([encode(m), encode({ ...m, data: '{"type":"PONG"}' })]);
    expect(r.push(two.subarray(0, 3))).toEqual([]);
    expect(r.push(two.subarray(3, 30))).toEqual([]);
    const out = r.push(two.subarray(30));
    expect(out.map((x) => JSON.parse(x.data).type)).toEqual(['GET_STATUS', 'PONG']);
  });

  it('refuses absurd lengths', () => {
    const bad = Buffer.alloc(4);
    bad.writeUInt32BE(MAX_MESSAGE_BYTES + 1);
    expect(() => new FrameReader().push(bad)).toThrow(/too large/);
  });
});

describe('a speaker', () => {
  let device: FakeCastDevice;
  let speaker: Speaker;
  const changes: BridgeDevice[] = [];
  const last = () => changes.at(-1)!;

  beforeEach(async () => {
    device = new FakeCastDevice();
    await device.start();
    changes.length = 0;
    speaker = new Speaker(
      { id: 'abc', name: 'Kitchen speaker', model: 'Google Nest Mini', group: false, host: '127.0.0.1', port: device.port },
      { connector: tcpConnector, log: silentLog, retryMs: 20, heartbeatMs: 50, announceTimeoutMs: 2_000 },
    );
    speaker.on('change', (d: BridgeDevice) => changes.push(d));
    speaker.start();
    await until(() => last()?.online === true && last()?.volume?.level === 40, 'connected');
  });

  afterEach(async () => {
    speaker.stop();
    await device.stop();
  });

  it('reports its volume and follows changes', async () => {
    expect(last()).toEqual({
      id: 'abc',
      name: 'Kitchen speaker',
      model: 'Google Nest Mini',
      group: false,
      online: true,
      volume: { level: 40, muted: false },
      media: { status: 'idle' },
    });
    await speaker.setVolume({ level: 65 });
    expect(device.sent('SET_VOLUME').at(-1)!.payload.volume).toEqual({ level: 0.65 });
    await until(() => last().volume?.level === 65, 'volume');
    await speaker.setVolume({ muted: true });
    await until(() => last().volume?.muted === true, 'mute');
  });

  it('shows what another app plays, and pauses it', async () => {
    device.startApp(
      { appId: 'CC32E753', displayName: 'Spotify', sessionId: 's1', transportId: 'spotify-1', namespaces: [{ name: NS.media }] },
      { mediaSessionId: 3, playerState: 'PLAYING', media: { metadata: { title: 'Blue in Green', artist: 'Miles Davis' } } },
    );
    await until(() => last().media?.status === 'playing', 'playing');
    expect(last().media).toEqual({ status: 'playing', app: 'Spotify', title: 'Blue in Green', artist: 'Miles Davis' });

    await speaker.mediaAction('pause');
    expect(device.sent('PAUSE').at(-1)).toMatchObject({ destinationId: 'spotify-1', payload: { mediaSessionId: 3 } });
    await until(() => last().media?.status === 'paused', 'paused');
    // Status updates without metadata keep the title.
    expect(last().media?.title).toBe('Blue in Green');

    await speaker.mediaAction('stop');
    expect(device.sent('STOP').at(-1)!.payload.sessionId).toBe('s1');
    await until(() => last().media?.status === 'idle' && !last().media?.app, 'stopped');
  });

  it('says so when nothing is playing', async () => {
    await expect(speaker.mediaAction('play')).rejects.toThrow('Nothing is playing on Kitchen speaker');
  });

  it('plays an announcement at a set volume, then puts things back', async () => {
    await speaker.play('http://10.0.0.2:8099/audio/x', 'audio/mpeg', 80);
    const launch = device.sent('LAUNCH')[0]!;
    expect(launch.payload.appId).toBe(DEFAULT_MEDIA_RECEIVER);
    const load = device.sent('LOAD')[0]!;
    expect(load.destinationId).toBe('transport-2');
    expect(load.payload.media).toMatchObject({ contentId: 'http://10.0.0.2:8099/audio/x', contentType: 'audio/mpeg', streamType: 'BUFFERED' });
    // Volume up for the announcement, then back down; the player is closed after.
    expect(device.sent('SET_VOLUME').map((r) => r.payload.volume)).toEqual([{ level: 0.8 }, { muted: false }, { level: 0.4 }, { muted: false }]);
    expect(device.sent('STOP')[0]!.payload.sessionId).toBe('session-2');
    expect(device.volume.level).toBe(0.4);
  });

  it('reports an announcement the speaker couldn’t play', async () => {
    device.failLoad = true;
    await expect(speaker.play('http://x/audio/y', 'audio/mpeg')).rejects.toThrow('The speaker couldn’t play the sound');
  });

  it('goes offline when the speaker stops answering, and reconnects', async () => {
    device.silent = true;
    await until(() => last().online === false, 'offline');
    await expect(speaker.setVolume({ level: 10 })).rejects.toThrow('Kitchen speaker isn’t reachable');
    device.silent = false;
    await until(() => last().online === true, 'back online');

    device.dropConnections();
    await until(() => last().online === false, 'dropped');
    await until(() => last().online === true, 'reconnected');
  });
});
