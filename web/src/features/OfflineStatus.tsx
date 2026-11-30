import { useEffect, useState } from 'react';
import { useI18n } from '../i18n/I18nContext';
import type { QueuedRequest } from '../offline/queue';
import { offlineQueue } from '../offline/runtime';

function useOnline(): boolean {
  const [online, setOnline] = useState(typeof navigator === 'undefined' ? true : navigator.onLine);
  useEffect(() => {
    const up = () => setOnline(true);
    const down = () => setOnline(false);
    window.addEventListener('online', up);
    window.addEventListener('offline', down);
    return () => {
      window.removeEventListener('online', up);
      window.removeEventListener('offline', down);
    };
  }, []);
  return online;
}

export function useQueuedRequests(): QueuedRequest[] {
  const [items, setItems] = useState<QueuedRequest[]>([]);
  useEffect(() => {
    const q = offlineQueue();
    const refresh = () => {
      q.list().then(setItems).catch(() => setItems([]));
    };
    refresh();
    return q.subscribe(refresh);
  }, []);
  return items;
}

/** Shows offline state, writes waiting to sync, and writes the server rejected (with discard). */
export function OfflineStatus() {
  const { t } = useI18n();
  const online = useOnline();
  const queued = useQueuedRequests();
  const [open, setOpen] = useState(false);
  const pending = queued.filter((q) => q.status === 'pending');
  const failed = queued.filter((q) => q.status === 'failed');
  if (online && queued.length === 0) return null;
  return (
    <div className={`offline-bar${online ? '' : ' offline'}`} role="status">
      {!online && <span>{t('off.offline')}</span>}
      {pending.length > 0 && (
        <span>
          {t('off.pending', { count: pending.length })}{' '}
          {online && <button type="button" className="link" onClick={() => void offlineQueue().flush()}>{t('off.syncNow')}</button>}
        </span>
      )}
      {failed.length > 0 && (
        <span>
          {t('off.failed', { count: failed.length })}{' '}
          <button type="button" className="link" aria-expanded={open} onClick={() => setOpen((o) => !o)}>{t('off.review')}</button>
        </span>
      )}
      {open && failed.length > 0 && (
        <ul className="plain">
          {failed.map((f) => (
            <li key={f.id}>
              <strong>{f.label}</strong>: {f.error ?? ''}{' '}
              <button type="button" className="link" onClick={() => void offlineQueue().discard(f.id)}>{t('off.discard')}</button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
