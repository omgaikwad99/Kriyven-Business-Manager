import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react';
import type { TermKey, Workspace } from '../api/types';
import type { DataSource } from '../data/DataSource';
import { termFor, useI18n } from '../i18n/I18nContext';
import { ErrorMessage } from '../components/ErrorMessage';

interface WorkspaceValue {
  ds: DataSource;
  workspace: Workspace;
  /** URL prefix of the workspace, e.g. "/app/<id>" or "/demo". */
  base: string;
  demo: boolean;
  reload: () => Promise<void>;
  /** Business terminology (configured words win over translations). */
  term: (key: TermKey) => string;
}

const WorkspaceContext = createContext<WorkspaceValue | null>(null);

export function WorkspaceProvider({
  ds,
  base,
  demo = false,
  children,
}: {
  ds: DataSource;
  base: string;
  demo?: boolean;
  children: ReactNode;
}) {
  const { t } = useI18n();
  const [workspace, setWorkspace] = useState<Workspace>();
  const [error, setError] = useState<unknown>();

  const reload = useCallback(async () => {
    try {
      setWorkspace(await ds.getWorkspace());
      setError(undefined);
    } catch (e) {
      setError(e);
    }
  }, [ds]);

  useEffect(() => {
    setWorkspace(undefined);
    void reload();
  }, [reload]);

  if (error && !workspace) {
    return (
      <main className="page narrow">
        <h1>{t('app.workspaceError')}</h1>
        <ErrorMessage error={error} />
        <a href="/app/businesses">{t('app.backToBusinesses')}</a>
      </main>
    );
  }
  if (!workspace) {
    return (
      <main className="page narrow" aria-busy="true">
        <p>{t('app.loadingWorkspace')}</p>
      </main>
    );
  }
  const value: WorkspaceValue = {
    ds,
    workspace,
    base,
    demo,
    reload,
    term: (key) => termFor(t, workspace.config, key),
  };
  return <WorkspaceContext.Provider value={value}>{children}</WorkspaceContext.Provider>;
}

export function useWorkspace(): WorkspaceValue {
  const ctx = useContext(WorkspaceContext);
  if (!ctx) throw new Error('useWorkspace must be used inside WorkspaceProvider');
  return ctx;
}

/** For components that also render outside a workspace (e.g. config previews during sign-up). */
export function useOptionalWorkspace(): WorkspaceValue | null {
  return useContext(WorkspaceContext);
}
