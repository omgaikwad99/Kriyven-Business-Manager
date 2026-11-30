import { PublicHeader, SupportChat } from '../components/Public';
import { useI18n } from '../i18n/I18nContext';
import { TUTORIALS } from '../tutorials/content';

export function TutorialsPage() {
  const { t, lang } = useI18n();
  return (
    <>
      <PublicHeader />
      <main id="main" className="page narrow">
        <h1>{t('tutorials.title')}</h1>
        <p className="muted">{t('tutorials.subtitle')}</p>
        {TUTORIALS[lang].map((tut) => (
          <section key={tut.id} className="card tutorial" aria-labelledby={`tut-${tut.id}`}>
            <h2 id={`tut-${tut.id}`}>{tut.title}</h2>
            <ol>
              {tut.steps.map((s, i) => <li key={i}>{s}</li>)}
            </ol>
          </section>
        ))}
      </main>
      <SupportChat />
    </>
  );
}
