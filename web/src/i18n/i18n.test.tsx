import { fireEvent, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { BusinessConfig } from '../api/types';
import { LanguageSwitcher } from '../components/Public';
import { renderWithI18n } from '../test/render';
import { createTranslator, termFor, useI18n } from './I18nContext';

function Hero() {
  const { t } = useI18n();
  return <h1>{t('landing.heroTitle')}</h1>;
}

describe('i18n', () => {
  it('translates, interpolates and falls back to English for missing keys', () => {
    const hi = createTranslator('hi');
    expect(hi('common.save')).toBe('सेव करें');
    expect(hi('validation.min', { min: 5 })).toBe('कम से कम 5 होना चाहिए।');
    expect(hi('inventory.sku')).toBe('SKU');
  });

  it('switches language from the language switcher and remembers it', () => {
    renderWithI18n(<><LanguageSwitcher /><Hero /></>);
    expect(screen.getByRole('heading')).toHaveTextContent('Run any business, your way.');
    fireEvent.change(screen.getByLabelText('Language'), { target: { value: 'mr' } });
    expect(screen.getByRole('heading')).toHaveTextContent('कोणताही व्यवसाय, तुमच्या पद्धतीने चालवा.');
    expect(localStorage.getItem('kriyven.lang')).toBe('mr');
  });

  it('lets business terminology override default labels in every language', () => {
    const config: BusinessConfig = { schemaVersion: 1, businessType: 'x', entities: [], terminology: { items: 'Materials' } };
    expect(termFor(createTranslator('en'), config, 'items')).toBe('Materials');
    expect(termFor(createTranslator('hi'), config, 'items')).toBe('Materials');
    expect(termFor(createTranslator('hi'), config, 'stock')).toBe('स्टॉक');
  });
});
