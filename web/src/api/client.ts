import type { Problem, ProblemFieldError } from './types';

export const API_BASE = '/api';
export const TOKEN_STORAGE_KEY = 'kriyven.token';
/** Dispatched on window when an authenticated request gets 401 (token is cleared first). */
export const UNAUTHORIZED_EVENT = 'kriyven:unauthorized';

/** Typed error for every failed API call (RFC 7807 problem details). */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly title?: string;
  readonly detail?: string;
  readonly fieldErrors: ProblemFieldError[];

  constructor(
    status: number,
    code: string,
    message: string,
    fieldErrors: ProblemFieldError[] = [],
    title?: string,
    detail?: string,
  ) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.fieldErrors = fieldErrors;
    this.title = title;
    this.detail = detail;
  }
}

export function isApiError(e: unknown): e is ApiError {
  return e instanceof ApiError;
}

export const tokenStore = {
  get(): string | null {
    try {
      return localStorage.getItem(TOKEN_STORAGE_KEY);
    } catch {
      return null;
    }
  },
  set(token: string): void {
    localStorage.setItem(TOKEN_STORAGE_KEY, token);
  },
  clear(): void {
    try {
      localStorage.removeItem(TOKEN_STORAGE_KEY);
    } catch {
      /* storage unavailable */
    }
  },
};

const DEFAULT_CODES: Record<number, string> = {
  400: 'BAD_REQUEST',
  401: 'UNAUTHENTICATED',
  403: 'FORBIDDEN',
  404: 'NOT_FOUND',
  409: 'CONFLICT',
  422: 'VALIDATION_FAILED',
  429: 'RATE_LIMITED',
  503: 'SERVICE_UNAVAILABLE',
};

export function defaultCodeForStatus(status: number): string {
  return DEFAULT_CODES[status] ?? `HTTP_${status}`;
}

function normalizeFieldErrors(raw: unknown): ProblemFieldError[] {
  if (!Array.isArray(raw)) return [];
  return raw
    .filter((e): e is Record<string, unknown> => !!e && typeof e === 'object')
    .map((e) => ({
      path: String(e.path ?? e.field ?? ''),
      message: String(e.message ?? e.detail ?? ''),
    }));
}

/** Converts a non-OK fetch Response into an ApiError, tolerating non-JSON bodies. */
export async function parseErrorResponse(res: Response): Promise<ApiError> {
  let text = '';
  try {
    text = await res.text();
  } catch {
    text = '';
  }
  let body: unknown = null;
  if (text) {
    try {
      body = JSON.parse(text);
    } catch {
      body = null;
    }
  }
  if (body && typeof body === 'object' && !Array.isArray(body)) {
    const p = body as Problem & Record<string, unknown>;
    const code = typeof p.code === 'string' && p.code ? p.code : defaultCodeForStatus(res.status);
    const message = p.detail || p.title || res.statusText || code;
    return new ApiError(res.status, code, message, normalizeFieldErrors(p.errors), p.title, p.detail);
  }
  const fallback = text && text.length < 300 ? text : res.statusText || `HTTP ${res.status}`;
  return new ApiError(res.status, defaultCodeForStatus(res.status), fallback);
}

export type QueryValue = string | number | boolean | null | undefined;

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PATCH' | 'PUT' | 'DELETE';
  body?: unknown;
  query?: Record<string, QueryValue>;
  headers?: Record<string, string>;
  /** Attach the bearer token (default true). */
  auth?: boolean;
  signal?: AbortSignal;
  /**
   * Label for the offline queue. When set on a POST that carries an Idempotency-Key and the device is offline,
   * the write is queued on the device and an ApiError with code QUEUED_OFFLINE is thrown.
   */
  offline?: string;
}

export interface OfflineWrite {
  path: string;
  body?: unknown;
  upload?: { part: string; fileName: string; blob: Blob; fields: Record<string, string> };
  idempotencyKey?: string;
  label: string;
}

type OfflineHandler = (write: OfflineWrite) => Promise<void>;
let offlineHandler: OfflineHandler | null = null;

/** Registered at startup by the offline runtime (kept as a hook to avoid an import cycle). */
export function setOfflineHandler(handler: OfflineHandler | null): void {
  offlineHandler = handler;
}

