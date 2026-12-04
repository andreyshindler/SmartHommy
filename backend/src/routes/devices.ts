import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';
import { commandSchema } from '../core/model.js';

const idParams = z.object({ id: z.string() });
const listQuery = z.object({ room: z.string().uuid().optional() });
const patchBody = z
  .object({
    name: z.string().trim().min(1).max(80).nullable().optional(),
    roomId: z.string().uuid().nullable().optional(),
    favourite: z.boolean().optional(),
  })
  .strict();

export const deviceRoutes: FastifyPluginAsync = async (app) => {
  const { devices } = app.services;

  app.get('/devices', async (req) => {
    const q = listQuery.parse(req.query);
    return { devices: await devices.list({ roomId: q.room }) };
  });

  app.get('/devices/:id', async (req) => devices.get(idParams.parse(req.params).id));

  app.patch('/devices/:id', async (req) => devices.update(idParams.parse(req.params).id, patchBody.parse(req.body)));

  app.post('/devices/:id/commands', async (req) => {
    const { id } = idParams.parse(req.params);
    return devices.execute(id, commandSchema.parse(req.body));
  });
};
