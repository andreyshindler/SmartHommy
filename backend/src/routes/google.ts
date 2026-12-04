import type { FastifyPluginAsync, FastifyReply } from 'fastify';
import { z } from 'zod';
import { OAuthError } from '../google/oauth.js';
import { googleSettingsPatchSchema } from '../google/service.js';

const escape = (s: string) =>
  s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]!);

const authorizeParams = z.object({
  client_id: z.string().optional(),
  redirect_uri: z.string().optional(),
  response_type: z.string().optional(),
  state: z.string().max(2000).optional(),
});
const loginBody = authorizeParams.extend({ username: z.string().default(''), password: z.string().default('') });

/** Google's account-linking sign-in page, in the app's colours. */
function page(title: string, body: string): string {
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escape(title)} · SmartHommy</title>
<style>
  body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0D1015;color:#F2F4F7;font:16px/1.5 system-ui,-apple-system,Roboto,sans-serif}
  main{width:100%;max-width:360px;padding:28px}
  h1{font-size:26px;margin:0 0 6px} p{color:#9AA3B2;margin:0 0 22px}
  label{display:block;font-size:13px;color:#9AA3B2;margin:14px 0 6px}
  input{box-sizing:border-box;width:100%;padding:14px;border-radius:14px;border:1px solid #262C36;background:#161A21;color:#F2F4F7;font-size:16px}
  input:focus{outline:2px solid #F7B538;border-color:transparent}
  button{width:100%;margin-top:24px;padding:14px;border:0;border-radius:24px;background:#F7B538;color:#0D1015;font-size:16px;font-weight:600;cursor:pointer}
  .error{color:#FF7A59;margin:14px 0 0}
</style></head><body><main>${body}</main></body></html>`;
}

function loginPage(params: z.infer<typeof authorizeParams>, error?: string): string {
  const hidden = (['client_id', 'redirect_uri', 'response_type', 'state'] as const)
    .map((k) => (params[k] !== undefined ? `<input type="hidden" name="${k}" value="${escape(params[k]!)}">` : ''))
    .join('');
  return page(
    'Link with Google',
    `<h1>Link with Google</h1>
<p>Sign in to your SmartHommy server to let Google Assistant and the Google Home app control your devices and scenes.</p>
<form method="post" action="/oauth/authorize">${hidden}
<label for="u">Username</label><input id="u" name="username" autocomplete="username" required autofocus>
<label for="p">Password</label><input id="p" name="password" type="password" autocomplete="current-password" required>
${error ? `<p class="error" role="alert">${escape(error)}</p>` : ''}
<button type="submit">Sign in and link</button>
</form>`,
  );
}

function sendHtml(reply: FastifyReply, status: number, html: string) {
  return reply
    .status(status)
    .header('content-type', 'text/html; charset=utf-8')
    .header('cache-control', 'no-store')
    .header('referrer-policy', 'no-referrer')
    .header('x-frame-options', 'DENY')
    .header(
      'content-security-policy',
      "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; " +
        "form-action 'self' https://oauth-redirect.googleusercontent.com https://oauth-redirect-sandbox.googleusercontent.com",
    )
    .send(html);
}

/**
 * Public endpoints Google calls: OAuth account linking (/oauth/authorize,
 * /oauth/token) and smart-home fulfillment (/google/fulfillment). Registered
 * only when Google is configured.
 */
export const googlePublicRoutes: FastifyPluginAsync = async (app) => {
  const google = app.services.google!;
  const { oauth } = google;
  const { auth } = app.services;

  // Google and the sign-in form post form-encoded bodies.
  app.addContentTypeParser('application/x-www-form-urlencoded', { parseAs: 'string' }, (_req, body, done) => {
    done(null, Object.fromEntries(new URLSearchParams(body as string)));
  });

  app.get('/oauth/authorize', async (req, reply) => {
    const params = authorizeParams.parse(req.query);
    try {
      oauth.checkAuthorizeRequest(params);
    } catch (err) {
      return sendHtml(reply, 400, page('Can’t link', `<h1>Can’t link</h1><p>${escape((err as Error).message)}. Check the client ID and project in Google's developer console against your server's .env.</p>`));
    }
    return sendHtml(reply, 200, loginPage(params));
  });

  app.post(
    '/oauth/authorize',
    { config: { rateLimit: { max: 5, timeWindow: '1 minute' } } },
    async (req, reply) => {
      const body = loginBody.parse(req.body ?? {});
      try {
        oauth.checkAuthorizeRequest(body);
      } catch (err) {
        return sendHtml(reply, 400, page('Can’t link', `<h1>Can’t link</h1><p>${escape((err as Error).message)}.</p>`));
      }
      if (!(await auth.checkCredentials(body.username, body.password))) {
        return sendHtml(reply, 401, loginPage(body, 'Wrong username or password'));
      }
      const target = new URL(body.redirect_uri!);
      target.searchParams.set('code', await oauth.issueCode(body.redirect_uri!));
      if (body.state !== undefined) target.searchParams.set('state', body.state);
      req.log.info('Google account linking: code issued');
      return reply.header('cache-control', 'no-store').redirect(target.toString(), 302);
    },
  );

  app.post(
    '/oauth/token',
    { config: { rateLimit: { max: 60, timeWindow: '1 minute' } } },
    async (req, reply) => {
      const body = (req.body ?? {}) as Record<string, string | undefined>;
      reply.header('cache-control', 'no-store').header('pragma', 'no-cache');
      try {
        // Client credentials in the body, or HTTP Basic.
        let { client_id: clientId, client_secret: clientSecret } = body;
        const basic = req.headers.authorization?.match(/^Basic (.+)$/i)?.[1];
        if (basic) {
          const decoded = Buffer.from(basic, 'base64').toString('utf8');
          const i = decoded.indexOf(':');
          clientId = decodeURIComponent(decoded.slice(0, i));
          clientSecret = decodeURIComponent(decoded.slice(i + 1));
        }
        oauth.checkClient(clientId, clientSecret);
        switch (body.grant_type) {
          case 'authorization_code':
            if (!body.code) throw new OAuthError('invalid_request', 'code is required');
            return await oauth.exchangeCode(body.code, body.redirect_uri);
          case 'refresh_token':
            if (!body.refresh_token) throw new OAuthError('invalid_request', 'refresh_token is required');
            return await oauth.refresh(body.refresh_token);
          default:
            throw new OAuthError('unsupported_grant_type', 'Use authorization_code or refresh_token');
        }
      } catch (err) {
        if (err instanceof OAuthError) {
          req.log.info({ error: err.error }, 'Google token request refused');
          return reply.status(err.error === 'invalid_client' ? 401 : 400).send({ error: err.error, error_description: err.message });
        }
        throw err;
      }
    },
  );

  app.post('/google/fulfillment', async (req, reply) => {
    const token = req.headers.authorization?.match(/^Bearer (.+)$/i)?.[1];
    const grantId = token ? await oauth.verifyAccess(token) : null;
    if (!grantId) return reply.status(401).send({ error: 'unauthorized', message: 'Invalid or expired access token' });
    return google.fulfill(req.body, grantId);
  });
};

/** The app's view of the Google link: status, what Google may see, sync and unlink. */
export const googleApiRoutes: FastifyPluginAsync = async (app) => {
  const google = app.services.google;

  app.get('/google', async (req) => {
    const base = `${req.protocol}://${req.host}`;
    if (!google) return { configured: false, fulfillmentUrl: `${base}/google/fulfillment`, authorizeUrl: `${base}/oauth/authorize`, tokenUrl: `${base}/oauth/token` };
    return {
      configured: true,
      fulfillmentUrl: `${base}/google/fulfillment`,
      authorizeUrl: `${base}/oauth/authorize`,
      tokenUrl: `${base}/oauth/token`,
      ...(await google.status()),
    };
  });

  app.patch('/google', async (req, reply) => {
    if (!google) return reply.status(409).send({ error: 'not_configured', message: 'Google isn’t set up on the server' });
    return google.updateSettings(googleSettingsPatchSchema.parse(req.body));
  });

  app.post('/google/sync', async (req, reply) => {
    if (!google) return reply.status(409).send({ error: 'not_configured', message: 'Google isn’t set up on the server' });
    const error = await google.requestSync();
    if (error) return reply.status(409).send({ error: 'sync_failed', message: error });
    return { ok: true };
  });

  app.delete('/google/link', async (_req, reply) => {
    if (!google) return reply.status(409).send({ error: 'not_configured', message: 'Google isn’t set up on the server' });
    await google.unlink();
    return reply.status(204).send();
  });
};
