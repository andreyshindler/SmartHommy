import { EventEmitter } from 'node:events';
import type { Device, Room } from './model.js';

/**
 * In-process event bus. SmartHommy runs as a single process for a single
 * home, so this is enough; it can be swapped for Redis/NATS later without
 * touching publishers or subscribers.
 */
export type HomeEvent =
  | { type: 'device.state'; device: Device }
  | { type: 'device.added'; device: Device }
  | { type: 'device.updated'; device: Device }
  | { type: 'device.removed'; deviceId: string }
  /** Any room added, renamed, reordered or removed: the full list, in order. */
  | { type: 'rooms.changed'; rooms: Room[] }
  /** A phone reported arriving or leaving. `anyoneHome` is null while no phone reports. */
  | { type: 'presence.changed'; anyoneHome: boolean | null; wasAnyoneHome: boolean | null; phone: { id: string; name: string; home: boolean } }
  | {
      type: 'scene.ran';
      sceneId: string;
      ok: boolean;
      results: { deviceId: string; ok: boolean; error?: string }[];
    }
  | {
      type: 'automation.ran';
      automationId: string;
      ok: boolean;
      error: string | null;
      at: string;
      source: 'trigger' | 'manual';
    }
  | {
      type: 'integration.status';
      integrationId: string;
      status: IntegrationStatus;
      error: string | null;
    };

export type IntegrationStatus = 'connected' | 'error' | 'connecting';

export class EventBus {
  private readonly emitter = new EventEmitter();

  constructor() {
    this.emitter.setMaxListeners(0);
  }

  publish(event: HomeEvent): void {
    this.emitter.emit('event', event);
  }

  subscribe(listener: (event: HomeEvent) => void): () => void {
    this.emitter.on('event', listener);
    return () => this.emitter.off('event', listener);
  }
}
