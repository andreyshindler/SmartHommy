import type { FastifyPluginAsync } from 'fastify';
import type { Device, SensorKind } from '../core/model.js';

function sensorValues(devices: Device[], kind: SensorKind): number[] {
  const values: number[] = [];
  for (const d of devices) {
    if (!d.online) continue;
    for (const c of d.capabilities) {
      if (c.type === 'Sensor' && c.state.kind === kind && typeof c.state.value === 'number') values.push(c.state.value);
      if (kind === 'temperature' && c.type === 'Thermostat' && c.state.ambient !== undefined) values.push(c.state.ambient);
    }
  }
  return values;
}

const avg = (xs: number[]) => (xs.length ? Math.round((xs.reduce((a, b) => a + b, 0) / xs.length) * 10) / 10 : null);

/** Everything the Home dashboard needs in one request. */
export const homeRoutes: FastifyPluginAsync = async (app) => {
  const { devices, rooms, integrations } = app.services;

  app.get('/home', async () => {
    const [allDevices, allRooms, allIntegrations] = await Promise.all([devices.list(), rooms.list(), integrations.list()]);
    const power = sensorValues(allDevices, 'power');
    return {
      summary: {
        temperature: avg(sensorValues(allDevices, 'temperature')),
        humidity: avg(sensorValues(allDevices, 'humidity')),
        powerWatts: power.length ? Math.round(power.reduce((a, b) => a + b, 0) * 10) / 10 : null,
        devicesOnline: allDevices.filter((d) => d.online).length,
        devicesTotal: allDevices.length,
      },
      rooms: allRooms,
      devices: allDevices,
      integrations: allIntegrations.map(({ id, displayName, status, error }) => ({ id, displayName, status, error })),
    };
  });
};
