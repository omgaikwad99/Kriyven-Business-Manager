import { useId, type ReactNode } from 'react';
import type { BusinessConfig, FieldDef } from '../api/types';
import { findEntity, isMoneyField, isReadOnlyField } from '../config/helpers';
import { maxLengthFor } from '../config/validation';
import type { DataSource } from '../data/DataSource';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { FieldValue } from './FieldValue';

interface Props {
  field: FieldDef;
  value: unknown;
  onChange: (value: unknown) => void;
  error?: string;
  config: BusinessConfig;
  entityKey: string;
  ds?: DataSource;
}

/** Renders the input for one configured field. Every field type in the schema is supported. */
export function FieldInput({ field, value, onChange, error, config, entityKey, ds }: Props) {
  const { t } = useI18n();
  const id = useId();
  const describedBy = [field.helpText ? `${id}-help` : '', error ? `${id}-error` : ''].filter(Boolean).join(' ') || undefined;
  const common = {
    id,
    name: field.key,
    'aria-invalid': error ? true : undefined,
    'aria-describedby': describedBy,
    'aria-required': field.required || undefined,
  } as const;

  let control: ReactNode;
  if (isReadOnlyField(field)) {
    control = (
      <output id={id} className="readonly-value" aria-describedby={describedBy}>
        <FieldValue config={config} entityKey={entityKey} field={field} value={value} />
        <span className="muted"> · {t('field.computed')}</span>
      </output>
    );
  } else {
    switch (field.type) {
      case 'longText':
        control = (
          <textarea {...common} rows={3} maxLength={maxLengthFor(field)} value={String(value ?? '')}
            onChange={(e) => onChange(e.target.value)} />
        );
        break;
      case 'number':
      case 'money':
        control = (
          <input {...common} type="number" inputMode="decimal" step={field.type === 'money' ? '0.01' : 'any'}
            min={field.min} max={field.max} value={String(value ?? '')} onChange={(e) => onChange(e.target.value)} />
        );
        break;
      case 'date':
        control = <input {...common} type="date" value={String(value ?? '')} onChange={(e) => onChange(e.target.value)} />;
        break;
      case 'boolean':
        control = (
          <input {...common} type="checkbox" className="checkbox" checked={value === true}
            onChange={(e) => onChange(e.target.checked)} />
        );
        break;
      case 'select':
        control = (
          <select {...common} value={String(value ?? '')} onChange={(e) => onChange(e.target.value)}>
            <option value="">{t('common.select')}</option>
            {field.options?.map((o) => (
              <option key={o.value} value={o.value}>{o.label}</option>
            ))}
          </select>
        );
        break;
      case 'multiSelect': {
        const selected = Array.isArray(value) ? (value as string[]) : [];
        control = (
          <fieldset id={id} className="checkbox-group" aria-describedby={describedBy}>
            <legend className="visually-hidden">{field.label}</legend>
            {field.options?.map((o) => (
              <label key={o.value} className="inline">
                <input type="checkbox" checked={selected.includes(o.value)}
                  onChange={(e) => onChange(e.target.checked ? [...selected, o.value] : selected.filter((v) => v !== o.value))} />
                {o.label}
              </label>
            ))}
          </fieldset>
        );
        break;
      }
      case 'reference':
        control = <ReferenceSelect {...common} field={field} value={value} onChange={onChange} config={config} ds={ds} />;
        break;
      case 'email':
        control = <input {...common} type="email" autoComplete="email" maxLength={maxLengthFor(field)}
          value={String(value ?? '')} onChange={(e) => onChange(e.target.value)} />;
        break;
      case 'phone':
        control = <input {...common} type="tel" autoComplete="tel" maxLength={maxLengthFor(field)}
          value={String(value ?? '')} onChange={(e) => onChange(e.target.value)} />;
        break;
      default:
        control = <input {...common} type="text" maxLength={maxLengthFor(field)} value={String(value ?? '')}
          onChange={(e) => onChange(e.target.value)} />;
    }
  }

  const moneyHint = field.type === 'money' || isMoneyField(config, entityKey, field.key) ? ' (₹)' : '';
  return (
    <div className={`field field-${field.type}${error ? ' has-error' : ''}`}>
      <label htmlFor={id}>
        {field.label}
        {moneyHint}
        {field.required && !isReadOnlyField(field) && <span className="required" aria-hidden="true"> *</span>}
      </label>
      {control}
      {field.helpText && <small id={`${id}-help`} className="help">{field.helpText}</small>}
      {error && <small id={`${id}-error`} className="field-error">{error}</small>}
    </div>
  );
}

function ReferenceSelect({
  field,
  value,
  onChange,
  config,
  ds,
  ...rest
}: {
  field: FieldDef;
  value: unknown;
  onChange: (v: unknown) => void;
  config: BusinessConfig;
  ds?: DataSource;
  id: string;
  name: string;
}) {
  const { t } = useI18n();
  const isItem = field.target === '@item';
  const options = useAsync(async () => {
    if (!ds) return [] as { id: string; label: string }[];
    if (isItem) return (await ds.listItems()).map((i) => ({ id: i.id, label: `${i.name} (${i.sku})` }));
    if (!field.target) return [];
    const page = await ds.listRecords(field.target, { size: 200, sort: 'title' });
    const options = page.items.map((r) => ({ id: r.id, label: r.title }));
    if (typeof value === 'string' && value && !options.some(option => option.id === value)) {
      const selected = await ds.getRecord(field.target, value);
      options.push({ id: selected.id, label: selected.title });
    }
    return options;
  }, [ds, field.target, value]);
  const targetLabel = isItem ? t('term.item') : findEntity(config, field.target)?.label ?? field.target;
  return (
    <select {...rest} value={String(value ?? '')} onChange={(e) => onChange(e.target.value)}
      aria-busy={options.loading || undefined} title={t('fieldType.reference', { target: targetLabel ?? '' })}>
      <option value="">{options.loading ? t('common.loading') : t('common.select')}</option>
      {options.data?.map((o) => (
        <option key={o.id} value={o.id}>{o.label}</option>
      ))}
    </select>
  );
}
