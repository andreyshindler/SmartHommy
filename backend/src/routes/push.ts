import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';

const registerBody = z.object({
  // FCM tokens are ~160 characters; leave room.
  token: z.string().min(20).max(4096),
  name: z.string().trim().min(1).max(60),
});
const tokenBody = z.object({ token: z.string().min(1).max(4096) });

/** Push notifications: setup for the app, the phones that get them, and a test. */
export const pushRoutes: FastifyPluginAsync = async (app) => {
  const { push } = app.services;

  app.get('/push', async () => ({
    configured: push.configured,
    // Public app values (they're in every APK built with google-services.json); the app starts Firebase with them.
    firebase: push.configured ? push.firebase : null,
    devices: await push.devices(),
  }));

  app.post('/push/devices', async (req) => {
    const { token, name } = registerBody.parse(req.body);
    return push.register(token, name);
  });

  /** A phone signing out or turning notifications off removes its own token. */
  app.post('/push/devices/unregister', async (req, reply) => {
    await push.unregisterToken(tokenBody.parse(req.body).token);
    return reply.status(204).send();
  });

  app.delete('/push/devices/:id', async (req, reply) => {
    await push.remove(z.object({ id: z.string().regex(/^[0-9a-f]{16}$/) }).parse(req.params).id);
    return reply.status(204).send();
  });

  app.post('/push/test', { config: { rateLimit: { max: 10, timeWindow: '1 minute' } } }, async () =>
    push.notify({ title: 'SmartHommy', body: 'Notifications work. Automations can now tell you things.', tag: 'test' }),
  );
};
