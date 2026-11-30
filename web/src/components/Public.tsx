import { useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { publicApi } from '../api/public';
import { LANGUAGES, useI18n, type Language } from '../i18n/I18nContext';

export function LanguageSwitcher() {
  const { lang, setLang, t } = useI18n();
  return (
    <label className="lang-switch">
      <span className="visually-hidden">{t('common.language')}</span>
      <select value={lang} onChange={(e) => setLang(e.target.value as Language)} aria-label={t('common.language')}>
        {LANGUAGES.map((l) => (
          <option key={l.code} value={l.code}>{l.label}</option>
        ))}
      </select>
    </label>
  );
}

export function PublicHeader() {
  const { t } = useI18n();
  return (
    <header className="public-header">
      <Link to="/" className="brand">Kriyven</Link>
      <nav aria-label={t('app.mainNav')}>
        <Link to="/demo">{t('nav.demo')}</Link>
        <Link to="/tutorials">{t('nav.tutorials')}</Link>
        <Link to="/login">{t('common.login')}</Link>
        <Link to="/signup" className="button primary small">{t('common.signup')}</Link>
        <LanguageSwitcher />
      </nav>
    </header>
  );
}

interface ChatMessage {
  from: 'you' | 'assistant';
  text: string;
}

/** Public AI support widget (POST /api/ai/support). */
export function SupportChat() {
  const { t, lang } = useI18n();
  const [open, setOpen] = useState(false);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [question, setQuestion] = useState('');
  const [busy, setBusy] = useState(false);
  const inputRef = useRef<HTMLInputElement>(null);

  async function ask(e: FormEvent) {
    e.preventDefault();
    const q = question.trim();
    if (!q) return;
    setQuestion('');
    setMessages((m) => [...m, { from: 'you', text: q }]);
    setBusy(true);
    try {
      const answer = await publicApi.askSupport(q, lang);
      setMessages((m) => [...m, { from: 'assistant', text: answer.answer }]);
    } catch {
      setMessages((m) => [...m, { from: 'assistant', text: t('chat.unavailable') }]);
    } finally {
      setBusy(false);
      inputRef.current?.focus();
    }
  }

  if (!open) {
    return (
      <button type="button" className="chat-launcher primary" onClick={() => setOpen(true)}>
        {t('chat.open')}
      </button>
    );
  }
  return (
    <section className="chat-panel card" aria-label={t('chat.title')}>
      <header>
        <h2>{t('chat.title')}</h2>
        <button type="button" onClick={() => setOpen(false)} aria-label={t('common.close')}>×</button>
      </header>
      <div className="chat-log" aria-live="polite">
        <p className="chat-msg assistant">{t('chat.intro')}</p>
        {messages.map((m, i) => (
          <p key={i} className={`chat-msg ${m.from}`}>
            <span className="visually-hidden">{m.from === 'you' ? t('chat.you') : t('chat.assistant')}: </span>
            {m.text}
          </p>
        ))}
        {busy && <p className="chat-msg assistant muted">{t('chat.thinking')}</p>}
      </div>
      <form onSubmit={ask} className="chat-form">
        <label className="visually-hidden" htmlFor="chat-input">{t('chat.inputLabel')}</label>
        <input id="chat-input" ref={inputRef} value={question} onChange={(e) => setQuestion(e.target.value)}
          placeholder={t('chat.placeholder')} maxLength={1000} />
        <button type="submit" className="primary" disabled={busy}>{t('chat.send')}</button>
      </form>
    </section>
  );
}
