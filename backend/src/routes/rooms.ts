import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';

const idParams = z.object({ id: z.string().uuid() });
const createBody = z.object({
  name: z.string().trim().min(1).max(60),
  icon: z.string().max(40).nullable().optional(),
  sortOrder: z.number().int().optional(),
});
const updateBody = createBody.partial().strict();

export const roomRoutes: FastifyPluginAsync = async (app) => {
  const { rooms } = app.services;

  app.get('/rooms', async () => ({ rooms: await rooms.list() }));

  app.post('/rooms', async (req, reply) => reply.status(201).send(await rooms.create(createBody.parse(req.body))));

  app.patch('/rooms/:id', async (req) => rooms.update(idParams.parse(req.params).id, updateBody.parse(req.body)));

  app.delete('/rooms/:id', async (req, reply) => {
    await rooms.remove(idParams.parse(req.params).id);
    return reply.status(204).send();
  });
};
