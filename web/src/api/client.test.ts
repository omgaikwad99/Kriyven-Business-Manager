import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  apiRequest,
  apiUpload,
  ApiError,
  mapFieldErrors,
  parseErrorResponse,
  QUEUED_OFFLINE,
  setOfflineHandler,
  tokenStore,
  UNAUTHORIZED_EVENT,
} from './client';

afterEach(() => vi.unstubAllGlobals());

describe('API client', () => {
  it('parses RFC 7807 problems into typed errors with field errors', async () => {
    const res = new Response(JSON.stringify({ status: 422, title: 'Unprocessable Entity', detail: 'Configuration is invalid',
      code: 'CONFIG_INVALID', errors: [{ path: 'entities[0].fields[2].target', message: "Unknown entity 'pet'" }] }),
    { status: 422, headers: { 'Content-Type': 'application/problem+json' } });
    const err = await parseErrorResponse(res);
    expect(err).toBeInstanceOf(ApiError);
    expect(err.code).toBe('CONFIG_INVALID');
    expect(err.message).toBe('Configuration is invalid');
    expect(err.fieldErrors).toEqual([{ path: 'entities[0].fields[2].target', message: "Unknown entity 'pet'" }]);
  });

  it('tolerates non-JSON error bodies', async () => {
    const err = await parseErrorResponse(new Response('Bad gateway', { status: 502 }));
    expect(err.code).toBe('HTTP_502');
    expect(err.message).toBe('Bad gateway');
  });

  it('sends the bearer token and Idempotency-Key, and clears the token on 401', async () => {
    tokenStore.set('abc');
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({ code: 'UNAUTHENTICATED' }), { status: 401 }));
    vi.stubGlobal('fetch', fetchMock);
    const onUnauthorized = vi.fn();
    window.addEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
    await expect(apiRequest('/x', { method: 'POST', body: {}, headers: { 'Idempotency-Key': 'k1' } })).rejects.toMatchObject({ status: 401 });
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe('/api/x');
    expect(init.headers.Authorization).toBe('Bearer abc');
    expect(init.headers['Idempotency-Key']).toBe('k1');
    expect(tokenStore.get()).toBeNull();
    expect(onUnauthorized).toHaveBeenCalled();
    window.removeEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
  });

  it.each(['JSON', 'upload'])('preserves a newer login after a delayed %s 401', async (kind) => {
    tokenStore.set('previous-session');
    let finish!: (response: Response) => void;
    vi.stubGlobal('fetch', () => new Promise<Response>((resolve) => { finish = resolve; }));
    const request = kind === 'JSON' ? apiRequest('/auth/me') :
      apiUpload('/documents', { part: 'file', blob: new Blob(['test']), fileName: 'test.txt' });
    tokenStore.set('new-session');
    finish(new Response('{}', { status: 401 }));
    await expect(request).rejects.toMatchObject({ status: 401 });
    expect(tokenStore.get()).toBe('new-session');
  });

  it('maps server error paths onto form fields', () => {
    const { byField, unmatched } = mapFieldErrors(
      [{ path: 'data.price', message: 'must be at least 0' }, { path: 'version', message: 'is required' }], ['price', 'name']);
    expect(byField).toEqual({ price: 'must be at least 0' });
    expect(unmatched).toEqual(['version: is required']);
  });

  it('queues idempotent writes on the device when the network is down', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')));
    const handler = vi.fn().mockResolvedValue(undefined);
    setOfflineHandler(handler);
    try {
      await expect(apiRequest('/businesses/b/stock/movements', {
        method: 'POST', body: { quantity: 2 }, headers: { 'Idempotency-Key': 'k9' }, offline: 'Stock receipt 2',
      })).rejects.toMatchObject({ code: QUEUED_OFFLINE });
      expect(handler).toHaveBeenCalledWith({ path: '/businesses/b/stock/movements', body: { quantity: 2 },
        idempotencyKey: 'k9', label: 'Stock receipt 2' });

      // Without an idempotency key a replay could duplicate the write, so it is not queued.
      await expect(apiRequest('/x', { method: 'POST', body: {}, offline: 'unsafe' })).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
      expect(handler).toHaveBeenCalledTimes(1);
    } finally {
      setOfflineHandler(null);
    }
  });
});
