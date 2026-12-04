import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';

const idParams = z.object({ id: z.string().regex(/^[a-z0-9_-]{1,40}$/) });

export const integrationRoutes: FastifyPluginAsync = async (app) => {
  const { integrations } = app.services;

  app.get('/integrations', async () => ({ integrations: await integrations.list() }));

  app.get('/integrations/available', async () => ({ integrations: integrations.available() }));

  app.post(
    '/integrations/:id/connect',
    { config: { rateLimit: { max: 10, timeWindow: '1 minute' } } },
    async (req) => integrations.connect(idParams.parse(req.params).id, req.body),
  );

  app.post('/integrations/:id/sync', async (req) => integrations.sync(idParams.parse(req.params).id));

  app.delete('/integrations/:id', async (req, reply) => {
    await integrations.disconnect(idParams.parse(req.params).id);
    return reply.status(204).send();
  });
};
