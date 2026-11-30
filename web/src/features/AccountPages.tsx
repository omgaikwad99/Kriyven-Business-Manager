import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { Link, Navigate, useParams, useSearchParams } from 'react-router-dom';
import { accountApi, featureApi } from '../api/features';
import type { Invoice } from '../api/featureTypes';
import { useAuth } from '../auth/AuthContext';
import { ErrorMessage } from '../components/ErrorMessage';
import { PublicHeader } from '../components/Public';
import { formatDate, formatMoney } from '../config/helpers';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { InvoiceDocument } from './InvoiceDocument';

export function VerifyEmailBanner({ email }: { email: string }) {
  const { t } = useI18n();
  const [sent, setSent] = useState(false);
  const [error, setError] = useState<unknown>();
  return (
    <div className="verify-banner" role="note">
      {t('acct.verifyBanner', { email })}{' '}
      {sent ? <span>{t('acct.resent')}</span> : (
        <button type="button" className="link" onClick={() => accountApi.requestVerification().then(() => setSent(true), setError)}>
          {t('acct.resend')}
        </button>
      )}
      <ErrorMessage error={error} />
    </div>
  );
}

function PublicShell({ children }: { children: ReactNode }) {
  return (
    <>
      <PublicHeader />
      <main id="main" className="page narrow">{children}</main>
    </>
  );
}

export function ForgotPasswordPage() {
  const { t } = useI18n();
  const [email, setEmail] = useState('');
  const [sent, setSent] = useState(false);
  const [error, setError] = useState<unknown>();
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(undefined);
    try {
      await accountApi.requestPasswordReset(email.trim());
      setSent(true);
    } catch (err) {
      setError(err);
    }
  }
  return (
    <PublicShell>
      <h1>{t('acct.forgotTitle')}</h1>
      {sent ? <p className="alert success" role="status">{t('acct.linkSent')}</p> : (
        <form onSubmit={submit} className="card">
          <p>{t('acct.forgotIntro')}</p>
          <label htmlFor="fp-email">{t('signup.email')}</label>
          <input id="fp-email" type="email" required autoComplete="email" value={email} onChange={(e) => setEmail(e.target.value)} />
          <ErrorMessage error={error} />
          <div className="actions"><button type="submit" className="primary">{t('acct.sendLink')}</button></div>
        </form>
      )}
      <p><Link to="/login">{t('acct.goToLogin')}</Link></p>
    </PublicShell>
  );
}

export function ResetPasswordPage() {
  const { t } = useI18n();
  const [params] = useSearchParams();
  const token = params.get('token') ?? '';
  const [password, setPassword] = useState('');
  const [done, setDone] = useState(false);
  const [error, setError] = useState<unknown>();
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(undefined);
    try {
      await accountApi.confirmPasswordReset(token, password);
      setDone(true);
    } catch (err) {
      setError(err);
    }
  }
  return (
    <PublicShell>
      <h1>{t('acct.resetTitle')}</h1>
      {!token && <p className="alert error">{t('acct.missingToken')}</p>}
      {done ? (
        <>
          <p className="alert success" role="status">{t('acct.resetDone')}</p>
          <Link to="/login" className="button primary">{t('acct.goToLogin')}</Link>
        </>
      ) : token && (
        <form onSubmit={submit} className="card">
          <label htmlFor="rp-password">{t('acct.newPassword')}</label>
          <input id="rp-password" type="password" required minLength={8} maxLength={100} autoComplete="new-password"
            value={password} onChange={(e) => setPassword(e.target.value)} />
          <ErrorMessage error={error} />
          <div className="actions"><button type="submit" className="primary">{t('f.save')}</button></div>
        </form>
      )}
    </PublicShell>
  );
}

