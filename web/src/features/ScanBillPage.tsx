import { useState, type FormEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import type { ConfirmLine, PurchaseDraft, PurchaseReceipt } from '../api/featureTypes';
import type { Item } from '../api/types';
import { ErrorMessage } from '../components/ErrorMessage';
import { canInventory, formatDate, formatMoney, hasModule } from '../config/helpers';
import { useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';
import { useWorkspace } from '../workspace/WorkspaceContext';
import { LiveOnly, todayIso, useCanMoney, useFeatureApi, useProtectedObjectUrl } from './common';

/** Shrinks phone photos (often 4-8 MB) to a sharp ~1600px JPEG before upload; other files are sent as they are. */
export async function prepareUpload(file: File): Promise<{ blob: Blob; name: string }> {
  if (!/^image\/(jpeg|png|webp)$/.test(file.type) || typeof createImageBitmap === 'undefined') {
    return { blob: file, name: file.name };
  }
  try {
    const bitmap = await createImageBitmap(file);
    const scale = Math.min(1, 1600 / Math.max(bitmap.width, bitmap.height));
    if (scale === 1 && file.size < 1_500_000) return { blob: file, name: file.name };
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(bitmap.width * scale);
    canvas.height = Math.round(bitmap.height * scale);
    canvas.getContext('2d')?.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.85));
    return blob ? { blob, name: file.name.replace(/\.\w+$/, '') + '.jpg' } : { blob: file, name: file.name };
  } catch {
    return { blob: file, name: file.name };
  }
}

interface ReviewLine {
  itemId: string;
  newSku: string;
  newName: string;
  newUnit: string;
  description: string;
  quantity: string;
  unitPrice: string;
  hint: string;
}

export function ScanBillPage() {
  const { t } = useI18n();
  const { workspace } = useWorkspace();
  if (!hasModule(workspace.config, 'inventory') || !canInventory(workspace.permissions, 'move')) {
    return <p className="alert info">{t('error.FORBIDDEN')}</p>;
  }
  return (
    <LiveOnly title={t('scan.title')}>
      <ScanBill />
    </LiveOnly>
  );
}

export function useStartPurchase() {
  const { base } = useWorkspace();
  const api = useFeatureApi();
  const navigate = useNavigate();
  return async (itemId: string, quantity: number) => {
    const draft = await api.createPurchaseDraft();
    const params = new URLSearchParams({ draft: draft.id, item: itemId, quantity: String(quantity) });
    navigate(`${base}/purchases?${params}`);
  };
}

