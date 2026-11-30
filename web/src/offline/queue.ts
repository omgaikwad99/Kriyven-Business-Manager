/**
 * Offline write queue. When the network is down, safe writes (records, stock movements, money entries, document
 * uploads) are stored on the device and replayed in order when connectivity returns. Every queued write carries an
 * idempotency key (or is content-deduplicated by the server), so a replay can never create duplicates.
 */

export interface QueuedUpload {
  part: string;
  fileName: string;
  blob: Blob;
  fields: Record<string, string>;
}

export interface QueuedRequest {
  id: string;
  path: string;
  body?: unknown;
  upload?: QueuedUpload;
  idempotencyKey?: string;
  label: string;
  createdAt: string;
  attempts: number;
  status: 'pending' | 'failed';
  error?: string;
}

export type NewQueuedRequest = Pick<QueuedRequest, 'path' | 'body' | 'upload' | 'idempotencyKey' | 'label'>;

export interface QueueStore {
  list(): Promise<QueuedRequest[]>;
  put(request: QueuedRequest): Promise<void>;
  remove(id: string): Promise<void>;
  clear(): Promise<void>;
}

/** Sends one queued request; resolves with the HTTP status, rejects on network failure. */
export type QueueSender = (request: QueuedRequest) => Promise<{ status: number; message?: string }>;

export interface FlushResult {
  sent: number;
  failed: number;
  remaining: number;
}

export class MemoryQueueStore implements QueueStore {
  private items = new Map<string, QueuedRequest>();
  async list() {
    return [...this.items.values()].sort((a, b) => a.createdAt.localeCompare(b.createdAt));
  }
  async put(request: QueuedRequest) {
    this.items.set(request.id, request);
  }
  async remove(id: string) {
    this.items.delete(id);
  }
  async clear() {
    this.items.clear();
  }
}

const DB_NAME = 'kriyven-offline';
const STORE = 'requests';

/** IndexedDB store (persists across reloads; Blobs are stored natively). */
export class IdbQueueStore implements QueueStore {
  private db: Promise<IDBDatabase>;

  constructor(factory: IDBFactory = indexedDB) {
    this.db = new Promise((resolve, reject) => {
      const open = factory.open(DB_NAME, 1);
      open.onupgradeneeded = () => open.result.createObjectStore(STORE, { keyPath: 'id' });
      open.onsuccess = () => resolve(open.result);
      open.onerror = () => reject(open.error);
    });
  }

  private async tx<T>(mode: IDBTransactionMode, run: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
    const db = await this.db;
    return new Promise((resolve, reject) => {
      const request = run(db.transaction(STORE, mode).objectStore(STORE));
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
  }

  async list() {
    const all = await this.tx<QueuedRequest[]>('readonly', (s) => s.getAll() as IDBRequest<QueuedRequest[]>);
    return all.sort((a, b) => a.createdAt.localeCompare(b.createdAt));
  }
  async put(request: QueuedRequest) {
    await this.tx('readwrite', (s) => s.put(request));
  }
  async remove(id: string) {
    await this.tx('readwrite', (s) => s.delete(id));
  }
  async clear() {
    await this.tx('readwrite', (s) => s.clear());
  }
}

function newId(): string {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) return crypto.randomUUID();
  return `${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

export class OfflineQueue {
  private listeners = new Set<() => void>();
  private flushing: Promise<FlushResult> | null = null;

  constructor(
    private readonly store: QueueStore,
    private readonly send: QueueSender,
    private readonly now: () => Date = () => new Date(),
  ) {}

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private changed() {
    this.listeners.forEach((l) => l());
  }

  list(): Promise<QueuedRequest[]> {
    return this.store.list();
  }

  async enqueue(request: NewQueuedRequest): Promise<QueuedRequest> {
    const queued: QueuedRequest = {
      ...request,
      id: newId(),
      createdAt: this.now().toISOString(),
      attempts: 0,
      status: 'pending',
    };
    await this.store.put(queued);
    this.changed();
    return queued;
  }

  async discard(id: string): Promise<void> {
    await this.store.remove(id);
    this.changed();
  }

  async clear(): Promise<void> {
    await this.store.clear();
    this.changed();
  }

  /**
   * Replays pending requests oldest-first. Stops at the first network error or server-side problem (5xx, 429, 401)
   * so order is preserved; requests the server rejects (other 4xx) are parked as "failed" for the user to review.
   */
  flush(): Promise<FlushResult> {
    if (!this.flushing) {
      this.flushing = this.doFlush().finally(() => {
        this.flushing = null;
      });
    }
    return this.flushing;
  }

  private async doFlush(): Promise<FlushResult> {
    let sent = 0;
    let failed = 0;
    for (const request of await this.store.list()) {
      if (request.status !== 'pending') continue;
      let result: { status: number; message?: string };
      try {
        result = await this.send(request);
      } catch {
        break;
      }
      if (result.status >= 200 && result.status < 300) {
        await this.store.remove(request.id);
        sent++;
      } else if (result.status >= 500 || result.status === 429 || result.status === 401 || result.status === 408) {
        await this.store.put({ ...request, attempts: request.attempts + 1, error: result.message });
        break;
      } else {
        await this.store.put({ ...request, attempts: request.attempts + 1, status: 'failed', error: result.message });
        failed++;
      }
    }
    const remaining = (await this.store.list()).length;
    this.changed();
    return { sent, failed, remaining };
  }
}
