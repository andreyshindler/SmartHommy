import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';
import { automationInputSchema, sceneInputSchema } from '../core/automation.js';
import { settingsPatchSchema } from '../services/settings.js';

const idParams = z.object({ id: z.string().uuid() });

/** Scenes, automations and the home settings they depend on (time zone, location). */
export const automationRoutes: FastifyPluginAsync = async (app) => {
  const { scenes, automations, settings } = app.services;

  app.get('/scenes', async () => ({ scenes: await scenes.list() }));
  app.post('/scenes', async (req, reply) => reply.status(201).send(await scenes.create(sceneInputSchema.parse(req.body))));
  app.patch('/scenes/:id', async (req) =>
    scenes.update(idParams.parse(req.params).id, sceneInputSchema.partial().strict().parse(req.body)),
  );
  app.delete('/scenes/:id', async (req, reply) => {
    await scenes.remove(idParams.parse(req.params).id);
    return reply.status(204).send();
  });
  app.post('/scenes/:id/run', async (req) => scenes.run(idParams.parse(req.params).id));

  app.get('/automations', async () => ({ automations: await automations.list() }));
  app.post('/automations', async (req, reply) =>
    reply.status(201).send(await automations.create(automationInputSchema.parse(req.body))),
  );
  app.get('/automations/:id', async (req) => automations.get(idParams.parse(req.params).id));
  app.patch('/automations/:id', async (req) =>
    automations.update(
      idParams.parse(req.params).id,
      automationInputSchema.partial().strict().parse(req.body) as Partial<z.infer<typeof automationInputSchema>>,
    ),
  );
  app.delete('/automations/:id', async (req, reply) => {
    await automations.remove(idParams.parse(req.params).id);
    return reply.status(204).send();
  });
  app.post('/automations/:id/run', async (req) => automations.runNow(idParams.parse(req.params).id));
  app.get('/automations/:id/runs', async (req) => ({ runs: await automations.runs(idParams.parse(req.params).id) }));

  app.get('/settings', async () => settings.get());
  app.patch('/settings', async (req) => settings.update(settingsPatchSchema.parse(req.body)));
};