export function RecordPurchaseButton({ itemId, quantity, disabled }: { itemId: string; quantity?: number; disabled?: boolean }) {
  const { t } = useI18n();
  const startPurchase = useStartPurchase();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  async function start() {
    if (!quantity || quantity <= 0) return;
    setBusy(true);
    setError(undefined);
    try {
      await startPurchase(itemId, quantity);
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  }
  return <>
    <button type="button" className="primary" disabled={busy || disabled} onClick={() => void start()}>{t('purchase.record')}</button>
    <ErrorMessage error={error} />
  </>;
}

function ScanBill() {
  const { t } = useI18n();
  const { ds, base } = useWorkspace();
  const api = useFeatureApi();
  const [params, setParams] = useSearchParams();
  const draftId = params.get('draft');
  const selected = useAsync(() => draftId ? api.purchaseDraft(draftId) : Promise.resolve(undefined), [api, draftId]);
  const draft = selected.data?.id === draftId ? selected.data : undefined;
  const canReadMoney = useCanMoney('read');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [duplicateDoc, setDuplicateDoc] = useState(false);
  const [done, setDone] = useState<PurchaseReceipt>();
  const items = useAsync(() => ds.listItems(), [ds]);
  const drafts = useAsync(() => api.purchaseDrafts(), [api]);
  const recent = useAsync(() => api.purchases(), [api]);

  async function start(file: File | null) {
    setBusy(true);
    setError(undefined);
    setDone(undefined);
    setDuplicateDoc(false);
    try {
      let documentId: string | undefined;
      if (file) {
        const { blob, name } = await prepareUpload(file);
        const doc = await api.uploadDocument(blob, name, 'receipt');
        setDuplicateDoc(doc.duplicate);
        documentId = doc.id;
      }
      const created = await api.createPurchaseDraft(documentId);
      setParams({ draft: created.id });
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  if (done) {
    return (
      <section>
        <h1>{t('scan.title')}</h1>
        <p className="alert success" role="status">
          {t('scan.done', { lines: done.lines.length, total: done.total })}
          {' '}{t(done.billRecorded ? 'purchase.billRecorded' : 'purchase.stockOnly')}
        </p>
        <div className="actions">
          <button type="button" className="primary" onClick={() => { setDone(undefined); void drafts.reload(); }}>
            {t('scan.another')}
          </button>
          <Link to={`${base}/inventory`} className="button">{t('term.items')}</Link>
          {done.billRecorded && canReadMoney && <Link to={`${base}/money`} className="button">{t('workspace.openLedger')}</Link>}
        </div>
      </section>
    );
  }

  if (draftId && selected.error) return <ErrorMessage error={selected.error} />;
  if (draftId && !draft) return <p aria-busy="true">{t('common.loading')}</p>;
  if (draft && draft.status === 'DRAFT') {
    return (
      <Review key={draft.id} draft={draft} items={items.data ?? []} duplicateDoc={duplicateDoc}
        initialItem={params.get('item')} initialQuantity={params.get('quantity')}
        onDone={(r) => { setParams({}, { replace: true }); setDone(r); void recent.reload(); void items.reload(); }}
        onDiscard={async () => { await api.discardDraft(draft.id); setParams({}, { replace: true }); void drafts.reload(); }} />
    );
  }

  return (
    <section>
      <h1>{t('scan.title')}</h1>
      <p>{t('scan.intro')}</p>
      <div className="card scan-start">
        <label className="button primary large file-button">
          📷 {t('scan.take')}
          <input type="file" accept="image/*,application/pdf,text/plain" capture="environment" className="visually-hidden"
            disabled={busy} onChange={(e) => void start(e.target.files?.[0] ?? null)} />
        </label>
        <button type="button" className="link" disabled={busy} onClick={() => void start(null)}>{t('scan.manual')}</button>
        {busy && <p aria-live="polite">{t('scan.reading')}</p>}
        <ErrorMessage error={error} />
      </div>
      {drafts.data && drafts.data.length > 0 && (
        <section className="card">
          <h2>{t('scan.drafts')}</h2>
          <ul className="plain">
            {drafts.data.map((d) => (
              <li key={d.id}>
                <button type="button" className="link" onClick={() => { setDuplicateDoc(false); setParams({ draft: d.id }); }}>
                  {d.supplierName ?? '—'} {d.invoiceNumber ? `· ${d.invoiceNumber}` : ''} · {formatDate(d.createdAt)}
                </button>
              </li>
            ))}
          </ul>
        </section>
      )}
      {recent.data && recent.data.length > 0 && (
        <section className="card">
          <h2>{t('scan.recent')}</h2>
          <div className="table-wrap">
            <table>
              <thead><tr><th>{t('scan.supplier')}</th><th>{t('scan.billNo')}</th><th>{t('f.date')}</th>
                <th className="num">{t('f.total')}</th></tr></thead>
              <tbody>
                {recent.data.slice(0, 20).map((r) => (
                  <tr key={r.id}><td>{r.supplierName}</td><td>{r.invoiceNumber ?? '—'}</td>
                    <td>{formatDate(r.invoiceDate ?? r.createdAt)}</td><td className="num">{formatMoney(r.total)}</td></tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}
    </section>
  );
}

function suggestSku(name: string): string {
  const base = name.toUpperCase().replace(/[^A-Z0-9]+/g, '-').replace(/^-|-$/g, '').slice(0, 20) || 'ITEM';
  return `${base}-${Math.floor(Math.random() * 900 + 100)}`;
}

function Review({ draft, items, duplicateDoc, initialItem, initialQuantity, onDone, onDiscard }: {
  draft: PurchaseDraft;
  items: Item[];
  duplicateDoc: boolean;
  initialItem: string | null;
  initialQuantity: string | null;
  onDone: (r: PurchaseReceipt) => void;
  onDiscard: () => Promise<void>;
}) {
  const { t } = useI18n();
  const { workspace } = useWorkspace();
  const api = useFeatureApi();
  const units = workspace.config.units ?? [];
  const canManage = canInventory(workspace.permissions, 'manage');
  const canRecordMoney = useCanMoney('record');
  const photo = useProtectedObjectUrl(draft.documentId ? api.documentUrl(draft.documentId) : null);
  const [supplier, setSupplier] = useState(draft.supplierName ?? '');
  const [gstin, setGstin] = useState(draft.supplierGstin ?? '');
  const [billNo, setBillNo] = useState(draft.invoiceNumber ?? '');
  const [billDate, setBillDate] = useState(draft.invoiceDate ?? todayIso());
  const [total, setTotal] = useState(draft.total != null ? String(draft.total) : '');
  const [paid, setPaid] = useState('');
  const [mode, setMode] = useState('cash');
  const [lines, setLines] = useState<ReviewLine[]>(() =>
    (draft.lines.length ? draft.lines : [{ description: '', quantity: null, unit: null, unitPrice: null, lineTotal: null,
      itemId: null, itemName: null, itemSku: null, itemUnit: null, match: 'none' as const }]).map((l) => ({
      itemId: l.itemId ?? (!draft.lines.length && initialItem ? initialItem : canManage && l.description ? 'new' : ''),
      newSku: l.itemId ? '' : suggestSku(l.description),
      newName: l.description,
      newUnit: l.unit ? units.find((u) => [u.code, u.label].some(v => v.toLowerCase() === l.unit?.toLowerCase()))?.code ?? '' : units[0]?.code ?? '',
      description: l.description,
      quantity: l.quantity != null ? String(l.quantity) : !draft.lines.length ? initialQuantity ?? '' : '',
      unitPrice: l.unitPrice != null ? String(l.unitPrice) : '',
      hint: l.match,
    })));
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const billTotal = total !== '' ? Number(total) : lines.reduce((sum, l) => sum + Number(l.quantity) * Number(l.unitPrice), 0);
  const hasPrice = total !== '' || lines.every((l) => l.unitPrice !== '' && l.quantity !== '');

  const setLine = (i: number, patch: Partial<ReviewLine>) =>
    setLines((ls) => ls.map((l, n) => (n === i ? { ...l, ...patch } : l)));

  function lineUnit(line: ReviewLine) {
    return line.itemId === 'new' || !line.itemId ? line.newUnit : items.find(it => it.id === line.itemId)?.unit ?? '';
  }

  function changeSelection(i: number, patch: Pick<ReviewLine, 'itemId'> | Pick<ReviewLine, 'newUnit'>) {
    const line = lines[i];
    const changedUnit = lineUnit(line) !== lineUnit({ ...line, ...patch });
    setLine(i, changedUnit ? { ...patch, quantity: '', unitPrice: '' } : patch);
  }

  async function confirm(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(undefined);
    const payload: ConfirmLine[] = lines.map((l) => ({
      itemId: l.itemId && l.itemId !== 'new' ? l.itemId : undefined,
      newItem: l.itemId === 'new' ? { sku: l.newSku.trim() || undefined, name: l.newName.trim(), unit: l.newUnit } : undefined,
      description: l.description || undefined,
      quantity: Number(l.quantity),
      unitPrice: l.unitPrice ? Number(l.unitPrice) : undefined,
    }));
    try {
      onDone(await api.confirmDraft(draft.id, {
        supplierName: supplier.trim(),
        supplierGstin: gstin.trim() || undefined,
        partyRecordId: supplier.trim() === draft.supplierName ? draft.partyRecordId ?? undefined : undefined,
        invoiceNumber: billNo.trim() || undefined,
        invoiceDate: billDate || undefined,
        total: total ? Number(total) : undefined,
        paidAmount: paid ? Number(paid) : undefined,
        paymentMode: mode,
        lines: payload,
      }));
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  }

  return (
    <form onSubmit={confirm} className="scan-review">
      <h1>{t('scan.review')}</h1>
      {photo && <img className="bill-photo" src={photo} alt={t('scan.photo')} />}
      {draft.note && <p className="alert info">{draft.note}</p>}
      {duplicateDoc && <p className="alert warn">{t('scan.duplicateDoc')}</p>}
      {draft.warnings.length > 0 && (
        <ul className="alert warn">{draft.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
      )}
      {draft.uncertain.length > 0 && <p className="alert info">{t('scan.uncertain', { fields: draft.uncertain.join(', ') })}</p>}
      <fieldset className="card">
        <legend>{t('scan.supplier')}</legend>
        <div className="form-grid">
          <label>{t('scan.supplier')}<input required maxLength={160} value={supplier} onChange={(e) => setSupplier(e.target.value)} /></label>
          <label>{t('scan.gstin')}<input maxLength={15} value={gstin} onChange={(e) => setGstin(e.target.value.toUpperCase())} /></label>
          <label>{t('scan.billNo')}<input maxLength={60} value={billNo} onChange={(e) => setBillNo(e.target.value)} /></label>
          <label>{t('scan.billDate')}<input type="date" max={todayIso()} value={billDate} onChange={(e) => setBillDate(e.target.value)} /></label>
          <label>{t('f.total')}<input type="number" min="0" step="0.01" value={total} onChange={(e) => setTotal(e.target.value)} /></label>
        </div>
      </fieldset>
      <fieldset className="card">
        <legend>{t('inv.lines')}</legend>
        {lines.map((l, i) => (
          <div key={i} className="line-row form-grid" role="group" aria-label={`${t('inv.lines')} ${i + 1}`}>
            <label className="wide">{t('inv.description')}
              <input value={l.description} maxLength={200} onChange={(e) => setLine(i, { description: e.target.value })} />
            </label>
            <label>{t('scan.matchTo')} <span className="muted small">({t(`scan.match.${l.hint}` as MessageKey)})</span>
              <select required value={l.itemId} onChange={(e) => changeSelection(i, { itemId: e.target.value })}>
                <option value="">{t('f.choose')}</option>
                {canManage && <option value="new">{t('scan.newItem')}</option>}
                {items.map((it) => <option key={it.id} value={it.id}>{it.name} ({it.unit})</option>)}
              </select>
            </label>
            {l.itemId === 'new' && (
              <>
                <label>{t('scan.newName')}<input required maxLength={160} value={l.newName} onChange={(e) => setLine(i, { newName: e.target.value })} /></label>
                <label>{t('scan.newSku')}<input maxLength={60} value={l.newSku} onChange={(e) => setLine(i, { newSku: e.target.value })} /></label>
                <label>{t('term.unit')}
                  <select required value={l.newUnit} onChange={(e) => changeSelection(i, { newUnit: e.target.value })}>
                    <option value="">{t('f.choose')}</option>
                    {units.map((u) => <option key={u.code} value={u.code}>{u.label}</option>)}
                  </select>
                </label>
              </>
            )}
            <label>{t('inv.qty')} {lineUnit(l) && `(${lineUnit(l)})`}<input type="number" min="0.000001" step="any" required value={l.quantity}
              onChange={(e) => setLine(i, { quantity: e.target.value })} /></label>
            <label>{t('inv.price')} {lineUnit(l) && `(/ ${lineUnit(l)})`}<input type="number" min="0" step="0.01" required={canRecordMoney && total === ''} value={l.unitPrice}
              onChange={(e) => setLine(i, { unitPrice: e.target.value })} /></label>
            {lines.length > 1 && (
              <button type="button" className="link" onClick={() => setLines((ls) => ls.filter((_, n) => n !== i))}>{t('inv.removeLine')}</button>
            )}
          </div>
        ))}
        <button type="button" onClick={() => setLines((ls) => [...ls, { itemId: '', newSku: '', newName: '', newUnit: units[0]?.code ?? '',
          description: '', quantity: '', unitPrice: '', hint: 'none' }])}>{t('scan.addLine')}</button>
      </fieldset>
      {canRecordMoney ? (
        <fieldset className="card">
          <legend>{t('money.title')}</legend>
          <div className="form-grid">
            <label>{t('scan.paidNow')}<input type="number" min="0" max={hasPrice ? billTotal.toFixed(2) : undefined} step="0.01" placeholder="0.00" value={paid} onChange={(e) => setPaid(e.target.value)} /></label>
            <label>{t('f.mode')}
              <select value={mode} onChange={(e) => setMode(e.target.value)}>
                {['cash', 'upi', 'bank', 'card', 'cheque', 'other'].map((m) => <option key={m} value={m}>{t(`money.mode.${m}` as MessageKey)}</option>)}
              </select>
            </label>
          </div>
          <p>{t('purchase.paymentHint')}</p>
          {hasPrice && <p>{t('purchase.breakdown', { total: formatMoney(billTotal), paid: formatMoney(Number(paid)), due: formatMoney(billTotal - Number(paid)) })}</p>}
        </fieldset>
      ) : <p>{t('purchase.stockOnly')}</p>}
      <ErrorMessage error={error} />
      <div className="actions">
        <button type="submit" className="primary" disabled={busy}>{t(canRecordMoney ? 'purchase.confirm' : 'scan.confirm')}</button>
        <button type="button" disabled={busy} onClick={async () => {
          setBusy(true);
          try { await onDiscard(); } catch (err) { setError(err); } finally { setBusy(false); }
        }}>{t('f.discard')}</button>
      </div>
    </form>
  );
}
