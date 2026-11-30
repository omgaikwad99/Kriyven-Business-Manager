import { buildUrl, setOfflineHandler, tokenStore } from '../api/client';
import { IdbQueueStore, MemoryQueueStore, OfflineQueue, type QueuedRequest } from './queue';

export const API_CACHE = 'kriyven-api';

let queue: OfflineQueue | null = null;

async function send(request: QueuedRequest): Promise<{ status: number; message?: string }> {
  const token = tokenStore.get();
  const headers: Record<string, string> = { Accept: 'application/json, application/problem+json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (request.idempotencyKey) headers['Idempotency-Key'] = request.idempotencyKey;
  let body: BodyInit | undefined;
  if (request.upload) {
    const form = new FormData();
    form.append(request.upload.part, request.upload.blob, request.upload.fileName);
    for (const [k, v] of Object.entries(request.upload.fields)) form.append(k, v);
    body = form;
  } else if (request.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(request.body);
  }
  const res = await fetch(buildUrl(request.path), { method: 'POST', headers, body });
  let message: string | undefined;
  if (!res.ok) {
    try {
      const problem = (await res.json()) as { detail?: string; title?: string; errors?: { path: string; message: string }[] };
      message = [problem.detail ?? problem.title, ...(problem.errors ?? []).map((e) => `${e.path}: ${e.message}`)]
        .filter(Boolean)
        .join(' · ');
    } catch {
      message = res.statusText;
    }
  }
  return { status: res.status, message };
}

export function offlineQueue(): OfflineQueue {
  if (!queue) {
    const store = typeof indexedDB !== 'undefined' ? new IdbQueueStore() : new MemoryQueueStore();
    queue = new OfflineQueue(store, send);
  }
  return queue;
}

/** Wires the API client to the queue and replays queued writes whenever the device is (back) online. */
export function startOfflineSync(): () => void {
  const q = offlineQueue();
  setOfflineHandler(async (write) => {
    await q.enqueue(write);
  });
  const flush = () => {
    if (navigator.onLine && tokenStore.get()) void q.flush();
  };
  window.addEventListener('online', flush);
  const timer = window.setInterval(flush, 30_000);
  flush();
  return () => {
    window.removeEventListener('online', flush);
    window.clearInterval(timer);
    setOfflineHandler(null);
  };
}

/** On logout: drop cached API responses and unsent writes so the next person on this device sees nothing. */
export async function clearOfflineData(): Promise<void> {
  await offlineQueue().clear().catch(() => undefined);
  if (typeof caches !== 'undefined') await caches.delete(API_CACHE).catch(() => false);
}
