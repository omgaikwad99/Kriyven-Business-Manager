import { useState } from 'react';
import { Link } from 'react-router-dom';
import { findEntity, formatDate, stageLabel } from '../config/helpers';
import { ErrorMessage } from '../components/ErrorMessage';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from './WorkspaceContext';

export function ApprovalsPage() {
  const { t } = useI18n();
  const { ds, workspace, base, term } = useWorkspace();
  const approvals = useAsync(() => ds.listApprovals('PENDING'), [ds]);
  const [comments, setComments] = useState<Record<string, string>>({});
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string>();

  async function decide(id: string, decision: 'approve' | 'reject') {
    setError(undefined);
    try {
      await ds.decideApproval(id, decision, comments[id]);
      setNotice(decision === 'approve' ? t('approvals.approved') : t('approvals.rejected'));
      await approvals.reload();
    } catch (e) {
      setError(e);
    }
  }

  return (
    <div className="page">
      <h1>{term('approvals')}</h1>
      {notice && <p className="alert success" role="status">{notice}</p>}
      <ErrorMessage error={error ?? approvals.error} />
      {approvals.data?.length === 0 && <p className="muted">{t('approvals.empty')}</p>}
      <ul className="card-list">
        {approvals.data?.map((a) => (
          <li key={a.id} className="card">
            <h2>
              <Link to={`${base}/e/${a.entity}/${a.recordId}`}>{a.recordTitle}</Link>{' '}
              <small className="muted">{findEntity(workspace.config, a.entity)?.label}</small>
            </h2>
            <p>
              {stageLabel(workspace.config, a.entity, a.fromStage)} → <strong>{stageLabel(workspace.config, a.entity, a.toStage)}</strong>
            </p>
            {a.comment && <p className="quote">{a.comment}</p>}
            <p className="muted small">{t('approvals.requested', { date: formatDate(a.requestedAt) })}</p>
            <label htmlFor={`c-${a.id}`}>{t('common.comment')}</label>
            <input id={`c-${a.id}`} value={comments[a.id] ?? ''} maxLength={500}
              onChange={(e) => setComments((c) => ({ ...c, [a.id]: e.target.value }))} />
            <div className="actions">
              <button type="button" className="primary" onClick={() => decide(a.id, 'approve')}>{t('common.approve')}</button>
              <button type="button" onClick={() => decide(a.id, 'reject')}>{t('common.reject')}</button>
            </div>
          </li>
        ))}
      </ul>
    </div>
  );
}

export function NotificationsPage() {
  const { t } = useI18n();
  const { ds, base, term } = useWorkspace();
  const [unreadOnly, setUnreadOnly] = useState(false);
  const list = useAsync(() => ds.listNotifications(unreadOnly), [ds, unreadOnly]);
  return (
    <div className="page">
      <div className="page-head">
        <h1>{term('notifications')}</h1>
        <label className="inline">
          <input type="checkbox" checked={unreadOnly} onChange={(e) => setUnreadOnly(e.target.checked)} />
          {t('notifications.unreadOnly')}
        </label>
      </div>
      <ErrorMessage error={list.error} />
      {list.data?.length === 0 && <p className="muted">{t('notifications.empty')}</p>}
      <ul className="card-list">
        {list.data?.map((n) => (
          <li key={n.id} className={`card notification${n.read ? '' : ' unread'}`}>
            <p>
              {!n.read && <span className="badge">{t('notifications.unread')}</span>} {n.message}
            </p>
            <p className="muted small">{formatDate(n.createdAt)}</p>
            <div className="actions">
              {n.recordId && n.entity && <Link to={`${base}/e/${n.entity}/${n.recordId}`}>{t('notifications.open')}</Link>}
              {!n.read && (
                <button type="button" className="link" onClick={async () => { await ds.markNotificationRead(n.id); await list.reload(); }}>
                  {t('notifications.markRead')}
                </button>
              )}
            </div>
          </li>
        ))}
      </ul>
    </div>
  );
}
