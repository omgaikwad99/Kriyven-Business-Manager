import { useMemo, useState, type FormEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import type { InvoiceLineInput } from '../api/featureTypes';
import { ErrorMessage } from '../components/ErrorMessage';
import { canInventory, formatDate, formatMoney, hasModule } from '../config/helpers';
import { newIdempotencyKey, useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';
import { useWorkspace } from '../workspace/WorkspaceContext';
import { LiveOnly, RequiresMoney, todayIso, useCanMoney, useFeatureApi, usePartyOptions } from './common';
import { GST_STATES, InvoiceDocument } from './InvoiceDocument';

const RATES = [0, 0.25, 3, 5, 12, 18, 28, 40];

export function InvoicesPage() {
  const { t } = useI18n();
  return (
    <LiveOnly title={t('inv.title')}>
      <RequiresMoney>
        <InvoiceList />
      </RequiresMoney>
    </LiveOnly>
  );
}

function InvoiceList() {
  const { t } = useI18n();
  const { base } = useWorkspace();
  const api = useFeatureApi();
  const canInvoice = useCanMoney('invoice');
  const [q, setQ] = useState('');
  const list = useAsync(() => api.invoices(undefined, q || undefined), [api, q]);
  return (
    <section>
      <div className="page-head">
        <h1>{t('inv.title')}</h1>
        {canInvoice && <Link to={`${base}/invoices/new`} className="button primary">{t('inv.new')}</Link>}
      </div>
      <label className="search">
        <span className="visually-hidden">{t('common.search')}</span>
        <input type="search" placeholder={t('common.search')} value={q} onChange={(e) => setQ(e.target.value)} />
      </label>
      <ErrorMessage error={list.error} />
      {list.data && list.data.length === 0 && <p className="muted">{t('inv.empty')}</p>}
      {list.data && list.data.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead><tr><th>{t('inv.number')}</th><th>{t('inv.date')}</th><th>{t('inv.buyer')}</th>
              <th className="num">{t('inv.grandTotal')}</th><th className="num">{t('inv.balance')}</th></tr></thead>
            <tbody>
              {list.data.map((i) => (
                <tr key={i.id} className={i.status === 'CANCELLED' ? 'voided' : undefined}>
                  <td><Link to={`${base}/invoices/${i.id}`}>{i.number}</Link>
                    {i.status === 'CANCELLED' && <span className="badge danger">{t('inv.status.CANCELLED')}</span>}</td>
                  <td>{formatDate(i.invoiceDate)}</td>
                  <td>{i.buyerName}</td>
                  <td className="num">{formatMoney(i.grandTotal)}</td>
                  <td className={i.balanceDue > 0 ? 'num strong' : 'num'}>{formatMoney(i.balanceDue)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

interface LineState {
  itemId: string;
  description: string;
  hsnSac: string;
  quantity: string;
  unitPrice: string;
  discount: string;
  gstRate: string;
}

const emptyLine = (rate: string): LineState => ({
  itemId: '', description: '', hsnSac: '', quantity: '1', unitPrice: '', discount: '', gstRate: rate,
});

export function NewInvoicePage() {
  const { t } = useI18n();
  return (
    <LiveOnly title={t('inv.new')}>
      <RequiresMoney>
        <NewInvoiceForm />
      </RequiresMoney>
    </LiveOnly>
  );
}

function NewInvoiceForm() {
  const { t } = useI18n();
  const { ds, base, workspace } = useWorkspace();
  const api = useFeatureApi();
  const navigate = useNavigate();
  const parties = usePartyOptions();
  const profile = useAsync(() => api.profile(), [api]);
  const showStock = hasModule(workspace.config, 'inventory') && canInventory(workspace.permissions, 'read');
  const canMove = showStock && canInventory(workspace.permissions, 'move');
  const items = useAsync(() => (showStock ? ds.listItems() : Promise.resolve([])), [ds, showStock]);
  const registered = !!profile.data?.gstin;
  const [partyId, setPartyId] = useState('');
  const [buyer, setBuyer] = useState({ name: '', gstin: '', phone: '', email: '', stateCode: '', address: '' });
  const [date, setDate] = useState(todayIso);
  const [due, setDue] = useState('');
  const [notes, setNotes] = useState('');
  const [deduct, setDeduct] = useState(canMove);
  const [lines, setLines] = useState<LineState[]>([emptyLine('0')]);
  const [key] = useState(newIdempotencyKey);
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);

  const estimate = useMemo(() => lines.reduce((sum, l) => {
    const value = Number(l.quantity || 0) * Number(l.unitPrice || 0) - Number(l.discount || 0);
    return sum + value * (1 + (registered ? Number(l.gstRate || 0) : 0) / 100);
  }, 0), [lines, registered]);

  const setLine = (i: number, patch: Partial<LineState>) =>
    setLines((ls) => ls.map((l, n) => (n === i ? { ...l, ...patch } : l)));

  function pickItem(i: number, itemId: string) {
    const item = items.data?.find((it) => it.id === itemId);
    setLine(i, { itemId, description: item ? item.name : lines[i].description });
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(undefined);
    const payload: InvoiceLineInput[] = lines.map((l) => ({
      itemId: l.itemId || undefined,
      description: l.description.trim() || undefined,
      hsnSac: l.hsnSac.trim() || undefined,
      quantity: Number(l.quantity),
      unitPrice: Number(l.unitPrice || 0),
      discount: l.discount ? Number(l.discount) : undefined,
      gstRate: registered ? Number(l.gstRate || 0) : 0,
    }));
    try {
      const inv = await api.createInvoice({
        buyer: {
          partyRecordId: partyId || undefined,
          name: buyer.name.trim(),
          gstin: buyer.gstin.trim() || undefined,
          phone: buyer.phone.trim() || undefined,
          email: buyer.email.trim() || undefined,
          stateCode: buyer.stateCode || undefined,
          address: buyer.address.trim() || undefined,
        },
        invoiceDate: date,
        dueDate: due || undefined,
        notes: notes.trim() || undefined,
        deductStock: deduct,
        lines: payload,
      }, key);
      navigate(`${base}/invoices/${inv.id}`);
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  }

  return (
    <form onSubmit={submit} className="invoice-form">
      <h1>{t('inv.new')}</h1>
      {profile.data && !registered && <p className="alert info">{t('inv.noGstin')}</p>}
      <fieldset className="card">
        <legend>{t('inv.buyer')}</legend>
        <div className="form-grid">
          <label>{t('f.party')}
            <select value={partyId} onChange={(e) => setPartyId(e.target.value)}>
              <option value="">{t('f.choose')}</option>
              {parties.map((p) => <option key={p.id} value={p.id}>{p.label} ({p.entityLabel})</option>)}
            </select>
          </label>
          {!partyId && (
            <label>{t('inv.buyerName')}
              <input required maxLength={160} value={buyer.name} onChange={(e) => setBuyer({ ...buyer, name: e.target.value })} />
            </label>
          )}
          <label>{t('inv.buyerPhone')}
            <input type="tel" maxLength={20} value={buyer.phone} onChange={(e) => setBuyer({ ...buyer, phone: e.target.value })} />
          </label>
          <label>{t('inv.buyerEmail')}
            <input type="email" maxLength={254} value={buyer.email} onChange={(e) => setBuyer({ ...buyer, email: e.target.value })} />
          </label>
          {registered && (
            <>
              <label>{t('inv.buyerGstin')}
                <input maxLength={15} value={buyer.gstin} autoCapitalize="characters"
                  onChange={(e) => setBuyer({ ...buyer, gstin: e.target.value.toUpperCase() })} />
              </label>
              <label>{t('inv.buyerState')}
                <select value={buyer.stateCode} onChange={(e) => setBuyer({ ...buyer, stateCode: e.target.value })}>
                  <option value="">{t('f.choose')}</option>
                  {Object.entries(GST_STATES).map(([code, name]) => <option key={code} value={code}>{code} – {name}</option>)}
                </select>
              </label>
            </>
          )}
          <label className="wide">{t('inv.buyerAddress')}
            <input maxLength={500} value={buyer.address} onChange={(e) => setBuyer({ ...buyer, address: e.target.value })} />
          </label>
          <label>{t('inv.date')}
            <input type="date" value={date} max={todayIso()} onChange={(e) => setDate(e.target.value)} />
          </label>
          <label>{t('inv.due')}
            <input type="date" value={due} min={date} onChange={(e) => setDue(e.target.value)} />
          </label>
        </div>
      </fieldset>

      <fieldset className="card">
        <legend>{t('inv.lines')}</legend>
        {lines.map((l, i) => (
          <div key={i} className="line-row form-grid" role="group" aria-label={`${t('inv.lines')} ${i + 1}`}>
            {showStock && (
              <label>{t('inv.item')}
                <select value={l.itemId} onChange={(e) => pickItem(i, e.target.value)}>
                  <option value="">—</option>
                  {items.data?.map((it) => <option key={it.id} value={it.id}>{it.name} ({it.balance} {it.unit})</option>)}
                </select>
              </label>
            )}
            <label className="wide">{t('inv.description')}
              <input required={!l.itemId} maxLength={200} value={l.description}
                onChange={(e) => setLine(i, { description: e.target.value })} />
            </label>
            <label>{t('inv.hsn')}
              <input inputMode="numeric" pattern="[0-9]{4,8}" maxLength={8} value={l.hsnSac}
                onChange={(e) => setLine(i, { hsnSac: e.target.value })} />
            </label>
            <label>{t('inv.qty')}
              <input type="number" inputMode="decimal" min="0.000001" step="any" required value={l.quantity}
                onChange={(e) => setLine(i, { quantity: e.target.value })} />
            </label>
            <label>{t('inv.price')}
              <input type="number" inputMode="decimal" min="0" step="0.01" required value={l.unitPrice}
                onChange={(e) => setLine(i, { unitPrice: e.target.value })} />
            </label>
            <label>{t('inv.discount')}
              <input type="number" inputMode="decimal" min="0" step="0.01" value={l.discount}
                onChange={(e) => setLine(i, { discount: e.target.value })} />
            </label>
            {registered && (
              <label>{t('inv.gst')}
                <select value={l.gstRate} onChange={(e) => setLine(i, { gstRate: e.target.value })}>
                  {RATES.map((r) => <option key={r} value={String(r)}>{r}%</option>)}
                </select>
              </label>
            )}
            {lines.length > 1 && (
              <button type="button" className="link" onClick={() => setLines((ls) => ls.filter((_, n) => n !== i))}>
                {t('inv.removeLine')}
              </button>
            )}
          </div>
        ))}
        <button type="button" onClick={() => setLines((ls) => [...ls, emptyLine(ls[ls.length - 1]?.gstRate ?? '0')])}>
          {t('inv.addLine')}
        </button>
        {canMove && (
          <label className="checkbox">
            <input type="checkbox" checked={deduct} onChange={(e) => setDeduct(e.target.checked)} /> {t('inv.deductStock')}
          </label>
        )}
        <label className="wide">{t('f.notes')}
          <input maxLength={500} value={notes} onChange={(e) => setNotes(e.target.value)} />
        </label>
        <p>{t('inv.estimate')}: <strong>{formatMoney(estimate)}</strong></p>
      </fieldset>
      <ErrorMessage error={error} />
      <div className="actions">
        <button type="submit" className="primary" disabled={busy}>{t('inv.create')}</button>
        <Link to={`${base}/invoices`} className="button">{t('f.cancel')}</Link>
      </div>
    </form>
  );
}

export function InvoiceDetailPage() {
  const { t } = useI18n();
  return (
    <LiveOnly title={t('inv.title')}>
      <RequiresMoney>
        <InvoiceDetail />
      </RequiresMoney>
    </LiveOnly>
  );
}

function InvoiceDetail() {
  const { t } = useI18n();
  const { id = '' } = useParams();
  const { base } = useWorkspace();
  const api = useFeatureApi();
  const canInvoice = useCanMoney('invoice');
  const canRecord = useCanMoney('record');
  const invoice = useAsync(() => api.invoice(id), [api, id]);
  const [channels, setChannels] = useState<string[]>(['whatsapp']);
  const [notice, setNotice] = useState<string>();
  const [error, setError] = useState<unknown>();
  const [payAmount, setPayAmount] = useState('');
  const [payMode, setPayMode] = useState('upi');
  const [payKey, setPayKey] = useState(newIdempotencyKey);

  async function run(action: () => Promise<unknown>, message?: string) {
    setError(undefined);
    setNotice(undefined);
    try {
      await action();
      if (message) setNotice(message);
      await invoice.reload();
    } catch (e) {
      setError(e);
    }
  }

  const inv = invoice.data;
  if (!inv) return <><ErrorMessage error={invoice.error} />{invoice.loading && <p>{t('f.loading')}</p>}</>;
  const issued = inv.status === 'ISSUED';

  async function share() {
    if (!inv) return;
    if (navigator.share) {
      await navigator.share({ title: `${inv.title} ${inv.number}`, url: inv.publicUrl }).catch(() => undefined);
    } else {
      await navigator.clipboard?.writeText(inv.publicUrl);
      setNotice(t('inv.copied'));
    }
  }

  return (
    <section>
      <p className="no-print"><Link to={`${base}/invoices`}>{t('inv.back')}</Link></p>
      <div className="actions no-print">
        <button type="button" className="primary" onClick={() => window.print()}>{t('inv.print')}</button>
        <button type="button" onClick={() => void share()}>{t('inv.share')}</button>
        {issued && canInvoice && inv.balanceDue > 0 && !inv.paymentLinkUrl && (
          <button type="button" onClick={() => void run(() => api.paymentLink(inv.id))}>{t('inv.payLink')}</button>
        )}
        {inv.paymentLinkUrl && <a className="button" href={inv.paymentLinkUrl} target="_blank" rel="noreferrer">{t('inv.payOnline')}</a>}
      </div>
      <ErrorMessage error={error} />
      {notice && <p className="alert success no-print" role="status">{notice}</p>}
      <InvoiceDocument invoice={inv} />

      {issued && canInvoice && (
        <form className="card no-print" onSubmit={(e) => {
          e.preventDefault();
          void run(async () => {
            const r = await api.sendInvoice(inv.id, channels);
            setNotice(t('inv.sent', { channels: r.queued.join(', ') }));
          });
        }}>
          <h2>{t('inv.sendVia')}</h2>
          {(['whatsapp', 'sms', 'email'] as const).map((c) => (
            <label key={c} className="checkbox">
              <input type="checkbox" checked={channels.includes(c)}
                onChange={(e) => setChannels((cs) => (e.target.checked ? [...cs, c] : cs.filter((x) => x !== c)))} />
              {c === 'whatsapp' ? 'WhatsApp' : c === 'sms' ? 'SMS' : 'Email'}
            </label>
          ))}
          <div className="actions"><button type="submit" disabled={channels.length === 0}>{t('inv.sendVia')}</button></div>
        </form>
      )}

      {issued && canRecord && inv.balanceDue > 0 && (
        <form className="card no-print" onSubmit={(e) => {
          e.preventDefault();
          void run(async () => {
            await api.createMoneyEntry({
              kind: 'PAYMENT_IN', amount: Number(payAmount || inv.balanceDue), invoiceId: inv.id, mode: payMode,
              partyRecordId: inv.buyer.partyRecordId ?? undefined,
              partyName: inv.buyer.partyRecordId ? undefined : inv.buyer.name, reference: inv.number,
            }, payKey);
            setPayKey(newIdempotencyKey());
            setPayAmount('');
          }, t('money.recorded'));
        }}>
          <h2>{t('inv.recordPayment')}</h2>
          <div className="form-grid">
            <label>{t('f.amount')}
              <input type="number" min="0.01" step="0.01" max={inv.balanceDue} placeholder={String(inv.balanceDue)}
                value={payAmount} onChange={(e) => { setPayAmount(e.target.value); setPayKey(newIdempotencyKey()); }} />
            </label>
            <label>{t('f.mode')}
              <select value={payMode} onChange={(e) => setPayMode(e.target.value)}>
                {['cash', 'upi', 'bank', 'card', 'cheque', 'other'].map((m) => (
                  <option key={m} value={m}>{t(`money.mode.${m}` as MessageKey)}</option>
                ))}
              </select>
            </label>
          </div>
          <div className="actions"><button type="submit">{t('f.save')}</button></div>
        </form>
      )}

      {issued && canInvoice && (
        <div className="actions no-print">
          <button type="button" className="danger" onClick={() => {
            const reason = window.prompt(t('inv.cancelReason'));
            if (reason) void run(() => api.cancelInvoice(inv.id, reason));
          }}>{t('inv.cancel')}</button>
        </div>
      )}
    </section>
  );
}
