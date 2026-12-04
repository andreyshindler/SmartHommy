import type { FastifyPluginAsync } from 'fastify';

/**
 * Live updates. Connect to /api/v1/ws with `Authorization: Bearer <accessToken>`
 * (or `?token=<accessToken>` where headers cannot be set). Messages are the
 * HomeEvent objects from core/events.ts, JSON-encoded.
 */
export const wsRoutes: FastifyPluginAsync = async (app) => {
  app.get(
    '/ws',
    {
      websocket: true,
      onRequest: async (req, reply) => {
        const queryToken = (req.query as Record<string, string | undefined>).token;
        try {
          if (queryToken && !req.headers.authorization) {
            app.jwt.verify(queryToken);
          } else {
            await req.jwtVerify();
          }
        } catch {
          return reply.status(401).send({ error: 'unauthorized', message: 'Invalid or missing token' });
        }
      },
    },
    (socket) => {
      socket.send(JSON.stringify({ type: 'hello' }));
      const unsubscribe = app.services.bus.subscribe((event) => {
        if (socket.readyState === socket.OPEN) socket.send(JSON.stringify(event));
      });
      const ping = setInterval(() => {
        if (socket.readyState === socket.OPEN) socket.ping();
      }, 30_000);
      socket.on('close', () => {
        clearInterval(ping);
        unsubscribe();
      });
    },
  );
};
