import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import { StockUnit } from './StockUnit';
import { stockQuantity } from '../config/stockUnits';
import { useState } from 'react';
import { canInventory, formatNumber, unitLabel } from '../config/helpers';
import { ErrorMessage } from '../components/ErrorMessage';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from './WorkspaceContext';

export function DeliveryMaterials({ label, disabled, onDeliver }: {
  label: string; disabled: boolean; onDeliver: (materials: Record<string, number>) => Promise<void>;
}) {
  const { ds, workspace, term } = useWorkspace();
  const { t } = useI18n();
  const canIssue = canInventory(workspace.permissions, 'move');
  const items = useAsync(() => canIssue ? ds.listItems() : Promise.resolve([]), [ds, canIssue]);
  const [rows, setRows] = useState([{ item: '', qty: '', unit: '' }]);
  const [skip, setSkip] = useState(false);
  const [busy, setBusy] = useState(false);
  function quantity(row: typeof rows[number]) {
    const item = items.data?.find(it => it.id === row.item);
    return item ? stockQuantity(row.qty, item.unit, row.unit) : NaN;
  }
  const complete = rows.every(r => Number.isFinite(quantity(r)) && quantity(r) > 0);
  function update(index: number, patch: { item?: string; qty?: string; unit?: string }) {
    setRows(prev => prev.map((row, i) => i === index ? { ...row, ...patch } : row));
  }
  return <fieldset disabled={disabled || busy}>
    <legend>{t('delivery.materials')}</legend>
    <ErrorMessage error={items.error} />
    {!skip && canIssue && <>
      {rows.map((r, i) => {
        const item = items.data?.find(it => it.id === r.item);
        return <div key={i} className="inline-form">
          <label>{term('item')}<select value={r.item} onChange={e => update(i, { item: e.target.value, qty: '', unit: '' })}>
            <option value="">{t('f.choose')}</option>
            {items.data?.map(it => <option value={it.id} key={it.id} disabled={rows.some((other, j) => j !== i && other.item === it.id)}>
              {it.name} ({formatNumber(it.balance)} {unitLabel(workspace.config, it.unit)})
            </option>)}
          </select></label>
          <label>{t('inventory.quantity')}
            <input type="number" step="any" min="0" value={r.qty} onChange={e => update(i, { qty: e.target.value })} />
          </label>
          {item && <StockUnit unit={item.unit} label={unitLabel(workspace.config, item.unit)} value={r.unit}
            onChange={unit => update(i, { unit })} />}
          {rows.length > 1 && <button type="button" onClick={() => setRows(rows.filter((_, j) => j !== i))}>{t('inv.removeLine')}</button>}
        </div>;
      })}
      <button type="button" disabled={!complete} onClick={() => setRows([...rows, { item: '', qty: '', unit: '' }])}>{t('delivery.add')}</button>
    </>}
    <label className="inline"><input type="checkbox" checked={skip} onChange={e => setSkip(e.target.checked)} /> {t('delivery.none')}</label>
    <button type="button" className="primary" disabled={!skip && (!canIssue || !complete)} onClick={async () => {
      setBusy(true);
      try { await onDeliver(skip ? {} : Object.fromEntries(rows.map(r => [r.item, quantity(r)]))); }
      finally { setBusy(false); }
    }}>{label}</button>
  </fieldset>;
}

export function DeliveryPage() {
  const { entity = 'job', id = '', to = 'delivered' } = useParams();
  const { ds, base, term } = useWorkspace();
  const { t } = useI18n();
  const navigate = useNavigate();
  const location = useLocation();
  const [error, setError] = useState<unknown>();
  const review = useAsync(async () => {
    const [record, transitions] = await Promise.all([ds.getRecord(entity, id), ds.getTransitions(entity, id)]);
    return { record, transition: transitions.find(tr => tr.to === to) };
  }, [ds, entity, id, to]);
  const recordUrl = `${base}/e/${entity}/${id}`;
  const transition = review.data?.transition;
  return <div className="page narrow">
    <h1>{transition?.label ?? term('items')}</h1>
    <p><Link to={recordUrl}>{review.data?.record.title ?? t('common.cancel')}</Link></p>
    <ErrorMessage error={error ?? review.error} />
    {review.loading && <p>{t('common.loading')}</p>}
    {review.data && (transition?.reviewMaterials
      && transition.allowed && !transition.missingFields.length && !review.data.record.pendingApproval
      ? <DeliveryMaterials key={id} label={transition.label} disabled={false} onDeliver={async materials => {
          setError(undefined);
          try {
            await ds.transition(entity, id, to, location.state?.comment ?? '', materials);
            navigate(recordUrl, { replace: true });
          } catch (e) { setError(e); }
        }} />
      : <p>{t('record.noTransitions')}</p>)}
  </div>;
}
