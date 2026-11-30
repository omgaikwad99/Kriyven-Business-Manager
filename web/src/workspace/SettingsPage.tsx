import { useState, type FormEvent } from 'react';
import type { ConfigVersion, Proposal } from '../api/types';
import { formatDate } from '../config/helpers';
import { ConfigSummary } from '../components/ConfigSummary';
import { ErrorMessage } from '../components/ErrorMessage';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';
import {
  BillingSection,
  BusinessProfileSection,
  MessagesSection,
  PaymentsSection,
  YourProfileSection,
} from '../features/SettingsSections';
import { useWorkspace } from './WorkspaceContext';

export function SettingsPage() {
  const { t } = useI18n();
  const { workspace, term, demo } = useWorkspace();
  const owner = workspace.permissions.canManageConfig;
  return (
    <div className="page">
      <h1>{term('settings')}</h1>
      {!demo && <YourProfileSection />}
      {!demo && owner && <BillingSection />}
      {!demo && <BusinessProfileSection />}
      {!demo && owner && <PaymentsSection />}
      {owner && <ConfigSection />}
      {workspace.permissions.canManageMembers && <MembersSection />}
      {!demo && owner && <MessagesSection />}
      <ReferralSection />
      {!owner && <p className="muted">{t('settings.ownerOnly')}</p>}
    </div>
  );
}

