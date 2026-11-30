import { Link, useParams } from 'react-router-dom';
import type { ReportColumn } from '../api/types';
import { findEntity, findField, formatDate, formatMoney, formatNumber, isMoneyField, stageLabel } from '../config/helpers';
import { ErrorMessage } from '../components/ErrorMessage';
import { FieldValue } from '../components/FieldValue';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';
import { useWorkspace } from './WorkspaceContext';

export function ReportsPage() {
  const { t } = useI18n();
  const { key } = useParams();
  const { ds, workspace, base, term } = useWorkspace();
  const reports = workspace.config.reports?.filter((r) => workspace.permissions.entities[r.entity]?.includes('read')) ?? [];
  const def = reports.find((r) => r.key === key) ?? reports[0];
  const data = useAsync(() => (def ? ds.getReport(def.key) : Promise.resolve(undefined)), [ds, def?.key]);
  if (!def) return <div className="page"><h1>{term('reports')}</h1><p>{t('reports.empty')}</p></div>;
  const config = workspace.config;
  const entity = findEntity(config, def.entity);

  const aggLabel = (name: string) => {
    const [fn, field] = name.split('_');
    const label = field ? findField(entity, field)?.label ?? field : '';
    return `${t(`agg.${fn}` as MessageKey)}${label ? ` · ${label}` : ''}`;
  };
  const aggValue = (name: string, value: number | null) => {
    const field = name.split('_')[1];
    if (value === null || value === undefined) return '—';
    return field && isMoneyField(config, def.entity, field) ? formatMoney(value) : formatNumber(value);
  };
  const cell = (col: ReportColumn, value: unknown) => {
    if (col.key === 'stage') return stageLabel(config, def.entity, value as string);
    if (col.type === 'datetime') return formatDate(value);
    const f = findField(entity, col.key);
    if (f && col.key !== 'title') return <FieldValue config={config} entityKey={def.entity} field={f} value={value} />;
    return String(value ?? '—');
  };

  return (
    <div className="page">
      <h1>{term('reports')}</h1>
      <nav className="tabs" aria-label={t('reports.choose')}>
        {reports.map((r) => (
          <Link key={r.key} to={`${base}/reports/${r.key}`} aria-current={r.key === def.key ? 'page' : undefined}>{r.label}</Link>
        ))}
      </nav>
      <h2>{def.label}</h2>
      <ErrorMessage error={data.error} />
      {data.data && (
        <>
          {Object.keys(data.data.totals).length > 0 && (
            <section className="summary-row" aria-label={t('reports.summary')}>
              {Object.entries(data.data.totals).map(([k, v]) => (
                <div key={k} className="card stat"><span className="muted small">{aggLabel(k)}</span><strong>{aggValue(k, v)}</strong></div>
              ))}
            </section>
          )}
          {data.data.groups.length > 0 && (
            <div className="table-wrap">
              <table className="data-table">
                <thead><tr><th scope="col">{t('reports.group')}</th><th scope="col">{t('reports.count')}</th>
                  {Object.keys(data.data.groups[0].aggregates).map((k) => <th scope="col" key={k}>{aggLabel(k)}</th>)}</tr></thead>
                <tbody>
                  {data.data.groups.map((g) => (
                    <tr key={g.key}><td>{g.label}</td><td>{g.count}</td>
                      {Object.entries(g.aggregates).map(([k, v]) => <td key={k}>{aggValue(k, v)}</td>)}</tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {data.data.rows.length === 0 ? (
            <p className="muted">{t('reports.noRows')}</p>
          ) : (
            <div className="table-wrap">
              <table className="data-table">
                <thead><tr>{data.data.columns.map((c) => <th scope="col" key={c.key}>{c.label}</th>)}</tr></thead>
                <tbody>
                  {data.data.rows.map((row, i) => (
                    <tr key={String(row.id ?? i)}>
                      {data.data!.columns.map((c, ci) => (
                        <td key={c.key} data-label={c.label}>
                          {ci === 0 && row.id ? <Link to={`${base}/e/${def.entity}/${String(row.id)}`}>{cell(c, row[c.key])}</Link> : cell(c, row[c.key])}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </div>
  );
}
