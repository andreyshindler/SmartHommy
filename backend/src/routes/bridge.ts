import type { FastifyPluginAsync } from 'fastify';
import { BRIDGE_TOKEN_PATTERN } from '../bridge/hub.js';
import { bridgeMessageSchema, type ServerMessage } from '../bridge/protocol.js';

/**
 * Where home bridges connect: a WebSocket to /api/v1/bridge with
 * `Authorization: Bearer <bridge token>`. The token is the bridge's own; it only
 * gets to do anything once an integration (e.g. Google Cast speakers) is set up with it.
 */
export const bridgeRoutes: FastifyPluginAsync = async (app) => {
  const hub = app.services.bridges;
  app.get(
    '/bridge',
    {
      websocket: true,
      config: { rateLimit: { max: 20, timeWindow: '1 minute' } },
      onRequest: async (req, reply) => {
        const token = /^Bearer (.+)$/.exec(req.headers.authorization ?? '')?.[1];
        if (!token || !BRIDGE_TOKEN_PATTERN.test(token)) {
          return reply.status(401).send({ error: 'unauthorized', message: 'Missing or malformed bridge token' });
        }
      },
    },
    (socket, req) => {
      const token = /^Bearer (.+)$/.exec(req.headers.authorization ?? '')![1]!;
      const link = {
        send: (m: ServerMessage) => {
          if (socket.readyState === socket.OPEN) socket.send(JSON.stringify(m));
        },
        close: (code: number, reason: string) => socket.close(code, reason),
      };
      const channel = hub.accept(token, link);
      if (!channel) {
        socket.close(4429, 'Too many unpaired bridges');
        return;
      }
      socket.on('message', (raw) => {
        let parsed;
        try {
          parsed = bridgeMessageSchema.safeParse(JSON.parse(String(raw)));
        } catch {
          parsed = null;
        }
        if (!parsed?.success) {
          req.log.warn('Ignoring a malformed message from the home bridge');
          return;
        }
        channel.receive(parsed.data);
      });
      const ping = setInterval(() => {
        if (socket.readyState === socket.OPEN) socket.ping();
      }, 30_000);
      socket.on('close', () => {
        clearInterval(ping);
        channel.disconnect(link);
        req.log.info('Home bridge disconnected');
      });
    },
  );
};
