import { isApiError, QUEUED_OFFLINE } from '../api/client';
import type { MessageKey } from '../i18n/messages.en';
import { en } from '../i18n/messages.en';
import { useI18n } from '../i18n/I18nContext';

/** Human message for any error: translated by code where we have a translation, otherwise the server detail. */
export function errorText(error: unknown, t: ReturnType<typeof useI18n>['t']): string {
  if (isApiError(error)) {
    const key = `error.${error.code}` as MessageKey;
    if (key in en) return t(key);
    return error.message || t('common.error');
  }
  return t('common.error');
}

export function ErrorMessage({ error }: { error: unknown }) {
  const { t } = useI18n();
  if (!error) return null;
  if (isApiError(error) && error.code === QUEUED_OFFLINE) {
    return (
      <div className="alert info" role="status">
        <p>{errorText(error, t)}</p>
      </div>
    );
  }
  const fieldErrors = isApiError(error) ? error.fieldErrors : [];
  return (
    <div className="alert error" role="alert">
      <p>{errorText(error, t)}</p>
      {fieldErrors.length > 0 && (
        <ul>
          {fieldErrors.map((e, i) => (
            <li key={i}>{e.path ? `${e.path}: ${e.message}` : e.message}</li>
          ))}
        </ul>
      )}
    </div>
  );
}
