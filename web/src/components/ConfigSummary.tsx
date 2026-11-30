import type { BusinessConfig, FieldDef } from '../api/types';
import { findEntity } from '../config/helpers';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';

/** Human-readable preview of a configuration (used in onboarding and proposal review). */
export function ConfigSummary({ config }: { config: BusinessConfig }) {
  const { t } = useI18n();
  const typeLabel = (f: FieldDef) =>
    t(`fieldType.${f.type}` as MessageKey, {
      target: f.target === '@item' ? t('term.item') : findEntity(config, f.target)?.label ?? f.target ?? '',
    });
  return (
    <div className="config-summary">
      {config.businessLabel && <p className="lead">{config.businessLabel}</p>}
      <h3>{t('config.entities')}</h3>
      <div className="entity-cards">
        {config.entities.map((e) => {
          const wf = config.workflows?.find((w) => w.key === e.workflow);
          return (
            <article key={e.key} className="card">
              <h4>{e.pluralLabel}</h4>
              <ul className="field-list">
                {e.fields.map((f) => (
                  <li key={f.key}>
                    <strong>{f.label}</strong> <span className="muted">· {typeLabel(f)}</span>
                    {f.required && <span className="tag">{t('config.required')}</span>}
                    {f.restricted && <span className="tag">{t('config.restricted')}</span>}
                  </li>
                ))}
              </ul>
              {wf && (
                <p className="stages">
                  <span className="muted">{t('config.stages')}: </span>
                  {wf.stages.map((s) => s.label).join(' → ')}
                </p>
              )}
            </article>
          );
        })}
      </div>
      {!!config.units?.length && (
        <p>
          <strong>{t('config.units')}:</strong> {config.units.map((u) => u.label).join(', ')}
        </p>
      )}
      {!!config.roles?.length && (
        <p>
          <strong>{t('config.roles')}:</strong> {config.roles.map((r) => r.label).join(', ')}
        </p>
      )}
      {!!config.modules?.length && (
        <p>
          <strong>{t('config.modules')}:</strong>{' '}
          {config.modules.map((m) => t(`module.${m}` as MessageKey)).join(', ')}
        </p>
      )}
    </div>
  );
}
