import type { FastifyBaseLogger } from 'fastify';
import type { z } from 'zod';
import type { BridgeHub } from '../bridge/hub.js';
import type { Capability, Command, DeviceKind } from '../core/model.js';

/** A device as an integration reports it, before SmartHommy assigns its own id. */
export interface DiscoveredDevice {
  externalId: string;
  name: string;
  kind: DeviceKind;
  capabilities: Capability[];
  online: boolean;
  /** Integration-private data persisted with the device (e.g. data-point specs). */
  meta?: Record<string, unknown>;
}

export interface StatePatch {
  capabilities?: Capability[];
  online?: boolean;
}

/** What SmartHommy gives each running integration. */
export interface IntegrationContext {
  log: FastifyBaseLogger;
  /** Push a state change (from polling, a push channel, or after a command). */
  reportState(externalId: string, patch: StatePatch): Promise<void>;
  /** Stored integration-private meta for a known device, or undefined if unknown. */
  getDeviceMeta(externalId: string): Promise<Record<string, unknown> | undefined>;
  /** Ask SmartHommy to run a full discovery, e.g. when an unknown device shows up. */
  requestSync(): void;
  /** Home bridges, for integrations that reach devices on the home network. */
  bridges: BridgeHub;
}

export interface DeviceRef {
  externalId: string;
  meta: Record<string, unknown>;
  capabilities: Capability[];
}

export interface IntegrationHealth {
  ok: boolean;
  message?: string;
  /** Integration-specific status shown in the app, e.g. whether instant updates are connected. */
  details?: Record<string, unknown>;
}

/** A running integration instance. */
export interface Integration {
  /** Begin receiving state (polling / push). Called after a successful connect or on boot. */
  start(): Promise<void>;
  /** Full device list. Also used to validate credentials on connect. */
  discover(): Promise<DiscoveredDevice[]>;
  /** Send a command to a device. Throw on failure. */
  execute(device: DeviceRef, cmd: Command): Promise<void>;
  health(): Promise<IntegrationHealth>;
  stop(): Promise<void>;
  /** Speaks a message on these devices (speakers only). Optional. */
  announce?(devices: DeviceRef[], message: string, volume?: number): Promise<void>;
}

/** Static description of an integration type; one entry per plugin. */
export interface IntegrationDefinition<C = unknown> {
  id: string;
  displayName: string;
  description: string;
  /** JSON Schema for the connect form the app renders. */
  configJsonSchema: Record<string, unknown>;
  /** Zod schema used to validate the submitted config. */
  configSchema: z.ZodType<C>;
  /** Config fields that are never returned to clients. */
  secretFields: string[];
  create(config: C, ctx: IntegrationContext): Integration;
}
