import { describe, expect, it, vi } from 'vitest';
import { MemoryQueueStore, OfflineQueue, type QueuedRequest } from './queue';

function queueWith(responses: (number | 'network')[]) {
  const sent: string[] = [];
  const send = vi.fn(async (r: QueuedRequest) => {
    const next = responses.shift();
    if (next === 'network' || next === undefined) throw new TypeError('Failed to fetch');
    sent.push(r.label);
    return { status: next, message: next >= 400 ? 'rejected' : undefined };
  });
  let tick = 0;
  const queue = new OfflineQueue(new MemoryQueueStore(), send, () => new Date(Date.UTC(2026, 0, 1, 0, 0, tick++)));
  return { queue, sent, send };
}

describe('offline queue', () => {
  it('replays writes in the order they were made and removes them once accepted', async () => {
    const { queue, sent } = queueWith([201, 201]);
    await queue.enqueue({ path: '/a', body: {}, idempotencyKey: 'k1', label: 'first' });
    await queue.enqueue({ path: '/b', body: {}, idempotencyKey: 'k2', label: 'second' });
    const result = await queue.flush();
    expect(sent).toEqual(['first', 'second']);
    expect(result).toEqual({ sent: 2, failed: 0, remaining: 0 });
  });

  it('stops at a network error or server problem and keeps everything for later', async () => {
    const { queue } = queueWith(['network']);
    await queue.enqueue({ path: '/a', idempotencyKey: 'k1', label: 'first' });
    await queue.enqueue({ path: '/b', idempotencyKey: 'k2', label: 'second' });
    expect(await queue.flush()).toEqual({ sent: 0, failed: 0, remaining: 2 });

    const server = queueWith([201, 503]);
    await server.queue.enqueue({ path: '/a', idempotencyKey: 'k1', label: 'first' });
    await server.queue.enqueue({ path: '/b', idempotencyKey: 'k2', label: 'second' });
    await server.queue.enqueue({ path: '/c', idempotencyKey: 'k3', label: 'third' });
    expect(await server.queue.flush()).toEqual({ sent: 1, failed: 0, remaining: 2 });
    expect((await server.queue.list()).map((r) => r.status)).toEqual(['pending', 'pending']);
  });

  it('parks writes the server rejects so the person can review or discard them', async () => {
    const { queue } = queueWith([422, 201]);
    await queue.enqueue({ path: '/a', idempotencyKey: 'k1', label: 'bad' });
    await queue.enqueue({ path: '/b', idempotencyKey: 'k2', label: 'good' });
    expect(await queue.flush()).toEqual({ sent: 1, failed: 1, remaining: 1 });
    const [parked] = await queue.list();
    expect(parked).toMatchObject({ label: 'bad', status: 'failed', error: 'rejected', attempts: 1 });
    // Failed items are not retried automatically.
    expect(await queue.flush()).toEqual({ sent: 0, failed: 0, remaining: 1 });
    await queue.discard(parked.id);
    expect(await queue.list()).toEqual([]);
  });

  it('runs one replay at a time and notifies subscribers', async () => {
    const { queue, send } = queueWith([201]);
    const listener = vi.fn();
    queue.subscribe(listener);
    await queue.enqueue({ path: '/a', idempotencyKey: 'k1', label: 'only' });
    const [a, b] = await Promise.all([queue.flush(), queue.flush()]);
    expect(a).toBe(b);
    expect(send).toHaveBeenCalledTimes(1);
    expect(listener).toHaveBeenCalled();
  });
});
