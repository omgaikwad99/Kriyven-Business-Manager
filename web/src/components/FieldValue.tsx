import { Link } from 'react-router-dom';
import type { BusinessConfig, FieldDef } from '../api/types';
import { formatFieldValue } from '../config/helpers';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { useOptionalWorkspace } from '../workspace/WorkspaceContext';

/** Displays one field value; references resolve to the linked record's title. */
export function FieldValue({
  config,
  entityKey,
  field,
  value,
}: {
  config: BusinessConfig;
  entityKey: string;
  field: FieldDef;
  value: unknown;
}) {
  const { t } = useI18n();
  if (field.type === 'reference' && typeof value === 'string' && value) {
    return <ReferenceValue target={field.target ?? ''} id={value} />;
  }
  return <>{formatFieldValue(config, entityKey, field, value, { yes: t('common.yes'), no: t('common.no') })}</>;
}

function ReferenceValue({ target, id }: { target: string; id: string }) {
  const ws = useOptionalWorkspace();
  const title = useAsync(async () => {
    if (!ws) return id;
    if (target === '@item') return (await ws.ds.getItem(id)).name;
    return (await ws.ds.getRecord(target, id)).title;
  }, [ws?.ds, target, id]);
  const label = title.data ?? (title.loading ? '…' : id.slice(0, 8));
  if (!ws || target === '@item') return <>{label}</>;
  return <Link to={`${ws.base}/e/${target}/${id}`}>{label}</Link>;
}
