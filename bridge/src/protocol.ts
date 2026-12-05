/**
 * The home bridge protocol, from the bridge's side. The server's copy, with
 * validation, is backend/src/bridge/protocol.ts; keep the two in step.
 */

export const PROTOCOL_VERSION = 1;

export type MediaStatus = 'playing' | 'paused' | 'buffering' | 'idle';

export interface MediaState {
  status: MediaStatus;
  app?: string;
  title?: string;
  artist?: string;
}

export interface BridgeDevice {
  id: string;
  name: string;
  model?: string;
  group: boolean;
  online: boolean;
  volume?: { level: number; muted: boolean };
  media?: MediaState;
}

export type SpeakerCommand =
  | { capability: 'Volume'; params: { level?: number; muted?: boolean } }
  | { capability: 'Media'; params: { action: 'play' | 'pause' | 'stop' } };

/** Server → bridge. */
export type ServerMessage =
  | { type: 'paired'; paired: boolean }
  | { type: 'command'; id: string; deviceId: string; command: SpeakerCommand }
  | { type: 'announce'; id: string; deviceIds: string[]; message: string; volume?: number };

/** Bridge → server. */
export type BridgeMessage =
  | { type: 'hello'; name: string; version: string; protocol: number }
  | { type: 'devices'; devices: BridgeDevice[] }
  | { type: 'state'; device: BridgeDevice }
  | { type: 'result'; id: string; ok: boolean; error?: string };
