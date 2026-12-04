import { Link } from 'react-router-dom';
import { formulaFields } from '../config/formula';
import type { BusinessConfig, WidgetData, WidgetDef, WorkspacePermissions } from '../api/types';
import { canEntity, findEntity, formatMoney, formatNumber, isMoneyField, stageLabel } from '../config/helpers';
import { useI18n } from '../i18n/I18nContext';

/** Renders one dashboard widget by type. The widget definition comes from configuration. */
export function WidgetView({
  widget,
  def,
  config,
  base,
  permissions,
}: {
  widget: WidgetData;
  def?: WidgetDef;
  config: BusinessConfig;
  base?: string;
  permissions?: WorkspacePermissions;
}) {
  const { t } = useI18n();
  const money = !!def?.entity && !!def.field && isMoneyField(config, def.entity, def.field);
  const fmt = (v: number | null | undefined) => (money ? formatMoney(v) : formatNumber(v));

  let body;
  switch (widget.type) {
    case 'count':
    case 'sum':
    case 'avg':
      body = <p className="widget-value">{widget.type === 'count' ? formatNumber(widget.value ?? 0) : fmt(widget.value)}</p>;
      break;
    case 'groupCount':
    case 'groupSum': {
      const groups = widget.groups ?? [];
      const empty = widget.type === 'groupCount' ? groups.filter((g) => g.value === 0) : [];
      const visible = widget.type === 'groupCount' ? groups.filter((g) => g.value !== 0) : groups;
      const max = Math.max(1, ...groups.map((g) => Number(g.value) || 0));
      body = groups.length ? (
        <>
        <ul className="bars">
          {visible.map((g) => (
            <li key={g.key}>
              <span className="bar-label">{g.label}</span>
              <span className="bar" style={{ width: `${(100 * (Number(g.value) || 0)) / max}%` }} aria-hidden="true" />
              <span className="bar-value">{widget.type === 'groupSum' ? fmt(g.value) : formatNumber(g.value)}</span>
            </li>
          ))}
        </ul>
        {empty.length > 0 && <details className="muted small">
          <summary>{t('workspace.emptyGroups', { count: empty.length })}</summary>
          <p>{empty.map((g) => g.label).join(', ')}</p>
        </details>}
        </>
      ) : (
        <p className="muted">{t('widget.noData')}</p>
      );
      break;
    }
    case 'recent': {
      const records = widget.records ?? [];
      body = records.length ? (
        <ul className="plain-list">
          {records.map((r) => (
            <li key={r.id}>
              {base ? <Link to={`${base}/e/${r.entity}/${r.id}`}>{r.title}</Link> : r.title}
              {r.stage && <span className="badge">{stageLabel(config, r.entity, r.stage)}</span>}
            </li>
          ))}
        </ul>
      ) : (
        <p className="muted">{t('widget.noData')}</p>
      );
      break;
    }
    case 'lowStock': {
      const items = widget.items ?? [];
      body = items.length ? (
        <ul className="plain-list">
          {items.map((i) => (
            <li key={i.id}>
              {i.name} <span className="badge warn">{formatNumber(i.balance)} {i.unit}</span>
            </li>
          ))}
        </ul>
      ) : (
        <p className="muted">{t('widget.lowStockNone')}</p>
      );
      break;
    }
    default:
      body = null;
  }
  const entity = def?.entity ? findEntity(config, def.entity) : undefined;
  const field = entity?.fields.find((f) => f.key === def?.field);
  const formula = field?.formula?.replace(/[a-zA-Z_][a-zA-Z0-9_]*/g,
    (key) => entity?.fields.find((f) => f.key === key)?.label ?? key);
  const inputs = field?.formula ? formulaFields(field.formula) : [];
  const sources = new Set(entity?.fields.filter((f) => inputs.includes(f.key) && f.rollup).map((f) => f.rollup!.entity));
  return (
    <section className={`card widget widget-${widget.type}`} aria-label={widget.label}>
      <h3>{widget.label}</h3>
      {body}
      {formula && <p className="muted small">{formula}</p>}
      {entity && base && permissions && canEntity(permissions, entity.key, 'read') && <div className="widget-links">
        <Link to={`${base}/e/${entity.key}`}>{entity.pluralLabel}</Link>
        {config.entities.filter((e) => sources.has(e.key) && e.key !== entity.key && canEntity(permissions, e.key, 'read')).map((e) =>
          <Link key={e.key} to={`${base}/e/${e.key}`}>{e.pluralLabel}</Link>)}
      </div>}
    </section>
  );
}
