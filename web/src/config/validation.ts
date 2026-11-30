import type { FieldDef } from '../api/types';
import type { Translate } from '../i18n/I18nContext';
import { isReadOnlyField } from './helpers';

export type FormValues = Record<string, unknown>;
export type FieldErrors = Record<string, string>;

const DEFAULT_MAX_LENGTH: Partial<Record<FieldDef['type'], number>> = {
  text: 200,
  longText: 2000,
  email: 200,
  phone: 40,
};

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const PHONE_RE = /^\+?[0-9\s\-()]{7,20}$/;
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

export function isEmptyValue(v: unknown): boolean {
  return v === undefined || v === null || (typeof v === 'string' && v.trim() === '') || (Array.isArray(v) && v.length === 0);
}

export function maxLengthFor(field: FieldDef): number | undefined {
  return field.maxLength ?? DEFAULT_MAX_LENGTH[field.type];
}

/** Initial form state: numbers are edited as strings, booleans as booleans, multi-selects as arrays. */
export function initialFormValues(fields: FieldDef[], data?: Record<string, unknown>): FormValues {
  const values: FormValues = {};
  for (const f of fields) {
    const raw = data && f.key in data ? data[f.key] : data ? undefined : f.defaultValue;
    switch (f.type) {
      case 'boolean':
        values[f.key] = raw === true;
        break;
      case 'multiSelect':
        values[f.key] = Array.isArray(raw) ? raw.map(String) : [];
        break;
      case 'number':
      case 'money':
        values[f.key] = raw === null || raw === undefined ? '' : String(raw);
        break;
      default:
        values[f.key] = raw === null || raw === undefined ? '' : raw;
    }
  }
  return values;
}

function toNumber(v: unknown): number | null {
  if (isEmptyValue(v)) return null;
  const n = typeof v === 'number' ? v : Number(String(v).trim());
  return Number.isFinite(n) ? n : Number.NaN;
}

/** Client-side validation mirroring the server rules from the configuration schema. */
export function validateValues(fields: FieldDef[], values: FormValues, t: Translate): FieldErrors {
  const errors: FieldErrors = {};
  for (const f of fields) {
    if (isReadOnlyField(f)) continue;
    const v = values[f.key];
    if (isEmptyValue(v) || (f.type === 'boolean' && v !== true && v !== false)) {
      if (f.required && f.type !== 'boolean') errors[f.key] = t('validation.required');
      continue;
    }
    switch (f.type) {
      case 'text':
      case 'longText':
      case 'email':
      case 'phone': {
        const s = String(v);
        const max = maxLengthFor(f);
        if (max !== undefined && s.length > max) errors[f.key] = t('validation.maxLength', { max });
        else if (f.type === 'email' && !EMAIL_RE.test(s.trim())) errors[f.key] = t('validation.email');
        else if (f.type === 'phone' && !PHONE_RE.test(s.trim())) errors[f.key] = t('validation.phone');
        break;
      }
      case 'number':
      case 'money': {
        const n = toNumber(v);
        if (n === null || Number.isNaN(n)) errors[f.key] = t('validation.number');
        else if (f.min !== undefined && n < f.min) errors[f.key] = t('validation.min', { min: f.min });
        else if (f.max !== undefined && n > f.max) errors[f.key] = t('validation.max', { max: f.max });
        else if (f.type === 'money' && !/^-?\d+(\.\d{1,2})?$/.test(String(v).trim()))
          errors[f.key] = t('validation.decimals', { decimals: 2 });
        break;
      }
      case 'date':
        if (!DATE_RE.test(String(v)) || Number.isNaN(new Date(`${String(v)}T00:00:00`).getTime()))
          errors[f.key] = t('validation.date');
        break;
      case 'select':
        if (f.options && !f.options.some((o) => o.value === v)) errors[f.key] = t('validation.option');
        break;
      case 'multiSelect':
        if (!Array.isArray(v) || (f.options && v.some((x) => !f.options!.some((o) => o.value === x))))
          errors[f.key] = t('validation.option');
        break;
      default:
        break;
    }
  }
  return errors;
}

/**
 * Converts form state into the JSON payload: numbers parsed, empty values → null,
 * read-only (computed/rollup) fields dropped.
 */
export function toPayload(fields: FieldDef[], values: FormValues): Record<string, unknown> {
  const data: Record<string, unknown> = {};
  for (const f of fields) {
    if (isReadOnlyField(f)) continue;
    const v = values[f.key];
    switch (f.type) {
      case 'number':
      case 'money':
        data[f.key] = toNumber(v);
        break;
      case 'boolean':
        data[f.key] = v === true;
        break;
      case 'multiSelect':
        data[f.key] = Array.isArray(v) ? v : [];
        break;
      default:
        data[f.key] = isEmptyValue(v) ? null : typeof v === 'string' ? v.trim() : v;
    }
  }
  return data;
}
