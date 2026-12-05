import { hostname } from 'node:os';
import { join } from 'node:path';

export interface Config {
  serverUrl: string;
  token?: string;
  dataDir: string;
  name: string;
  language: string;
  ttsUrl?: string;
  audioPort: number;
  advertiseHost?: string;
  logLevel: string;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  const serverUrl = env.SERVER_URL?.trim();
  if (!serverUrl) throw new Error('Set SERVER_URL to your SmartHommy address, e.g. https://home.example.com');
  const audioPort = Number(env.AUDIO_PORT ?? 8099);
  if (!Number.isInteger(audioPort) || audioPort < 1 || audioPort > 65535) throw new Error('AUDIO_PORT must be a port number');
  const dataDir = env.DATA_DIR?.trim() || '/data';
  return {
    serverUrl,
    ...(env.BRIDGE_TOKEN?.trim() ? { token: env.BRIDGE_TOKEN.trim() } : {}),
    dataDir,
    name: env.BRIDGE_NAME?.trim() || hostname(),
    language: env.TTS_LANGUAGE?.trim() || 'en',
    ...(env.TTS_URL?.trim() ? { ttsUrl: env.TTS_URL.trim() } : {}),
    audioPort,
    ...(env.ADVERTISE_HOST?.trim() ? { advertiseHost: env.ADVERTISE_HOST.trim() } : {}),
    logLevel: env.LOG_LEVEL?.trim() || 'info',
  };
}

export const tokenFile = (c: Config) => join(c.dataDir, 'token');
export const speakersFile = (c: Config) => join(c.dataDir, 'speakers.json');
