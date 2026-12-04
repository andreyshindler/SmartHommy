import type { FastifyPluginAsync } from 'fastify';
import { z } from 'zod';
import { ACCESS_TOKEN_TTL } from '../services/auth.js';

const loginBody = z.object({ username: z.string().min(1), password: z.string().min(1) });
const refreshBody = z.object({ refreshToken: z.string().min(1) });

export const authRoutes: FastifyPluginAsync = async (app) => {
  const { auth } = app.services;

  const tokens = async (refreshToken: string) => ({
    accessToken: app.jwt.sign({ sub: 'admin' }, { expiresIn: ACCESS_TOKEN_TTL }),
    refreshToken,
    tokenType: 'Bearer',
  });

  app.post(
    '/auth/login',
    { config: { rateLimit: { max: 5, timeWindow: '1 minute' } } },
    async (req, reply) => {
      const body = loginBody.parse(req.body);
      if (!(await auth.checkCredentials(body.username, body.password))) {
        return reply.status(401).send({ error: 'unauthorized', message: 'Wrong username or password' });
      }
      return tokens(await auth.issueRefreshToken());
    },
  );

  app.post(
    '/auth/refresh',
    { config: { rateLimit: { max: 30, timeWindow: '1 minute' } } },
    async (req, reply) => {
      const body = refreshBody.parse(req.body);
      const next = await auth.rotateRefreshToken(body.refreshToken);
      if (!next) return reply.status(401).send({ error: 'unauthorized', message: 'Refresh token is invalid or expired' });
      return tokens(next);
    },
  );

  app.post('/auth/logout', async (req, reply) => {
    const body = refreshBody.parse(req.body);
    await auth.revokeRefreshToken(body.refreshToken);
    return reply.status(204).send();
  });
};
