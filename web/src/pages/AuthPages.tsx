import { useState, type FormEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { isApiError } from '../api/client';
import { publicApi } from '../api/public';
import type { BusinessConfig, OnboardingSuggestion } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { ConfigSummary } from '../components/ConfigSummary';
import { ErrorMessage } from '../components/ErrorMessage';
import { PublicHeader } from '../components/Public';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';

export function SignupPage() {
  const { t, lang } = useI18n();
  const auth = useAuth();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const referralCode = params.get('ref')?.slice(0, 12) || undefined;
  const [step, setStep] = useState(1);
  const [account, setAccount] = useState({ displayName: '', email: '', password: '', businessName: '' });
  const [accountErrors, setAccountErrors] = useState<Record<string, string>>({});
  const [templateKey, setTemplateKey] = useState(params.get('template') ?? '');
  const [description, setDescription] = useState('');
  const [suggestion, setSuggestion] = useState<OnboardingSuggestion>();
  const [aiFallback, setAiFallback] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const templates = useAsync(() => publicApi.listTemplates(), []);
  const templatePreview = useAsync(
    () => (templateKey && templateKey !== 'other' ? publicApi.getTemplate(templateKey) : Promise.resolve(undefined)),
    [templateKey],
  );

  function nextFromAccount(e: FormEvent) {
    e.preventDefault();
    const errs: Record<string, string> = {};
    if (!account.displayName.trim()) errs.displayName = t('validation.required');
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(account.email.trim())) errs.email = t('validation.email');
    if (account.password.length < 8) errs.password = t('validation.password');
    if (!account.businessName.trim()) errs.businessName = t('validation.required');
    setAccountErrors(errs);
    if (!Object.keys(errs).length) setStep(2);
  }

  async function suggest(e: FormEvent) {
    e.preventDefault();
    if (!description.trim()) return;
    setBusy(true);
    setError(undefined);
    setAiFallback(false);
    try {
      setSuggestion(await publicApi.suggestOnboarding(description.trim(), lang));
    } catch (err) {
      if (isApiError(err) && (err.code === 'AI_UNAVAILABLE' || err.code === 'AI_OUTPUT_INVALID' || err.status === 0)) {
        setAiFallback(true);
      } else {
        setError(err);
      }
    } finally {
      setBusy(false);
    }
  }

  async function create(config?: BusinessConfig, key?: string) {
    setBusy(true);
    setError(undefined);
    try {
      const res = await auth.register({
        email: account.email.trim(),
        password: account.password,
        displayName: account.displayName.trim(),
        businessName: account.businessName.trim(),
        templateKey: config ? undefined : key,
        config,
        referralCode,
      });
      navigate(res.business ? `/app/${res.business.id}` : '/app', { replace: true });
    } catch (err) {
      setError(err);
      if (isApiError(err) && err.code === 'EMAIL_TAKEN') setStep(1);
    } finally {
      setBusy(false);
    }
  }

  const accountField = (key: keyof typeof account, label: string, type = 'text', extra?: string) => (
    <div className={`field${accountErrors[key] ? ' has-error' : ''}`}>
      <label htmlFor={`su-${key}`}>{label}</label>
      <input id={`su-${key}`} type={type} value={account[key]} aria-invalid={accountErrors[key] ? true : undefined}
        aria-describedby={accountErrors[key] ? `su-${key}-err` : extra ? `su-${key}-help` : undefined}
        autoComplete={type === 'password' ? 'new-password' : type === 'email' ? 'email' : undefined}
        onChange={(e) => setAccount({ ...account, [key]: e.target.value })} />
      {extra && <small id={`su-${key}-help`} className="help">{extra}</small>}
      {accountErrors[key] && <small id={`su-${key}-err`} className="field-error">{accountErrors[key]}</small>}
    </div>
  );

  return (
    <>
      <PublicHeader />
      <main id="main" className="page narrow">
        <h1>{t('signup.title')}</h1>
        <p className="muted">{t('signup.step', { step, total: 2 })} · {step === 1 ? t('signup.stepAccount') : t('signup.stepSetup')}</p>
        {referralCode && <p className="alert info">{t('signup.referral', { code: referralCode })}</p>}
        <ErrorMessage error={error} />

        {step === 1 && (
          <form onSubmit={nextFromAccount} noValidate className="card">
            {accountField('displayName', t('signup.displayName'))}
            {accountField('email', t('signup.email'), 'email')}
            {accountField('password', t('signup.password'), 'password', t('signup.passwordHelp'))}
            {accountField('businessName', t('signup.businessName'))}
            <div className="actions"><button type="submit" className="primary">{t('common.next')}</button></div>
            <p>{t('signup.haveAccount')} <Link to="/login">{t('common.login')}</Link></p>
          </form>
        )}

        {step === 2 && (
          <div className="card">
            <fieldset>
              <legend>{t('signup.chooseTemplate')}</legend>
              <div className="choice-grid">
                {templates.data?.filter((tpl) => tpl.key !== 'other').map((tpl) => (
                  <label key={tpl.key} className={`choice${templateKey === tpl.key ? ' selected' : ''}`}>
                    <input type="radio" name="template" value={tpl.key} checked={templateKey === tpl.key}
                      onChange={() => { setTemplateKey(tpl.key); setSuggestion(undefined); }} />
                    <strong>{tpl.name}</strong>
                    <small>{tpl.description}</small>
                  </label>
                ))}
                <label className={`choice${templateKey === 'other' ? ' selected' : ''}`}>
                  <input type="radio" name="template" value="other" checked={templateKey === 'other'}
                    onChange={() => setTemplateKey('other')} />
                  <strong>{t('signup.otherBusiness')}</strong>
                  <small>{t('signup.otherBusinessDesc')}</small>
                </label>
              </div>
            </fieldset>

            {templateKey && templateKey !== 'other' && templatePreview.data && (
              <>
                <h2>{t('signup.templatePreview')}</h2>
                <ConfigSummary config={templatePreview.data.config} />
                <div className="actions">
                  <button type="button" className="primary" disabled={busy} onClick={() => create(undefined, templateKey)}>
                    {busy ? t('signup.creating') : t('signup.create')}
                  </button>
                </div>
              </>
            )}

            {templateKey === 'other' && !suggestion && (
              <form onSubmit={suggest}>
                <label htmlFor="su-describe">{t('signup.describeLabel')}</label>
                <textarea id="su-describe" rows={4} maxLength={2000} value={description} aria-describedby="su-describe-help"
                  onChange={(e) => setDescription(e.target.value)} />
                <small id="su-describe-help" className="help">{t('signup.describeHelp')}</small>
                {aiFallback && <p className="alert warn" role="alert">{t('signup.aiUnavailable')}</p>}
                <div className="actions">
                  {!aiFallback && (
                    <button type="submit" className="primary" disabled={busy || !description.trim()}>
                      {busy ? t('signup.suggesting') : t('signup.suggest')}
                    </button>
                  )}
                  <button type="button" className={aiFallback ? 'primary' : 'link'} disabled={busy} onClick={() => create(undefined, 'other')}>
                    {aiFallback ? t('signup.create') : t('signup.skipAi')}
                  </button>
                </div>
              </form>
            )}

            {templateKey === 'other' && suggestion && (
              <section aria-labelledby="preview-title">
                <h2 id="preview-title">{t('signup.previewTitle')}</h2>
                {suggestion.rationale && (
                  <p className="alert info"><strong>{t('signup.rationale')}:</strong> {suggestion.rationale}</p>
                )}
                <ConfigSummary config={suggestion.config} />
                <div className="actions">
                  <button type="button" className="primary" disabled={busy} onClick={() => create(suggestion.config)}>
                    {busy ? t('signup.creating') : t('signup.accept')}
                  </button>
                  <button type="button" disabled={busy} onClick={() => setSuggestion(undefined)}>{t('signup.describeAgain')}</button>
                </div>
              </section>
            )}
            <div className="actions"><button type="button" className="link" onClick={() => setStep(1)}>{t('common.back')}</button></div>
          </div>
        )}
      </main>
    </>
  );
}

