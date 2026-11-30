import { useState, type FormEvent } from 'react';
import type { AssistantAnswer } from '../api/featureTypes';
import { ErrorMessage } from '../components/ErrorMessage';
import { useI18n } from '../i18n/I18nContext';
import { LiveOnly, useFeatureApi } from './common';

interface Turn {
  question: string;
  answer?: AssistantAnswer;
  error?: unknown;
}

export function AssistantPage() {
  const { t } = useI18n();
  return (
    <LiveOnly title={t('assist.title')}>
      <Assistant />
    </LiveOnly>
  );
}

function Assistant() {
  const { t, lang } = useI18n();
  const api = useFeatureApi();
  const [question, setQuestion] = useState('');
  const [turns, setTurns] = useState<Turn[]>([]);
  const [busy, setBusy] = useState(false);

  async function ask(q: string) {
    const text = q.trim();
    if (!text) return;
    setBusy(true);
    setQuestion('');
    setTurns((ts) => [...ts, { question: text }]);
    try {
      const answer = await api.ask(text, lang);
      setTurns((ts) => ts.map((turn, i) => (i === ts.length - 1 ? { ...turn, answer } : turn)));
    } catch (error) {
      setTurns((ts) => ts.map((turn, i) => (i === ts.length - 1 ? { ...turn, error } : turn)));
    } finally {
      setBusy(false);
    }
  }

  const suggestions = [t('assist.suggest1'), t('assist.suggest2'), t('assist.suggest3'), t('assist.suggest4')];
  return (
    <section className="assistant">
      <h1>{t('assist.title')}</h1>
      <p className="muted small">{t('assist.privacy')}</p>
      <ol className="chat" aria-live="polite">
        {turns.map((turn, i) => (
          <li key={i}>
            <p className="bubble me">{turn.question}</p>
            {turn.answer && (
              <div className="bubble bot">
                <p>{turn.answer.answer}</p>
                {turn.answer.facts.length > 0 && turn.answer.provider !== 'mock' && (
                  <details><summary className="small">{t('assist.facts')}</summary>
                    <ul className="small">{turn.answer.facts.map((f) => <li key={f}>{f}</li>)}</ul>
                  </details>
                )}
              </div>
            )}
            {turn.error ? <ErrorMessage error={turn.error} /> : null}
            {!turn.answer && !turn.error && <p className="muted">{t('assist.thinking')}</p>}
          </li>
        ))}
      </ol>
      <div className="suggestions">
        {suggestions.map((s) => (
          <button key={s} type="button" className="chip" disabled={busy} onClick={() => void ask(s)}>{s}</button>
        ))}
      </div>
      <form className="inline-form" onSubmit={(e: FormEvent) => { e.preventDefault(); void ask(question); }}>
        <label htmlFor="assistant-q" className="visually-hidden">{t('assist.placeholder')}</label>
        <input id="assistant-q" value={question} maxLength={500} placeholder={t('assist.placeholder')}
          onChange={(e) => setQuestion(e.target.value)} />
        <button type="submit" className="primary" disabled={busy || !question.trim()}>{t('assist.ask')}</button>
      </form>
    </section>
  );
}