function ConfigSection() {
  const { t } = useI18n();
  const { ds, workspace, reload } = useWorkspace();
  const versions = useAsync(() => ds.listConfigVersions(), [ds, workspace.configVersion]);
  const templates = useAsync(() => ds.listTemplates(), [ds]);
  const [proposal, setProposal] = useState<Proposal>();
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string>();
  const [aiRequest, setAiRequest] = useState('');
  const [templateKey, setTemplateKey] = useState('');
  const [busy, setBusy] = useState(false);

  async function run(action: () => Promise<Proposal | ConfigVersion | void>, done?: (r: never) => void) {
    setBusy(true);
    setError(undefined);
    setNotice(undefined);
    try {
      const result = await action();
      done?.(result as never);
      await versions.reload();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  const proposeAi = (e: FormEvent) => {
    e.preventDefault();
    if (aiRequest.trim()) void run(() => ds.proposeWithAi(aiRequest.trim()), (p: Proposal) => setProposal(p));
  };
  const proposeTemplate = (e: FormEvent) => {
    e.preventDefault();
    if (templateKey) void run(() => ds.proposeTemplate(templateKey), (p: Proposal) => setProposal(p));
  };

  return (
    <>
      <section className="card">
        <h2>{t('settings.aiTitle')}</h2>
        <p className="muted">{t('settings.aiHelp')}</p>
        <form onSubmit={proposeAi}>
          <label htmlFor="ai-request">{t('settings.aiLabel')}</label>
          <textarea id="ai-request" rows={3} maxLength={2000} value={aiRequest} onChange={(e) => setAiRequest(e.target.value)} />
          <div className="actions">
            <button type="submit" className="primary" disabled={busy || !aiRequest.trim()}>
              {busy ? t('settings.aiWorking') : t('settings.aiSubmit')}
            </button>
          </div>
        </form>
      </section>

      {notice && <p className="alert success" role="status">{notice}</p>}
      <ErrorMessage error={error} />
      {proposal && (
        <ProposalReview proposal={proposal} busy={busy}
          onApprove={() => run(() => ds.approveProposal(proposal.proposal.version), () => {
            setNotice(t('settings.approved', { n: proposal.proposal.version }));
            setProposal(undefined);
            void reload();
          })}
          onReject={() => run(() => ds.rejectProposal(proposal.proposal.version), () => {
            setNotice(t('settings.rejectedMsg'));
            setProposal(undefined);
          })} />
      )}

      <section className="card">
        <h2>{t('settings.versions')}</h2>
        <p>{t('settings.currentVersion', { n: workspace.configVersion })}</p>
        <ErrorMessage error={versions.error} />
        <ul className="version-list">
          {versions.data?.map((v) => (
            <li key={v.version}>
              <strong>{t('settings.version', { n: v.version })}</strong>{' '}
              <span className={`badge status-${v.status.toLowerCase()}`}>{t(`settings.status.${v.status}` as MessageKey)}</span>{' '}
              <span className="badge">{t(`settings.source.${v.source}` as MessageKey)}</span>
              <div className="muted small">{v.summary} · {formatDate(v.createdAt)}</div>
              <div className="actions">
                <button type="button" disabled={busy} onClick={() => run(() => ds.getProposal(v.version), (p: Proposal) => setProposal(p))}>
                  {t('settings.preview')}
                </button>
                {v.status !== 'ACTIVE' && v.status !== 'PROPOSED' && (
                  <button type="button" disabled={busy} onClick={() => run(() => ds.restoreVersion(v.version), (p: Proposal) => {
                    setProposal(p);
                    setNotice(t('settings.restoreCreated', { n: v.version }));
                  })}>
                    {t('settings.restore')}
                  </button>
                )}
              </div>
            </li>
          ))}
        </ul>
      </section>

      <section className="card">
        <h2>{t('settings.templateTitle')}</h2>
        <form onSubmit={proposeTemplate} className="toolbar">
          <label className="visually-hidden" htmlFor="template-key">{t('settings.templateLabel')}</label>
          <select id="template-key" value={templateKey} onChange={(e) => setTemplateKey(e.target.value)}>
            <option value="">{t('common.select')}</option>
            {templates.data?.map((tpl) => <option key={tpl.key} value={tpl.key}>{tpl.name}</option>)}
          </select>
          <button type="submit" disabled={busy || !templateKey}>{t('settings.templateSubmit')}</button>
        </form>
      </section>
    </>
  );
}

export function ProposalReview({ proposal, busy, onApprove, onReject }: {
  proposal: Proposal;
  busy: boolean;
  onApprove: () => void;
  onReject: () => void;
}) {
  const { t } = useI18n();
  const p = proposal.proposal;
  const show = (v: unknown) => (v === undefined || v === null ? '' : typeof v === 'object' ? JSON.stringify(v) : String(v));
  return (
    <section className="card proposal" aria-label={t('settings.proposalTitle', { n: p.version })}>
      <h2>{t('settings.proposalTitle', { n: p.version })}</h2>
      <p>
        <span className="badge">{t(`settings.status.${p.status}` as MessageKey)}</span>{' '}
        <span className="badge">{t(`settings.source.${p.source}` as MessageKey)}</span> {p.summary}
      </p>
      {proposal.warnings.length > 0 && (
        <div className="alert warn">
          <strong>{t('settings.warnings')}</strong>
          <ul>{proposal.warnings.map((w, i) => <li key={i}>{w}</li>)}</ul>
        </div>
      )}
      <h3>{t('settings.diff')}</h3>
      {proposal.diff.length === 0 ? (
        <p className="muted">{t('settings.noDiff')}</p>
      ) : (
        <ul className="diff-list">
          {proposal.diff.map((d, i) => (
            <li key={i} className={`diff-${d.change}`}>
              <span className="badge">{t(`settings.change.${d.change}` as MessageKey)}</span> <code>{d.path}</code>
              {d.change === 'changed' && (
                <div className="small">
                  <span className="muted">{t('settings.before')}:</span> {show(d.before).slice(0, 200)}{' '}
                  <span className="muted">{t('settings.after')}:</span> {show(d.after).slice(0, 200)}
                </div>
              )}
            </li>
          ))}
        </ul>
      )}
      {p.config && (
        <details>
          <summary>{t('settings.fullPreview')}</summary>
          <ConfigSummary config={p.config} />
        </details>
      )}
      {p.status === 'PROPOSED' && (
        <div className="actions">
          <button type="button" className="primary" disabled={busy} onClick={onApprove}>{t('settings.approveProposal')}</button>
          <button type="button" disabled={busy} onClick={onReject}>{t('settings.rejectProposal')}</button>
        </div>
      )}
    </section>
  );
}

function MembersSection() {
  const { t } = useI18n();
  const { ds, workspace } = useWorkspace();
  const members = useAsync(() => ds.listMembers(), [ds]);
  const roles = [{ key: 'OWNER', label: t('settings.ownerRole') }, ...(workspace.config.roles ?? [])];
  const [form, setForm] = useState({ email: '', displayName: '', password: '', role: workspace.config.roles?.[0]?.key ?? 'OWNER' });
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState<string>();

  async function add(e: FormEvent) {
    e.preventDefault();
    setError(undefined);
    try {
      await ds.addMember(form);
      setNotice(t('settings.memberAdded'));
      setForm((f) => ({ ...f, email: '', displayName: '', password: '' }));
      await members.reload();
    } catch (err) {
      setError(err);
    }
  }

  return (
    <section className="card">
      <h2>{t('settings.membersTitle')}</h2>
      <ul className="plain-list">
        {members.data?.map((m) => (
          <li key={m.userId}>
            {m.displayName} <span className="muted">· {m.email}</span>{' '}
            <span className="badge">{roles.find((r) => r.key === m.role)?.label ?? m.role}</span>
          </li>
        ))}
      </ul>
      <h3>{t('settings.addMember')}</h3>
      {notice && <p className="alert success" role="status">{notice}</p>}
      <ErrorMessage error={error} />
      <form onSubmit={add} className="form-grid">
        <div className="field"><label htmlFor="m-email">{t('settings.memberEmail')}</label>
          <input id="m-email" type="email" required value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} /></div>
        <div className="field"><label htmlFor="m-name">{t('settings.memberName')}</label>
          <input id="m-name" value={form.displayName} onChange={(e) => setForm({ ...form, displayName: e.target.value })} /></div>
        <div className="field"><label htmlFor="m-pass">{t('settings.memberPassword')}</label>
          <input id="m-pass" type="password" minLength={8} autoComplete="new-password" value={form.password}
            onChange={(e) => setForm({ ...form, password: e.target.value })} /></div>
        <div className="field"><label htmlFor="m-role">{t('settings.memberRole')}</label>
          <select id="m-role" value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value })}>
            {roles.map((r) => <option key={r.key} value={r.key}>{r.label}</option>)}
          </select></div>
        <div className="actions"><button type="submit" className="primary">{t('settings.addMember')}</button></div>
      </form>
    </section>
  );
}

