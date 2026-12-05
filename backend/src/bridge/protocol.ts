import { z } from 'zod';

/**
 * The home bridge protocol: JSON messages over a WebSocket the bridge opens to
 * /api/v1/bridge with `Authorization: Bearer <bridge token>`. The bridge runs on
 * the home network (e.g. a Raspberry Pi) and reaches devices the server can't,
 * such as Google Cast speakers. bridge/src/protocol.ts holds the same types.
 */

export const BRIDGE_PROTOCOL_VERSION = 1;

const volumeSchema = z.object({ level: z.number().min(0).max(100), muted: z.boolean() });
const mediaSchema = z.object({
  status: z.enum(['playing', 'paused', 'buffering', 'idle']),
  app: z.string().max(100).optional(),
  title: z.string().max(300).optional(),
  artist: z.string().max(300).optional(),
});

export const bridgeDeviceSchema = z.object({
  /** Stable id from the device itself (a Cast device's UUID). */
  id: z.string().min(1).max(100),
  name: z.string().min(1).max(100),
  model: z.string().max(100).optional(),
  /** A speaker group made in the Google Home app, rather than one speaker. */
  group: z.boolean().default(false),
  online: z.boolean(),
  volume: volumeSchema.optional(),
  media: mediaSchema.optional(),
});
export type BridgeDevice = z.infer<typeof bridgeDeviceSchema>;

/** Bridge → server. */
export const bridgeMessageSchema = z.discriminatedUnion('type', [
  z.object({ type: z.literal('hello'), name: z.string().max(100), version: z.string().max(40), protocol: z.number().int() }),
  /** The whole device list, sent on connect and whenever a device appears or goes. */
  z.object({ type: z.literal('devices'), devices: z.array(bridgeDeviceSchema).max(200) }),
  /** One device changed (volume, playback, online). */
  z.object({ type: z.literal('state'), device: bridgeDeviceSchema }),
  z.object({ type: z.literal('result'), id: z.string(), ok: z.boolean(), error: z.string().max(500).optional() }),
]);
export type BridgeMessage = z.infer<typeof bridgeMessageSchema>;

export type SpeakerCommand =
  | { capability: 'Volume'; params: { level?: number; muted?: boolean } }
  | { capability: 'Media'; params: { action: 'play' | 'pause' | 'stop' } };

/** What the server asks a bridge to do; each gets an id the bridge answers with a result. */
export type BridgeRequest =
  | { type: 'command'; deviceId: string; command: SpeakerCommand }
  /** Speak the message on these devices, at this volume (0–100) if given, then put the volume back. */
  | { type: 'announce'; deviceIds: string[]; message: string; volume?: number };

/** Server → bridge. */
export type ServerMessage =
  /** Whether a SmartHommy integration uses this bridge yet; until then it just waits. */
  | { type: 'paired'; paired: boolean }
  | (BridgeRequest & { id: string });
