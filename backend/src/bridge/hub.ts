import { createHash, randomUUID } from 'node:crypto';
import type { FastifyBaseLogger } from 'fastify';
import type { BridgeDevice, BridgeMessage, BridgeRequest, ServerMessage } from './protocol.js';

/** A bridge token: long and random, made by the bridge on first start. */
export const BRIDGE_TOKEN_PATTERN = /^[A-Za-z0-9_-]{32,128}$/;

export const hashBridgeToken = (token: string) => createHash('sha256').update(token).digest('hex');

/** What a connected bridge socket needs to offer the hub. */
export interface BridgeSocket {
  send(message: ServerMessage): void;
  close(code: number, reason: string): void;
}

export type ChannelEvent =
  | { type: 'connected' }
  | { type: 'disconnected' }
  | { type: 'devices'; devices: BridgeDevice[] }
  | { type: 'state'; device: BridgeDevice };

interface Pending {
  resolve: () => void;
  reject: (err: Error) => void;
  timer: NodeJS.Timeout;
}

/** One bridge, known by its token. Lives on across reconnects, so integrations can hold on to it. */
export class BridgeChannel {
  socket: BridgeSocket | null = null;
  name: string | null = null;
  version: string | null = null;
  lastSeenAt: Date | null = null;
  /** The latest device list, kept while nobody listens so a pairing finds them at once. */
  devices: BridgeDevice[] = [];
  private listeners = new Set<(e: ChannelEvent) => void>();
  private pending = new Map<string, Pending>();
  private waiters = new Set<() => void>();

  get connected() {
    return this.socket !== null;
  }

  get paired() {
    return this.listeners.size > 0;
  }

  /** Listen to the bridge; while anyone listens it counts as paired. Returns the unsubscribe. */
  attach(listener: (e: ChannelEvent) => void): () => void {
    this.listeners.add(listener);
    if (this.listeners.size === 1) this.socket?.send({ type: 'paired', paired: true });
    return () => {
      this.listeners.delete(listener);
      if (this.listeners.size === 0) this.socket?.send({ type: 'paired', paired: false });
    };
  }

  /** Resolves once connected (true), or after the timeout (false). */
  waitForConnection(timeoutMs: number): Promise<boolean> {
    if (this.connected) return Promise.resolve(true);
    return new Promise((resolve) => {
      const done = () => {
        clearTimeout(timer);
        this.waiters.delete(done);
        resolve(this.connected);
      };
      const timer = setTimeout(done, timeoutMs);
      this.waiters.add(done);
    });
  }

  /** Sends a request and waits for the bridge's answer. */
  request(req: BridgeRequest, timeoutMs = 15_000): Promise<void> {
    const socket = this.socket;
    if (!socket) return Promise.reject(new Error('The home bridge isn’t connected'));
    const id = randomUUID();
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error('The home bridge didn’t answer in time'));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      socket.send({ ...req, id } as ServerMessage);
    });
  }

  /* ----------------------- called by the hub ----------------------- */

  connect(socket: BridgeSocket) {
    this.socket?.close(4000, 'Replaced by a newer connection');
    this.socket = socket;
    this.lastSeenAt = new Date();
    socket.send({ type: 'paired', paired: this.paired });
    this.emit({ type: 'connected' });
    for (const w of [...this.waiters]) w();
  }

  disconnect(socket: BridgeSocket) {
    if (this.socket !== socket) return;
    this.socket = null;
    for (const [id, p] of this.pending) {
      clearTimeout(p.timer);
      p.reject(new Error('The home bridge disconnected'));
      this.pending.delete(id);
    }
    this.emit({ type: 'disconnected' });
  }

  receive(message: BridgeMessage) {
    this.lastSeenAt = new Date();
    switch (message.type) {
      case 'hello':
        this.name = message.name;
        this.version = message.version;
        break;
      case 'devices':
        this.devices = message.devices;
        this.emit({ type: 'devices', devices: message.devices });
        break;
      case 'state': {
        const i = this.devices.findIndex((d) => d.id === message.device.id);
        if (i >= 0) this.devices[i] = message.device;
        else this.devices.push(message.device);
        this.emit({ type: 'state', device: message.device });
        break;
      }
      case 'result': {
        const p = this.pending.get(message.id);
        if (!p) return;
        clearTimeout(p.timer);
        this.pending.delete(message.id);
        if (message.ok) p.resolve();
        else p.reject(new Error(message.error ?? 'The home bridge reported a failure'));
        break;
      }
    }
  }

  private emit(e: ChannelEvent) {
    for (const l of this.listeners) {
      try {
        l(e);
      } catch {
        // A listener's problem is its own.
      }
    }
  }
}

/** Every bridge that has connected (or that an integration waits for), by token hash. */
export class BridgeHub {
  private readonly channels = new Map<string, BridgeChannel>();

  constructor(
    private readonly log: FastifyBaseLogger,
    /** Unpaired bridges kept at most; stops a stranger with the address from filling memory. */
    private readonly maxUnpaired = 5,
  ) {}

  channel(token: string): BridgeChannel {
    const key = hashBridgeToken(token);
    let c = this.channels.get(key);
    if (!c) {
      c = new BridgeChannel();
      this.channels.set(key, c);
    }
    return c;
  }

  /** A bridge connected. Returns the channel, or null if refused. */
  accept(token: string, socket: BridgeSocket): BridgeChannel | null {
    const key = hashBridgeToken(token);
    if (!this.channels.has(key)) {
      const unpaired = [...this.channels.entries()].filter(([, c]) => !c.paired);
      if (unpaired.length >= this.maxUnpaired) {
        // Forget the oldest one nobody uses.
        const idle = unpaired.find(([, c]) => !c.connected);
        if (!idle) return null;
        this.channels.delete(idle[0]);
      }
    }
    const channel = this.channel(token);
    channel.connect(socket);
    this.log.info({ paired: channel.paired }, 'Home bridge connected');
    return channel;
  }

  /** For the status endpoint: bridges that are connected but no integration uses. */
  unpaired(): { name: string | null; version: string | null; devices: number }[] {
    return [...this.channels.values()]
      .filter((c) => c.connected && !c.paired)
      .map((c) => ({ name: c.name, version: c.version, devices: c.devices.length }));
  }
}
