import { useState, type FormEvent } from 'react';
import { isApiError, mapFieldErrors } from '../api/client';
import type { BusinessConfig, FieldDef } from '../api/types';
import { initialFormValues, toPayload, validateValues, type FieldErrors, type FormValues } from '../config/validation';
import type { DataSource } from '../data/DataSource';
import { useI18n } from '../i18n/I18nContext';
import { ErrorMessage } from './ErrorMessage';
import { FieldInput } from './FieldInput';

interface Props {
  fields: FieldDef[];
  config: BusinessConfig;
  entityKey: string;
  ds?: DataSource;
  initialData?: Record<string, unknown>;
  submitLabel: string;
  onSubmit: (data: Record<string, unknown>) => Promise<void>;
  onCancel?: () => void;
}

/** A form generated entirely from field definitions; validates like the server and maps server errors to fields. */
export function DynamicForm({ fields, config, entityKey, ds, initialData, submitLabel, onSubmit, onCancel }: Props) {
  const { t } = useI18n();
  const [values, setValues] = useState<FormValues>(() => initialFormValues(fields, initialData));
  const [errors, setErrors] = useState<FieldErrors>({});
  const [formError, setFormError] = useState<unknown>();
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    const clientErrors = validateValues(fields, values, t);
    setErrors(clientErrors);
    setFormError(undefined);
    if (Object.keys(clientErrors).length) return;
    setBusy(true);
    try {
      await onSubmit(toPayload(fields, values));
    } catch (err) {
      if (isApiError(err) && err.fieldErrors.length) {
        const { byField, unmatched } = mapFieldErrors(err.fieldErrors, fields.map((f) => f.key));
        setErrors(byField);
        if (unmatched.length || !Object.keys(byField).length) setFormError(err);
      } else {
        setFormError(err);
      }
    } finally {
      setBusy(false);
    }
  }

  const hasErrors = Object.keys(errors).length > 0;
  return (
    <form className="dynamic-form" onSubmit={submit} noValidate>
      {hasErrors && (
        <p className="alert error" role="alert">
          {t('validation.fixErrors')}
        </p>
      )}
      <ErrorMessage error={formError} />
      <div className="form-grid">
        {fields.map((f) => (
          <FieldInput key={f.key} field={f} value={values[f.key]} error={errors[f.key]} config={config} entityKey={entityKey}
            ds={ds} onChange={(v) => setValues((prev) => ({ ...prev, [f.key]: v }))} />
        ))}
      </div>
      <div className="actions">
        <button type="submit" className="primary" disabled={busy}>
          {busy ? t('common.saving') : submitLabel}
        </button>
        {onCancel && (
          <button type="button" onClick={onCancel} disabled={busy}>
            {t('common.cancel')}
          </button>
        )}
      </div>
    </form>
  );
}
