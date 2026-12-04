import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { tokenStore } from '../api/client';
import { featureApi, type FeatureApi } from '../api/features';
import type { MoneyPermission } from '../api/types';
import { hasModule } from '../config/helpers';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from '../workspace/WorkspaceContext';

export function useFeatureApi(): FeatureApi {
  const { workspace } = useWorkspace();
  return useMemo(() => featureApi(workspace.business.id), [workspace.business.id]);
}

export function useCanMoney(permission: MoneyPermission): boolean {
  const { workspace } = useWorkspace();
  return hasModule(workspace.config, 'money') && (workspace.permissions.money ?? []).includes(permission);
}

/** Renders children only in the live app; the in-browser demo explains how to unlock the feature. */
export function LiveOnly({ title, children }: { title: string; children: ReactNode }) {
  const { t } = useI18n();
  const { demo } = useWorkspace();
  if (!demo) return <>{children}</>;
  return (
    <section>
      <h1>{title}</h1>
      <div className="card">
        <p>{t('f.demoOnly')}</p>
        <Link to="/signup" className="button primary">{t('f.signupCta')}</Link>
      </div>
    </section>
  );
}

export function RequiresMoney({ children }: { children: ReactNode }) {
  const { t } = useI18n();
  const { workspace } = useWorkspace();
  if (!hasModule(workspace.config, 'money')) return <p className="alert info">{t('f.moduleOff')}</p>;
  return <>{children}</>;
}

export interface PartyOption {
  id: string;
  label: string;
  entityLabel: string;
}

/** Records of the configured party entities (customers, suppliers, …) that the member can read. */
export function usePartyOptions(): PartyOption[] {
  const { ds, workspace } = useWorkspace();
  const [options, setOptions] = useState<PartyOption[]>([]);
  const entities = useMemo(
    () => (workspace.config.money?.partyEntities ?? [])
      .map((key) => workspace.config.entities.find((e) => e.key === key))
      .filter((e) => e && workspace.permissions.entities[e.key]?.includes('read')),
    [workspace],
  );
  useEffect(() => {
    let alive = true;
    Promise.all(entities.map((e) => ds.listRecords(e!.key, { size: 100 }).then((page) =>
      page.items.map((r) => ({ id: r.id, label: r.title || r.id, entityLabel: e!.label })))))
      .then((lists) => alive && setOptions(lists.flat().sort((a, b) => a.label.localeCompare(b.label))))
      .catch(() => alive && setOptions([]));
    return () => {
      alive = false;
    };
  }, [ds, entities]);
  return options;
}

export function todayIso(): string {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit',
  }).format(new Date());
}

/** Fetches a protected file (bearer token) and exposes it as an object URL for <img>/<a>. */
export function useProtectedObjectUrl(url: string | null): string | null {
  const [objectUrl, setObjectUrl] = useState<string | null>(null);
  useEffect(() => {
    if (!url) return undefined;
    let revoke: string | null = null;
    let alive = true;
    const token = tokenStore.get();
    fetch(url, { headers: token ? { Authorization: `Bearer ${token}` } : {} })
      .then((r) => (r.ok ? r.blob() : null))
      .then((blob) => {
        if (blob && alive) {
          revoke = URL.createObjectURL(blob);
          setObjectUrl(revoke);
        }
      })
      .catch(() => undefined);
    return () => {
      alive = false;
      if (revoke) URL.revokeObjectURL(revoke);
    };
  }, [url]);
  return objectUrl;
}
