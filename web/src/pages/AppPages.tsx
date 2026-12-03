import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { Link, Navigate, useNavigate, useParams } from 'react-router-dom';
import { publicApi } from '../api/public';
import { useAuth } from '../auth/AuthContext';
import { ErrorMessage } from '../components/ErrorMessage';
import { PublicHeader } from '../components/Public';
import { ApiDataSource } from '../data/ApiDataSource';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { WorkspaceProvider } from '../workspace/WorkspaceContext';
import { WorkspaceRoutes } from '../workspace/WorkspaceRoutes';

/** /app — pick a business (or jump straight in when there is only one). */
export function BusinessesPage({ autoOpenSingle = true }: { autoOpenSingle?: boolean }) {
  const { t } = useI18n();
  const auth = useAuth();
  const navigate = useNavigate();
  const [name, setName] = useState('');
  const [creating, setCreating] = useState(false);
  const [error, setError] = useState<unknown>();
  const list = useAsync(() => (auth.token ? publicApi.listBusinesses() : Promise.resolve([])), [auth.token]);

  useEffect(() => {
    if (autoOpenSingle && list.data?.length === 1) navigate(`/app/${list.data[0].id}`, { replace: true });
  }, [autoOpenSingle, list.data, navigate]);

  if (!auth.token) return <Navigate to="/login" replace />;

  async function create(e: FormEvent) {
    e.preventDefault();
    if (creating || !name.trim()) return;
    setCreating(true);
    setError(undefined);
    try {
      const b = await publicApi.createBusiness(name.trim(), 'other');
      navigate(`/app/${b.id}`);
    } catch (err) {
      setError(err);
    } finally {
      setCreating(false);
    }
  }

  return (
    <>
      <PublicHeader />
      <main id="main" className="page narrow">
        <h1>{t('app.switchBusiness')}</h1>
        <ErrorMessage error={list.error ?? error} />
        {list.data?.length === 0 && <p>{t('app.noBusinesses')}</p>}
        <ul className="card-list">
          {list.data?.map((b) => (
            <li key={b.id} className="card"><Link to={`/app/${b.id}`}>{b.name}</Link> <span className="muted">· {b.role}</span></li>
          ))}
        </ul>
        <form onSubmit={create} className="card">
          <h2>{t('app.createBusiness')}</h2>
          <label htmlFor="nb-name">{t('app.businessName')}</label>
          <input id="nb-name" required maxLength={120} value={name} onChange={(e) => setName(e.target.value)} />
          <div className="actions"><button type="submit" className="primary" disabled={creating || !name.trim()}>{t('common.create')}</button></div>
        </form>
      </main>
    </>
  );
}

/** /app/:businessId/* — the live workspace backed by the REST API. */
export function LiveWorkspace() {
  const { businessId = '' } = useParams();
  const auth = useAuth();
  const ds = useMemo(() => new ApiDataSource(businessId), [businessId]);
  if (!auth.token) return <Navigate to="/login" replace />;
  return (
    <WorkspaceProvider key={businessId} ds={ds} base={`/app/${businessId}`}>
      <WorkspaceRoutes />
    </WorkspaceProvider>
  );
}
