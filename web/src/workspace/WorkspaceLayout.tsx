import { useEffect, useState } from 'react';
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import type { BusinessSummary } from '../api/types';
import { canEntity, canInventory, hasModule } from '../config/helpers';
import { useAuth } from '../auth/AuthContext';
import { LanguageSwitcher } from '../components/Public';
import { VerifyEmailBanner } from '../features/AccountPages';
import { OfflineStatus, useQueuedRequests } from '../features/OfflineStatus';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from './WorkspaceContext';

/** App shell. Navigation is generated from the business configuration and the member's permissions. */
export function WorkspaceLayout() {
  const { t } = useI18n();
  const { workspace, base, demo, ds, term } = useWorkspace();
  const { config, permissions } = workspace;
  const location = useLocation();
  const navigate = useNavigate();
  const auth = useAuth();
  const [unread, setUnread] = useState(0);
  const [businesses, setBusinesses] = useState<BusinessSummary[]>([]);
  const [menuOpen, setMenuOpen] = useState(false);

  useEffect(() => {
    ds.listNotifications(true).then((n) => setUnread(n.length)).catch(() => setUnread(0));
    setMenuOpen(false);
  }, [ds, location.pathname]);

  useEffect(() => {
    if (!demo) ds.listBusinesses().then(setBusinesses).catch(() => setBusinesses([]));
  }, [ds, demo]);

  const entities = config.entities.filter((e) => canEntity(permissions, e.key, 'read'));
  const partyKeys = config.money?.partyEntities ?? [];
  const contacts = entities.filter((e) => partyKeys.includes(e.key));
  const work = entities.filter((e) => !partyKeys.includes(e.key));
  const dashboards = hasModule(config, 'dashboards') ? config.dashboards ?? [] : [];
  const showInventory = hasModule(config, 'inventory') && canInventory(permissions, 'read');
  const showReports = hasModule(config, 'reports') && (config.reports?.length ?? 0) > 0;
  const showApprovals = hasModule(config, 'approvals');
  const showMoney = hasModule(config, 'money') && (permissions.money ?? []).includes('read');
  const showScan = hasModule(config, 'inventory') && canInventory(permissions, 'move');
  const queued = useQueuedRequests();

  function logout() {
    if (queued.length > 0 && !window.confirm(t('off.logoutWarning'))) return;
    auth.logout();
    navigate('/login');
  }

  return (
    <div className="app-shell">
      <a href="#main" className="skip-link">{t('app.skipToContent')}</a>
      <header className="app-header">
        <button type="button" className="menu-toggle" aria-expanded={menuOpen} aria-controls="app-nav"
          onClick={() => setMenuOpen((o) => !o)}>
          ☰<span className="visually-hidden">{t('common.menu')}</span>
        </button>
        <Link to={base} className="brand">Kriyven</Link>
        {demo ? (
          <span className="business-name">{workspace.business.name}</span>
        ) : (
          <label className="business-switch">
            <span className="visually-hidden">{t('app.switchBusiness')}</span>
            <select value={workspace.business.id} aria-label={t('app.switchBusiness')}
              onChange={(e) => navigate(`/app/${e.target.value}`)}>
              {(businesses.length ? businesses : [{ id: workspace.business.id, name: workspace.business.name }]).map((b) => (
                <option key={b.id} value={b.id}>{b.name}</option>
              ))}
              <option value="businesses">{t('app.createBusiness')}</option>
            </select>
          </label>
        )}
        <div className="header-actions">
          <Link to={`${base}/notifications`} className="notif-link">
            🔔<span className="visually-hidden">{term('notifications')}</span>
            {unread > 0 && <span className="count" aria-label={t('app.unread', { count: unread })}>{unread}</span>}
          </Link>
          <LanguageSwitcher />
          {!demo && (
            <button type="button" className="link" onClick={logout}>
              {t('common.logout')}
            </button>
          )}
        </div>
      </header>
      {demo && (
        <div className="demo-banner" role="note">
          {t('demo.banner')} <Link to="/signup">{t('demo.signupCta')}</Link>
        </div>
      )}
      {!demo && <OfflineStatus />}
      {!demo && auth.me && auth.me.user.emailVerified === false && <VerifyEmailBanner email={auth.me.user.email} />}
      <div className="app-body">
        <nav id="app-nav" className={`app-nav${menuOpen ? ' open' : ''}`} aria-label={t('app.mainNav')}>
          <h2>{t('workspace.overview')}</h2>
          {dashboards.map((d) => (
            <NavLink key={d.key} to={`${base}/dashboards/${d.key}`}>{d.label === 'Today' ? t('workspace.businessOverview') : d.label}</NavLink>
          ))}
          {showReports && <NavLink to={`${base}/reports`}>{term('reports')}</NavLink>}
          <NavLink to={`${base}/assistant`}>{t('nav2.assistant')}</NavLink>
          {contacts.length > 0 && <h2>{t('workspace.contacts')}</h2>}
          {contacts.map((e) => (
            <NavLink key={e.key} to={`${base}/e/${e.key}`}>{e.pluralLabel}</NavLink>
          ))}
          {work.length > 0 && <h2>{t('workspace.work')}</h2>}
          {work.map((e) => {
            const parent = entities.find((p) => p.fields.some((f) =>
              f.rollup?.entity === e.key && e.fields.some((child) => child.key === f.rollup?.field && child.type === 'money')));
            return <NavLink key={e.key} to={`${base}/e/${e.key}`}>
              {parent ? t('workspace.related', { records: e.pluralLabel, parent: parent.label }) : e.pluralLabel}
            </NavLink>;
          })}
          {showMoney && <h2>{t('workspace.accounts')}</h2>}
          {showMoney && <NavLink to={`${base}/money`}>{t('workspace.ledger')}</NavLink>}
          {showMoney && <NavLink to={`${base}/invoices`}>{t('nav2.invoices')}</NavLink>}
          {(showInventory || showScan) && <h2>{t('workspace.stock')}</h2>}
          {showInventory && <NavLink to={`${base}/inventory`}>{term('items')}</NavLink>}
          {showScan && <NavLink to={`${base}/purchases`}>{t('nav2.scan')}</NavLink>}
          <h2>{t('workspace.inbox')}</h2>
          {showApprovals && <NavLink to={`${base}/approvals`}>{term('approvals')}</NavLink>}
          <NavLink to={`${base}/notifications`}>{term('notifications')}</NavLink>
          <NavLink to={`${base}/settings`}>{term('settings')}</NavLink>
          {!demo && auth.me?.user.platformAdmin && <NavLink to="/platform">{t('nav2.platform')}</NavLink>}
        </nav>
        <main id="main" className="app-main" tabIndex={-1}>
          <Outlet />
        </main>
      </div>
    </div>
  );
}

/** Index route: first dashboard, otherwise the first readable entity. */
export function WorkspaceHome() {
  const { workspace, base } = useWorkspace();
  const navigate = useNavigate();
  const { config, permissions } = workspace;
  useEffect(() => {
    const dash = hasModule(config, 'dashboards') ? config.dashboards?.[0] : undefined;
    const entity = config.entities.find((e) => canEntity(permissions, e.key, 'read'));
    if (dash) navigate(`${base}/dashboards/${dash.key}`, { replace: true });
    else if (entity) navigate(`${base}/e/${entity.key}`, { replace: true });
    else navigate(`${base}/settings`, { replace: true });
  }, [config, permissions, base, navigate]);
  return null;
}
