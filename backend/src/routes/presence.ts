import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';

const phoneParams = z.object({ id: z.string().uuid() });
const reportBody = z.object({ name: z.string().trim().min(1).max(60), home: z.boolean() });

/** Arrive / leave home: phones report crossing their geofence. */
export const presenceRoutes: FastifyPluginAsync = async (app) => {
  const { presence } = app.services;

  app.get('/presence', async () => presence.status());

  app.put('/presence/phones/:id', async (req) => {
    const { name, home } = reportBody.parse(req.body);
    return presence.report(phoneParams.parse(req.params).id, name, home);
  });

  app.delete('/presence/phones/:id', async (req) => presence.remove(phoneParams.parse(req.params).id));
};
