import { describe, expect, it, vi } from 'vitest';
import pino from 'pino';
import { BridgeHub } from '../src/bridge/hub.js';
import { TuyaIntegration } from '../src/integrations/tuya/index.js';
import type { IntegrationContext } from '../src/integrations/types.js';
import { FakeTuyaCloud, sampleDevices } from './fakeTuyaCloud.js';

const creds = { accessId: 'acc-id', accessSecret: 'acc-secret' };

function setup() {
  const cloud = new FakeTuyaCloud({ ...creds, devices: sampleDevices() });
  const metas = new Map<string, Record<string, unknown>>();
  const ctx: IntegrationContext = {
    log: pino({ level: 'silent' }),
    reportState: vi.fn(async () => {}),
    getDeviceMeta: async (id) => metas.get(id),
    requestSync: vi.fn(),
    bridges: new BridgeHub(pino({ level: 'silent' })),
  };
  const integration = new TuyaIntegration(
    { ...creds, region: 'eu', pollIntervalSeconds: 60, realtime: false, messageEnvironment: 'production' },
    ctx,
    { fetch: cloud.fetch },
  );
  return { cloud, ctx, integration, metas };
}

describe('TuyaIntegration', () => {
  it('discovers devices with their specifications', async () => {
    const { integration } = setup();
    const devices = await integration.discover();
    expect(devices.map((d) => [d.externalId, d.kind])).toEqual([
      ['bulb1', 'light'],
      ['plug1', 'plug'],
      ['th1', 'sensor'],
    ]);
    expect(devices[0]!.meta).toMatchObject({ category: 'dj', writable: expect.arrayContaining(['switch_led']) });
  });

  it('polls and reports state; asks for a sync when an unknown device appears', async () => {
    const { integration, ctx, metas, cloud } = setup();
    for (const d of await integration.discover()) if (d.externalId !== 'th1') metas.set(d.externalId, d.meta!);

    cloud.device('bulb1').status.switch_led = false;
    await integration.pollOnce();

    expect(ctx.reportState).toHaveBeenCalledWith('bulb1', {
      capabilities: expect.arrayContaining([{ type: 'OnOff', state: { on: false } }]),
      online: true,
    });
    expect(ctx.requestSync).toHaveBeenCalledTimes(1); // th1 is not known yet
    expect(await integration.health()).toMatchObject({ ok: true, details: { realtime: 'disabled' } });
  });

  it('reports poll failures through health()', async () => {
    const { integration } = setup();
    const broken = new TuyaIntegration(
      { ...creds, region: 'eu', pollIntervalSeconds: 60, realtime: false, messageEnvironment: 'production' },
      { log: pino({ level: 'silent' }), reportState: async () => {}, getDeviceMeta: async () => undefined, requestSync: () => {}, bridges: new BridgeHub(pino({ level: 'silent' })) },
      { fetch: async () => new Response('oops', { status: 503 }) },
    );
    await broken.pollOnce();
    expect((await broken.health()).ok).toBe(false);
    await integration.stop();
  });

  it('confirms state shortly after a command', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    try {
      const { integration, ctx, metas, cloud } = setup();
      for (const d of await integration.discover()) metas.set(d.externalId, d.meta!);
      await integration.start();
      await integration.execute(
        { externalId: 'plug1', meta: metas.get('plug1')!, capabilities: [] },
        { capability: 'OnOff', params: { on: true } },
      );
      expect(cloud.commands).toEqual([{ deviceId: 'plug1', commands: [{ code: 'switch_1', value: true }] }]);
      await vi.advanceTimersByTimeAsync(2500);
      expect(ctx.reportState).toHaveBeenCalledWith('plug1', {
        capabilities: expect.arrayContaining([{ type: 'OnOff', state: { on: true } }]),
      });
      await integration.stop();
    } finally {
      vi.useRealTimers();
    }
  });
});
