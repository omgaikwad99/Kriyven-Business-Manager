import { useI18n } from '../i18n/I18nContext';
import { stockUnits } from '../config/stockUnits';

export function StockUnit({ unit, label, value, onChange }: {
  unit: string; label: string; value: string; onChange: (unit: string) => void;
}) {
  const { t } = useI18n();
  const alternatives = stockUnits(unit);
  if (!alternatives.length) return <span>{label}</span>;
  return <label>{t('term.unit')}
    <select value={value || unit} onChange={e => onChange(e.target.value)}>
      <option value={unit}>{label}</option>
      {alternatives.map(code => <option key={code} value={code}>
        {code === 'sheet' ? t('inventory.sheetsPerReam') : code}
      </option>)}
    </select>
  </label>;
}