function ReferralSection() {
  const { t } = useI18n();
  const { ds } = useWorkspace();
  const referrals = useAsync(() => ds.getReferrals(), [ds]);
  const [copied, setCopied] = useState(false);
  if (!referrals.data) return <ErrorMessage error={referrals.error} />;
  const link = `${window.location.origin}/signup?ref=${encodeURIComponent(referrals.data.referralCode)}`;
  return (
    <section className="card">
      <h2>{t('settings.referralTitle')}</h2>
      <label htmlFor="ref-link">{t('settings.referralLink')}</label>
      <div className="toolbar">
        <input id="ref-link" readOnly value={link} onFocus={(e) => e.target.select()} />
        <button type="button" onClick={async () => {
          try {
            await navigator.clipboard.writeText(link);
            setCopied(true);
          } catch {
            setCopied(false);
          }
        }}>{copied ? t('common.copied') : t('common.copy')}</button>
      </div>
      <p>{t('settings.referredCount', { count: referrals.data.referredCount })}</p>
      {referrals.data.referred.length > 0 && (
        <ul className="plain-list">
          {referrals.data.referred.map((r, i) => <li key={i}>{r.businessName} <small className="muted">{formatDate(r.createdAt)}</small></li>)}
        </ul>
      )}
    </section>
  );
}
