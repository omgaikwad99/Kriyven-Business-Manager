import { Link, useParams } from 'react-router-dom';
import { formatDate, formatMoney } from '../config/helpers';
import { useCanMoney, useFeatureApi } from '../features/common';
import type { WidgetData } from '../api/types';
import { ErrorMessage } from '../components/ErrorMessage';
import { WidgetView } from '../components/WidgetView';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from './WorkspaceContext';

function CashSummary() {
  const { base } = useWorkspace();
  const { t } = useI18n();
  const api = useFeatureApi();
  const summary = useAsync(() => api.moneySummary(), [api]);
  return (
    <section className="dashboard-section">
      <div className="page-head"><h2>{t('workspace.cash')}</h2>
        <Link to={`${base}/money`}>{t('workspace.openLedger')}</Link>
      </div>
      {summary.data && <p className="muted small">{formatDate(summary.data.from)} – {formatDate(summary.data.to)}</p>}
      <ErrorMessage error={summary.error} />
      {summary.loading && !summary.data && <p aria-busy="true">{t('common.loading')}</p>}
      {summary.data && <dl className="cash-strip">
        <div><dt>{t('money.cashIn')}</dt><dd>{formatMoney(summary.data.cashIn)}</dd>
          {summary.data.jobPaymentsIn > 0 && <small>{t('money.includesJobPayments', { amount: formatMoney(summary.data.jobPaymentsIn) })}</small>}
        </div>
        <div><dt>{t('money.cashOut')}</dt><dd>{formatMoney(summary.data.cashOut)}</dd></div>
        <div><dt>{t('money.net')}</dt><dd>{formatMoney(summary.data.net)}</dd></div>
        <div><dt>{t('money.receivable')}</dt><dd>{formatMoney(summary.data.totalReceivable)}</dd></div>
        <div><dt>{t('money.payable')}</dt><dd>{formatMoney(summary.data.totalPayable)}</dd></div>
      </dl>}
    </section>
  );
}

export function DashboardPage() {
  const { t } = useI18n();
  const { key } = useParams();
  const { ds, workspace, base, demo } = useWorkspace();
  const canReadMoney = useCanMoney('read');
  const def = workspace.config.dashboards?.find((d) => d.key === key) ?? workspace.config.dashboards?.[0];
  const data = useAsync(() => (def ? ds.getDashboard(def.key) : Promise.resolve(undefined)), [ds, def?.key]);

  if (!def) return <p>{t('dashboard.empty')}</p>;
  const totals: WidgetData[] = [];
  const details: WidgetData[] = [];
  for (const widget of data.data?.widgets ?? []) {
    if (['count', 'sum', 'avg'].includes(widget.type)) totals.push(widget);
    else details.push(widget);
  }
  function card(w: WidgetData) {
    return <WidgetView key={w.key} widget={w} def={def?.widgets.find((d) => d.key === w.key)}
      config={workspace.config} base={base} permissions={workspace.permissions} />;
  }
  return (
    <div className="page">
      <h1>{def.label === 'Today' ? t('workspace.businessOverview') : def.label}</h1>
      {!demo && canReadMoney && <CashSummary key={workspace.business.id} />}
      <ErrorMessage error={data.error} />
      {data.loading && !data.data && <p aria-busy="true">{t('common.loading')}</p>}
      {totals.length > 0 && <section className="dashboard-section">
        <h2>{t('workspace.summary')}</h2>
        {!demo && canReadMoney && <p className="muted small">{t('workspace.sourceHint')}</p>}
        <div className="dashboard-totals">{totals.map(card)}</div>
      </section>}
      <div className="dashboard-details">{details.map(card)}</div>
    </div>
  );
}
