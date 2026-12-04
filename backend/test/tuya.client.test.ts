import { createHash, createHmac } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { buildUrlPath, sign, stringToSign, TuyaApiError, TuyaClient } from '../src/integrations/tuya/client.js';
import { FakeTuyaCloud, sampleDevices } from './fakeTuyaCloud.js';

const creds = { accessId: 'test-access-id', accessSecret: 'test-access-secret' };

describe('Tuya signing', () => {
  it('sorts query parameters by key', () => {
    expect(buildUrlPath('/v1.0/token', { grant_type: 1 })).toBe('/v1.0/token?grant_type=1');
    expect(buildUrlPath('/x', { size: 100, last_row_key: 'abc', a: undefined })).toBe('/x?last_row_key=abc&size=100');
    expect(buildUrlPath('/x')).toBe('/x');
  });

  it('builds the string-to-sign with the body hash', () => {
    const emptyHash = createHash('sha256').update('').digest('hex');
    expect(stringToSign('get', '/v1.0/token?grant_type=1', '')).toBe(`GET\n${emptyHash}\n\n/v1.0/token?grant_type=1`);
    const body = '{"commands":[{"code":"switch_led","value":true}]}';
    expect(stringToSign('POST', '/p', body).split('\n')[1]).toBe(createHash('sha256').update(body).digest('hex'));
  });

  it('signs token requests without, and business requests with, the access token', () => {
    const base = { ...creds, t: '1700000000000', nonce: 'n-1', stringToSign: 'STS' };
    const hmac = (s: string) => createHmac('sha256', creds.accessSecret).update(s).digest('hex').toUpperCase();
    expect(sign(base)).toBe(hmac(`${creds.accessId}1700000000000n-1STS`));
    expect(sign({ ...base, accessToken: 'TOKEN' })).toBe(hmac(`${creds.accessId}TOKEN1700000000000n-1STS`));
    expect(sign(base)).toMatch(/^[0-9A-F]{64}$/);
  });
});

describe('TuyaClient', () => {
  it('gets a token, reuses it, and signs requests the cloud accepts', async () => {
    const cloud = new FakeTuyaCloud({ ...creds, devices: sampleDevices() });
    const client = new TuyaClient({ ...creds, region: 'eu', fetch: cloud.fetch });

    await client.request('GET', '/v1.0/iot-03/devices/bulb1/status');
    await client.request('POST', '/v1.0/iot-03/devices/bulb1/commands', undefined, {
      commands: [{ code: 'switch_led', value: false }],
    });

    expect(cloud.tokenCount).toBe(1);
    expect(cloud.device('bulb1').status.switch_led).toBe(false);
    const tokenReq = cloud.requests[0]!;
    expect(tokenReq.path).toBe('/v1.0/token');
    expect(tokenReq.headers.access_token).toBeUndefined();
    expect(cloud.requests[1]!.headers.access_token).toBe('tok-1');
  });

  it('fetches a new token once when Tuya reports it invalid', async () => {
    const cloud = new FakeTuyaCloud({ ...creds, devices: sampleDevices() });
    const client = new TuyaClient({ ...creds, region: 'eu', fetch: cloud.fetch });
    await client.request('GET', '/v1.0/iot-03/devices/bulb1/status');
    cloud.expireTokens();
    await client.request('GET', '/v1.0/iot-03/devices/bulb1/status');
    expect(cloud.tokenCount).toBe(2);
  });

  it('surfaces Tuya errors, e.g. wrong secret', async () => {
    const cloud = new FakeTuyaCloud({ ...creds, devices: [] });
    const client = new TuyaClient({ ...creds, accessSecret: 'wrong', region: 'eu', fetch: cloud.fetch });
    await expect(client.request('GET', '/v1.0/iot-01/associated-users/devices')).rejects.toBeInstanceOf(TuyaApiError);
    await expect(client.request('GET', '/v1.0/iot-01/associated-users/devices')).rejects.toThrow(/sign invalid/);
  });

  it('rejects unknown regions', () => {
    expect(() => new TuyaClient({ ...creds, region: 'mars' as never })).toThrow(/region/);
  });
});
