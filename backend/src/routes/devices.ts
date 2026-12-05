import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';
import { commandSchema } from '../core/model.js';
import { isSpeaker } from '../services/automations.js';
import { BadRequestError, NotFoundError } from '../services/devices.js';

const idParams = z.object({ id: z.string() });
const listQuery = z.object({ room: z.string().uuid().optional() });
const patchBody = z
  .object({
    name: z.string().trim().min(1).max(80).nullable().optional(),
    roomId: z.string().uuid().nullable().optional(),
    favourite: z.boolean().optional(),
  })
  .strict();

const announceBody = z
  .object({
    deviceIds: z.array(z.string().uuid()).min(1).max(20),
    message: z.string().trim().min(1).max(300),
    volume: z.number().int().min(0).max(100).optional(),
  })
  .strict();

export const deviceRoutes: FastifyPluginAsync = async (app) => {
  const { devices } = app.services;

  /** Speak a message on speakers now; answers once it has been said. */
  app.post('/devices/announce', { config: { rateLimit: { max: 20, timeWindow: '1 minute' } } }, async (req, reply) => {
    const body = announceBody.parse(req.body);
    for (const id of body.deviceIds) {
      const d = await devices.get(id);
      if (!isSpeaker(d)) throw new BadRequestError(`${d.name} can't make announcements`);
    }
    try {
      await app.services.integrations.announce(body.deviceIds, body.message, body.volume);
    } catch (err) {
      if (err instanceof BadRequestError) throw err;
      return reply.status(502).send({ error: 'bad_gateway', message: err instanceof Error ? err.message : String(err) });
    }
    return reply.status(204).send();
  });

  app.get('/devices', async (req) => {
    const q = listQuery.parse(req.query);
    return { devices: await devices.list({ roomId: q.room }) };
  });

  app.get('/devices/:id', async (req) => devices.get(idParams.parse(req.params).id));

  app.patch('/devices/:id', async (req) => devices.update(idParams.parse(req.params).id, patchBody.parse(req.body)));

  app.post('/devices/:id/commands', async (req, reply) => {
    const { id } = idParams.parse(req.params);
    const cmd = commandSchema.parse(req.body);
    try {
      return await devices.execute(id, cmd);
    } catch (err) {
      // The device or its cloud refused or couldn't be reached: say why, rather than "internal error".
      if (err instanceof BadRequestError || err instanceof NotFoundError || (err as { name?: string }).name === 'UnsupportedCommandError') throw err;
      return reply.status(502).send({ error: 'bad_gateway', message: err instanceof Error ? err.message : String(err) });
    }
  });
};
