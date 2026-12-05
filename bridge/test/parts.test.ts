import { mkdtemp, readFile, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { AudioServer, localAddressFor } from '../src/audio.js';
import { loadConfig } from '../src/config.js';
import { CAST_SERVICE, parseCastRecords, type MdnsRecord } from '../src/discovery.js';
import { bridgeUrl } from '../src/link.js';
import { loadToken } from '../src/token.js';
import { GoogleTranslateTts, splitText, UrlTts } from '../src/tts.js';

describe('mDNS answers', () => {
  const speaker = (instance: string, id: string, fn: string, md: string, target: string, ip: string, port = 8009): MdnsRecord[] => [
    { name: CAST_SERVICE, type: 'PTR', data: instance },
    { name: instance, type: 'SRV', data: { port, target, priority: 0, weight: 0 } },
    { name: instance, type: 'TXT', data: [Buffer.from(`id=${id}`), Buffer.from(`md=${md}`), Buffer.from(`fn=${fn}`), Buffer.from('ca=199172')] },
    { name: target, type: 'A', data: ip },
  ];

  it('finds speakers and groups', () => {
    const records = [
      ...speaker('Google-Nest-Mini-1a2b._googlecast._tcp.local', '1a2b', 'Kitchen speaker', 'Google Nest Mini', '1a2b.local', '192.168.1.40'),
      ...speaker('Google-Cast-Group-9f._googlecast._tcp.local', '9f', 'Downstairs', 'Google Cast Group', '1a2b.local', '192.168.1.40', 32187),
      { name: '_spotify-connect._tcp.local', type: 'PTR', data: 'Other._spotify-connect._tcp.local' },
    ];
    expect(parseCastRecords(records)).toEqual([
      { id: '1a2b', name: 'Kitchen speaker', model: 'Google Nest Mini', group: false, host: '192.168.1.40', port: 8009 },
      { id: '9f', name: 'Downstairs', model: 'Google Cast Group', group: true, host: '192.168.1.40', port: 32187 },
    ]);
  });

  it('skips answers that are missing parts', () => {
    const r = speaker('X._googlecast._tcp.local', 'x', 'X', 'Nest Audio', 'x.local', '10.0.0.5');
    expect(parseCastRecords(r.filter((x) => x.type !== 'A'))).toEqual([]);
    expect(parseCastRecords(r.filter((x) => x.type !== 'TXT'))).toEqual([]);
  });
});

describe('speech', () => {
  it('splits long text at sentences, then commas, then spaces', () => {
    const s = 'The washing machine has finished. ' + 'Please hang the clothes up, '.repeat(5) + 'thank you.';
    const parts = splitText(s, 60);
    expect(parts.every((p) => p.length <= 60)).toBe(true);
    expect(parts[0]).toBe('The washing machine has finished.');
    expect(parts.join(' ')).toBe(s.trim());
    expect(splitText('x'.repeat(130), 60)).toEqual(['x'.repeat(60), 'x'.repeat(60), 'x'.repeat(10)]);
    expect(splitText('  Hi  there ')).toEqual(['Hi there']);
  });

  it('asks Google Translate piece by piece and joins the audio', async () => {
    const asked: URL[] = [];
    const tts = new GoogleTranslateTts('en-GB', async (url) => {
      asked.push(new URL(String(url)));
      return new Response(Buffer.from(`mp3-${asked.length}|`));
    });
    const long = 'A'.repeat(150) + '. ' + 'B'.repeat(150) + '.';
    const out = await tts.speak(long);
    expect(out.contentType).toBe('audio/mpeg');
    expect(out.audio.toString()).toBe('mp3-1|mp3-2|');
    expect(asked.map((u) => [u.searchParams.get('tl'), u.searchParams.get('idx'), u.searchParams.get('total')])).toEqual([
      ['en-GB', '0', '2'],
      ['en-GB', '1', '2'],
    ]);
    await expect(new GoogleTranslateTts('en', async () => new Response('', { status: 429 })).speak('Hi')).rejects.toThrow(
      'Couldn’t make the speech (Google answered 429)',
    );
  });

  it('can use any speech server instead', async () => {
    let asked = '';
    const tts = new UrlTts('http://piper:5000/?text={text}&voice={lang}', 'de', async (url) => {
      asked = String(url);
      return new Response(Buffer.from('RIFF'), { headers: { 'content-type': 'audio/wav; charset=binary' } });
    });
    expect(await tts.speak('Guten Morgen & so')).toEqual({ audio: Buffer.from('RIFF'), contentType: 'audio/wav' });
    expect(asked).toBe('http://piper:5000/?text=Guten%20Morgen%20%26%20so&voice=de');
  });
});

describe('audio for the speakers', () => {
  it('serves a clip once added, and nothing else', async () => {
    const server = new AudioServer(0, '10.0.0.2');
    await server.start();
    try {
      const url = server.add(Buffer.from('sound'), 'audio/mpeg', '10.0.0.40');
      expect(url).toMatch(new RegExp(`^http://10\\.0\\.0\\.2:${server.boundPort}/audio/[0-9a-f-]{36}$`));
      const local = url.replace('10.0.0.2', '127.0.0.1');
      const res = await fetch(local);
      expect(res.headers.get('content-type')).toBe('audio/mpeg');
      expect(await res.text()).toBe('sound');
      expect((await fetch(local.replace(/audio\/.+$/, 'audio/00000000-0000-0000-0000-000000000000'))).status).toBe(404);
      expect((await fetch(`http://127.0.0.1:${server.boundPort}/etc/passwd`)).status).toBe(404);
    } finally {
      server.stop();
    }
  });

  it('picks the address on the speaker’s network', () => {
    const nic = (address: string, netmask: string, internal = false) => ({
      address,
      netmask,
      family: 'IPv4' as const,
      mac: '00:00:00:00:00:00',
      internal,
      cidr: null,
    });
    const interfaces = {
      lo: [nic('127.0.0.1', '255.0.0.0', true)],
      docker0: [nic('172.17.0.1', '255.255.0.0')],
      wlan0: [nic('192.168.1.23', '255.255.255.0')],
    };
    expect(localAddressFor('192.168.1.40', interfaces)).toBe('192.168.1.23');
    expect(localAddressFor('10.9.9.9', interfaces)).toBe('172.17.0.1');
    expect(() => localAddressFor('192.168.1.40', { lo: interfaces.lo })).toThrow(/no network address/);
  });
});

describe('setup', () => {
  it('makes a token once and keeps it', async () => {
    const dir = await mkdtemp(join(tmpdir(), 'bridge-'));
    const file = join(dir, 'data', 'token');
    const first = await loadToken(file);
    expect(first).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(await loadToken(file)).toBe(first);
    expect((await stat(file)).mode & 0o777).toBe(0o600);
    expect(await loadToken(file, 'e'.repeat(40))).toBe('e'.repeat(40));
    await expect(loadToken(file, 'short')).rejects.toThrow(/BRIDGE_TOKEN/);
    await writeFile(file, 'garbage');
    const fresh = await loadToken(file);
    expect(fresh).not.toBe(first);
    expect((await readFile(file, 'utf8')).trim()).toBe(fresh);
  });

  it('reads its settings from the environment', () => {
    expect(() => loadConfig({})).toThrow(/SERVER_URL/);
    expect(loadConfig({ SERVER_URL: 'https://home.example.com', BRIDGE_NAME: 'pi' })).toMatchObject({
      serverUrl: 'https://home.example.com',
      name: 'pi',
      language: 'en',
      audioPort: 8099,
      dataDir: '/data',
    });
    expect(() => loadConfig({ SERVER_URL: 'x', AUDIO_PORT: '99999' })).toThrow(/AUDIO_PORT/);
  });

  it('turns the server address into the bridge endpoint', () => {
    expect(bridgeUrl('https://home.example.com')).toBe('wss://home.example.com/api/v1/bridge');
    expect(bridgeUrl('home.example.com/')).toBe('wss://home.example.com/api/v1/bridge');
    expect(bridgeUrl('https://example.com/smarthommy/api/v1/')).toBe('wss://example.com/smarthommy/api/v1/bridge');
    expect(bridgeUrl('http://192.168.1.10:8080')).toBe('ws://192.168.1.10:8080/api/v1/bridge');
  });
});
