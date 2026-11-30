import { Link } from 'react-router-dom';
import { accountApi } from '../api/features';
import { publicApi } from '../api/public';
import { PublicHeader, SupportChat } from '../components/Public';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';

export function LandingPage() {
  const { t } = useI18n();
  const templates = useAsync(() => publicApi.listTemplates(), []);
  const plans = useAsync(() => accountApi.plans(), []);
  const pilots = templates.data?.filter((tpl) => tpl.key !== 'other') ?? [];
  const features = Array.from({ length: 12 }, (_, i) => `landing.feature${i + 1}` as MessageKey);
  const faqs = [1, 2, 3, 4, 5].map((n) => [`landing.faq${n}q`, `landing.faq${n}a`] as [MessageKey, MessageKey]);

  return (
    <>
      <PublicHeader />
      <main id="main">
        <section className="hero">
          <h1>{t('landing.heroTitle')}</h1>
          <p className="lead">{t('landing.heroSubtitle')}</p>
          <div className="actions center">
            <Link to="/signup" className="button primary large">{t('landing.ctaStart')}</Link>
            <Link to="/demo" className="button large">{t('landing.ctaDemo')}</Link>
          </div>
          <p className="muted">{t('landing.worksForAny')}</p>
        </section>

        <section className="section" aria-labelledby="how">
          <h2 id="how">{t('landing.howTitle')}</h2>
          <ol className="steps">
            {[1, 2, 3].map((n) => (
              <li key={n} className="card">
                <h3>{t(`landing.step${n}Title` as MessageKey)}</h3>
                <p>{t(`landing.step${n}Body` as MessageKey)}</p>
              </li>
            ))}
          </ol>
        </section>

        <section className="section" aria-labelledby="features">
          <h2 id="features">{t('landing.featuresTitle')}</h2>
          <ul className="feature-grid">
            {features.map((f) => <li key={f} className="card">{t(f)}</li>)}
          </ul>
        </section>

        <section className="section" aria-labelledby="templates">
          <h2 id="templates">{t('landing.templatesTitle')}</h2>
          <p className="muted">{t('landing.templatesSubtitle')}</p>
          {templates.error ? <p className="muted">{t('landing.templatesError')}</p> : null}
          <div className="template-grid">
            {pilots.map((tpl) => (
              <article key={tpl.key} className="card">
                <h3>{tpl.name}</h3>
                <p>{tpl.description}</p>
                <p className="muted small">{tpl.entityLabels.join(' · ')}</p>
                <Link to={`/signup?template=${tpl.key}`}>{t('landing.useTemplate')}</Link>
              </article>
            ))}
            <article className="card highlight">
              <h3>{t('landing.otherTitle')}</h3>
              <p>{t('landing.otherBody')}</p>
              <Link to="/signup?template=other" className="button primary">{t('landing.otherCta')}</Link>
            </article>
          </div>
        </section>

        <section className="section" aria-labelledby="pricing">
          <h2 id="pricing">{t('landing.pricingTitle')}</h2>
          <p className="muted">{t('landing.pricingBody')}</p>
          <div className="template-grid">
            {(plans.data ?? []).map((p) => (
              <article key={p.key} className={`card${p.key === 'growth' ? ' highlight' : ''}`}>
                <h3>{p.name}</h3>
                <p className="price">{p.priceInr > 0 ? t('landing.planPrice', { price: p.priceInr }) : t('landing.planFree')}</p>
                <p>{t('landing.planUsers', { n: p.maxUsers })}</p>
                <p>{p.maxRecordsPerMonth == null ? t('landing.planUnlimited') : t('landing.planRecords', { n: p.maxRecordsPerMonth })}</p>
                <Link to="/signup" className={p.key === 'growth' ? 'button primary' : 'button'}>{t('landing.ctaStart')}</Link>
              </article>
            ))}
            {plans.error ? (
              <article className="card"><h3>{t('landing.planPilot')}</h3><p className="price">{t('landing.planFree')}</p>
                <p>{t('landing.planPilotFeatures')}</p></article>
            ) : null}
          </div>
        </section>

        <section className="section" aria-labelledby="faq">
          <h2 id="faq">{t('landing.faqTitle')}</h2>
          {faqs.map(([q, a]) => (
            <details key={q} className="faq">
              <summary>{t(q)}</summary>
              <p>{t(a)}</p>
            </details>
          ))}
        </section>

        <section className="section cta">
          <h2>{t('landing.ctaTitle')}</h2>
          <p>{t('landing.ctaBody')}</p>
          <Link to="/signup" className="button primary large">{t('landing.ctaStart')}</Link>
        </section>
      </main>
      <footer className="footer">
        <p>{t('landing.footer', { year: new Date().getFullYear() })}</p>
        <p><Link to="/tutorials">{t('nav.tutorials')}</Link> · <Link to="/demo">{t('nav.demo')}</Link></p>
      </footer>
      <SupportChat />
    </>
  );
}
