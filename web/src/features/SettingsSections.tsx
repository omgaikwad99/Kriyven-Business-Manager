import { useEffect, useState, type FormEvent } from 'react';
import { accountApi } from '../api/features';
import type { BusinessProfile } from '../api/featureTypes';
import { useAuth } from '../auth/AuthContext';
import { ErrorMessage } from '../components/ErrorMessage';
import { formatDate, formatMoney } from '../config/helpers';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from '../workspace/WorkspaceContext';
import { useFeatureApi } from './common';
import { GST_STATES } from './InvoiceDocument';

export function YourProfileSection() {
  const { t } = useI18n();
  const auth = useAuth();
  const [name, setName] = useState(auth.me?.user.displayName ?? '');
  const [phone, setPhone] = useState(auth.me?.user.phone ?? '');
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  useEffect(() => {
    setName(auth.me?.user.displayName ?? '');
    setPhone(auth.me?.user.phone ?? '');
  }, [auth.me]);

  async function save(e: FormEvent) {
    e.preventDefault();
    setError(undefined);
    setSaved(false);
    try {
      await accountApi.updateMe({ displayName: name.trim() || undefined, phone: phone.trim() });
      await auth.refreshMe();
      setSaved(true);
    } catch (err) {
      setError(err);
    }
  }

  return (
    <form className="card" onSubmit={save} aria-labelledby="you-title">
      <h2 id="you-title">{t('set.you')}</h2>
      <div className="form-grid">
        <label>{t('set.displayName')}<input maxLength={120} value={name} onChange={(e) => setName(e.target.value)} /></label>
        <label>{t('set.yourPhone')}<input type="tel" maxLength={20} value={phone} onChange={(e) => setPhone(e.target.value)} /></label>
      </div>
      <ErrorMessage error={error} />
      {saved && <p className="alert success" role="status">{t('f.saved')}</p>}
      <div className="actions"><button type="submit">{t('f.save')}</button></div>
    </form>
  );
}

export function BusinessProfileSection() {
  const { t } = useI18n();
  const { workspace } = useWorkspace();
  const api = useFeatureApi();
  const owner = workspace.role === 'OWNER';
  const profile = useAsync(() => api.profile(), [api]);
  const [form, setForm] = useState<Partial<BusinessProfile>>({});
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  useEffect(() => {
    if (profile.data) setForm(profile.data);
  }, [profile.data]);

  async function save(e: FormEvent) {
    e.preventDefault();
    setError(undefined);
    setSaved(false);
    try {
      const next = await api.saveProfile({
        legalName: form.legalName || null, gstin: form.gstin || null, address: form.address || null,
        stateCode: form.stateCode || null, phone: form.phone || null, email: form.email || null,
        upiId: form.upiId || null, invoicePrefix: form.invoicePrefix || null, invoiceTerms: form.invoiceTerms || null,
      });
      setForm(next);
      setSaved(true);
    } catch (err) {
      setError(err);
    }
  }

  const field = (key: keyof BusinessProfile, label: string, props: Record<string, unknown> = {}) => (
    <label>{label}
      <input value={(form[key] as string | null | undefined) ?? ''} disabled={!owner}
        onChange={(e) => setForm({ ...form, [key]: e.target.value })} {...props} />
    </label>
  );

  return (
    <form className="card" onSubmit={save} aria-labelledby="profile-title">
      <h2 id="profile-title">{t('set.profile')}</h2>
      <ErrorMessage error={profile.error} />
      <div className="form-grid">
        {field('legalName', t('set.legalName'), { maxLength: 160 })}
        {field('gstin', t('set.gstin'), { maxLength: 15, autoCapitalize: 'characters' })}
        {!form.gstin && (
          <label>{t('set.stateCode')}
            <select value={form.stateCode ?? ''} disabled={!owner} onChange={(e) => setForm({ ...form, stateCode: e.target.value })}>
              <option value="">{t('f.choose')}</option>
              {Object.entries(GST_STATES).map(([code, name]) => <option key={code} value={code}>{code} – {name}</option>)}
            </select>
          </label>
        )}
        {field('phone', t('set.phone'), { type: 'tel', maxLength: 20 })}
        {field('email', t('set.email'), { type: 'email', maxLength: 254 })}
        {field('upiId', t('set.upi'), { maxLength: 80, placeholder: 'name@bank' })}
        {field('invoicePrefix', t('set.prefix'), { maxLength: 5 })}
        <label className="wide">{t('set.address')}
          <textarea rows={2} maxLength={500} value={form.address ?? ''} disabled={!owner}
            onChange={(e) => setForm({ ...form, address: e.target.value })} />
        </label>
        <label className="wide">{t('set.terms')}
          <textarea rows={2} maxLength={500} value={form.invoiceTerms ?? ''} disabled={!owner}
            onChange={(e) => setForm({ ...form, invoiceTerms: e.target.value })} />
        </label>
      </div>
      <ErrorMessage error={error} />
      {saved && <p className="alert success" role="status">{t('f.saved')}</p>}
      {owner ? <div className="actions"><button type="submit">{t('f.save')}</button></div>
        : <p className="muted small">{t('set.ownerOnly')}</p>}
    </form>
  );
}

