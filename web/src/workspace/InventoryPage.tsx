import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import type { Item, MovementType } from '../api/types';
import { canInventory, categoryLabel, formatDate, formatNumber, unitLabel } from '../config/helpers';
import { DynamicForm } from '../components/DynamicForm';
import { ErrorMessage } from '../components/ErrorMessage';
import { BarcodeScanner } from '../features/BarcodeScanner';
import { VoiceEntry } from '../features/VoiceEntry';
import { useStartPurchase } from '../features/ScanBillPage';
import { useCanMoney } from '../features/common';
import { newIdempotencyKey, useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';
import { StockUnit } from './StockUnit';
import { stockQuantity } from '../config/stockUnits';
import { useWorkspace } from './WorkspaceContext';

export function InventoryPage() {
  const { t } = useI18n();
  const { ds, workspace, term, demo, base } = useWorkspace();
  const config = workspace.config;
  const [lowOnly, setLowOnly] = useState(false);
  const [creating, setCreating] = useState(false);
  const [scanning, setScanning] = useState(false);
  const [selected, setSelected] = useState<Item>();
  const [initialType, setInitialType] = useState<MovementType>('RECEIPT');
  const [notice, setNotice] = useState<string>();
  const items = useAsync(() => ds.listItems({ lowOnly }), [ds, lowOnly]);
  const canManage = canInventory(workspace.permissions, 'manage');
  const canMove = canInventory(workspace.permissions, 'move');

  async function onBarcode(code: string) {
    setScanning(false);
    const found = await ds.listItems({ barcode: code }).catch(() => []);
    const match = found.find((i) => i.barcode === code);
    if (match) {
      setNotice(t('barcode.found', { name: match.name }));
      if (canMove) { setInitialType('RECEIPT'); setSelected(match); }
    } else {
      setNotice(t('barcode.notFound', { code }));
    }
  }

  return (
    <div className="page">
      <div className="page-head">
        <h1>{term('items')}</h1>
        <div className="actions">
          {!demo && (
            <button type="button" onClick={() => { setScanning(true); setNotice(undefined); }}>{t('barcode.scan')}</button>
          )}
          {!demo && canMove && <Link to={`${base}/purchases`} className="button">📷 {t('nav2.scan')}</Link>}
          {canManage && !creating && (
            <button type="button" className="primary" onClick={() => setCreating(true)}>{t('inventory.newItem', { item: term('item') })}</button>
          )}
        </div>
      </div>
      {scanning && <BarcodeScanner onCode={(c) => void onBarcode(c)} onClose={() => setScanning(false)} />}
      {notice && <p className="alert success" role="status">{notice}</p>}
      {!demo && canMove && <VoiceEntry onSaved={() => void items.reload()} />}
      {creating && (
        <section className="card">
          <h2>{t('inventory.newItem', { item: term('item') })}</h2>
          <NewItemForm onDone={async (name) => { setCreating(false); if (name) setNotice(t('inventory.itemCreated', { name })); await items.reload(); }} />
        </section>
      )}
      <label className="inline">
        <input type="checkbox" checked={lowOnly} onChange={(e) => setLowOnly(e.target.checked)} /> {t('inventory.lowOnly')}
      </label>
      <ErrorMessage error={items.error} />
      {items.data?.length === 0 && <p className="muted">{t('inventory.empty', { items: term('items') })}</p>}
      {!!items.data?.length && (
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th scope="col">{t('inventory.sku')}</th><th scope="col">{t('inventory.name')}</th>
                <th scope="col">{term('category')}</th><th scope="col">{t('inventory.balance')}</th>
                <th scope="col">{t('common.status')}</th>{canMove && <th scope="col"><span className="visually-hidden">{t('common.view')}</span></th>}
              </tr>
            </thead>
            <tbody>
              {items.data.map((i) => (
                <tr key={i.id}>
                  <td data-label={t('inventory.sku')}>{i.sku}</td>
                  <td data-label={t('inventory.name')}>{i.name}</td>
                  <td data-label={term('category')}>{categoryLabel(config, i.category)}</td>
                  <td data-label={t('inventory.balance')}>{formatNumber(i.balance)} {unitLabel(config, i.unit)}</td>
                  <td data-label={t('common.status')}>
                    <span className={`badge${i.lowStock ? ' warn' : ''}`}>{i.lowStock ? t('inventory.low') : t('inventory.ok')}</span>
                  </td>
                  {canMove && (
                    <td><button type="button" onClick={() => { setInitialType('RECEIPT'); setSelected(i); setNotice(undefined); }}>
                      {t('inventory.movementTitle', { stock: term('stock') })}</button>
                      <button type="button" onClick={() => { setInitialType('COUNT'); setSelected(i); setNotice(undefined); }}>
                        {t('inventory.type.COUNT')}</button></td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {selected && (
        <MovementForm key={`${selected.id}-${initialType}`} item={selected} initialType={initialType} onDone={async (balance) => {
          setSelected(undefined);
          if (balance !== undefined) setNotice(t('inventory.movementSaved', { balance: `${formatNumber(balance)} ${unitLabel(config, selected.unit)}` }));
          await items.reload();
        }} />
      )}
    </div>
  );
}

function NewItemForm({ onDone }: { onDone: (name?: string) => Promise<void> }) {
  const { t } = useI18n();
  const { ds, workspace, term } = useWorkspace();
  const config = workspace.config;
  const fields = [
    { key: 'sku', label: t('inventory.sku'), helpText: t('inventory.skuHint'), type: 'text' as const, maxLength: 60 },
    { key: 'name', label: t('inventory.name'), type: 'text' as const, required: true, maxLength: 160 },
    { key: 'unit', label: term('unit'), type: 'select' as const, required: true,
      options: (config.units ?? []).map((u) => ({ value: u.code, label: u.label })) },
    { key: 'category', label: term('category'), type: 'select' as const,
      options: (config.categories ?? []).map((c) => ({ value: c.code, label: c.label })) },
    { key: 'lowStockThreshold', label: t('inventory.threshold'), type: 'number' as const, min: 0 },
    { key: 'barcode', label: t('barcode.field'), type: 'text' as const, maxLength: 64 },
    ...(config.inventory?.itemFields ?? []),
  ];
  const builtIn = new Set(['sku', 'name', 'unit', 'category', 'lowStockThreshold', 'barcode']);
  return (
    <DynamicForm fields={fields} config={config} entityKey="@item" ds={ds} submitLabel={t('common.create')}
      onCancel={() => void onDone()}
      onSubmit={async (values) => {
        const data: Record<string, unknown> = {};
        for (const [k, v] of Object.entries(values)) if (!builtIn.has(k) && v !== null) data[k] = v;
        const item = await ds.createItem({
          sku: String(values.sku ?? '').trim() || undefined, name: String(values.name), unit: String(values.unit),
          category: (values.category as string) || undefined,
          lowStockThreshold: (values.lowStockThreshold as number | null) ?? undefined,
          barcode: (values.barcode as string) || undefined,
          data,
        });
        await onDone(item.name);
      }} />
  );
}

function MovementForm({ item, initialType, onDone }: { item: Item; initialType: MovementType; onDone: (balance?: number) => Promise<void> }) {
  const { t } = useI18n();
  const { ds, workspace, term, demo } = useWorkspace();
  const canRecordMoney = useCanMoney('record');
  const startPurchase = useStartPurchase();
  const [stockOnly, setStockOnly] = useState(false);
  const [type, setType] = useState<MovementType>(initialType);
  const pricedReceipt = type === 'RECEIPT' && !demo && canRecordMoney;
  const [quantity, setQuantity] = useState('');
  const [enteredUnit, setEnteredUnit] = useState(item.unit);
  const q = stockQuantity(quantity, item.unit, enteredUnit);
  const [reason, setReason] = useState('');
  const [error, setError] = useState<unknown>();
  const [localError, setLocalError] = useState<string>();
  const [busy, setBusy] = useState(false);
  // One key per logical submission: a retry after a network error reuses it, so stock never double-counts.
  const [key, setKey] = useState(newIdempotencyKey);
  const movements = useAsync(() => ds.listMovements(item.id), [ds, item.id]);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setLocalError(undefined);
    if (!Number.isFinite(q) || (type !== 'COUNT' && q === 0) || (type !== 'ADJUSTMENT' && q < 0)) {
      setLocalError(type === 'COUNT' ? t('inventory.countHint') : type === 'ADJUSTMENT' ? t('inventory.quantityNonZero') : t('inventory.quantityPositive'));
      return;
    }
    setBusy(true);
    setError(undefined);
    try {
      if (pricedReceipt && !stockOnly) {
        await startPurchase(item.id, q);
        return;
      }
      const result = await ds.createMovement({ itemId: item.id, type, quantity: q, reason: reason || undefined,
        expectedBalance: type === 'COUNT' ? item.balance : undefined }, key);
      setKey(newIdempotencyKey());
      await onDone(result.balance);
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="card">
      <h2>{t('inventory.movementTitle', { stock: term('stock') })}: {item.name}</h2>
      <ErrorMessage error={error} />
      <form onSubmit={submit} className="form-grid" noValidate>
        <div className="field">
          <label htmlFor="mv-type">{t('inventory.movementType')}</label>
          <select id="mv-type" autoFocus disabled={busy} value={type} onChange={(e) => { setType(e.target.value as MovementType); setStockOnly(false); setQuantity(''); setLocalError(undefined); setKey(newIdempotencyKey()); }}>
            {(['RECEIPT', 'ISSUE', 'ADJUSTMENT', 'COUNT'] as const).map((m) => (
              <option key={m} value={m}>{t(`inventory.type.${m}` as MessageKey)}</option>
            ))}
          </select>
        </div>
        <div className={`field${localError ? ' has-error' : ''}`}>
          <label htmlFor="mv-qty">{t(type === 'COUNT' ? 'inventory.remaining' : 'inventory.quantity')}</label>
          <input id="mv-qty" type="number" inputMode="decimal" step="any" value={quantity}
            aria-invalid={localError ? true : undefined} aria-describedby={localError ? 'mv-qty-error' : undefined}
            onChange={(e) => { setQuantity(e.target.value); setKey(newIdempotencyKey()); }} />
          <StockUnit unit={item.unit} label={unitLabel(workspace.config, item.unit)} value={enteredUnit}
            onChange={u => { setEnteredUnit(u); setKey(newIdempotencyKey()); }} />
          {type === 'COUNT' && <small>{t('inventory.countHint')}</small>}
          {localError && <small id="mv-qty-error" className="field-error">{localError}</small>}
        </div>
        {(!pricedReceipt || stockOnly) && <div className="field">
          <label htmlFor="mv-reason">{t('inventory.reason')}</label>
          <input id="mv-reason" value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} />
        </div>}
        {pricedReceipt && <label className="inline">
          <input type="checkbox" checked={stockOnly} onChange={e => setStockOnly(e.target.checked)} />
          {t('purchase.stockOnly')}
        </label>}
        <div className="actions">
          <button type="submit" className="primary" disabled={busy}>
            {busy ? t('common.saving') : t(pricedReceipt && !stockOnly ? 'purchase.record' : type === 'RECEIPT' ? 'purchase.saveQuantity' : 'common.save')}
          </button>
          <button type="button" onClick={() => void onDone()} disabled={busy}>{t('common.cancel')}</button>
        </div>
      </form>
      <h3>{t('inventory.recentMovements')}</h3>
      {movements.data?.length === 0 && <p className="muted">{t('inventory.noMovements')}</p>}
      <ul className="plain-list">
        {movements.data?.slice(0, 10).map((m) => (
          <li key={m.id}>
            {t(`inventory.type.${m.type}` as MessageKey)}: <strong>{formatNumber(m.type === 'COUNT' ? m.balanceAfter : m.quantity)} {unitLabel(workspace.config, item.unit)}</strong>
            {m.reason && <> · {m.reason}</>} <small className="muted">{formatDate(m.createdAt)}</small>
          </li>
        ))}
      </ul>
    </section>
  );
}
