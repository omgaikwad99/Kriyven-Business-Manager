import { createContext, useCallback, useContext, useMemo, useState, type ReactNode } from 'react';
import { en, type MessageKey } from './messages.en';
import { hi } from './messages.hi';
import { mr } from './messages.mr';
import type { BusinessConfig, TermKey } from '../api/types';

export type Language = 'en' | 'hi' | 'mr';
export const LANGUAGES: { code: Language; label: string }[] = [
  { code: 'en', label: 'English' },
  { code: 'hi', label: 'हिन्दी' },
  { code: 'mr', label: 'मराठी' },
];

export type Translate = (key: MessageKey, vars?: Record<string, string | number>) => string;

const CATALOGS: Record<Language, Partial<Record<MessageKey, string>>> = { en, hi, mr };
const STORAGE_KEY = 'kriyven.lang';

export function interpolate(template: string, vars?: Record<string, string | number>): string {
  if (!vars) return template;
  return template.replace(/\{(\w+)\}/g, (m, name: string) => (name in vars ? String(vars[name]) : m));
}

/** Pure translator: language catalog → English fallback → key. */
export function createTranslator(lang: Language): Translate {
  const catalog = CATALOGS[lang];
  return (key, vars) => interpolate(catalog[key] ?? en[key] ?? key, vars);
}

/**
 * Business terminology: the configuration may rename generic terms (e.g. "Items" → "Materials").
 * Configured terms win over translated defaults because they are the owner's own words.
 */
export function termFor(t: Translate, config: BusinessConfig | undefined, key: TermKey): string {
  return config?.terminology?.[key] || t(`term.${key}` as MessageKey);
}

function initialLanguage(): Language {
  try {
    const stored = localStorage.getItem(STORAGE_KEY);
    if (stored === 'en' || stored === 'hi' || stored === 'mr') return stored;
  } catch {
    /* storage unavailable */
  }
  return 'en';
}

interface I18nValue {
  lang: Language;
  setLang: (lang: Language) => void;
  t: Translate;
}

const I18nContext = createContext<I18nValue | null>(null);

export function I18nProvider({ children, initial }: { children: ReactNode; initial?: Language }) {
  const [lang, setLangState] = useState<Language>(initial ?? initialLanguage);
  const setLang = useCallback((next: Language) => {
    setLangState(next);
    try {
      localStorage.setItem(STORAGE_KEY, next);
    } catch {
      /* ignore */
    }
    document.documentElement.lang = next;
  }, []);
  const value = useMemo(() => ({ lang, setLang, t: createTranslator(lang) }), [lang, setLang]);
  return <I18nContext.Provider value={value}>{children}</I18nContext.Provider>;
}

export function useI18n(): I18nValue {
  const ctx = useContext(I18nContext);
  if (!ctx) throw new Error('useI18n must be used inside I18nProvider');
  return ctx;
}