export function VerifyEmailPage() {
  const { t } = useI18n();
  const auth = useAuth();
  const [params] = useSearchParams();
  const token = params.get('token') ?? '';
  const [state, setState] = useState<'working' | 'done' | 'error'>('working');
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    if (!token) return;
    accountApi.confirmVerification(token).then(
      () => {
        setState('done');
        void auth.refreshMe();
      },
      (e) => {
        setError(e);
        setState('error');
      },
    );
    // Run once per token; auth is stable enough for this one-shot call.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [token]);
  return (
    <PublicShell>
      <h1>{t('acct.verifyTitle')}</h1>
      {!token && <p className="alert error">{t('acct.missingToken')}</p>}
      {token && state === 'working' && <p>{t('acct.verifying')}</p>}
      {state === 'done' && <p className="alert success" role="status">{t('acct.verified')}</p>}
      {state === 'error' && <ErrorMessage error={error} />}
      <p><Link to={auth.token ? '/app' : '/login'} className="button">{auth.token ? t('acct.goToApp') : t('acct.goToLogin')}</Link></p>
    </PublicShell>
  );
}

/** /i/:token — what the buyer sees from a shared link: printable invoice, UPI QR and the online payment button. */
export function PublicInvoicePage() {
  const { t } = useI18n();
  const { token = '' } = useParams();
  const invoice = useAsync<Invoice>(() => accountApi.publicInvoice(token), [token]);
  const inv = invoice.data;
  return (
    <>
      <main id="main" className="page public-invoice">
        <ErrorMessage error={invoice.error} />
        {inv && (
          <>
            <div className="actions no-print">
              {inv.paymentLinkUrl && inv.balanceDue > 0 && inv.status === 'ISSUED' && (
                <a className="button primary large" href={inv.paymentLinkUrl}>{t('inv.payOnline')} · {formatMoney(inv.balanceDue)}</a>
              )}
              <button type="button" onClick={() => window.print()}>{t('inv.print')}</button>
            </div>
            {inv.status === 'ISSUED' && inv.balanceDue === 0 && <p className="alert success">{t('inv.paidInFull')}</p>}
            <InvoiceDocument invoice={inv} />
          </>
        )}
      </main>
      <footer className="footer no-print"><p><Link to="/">Kriyven</Link></p></footer>
    </>
  );
}

/** /pay/mock/:linkId — simulated checkout used when the server runs with the mock payment provider. */
export function MockPayPage() {
  const { t } = useI18n();
  const { linkId = '' } = useParams();
  const link = useAsync(() => accountApi.mockPayment(linkId), [linkId]);
  const [paid, setPaid] = useState(false);
  const [error, setError] = useState<unknown>();
  const l = link.data;
  return (
    <PublicShell>
      {l && <h1>{t('pay.title', { number: l.invoiceNumber })}</h1>}
      <p className="alert info">{t('pay.mockNote')}</p>
      <ErrorMessage error={link.error ?? error} />
      {l && !paid && (
        <div className="card">
          <p>{l.businessName}</p>
          <p>{t('pay.amountDue')}: <strong>{formatMoney(l.amountDue)}</strong></p>
          <button type="button" className="primary large" disabled={l.amountDue <= 0}
            onClick={() => accountApi.payMock(linkId).then(() => setPaid(true), setError)}>{t('pay.payNow')}</button>
        </div>
      )}
      {paid && <p className="alert success" role="status">{t('pay.done')}</p>}
    </PublicShell>
  );
}

/** /billing/mock-checkout/:subscriptionId?business=… — simulated plan checkout (mock payment provider only). */
export function MockCheckoutPage() {
  const { t } = useI18n();
  const auth = useAuth();
  const { subscriptionId = '' } = useParams();
  const [params] = useSearchParams();
  const businessId = params.get('business') ?? '';
  const [plan, setPlan] = useState<string>();
  const [error, setError] = useState<unknown>();
  if (!auth.token) return <Navigate to="/login" replace />;
  return (
    <PublicShell>
      <h1>{t('checkout.title')}</h1>
      <p className="alert info">{t('checkout.mockNote')}</p>
      <ErrorMessage error={error} />
      {plan ? (
        <>
          <p className="alert success" role="status">{t('checkout.done', { plan })}</p>
          <Link className="button primary" to={`/app/${businessId}/settings`}>{t('checkout.back')}</Link>
        </>
      ) : (
        <button type="button" className="primary large" disabled={!businessId}
          onClick={() => featureApi(businessId).mockCompleteCheckout(subscriptionId).then((b) => setPlan(b.planName), setError)}>
          {t('checkout.complete')}
        </button>
      )}
    </PublicShell>
  );
}

