import { Link } from 'react-router-dom';
import type { BusinessConfig, WidgetData } from '../api/types';
import { findEntity, formatMoney, formatNumber, isMoneyField, stageLabel } from '../config/helpers';
import type { WidgetDef } from '../api/types';
import { useI18n } from '../i18n/I18nContext';

/** Renders one dashboard widget by type. The widget definition comes from configuration. */
export function WidgetView({
  widget,
  def,
  config,
  base,
}: {
  widget: WidgetData;
  def?: WidgetDef;
  config: BusinessConfig;
  base?: string;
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
      const max = Math.max(1, ...groups.map((g) => Number(g.value) || 0));
      body = groups.length ? (
        <ul className="bars">
          {groups.map((g) => (
            <li key={g.key}>
              <span className="bar-label">{g.label}</span>
              <span className="bar" style={{ width: `${(100 * (Number(g.value) || 0)) / max}%` }} aria-hidden="true" />
              <span className="bar-value">{widget.type === 'groupSum' ? fmt(g.value) : formatNumber(g.value)}</span>
            </li>
          ))}
        </ul>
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
  const entityLabel = def?.entity ? findEntity(config, def.entity)?.pluralLabel : undefined;
  return (
    <section className={`card widget widget-${widget.type}`} aria-label={widget.label}>
      <h3>{widget.label}</h3>
      {entityLabel && <p className="muted small">{entityLabel}</p>}
      {body}
    </section>
  );
}
