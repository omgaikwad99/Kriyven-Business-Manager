import { useParams } from 'react-router-dom';
import { ErrorMessage } from '../components/ErrorMessage';
import { WidgetView } from '../components/WidgetView';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from './WorkspaceContext';

export function DashboardPage() {
  const { t } = useI18n();
  const { key } = useParams();
  const { ds, workspace, base } = useWorkspace();
  const def = workspace.config.dashboards?.find((d) => d.key === key) ?? workspace.config.dashboards?.[0];
  const data = useAsync(() => (def ? ds.getDashboard(def.key) : Promise.resolve(undefined)), [ds, def?.key]);

  if (!def) return <p>{t('dashboard.empty')}</p>;
  return (
    <div className="page">
      <h1>{def.label}</h1>
      <ErrorMessage error={data.error} />
      {data.loading && !data.data && <p aria-busy="true">{t('common.loading')}</p>}
      <div className="widget-grid">
        {data.data?.widgets.map((w) => (
          <WidgetView key={w.key} widget={w} def={def.widgets.find((d) => d.key === w.key)} config={workspace.config}
            base={base} />
        ))}
      </div>
    </div>
  );
}