/** /platform — SaaS health for Kriyven's operators (verified platform admins only). */
export function PlatformPage() {
  const { t } = useI18n();
  const auth = useAuth();
  const data = useAsync(() => (auth.token ? accountApi.platformAnalytics() : Promise.reject(new Error('login'))), [auth.token]);
  if (!auth.token) return <Navigate to="/login" replace />;
  const a = data.data;
  const maxSignups = Math.max(1, ...(a?.signupsByWeek.map((w) => w.count) ?? [1]));
  return (
    <>
      <PublicHeader />
      <main id="main" className="page">
        <h1>{t('plat.title')}</h1>
        <ErrorMessage error={data.error} />
        {a && (
          <>
            <div className="stat-grid">
              <div className="card stat"><span className="muted">{t('plat.users')}</span><strong>{a.users}</strong>
                <span className="small">{t('plat.verified', { n: a.verifiedUsers })}</span></div>
              <div className="card stat"><span className="muted">{t('plat.businesses')}</span><strong>{a.businesses}</strong></div>
              <div className="card stat"><span className="muted">{t('plat.dau')}</span><strong>{a.dailyActiveUsers}</strong></div>
              <div className="card stat"><span className="muted">{t('plat.wau')}</span><strong>{a.weeklyActiveUsers}</strong></div>
              <div className="card stat"><span className="muted">{t('plat.mau')}</span><strong>{a.monthlyActiveUsers}</strong></div>
              <div className="card stat"><span className="muted">{t('plat.activation')}</span><strong>{a.activationPercent}%</strong>
                <span className="small">{a.activationDefinition}</span></div>
              <div className="card stat"><span className="muted">{t('plat.churn')}</span><strong>{a.churnPercent30d}%</strong></div>
              <div className="card stat"><span className="muted">{t('plat.mrr')}</span><strong>{formatMoney(a.monthlyRecurringRevenue)}</strong></div>
            </div>
            <section className="card">
              <h2>{t('plat.signups')}</h2>
              <ol className="bars">
                {a.signupsByWeek.map((w) => (
                  <li key={w.weekStart}>
                    <span className="bar-label">{formatDate(w.weekStart)}</span>
                    <span className="bar" style={{ width: `${(w.count / maxSignups) * 100}%` }} aria-hidden="true" />
                    <span>{w.count}</span>
                  </li>
                ))}
              </ol>
            </section>
            <section className="card">
              <h2>{t('plat.cohorts')}</h2>
              <div className="table-wrap">
                <table className="cohorts">
                  <thead>
                    <tr><th>{t('plat.cohortWeek')}</th><th>{t('plat.size')}</th>
                      {Array.from({ length: 8 }, (_, n) => <th key={n}>W{n}</th>)}</tr>
                  </thead>
                  <tbody>
                    {a.cohorts.map((c) => (
                      <tr key={c.weekStart}>
                        <td>{formatDate(c.weekStart)}</td><td>{c.size}</td>
                        {Array.from({ length: 8 }, (_, n) => (
                          <td key={n} style={c.retainedPercent[n] != null && c.size > 0
                            ? { background: `rgba(67, 56, 202, ${c.retainedPercent[n] / 125})` } : undefined}>
                            {c.retainedPercent[n] != null && c.size > 0 ? `${c.retainedPercent[n]}%` : ''}
                          </td>
                        ))}
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </section>
            <div className="template-grid">
              <section className="card"><h2>{t('plat.byType')}</h2>
                <ul className="plain">{Object.entries(a.businessesByType).map(([k, v]) => <li key={k}>{k}: {v}</li>)}</ul></section>
              <section className="card"><h2>{t('plat.plans')}</h2>
                <ul className="plain">{Object.entries(a.plans).map(([k, v]) => <li key={k}>{k}: {v}</li>)}</ul></section>
            </div>
            <p>{t('plat.referrals', { referred: a.referredBusinesses, referrers: a.referringBusinesses })}</p>
          </>
        )}
      </main>
    </>
  );
}