export const QUEUED_OFFLINE = 'QUEUED_OFFLINE';

async function queueOffline(write: OfflineWrite): Promise<never> {
  if (!offlineHandler) {
    throw new ApiError(0, 'NETWORK_ERROR', 'Network error – please check your connection and try again.');
  }
  await offlineHandler(write);
  throw new ApiError(0, QUEUED_OFFLINE, 'Saved on this device. It will be sent when you are back online.');
}

function isOffline(): boolean {
  return typeof navigator !== 'undefined' && navigator.onLine === false;
}

export function buildUrl(path: string, query?: Record<string, QueryValue>): string {
  const url = `${API_BASE}${path.startsWith('/') ? path : `/${path}`}`;
  if (!query) return url;
  const params = new URLSearchParams();
  for (const [k, v] of Object.entries(query)) {
    if (v === undefined || v === null || v === '') continue;
    params.append(k, String(v));
  }
  const qs = params.toString();
  return qs ? `${url}?${qs}` : url;
}

/** fetch wrapper: JSON in/out, bearer token, problem+json errors → ApiError. */
export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = {
    Accept: 'application/json, application/problem+json',
    ...options.headers,
  };
  const token = options.auth === false ? null : tokenStore.get();
  if (token) headers.Authorization = `Bearer ${token}`;
  let body: string | undefined;
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(options.body);
  }
  const idempotencyKey = options.headers?.['Idempotency-Key'];
  const queueable = !!options.offline && (options.method ?? 'GET') === 'POST' && !!idempotencyKey;
  const toQueue = (): OfflineWrite => ({ path, body: options.body, idempotencyKey, label: options.offline ?? '' });
  if (queueable && isOffline()) return queueOffline(toQueue());

  let res: Response;
  try {
    res = await fetch(buildUrl(path, options.query), {
      method: options.method ?? 'GET',
      headers,
      body,
      signal: options.signal,
    });
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') throw e;
    if (queueable) return queueOffline(toQueue());
    throw new ApiError(0, 'NETWORK_ERROR', 'Network error – please check your connection and try again.');
  }

  return handleResponse<T>(res, token);
}

async function handleResponse<T>(res: Response, requestToken: string | null): Promise<T> {
  if (!res.ok) {
    const error = await parseErrorResponse(res);
    if (res.status === 401 && requestToken && requestToken === tokenStore.get()) {
      tokenStore.clear();
      window.dispatchEvent(new CustomEvent(UNAUTHORIZED_EVENT));
    }
    throw error;
  }
  if (res.status === 204) return undefined as T;
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Multipart upload (files, audio). With `offline`, uploads made while offline are queued on the device. */
export async function apiUpload<T>(
  path: string,
  file: { part: string; blob: Blob; fileName: string },
  fields: Record<string, string> = {},
  offline?: string,
): Promise<T> {
  const write = (): OfflineWrite => ({ path, upload: { ...file, fields }, label: offline ?? '' });
  if (offline && isOffline()) return queueOffline(write());
  const form = new FormData();
  form.append(file.part, file.blob, file.fileName);
  for (const [k, v] of Object.entries(fields)) form.append(k, v);
  const token = tokenStore.get();
  let res: Response;
  try {
    res = await fetch(buildUrl(path), {
      method: 'POST',
      headers: { Accept: 'application/json, application/problem+json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body: form,
    });
  } catch {
    if (offline) return queueOffline(write());
    throw new ApiError(0, 'NETWORK_ERROR', 'Network error – please check your connection and try again.');
  }
  return handleResponse<T>(res, token);
}

/** Maps problem `errors[].path` (e.g. `data.price`, `price`) onto known field keys. */
export function mapFieldErrors(
  errors: ProblemFieldError[],
  fieldKeys: string[],
): { byField: Record<string, string>; unmatched: string[] } {
  const byField: Record<string, string> = {};
  const unmatched: string[] = [];
  const keys = new Set(fieldKeys);
  for (const e of errors) {
    const segments = e.path.split(/[.[\]]+/).filter(Boolean);
    const match = [...segments].reverse().find((s) => keys.has(s));
    if (match && !byField[match]) byField[match] = e.message;
    else if (!match) unmatched.push(e.path ? `${e.path}: ${e.message}` : e.message);
  }
  return { byField, unmatched };
}