export function PaymentsSection() {
  const { t } = useI18n();
  const api = useFeatureApi();
  const status = useAsync(() => api.paymentStatus(), [api]);
  const [keys, setKeys] = useState({ keyId: '', keySecret: '', webhookSecret: '' });
  const [error, setError] = useState<unknown>();

  async function run(action: () => Promise<unknown>) {
    setError(undefined);
    try {
      await action();
      await status.reload();
    } catch (err) {
      setError(err);
    }
  }

  const s = status.data;
  return (
    <section className="card" aria-labelledby="payments-title">
      <h2 id="payments-title">{t('set.payments')}</h2>
      <ErrorMessage error={status.error ?? error} />
      {s?.provider === 'mock' && <p className="muted">{t('set.paymentsMock')}</p>}
      {s?.provider === 'razorpay' && s.connected && (
        <>
          <p>{t('set.paymentsConnected', { key: s.keyId ?? '' })}</p>
          <p className="small">{t('set.paymentsHelp')} <code>{s.webhookUrl}</code></p>
          <button type="button" onClick={() => void run(() => api.disconnectRazorpay())}>{t('set.disconnect')}</button>
        </>
      )}
      {s?.provider === 'razorpay' && !s.connected && (
        <form onSubmit={(e) => { e.preventDefault(); void run(() => api.connectRazorpay(keys.keyId, keys.keySecret, keys.webhookSecret)); }}>
          <p className="small">{t('set.paymentsHelp')} <code>{s.webhookUrl}</code></p>
          <div className="form-grid">
            <label>{t('set.keyId')}<input required value={keys.keyId} placeholder="rzp_live_…" autoComplete="off"
              onChange={(e) => setKeys({ ...keys, keyId: e.target.value })} /></label>
            <label>{t('set.keySecret')}<input required type="password" autoComplete="off" value={keys.keySecret}
              onChange={(e) => setKeys({ ...keys, keySecret: e.target.value })} /></label>
            <label>{t('set.webhookSecret')}<input required type="password" autoComplete="off" value={keys.webhookSecret}
              onChange={(e) => setKeys({ ...keys, webhookSecret: e.target.value })} /></label>
          </div>
          <div className="actions"><button type="submit" className="primary">{t('set.connect')}</button></div>
        </form>
      )}
    </section>
  );
}

export function BillingSection() {
  const { t } = useI18n();
  const api = useFeatureApi();
  const billing = useAsync(() => api.billing(), [api]);
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);

  async function choose(planKey: string) {
    setBusy(true);
    setError(undefined);
    try {
      const { checkoutUrl } = await api.checkout(planKey);
      window.location.assign(checkoutUrl);
    } catch (err) {
      setError(err);
      setBusy(false);
    }
  }

  async function cancel() {
    setError(undefined);
    try {
      await api.cancelSubscription();
      await billing.reload();
    } catch (err) {
      setError(err);
    }
  }

  const b = billing.data;
  return (
    <section className="card" aria-labelledby="billing-title">
      <h2 id="billing-title">{t('set.billing')}</h2>
      <ErrorMessage error={billing.error ?? error} />
      {b && (
        <>
          <p><strong>{t('set.currentPlan', { plan: b.planName })}</strong></p>
          <p className="muted">{t('set.usage', { members: b.usage.members, maxUsers: b.limits.maxUsers, records: b.usage.recordsThisMonth })}
            {b.limits.maxRecordsPerMonth != null ? ` / ${b.limits.maxRecordsPerMonth}` : ''}</p>
          {b.status === 'CANCELLED' && b.currentPeriodEnd && (
            <p className="alert info">{t('set.cancelledUntil', { date: formatDate(b.currentPeriodEnd) })}</p>
          )}
          <div className="template-grid">
            {b.plans.map((p) => (
              <article key={p.key} className={`card${p.key === b.planKey ? ' highlight' : ''}`}>
                <h3>{p.name}</h3>
                <p className="price">{p.priceInr > 0 ? `${formatMoney(p.priceInr)}${t('set.perMonth')}` : t('landing.planFree')}</p>
                <p className="small">{t('set.users', { n: p.maxUsers })} · {p.maxRecordsPerMonth == null ? t('set.unlimited')
                  : t('set.recordsPerMonth', { n: p.maxRecordsPerMonth })}</p>
                {p.key !== b.planKey && p.priceInr > 0 && (
                  <button type="button" className="primary" disabled={busy} onClick={() => void choose(p.key)}>
                    {t('set.choose', { plan: p.name })}
                  </button>
                )}
              </article>
            ))}
          </div>
          {b.planKey !== 'free' && b.status !== 'CANCELLED' && (
            <button type="button" className="link" onClick={() => void cancel()}>{t('set.cancelPlan')}</button>
          )}
        </>
      )}
    </section>
  );
}

export function MessagesSection() {
  const { t } = useI18n();
  const api = useFeatureApi();
  const messages = useAsync(() => api.messages(), [api]);
  return (
    <section className="card" aria-labelledby="messages-title">
      <h2 id="messages-title">{t('set.messages')}</h2>
      <ErrorMessage error={messages.error} />
      {messages.data?.length === 0 && <p className="muted">{t('set.noMessages')}</p>}
      {!!messages.data?.length && (
        <div className="table-wrap">
          <table>
            <thead><tr><th>{t('f.date')}</th><th>Channel</th><th>To</th><th>{t('common.status')}</th></tr></thead>
            <tbody>
              {messages.data.slice(0, 30).map((m) => (
                <tr key={m.id}>
                  <td>{formatDate(m.createdAt)}</td>
                  <td>{m.channel}</td>
                  <td>{m.recipient}</td>
                  <td title={m.lastError ?? undefined}>{m.status}{m.status !== 'SENT' && m.attempts > 0 ? ` (${m.attempts})` : ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