export function LoginPage() {
  const { t } = useI18n();
  const auth = useAuth();
  const navigate = useNavigate();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(undefined);
    try {
      await auth.login(email.trim(), password);
      navigate('/app');
    } catch (err) {
      setError(isApiError(err) && err.status === 401 ? t('login.failed') : isApiError(err) ? err.message : t('common.error'));
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PublicHeader />
      <main id="main" className="page narrow">
        <h1>{t('login.title')}</h1>
        {auth.sessionExpired && <p className="alert info">{t('login.sessionExpired')}</p>}
        <form onSubmit={submit} className="card">
          {error && <p className="alert error" role="alert">{error}</p>}
          <div className="field"><label htmlFor="li-email">{t('signup.email')}</label>
            <input id="li-email" type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} /></div>
          <div className="field"><label htmlFor="li-pass">{t('signup.password')}</label>
            <input id="li-pass" type="password" autoComplete="current-password" required value={password}
              onChange={(e) => setPassword(e.target.value)} /></div>
          <div className="actions"><button type="submit" className="primary" disabled={busy}>{t('login.submit')}</button></div>
          <p><Link to="/forgot-password">{t('acct.forgot')}</Link></p>
          <p>{t('login.noAccount')} <Link to="/signup">{t('common.signup')}</Link></p>
        </form>
      </main>
    </>
  );
}
