import { useState, type FormEvent } from 'react';
import { MANUAL_KINDS, PAYMENT_MODES, type MoneyEntryInput, type MoneyKind } from '../api/featureTypes';
import { ErrorMessage } from '../components/ErrorMessage';
import { formatDate, formatMoney } from '../config/helpers';
import { newIdempotencyKey, useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';
import { useWorkspace } from '../workspace/WorkspaceContext';
import { LiveOnly, RequiresMoney, todayIso, useCanMoney, useFeatureApi, usePartyOptions } from './common';
import { VoiceEntry } from './VoiceEntry';

export function MoneyPage() {
  const { t } = useI18n();
  return (
    <LiveOnly title={t('money.title')}>
      <RequiresMoney>
        <MoneyContent />
      </RequiresMoney>
    </LiveOnly>
  );
}

function MoneyContent() {
  const { t } = useI18n();
  const { workspace } = useWorkspace();
  const api = useFeatureApi();
  const canRecord = useCanMoney('record');
  const summary = useAsync(() => api.moneySummary(), [api]);
  const entries = useAsync(() => api.moneyEntries(), [api]);
  const parties = useAsync(() => api.parties(), [api]);
  const reloadAll = () => {
    void summary.reload();
    void entries.reload();
    void parties.reload();
  };
  const categories = [...(workspace.config.money?.expenseCategories ?? []), ...(workspace.config.money?.incomeCategories ?? [])];
  const categoryLabel = (code: string) => categories.find((c) => c.code === code)?.label ?? code;

  async function voidEntry(id: string) {
    const reason = window.prompt(t('money.voidReason'));
    if (!reason) return;
    try {
      await api.voidMoneyEntry(id, reason);
      reloadAll();
    } catch (e) {
      window.alert(e instanceof Error ? e.message : String(e));
    }
  }

  const s = summary.data;
  return (
    <section>
      <h1>{t('money.title')}</h1>
      <ErrorMessage error={summary.error ?? entries.error ?? parties.error} />
      {s && (
        <div className="stat-grid" aria-label={t('money.thisMonth')}>
          <div className="card stat"><span className="muted">{t('money.cashIn')}</span><strong>{formatMoney(s.cashIn)}</strong></div>
          <div className="card stat"><span className="muted">{t('money.cashOut')}</span><strong>{formatMoney(s.cashOut)}</strong></div>
          <div className="card stat"><span className="muted">{t('money.net')}</span><strong>{formatMoney(s.net)}</strong></div>
          <div className="card stat"><span className="muted">{t('money.receivable')}</span><strong>{formatMoney(s.totalReceivable)}</strong></div>
          <div className="card stat"><span className="muted">{t('money.payable')}</span><strong>{formatMoney(s.totalPayable)}</strong></div>
        </div>
      )}
      {canRecord && <VoiceEntry onSaved={reloadAll} />}
      {canRecord && <EntryForm onSaved={reloadAll} />}

      {s && Object.keys(s.expensesByCategory).length > 0 && (
        <section className="card">
          <h2>{t('money.expensesByCategory')}</h2>
          <ul className="plain">
            {Object.entries(s.expensesByCategory).map(([code, amount]) => (
              <li key={code}>{categoryLabel(code)}: <strong>{formatMoney(amount)}</strong></li>
            ))}
          </ul>
        </section>
      )}

      <section className="card">
        <h2>{t('money.parties')}</h2>
        {parties.data && parties.data.length === 0 && <p className="muted">{t('money.noEntries')}</p>}
        {parties.data && parties.data.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead><tr><th>{t('f.party')}</th><th>{t('money.receivable')}</th><th>{t('money.payable')}</th></tr></thead>
              <tbody>
                {parties.data.map((p) => (
                  <tr key={p.partyKey}>
                    <td>{p.partyName}</td>
                    <td className={p.receivable > 0 ? 'num strong' : 'num'}>{formatMoney(p.receivable)}</td>
                    <td className={p.payable > 0 ? 'num strong' : 'num'}>{formatMoney(p.payable)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <section className="card">
        <h2>{t('money.entries')}</h2>
        {entries.data && entries.data.length === 0 && <p className="muted">{t('money.noEntries')}</p>}
        {entries.data && entries.data.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr><th>{t('f.date')}</th><th>{t('f.kind')}</th><th>{t('f.party')}</th><th>{t('f.category')}</th>
                  <th>{t('f.amount')}</th><th /></tr>
              </thead>
              <tbody>
                {entries.data.map((e) => (
                  <tr key={e.id} className={e.voided ? 'voided' : undefined}>
                    <td>{formatDate(e.date)}</td>
                    <td>{t(`money.kind.${e.kind}` as MessageKey)}{e.voided ? ` · ${t('money.voided')}` : ''}</td>
                    <td>{e.partyName ?? '—'}</td>
                    <td>{e.category ? categoryLabel(e.category) : '—'}</td>
                    <td className="num">{formatMoney(e.amount)}</td>
                    <td>{canRecord && !e.voided && e.kind !== 'INVOICE' && (
                      <button type="button" className="link" onClick={() => void voidEntry(e.id)}>{t('money.void')}</button>
                    )}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </section>
  );
}

function EntryForm({ onSaved }: { onSaved: () => void }) {
  const { t } = useI18n();
  const { workspace } = useWorkspace();
  const api = useFeatureApi();
  const parties = usePartyOptions();
  const [kind, setKind] = useState<MoneyKind>('EXPENSE');
  const [amount, setAmount] = useState('');
  const [date, setDate] = useState(todayIso);
  const [partyId, setPartyId] = useState('');
  const [partyName, setPartyName] = useState('');
  const [category, setCategory] = useState('');
  const [mode, setMode] = useState('cash');
  const [notes, setNotes] = useState('');
  const [key, setKey] = useState(newIdempotencyKey);
  const [error, setError] = useState<unknown>();
  const [done, setDone] = useState(false);
  const categories = kind === 'INCOME' ? workspace.config.money?.incomeCategories ?? []
    : kind === 'EXPENSE' ? workspace.config.money?.expenseCategories ?? [] : [];

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(undefined);
    setDone(false);
    const body: MoneyEntryInput = {
      kind,
      amount: Number(amount),
      date,
      partyRecordId: partyId || undefined,
      partyName: partyId ? undefined : partyName.trim() || undefined,
      category: category || undefined,
      mode,
      notes: notes.trim() || undefined,
    };
    try {
      await api.createMoneyEntry(body, key);
      setDone(true);
      setAmount('');
      setNotes('');
      setKey(newIdempotencyKey());
      onSaved();
    } catch (err) {
      setError(err);
    }
  }

  return (
    <form className="card" onSubmit={submit} aria-labelledby="money-new">
      <h2 id="money-new">{t('money.newEntry')}</h2>
      <div className="form-grid">
        <label>{t('f.kind')}
          <select value={kind} onChange={(e) => { setKind(e.target.value as MoneyKind); setCategory(''); setKey(newIdempotencyKey()); }}>
            {MANUAL_KINDS.map((k) => <option key={k} value={k}>{t(`money.kind.${k}` as MessageKey)}</option>)}
          </select>
        </label>
        <label>{t('f.amount')}
          <input type="number" inputMode="decimal" min="0.01" step="0.01" required value={amount}
            onChange={(e) => { setAmount(e.target.value); setKey(newIdempotencyKey()); }} />
        </label>
        <label>{t('f.date')}
          <input type="date" value={date} max={todayIso()} onChange={(e) => setDate(e.target.value)} />
        </label>
        <label>{t('f.party')}
          <select value={partyId} onChange={(e) => setPartyId(e.target.value)}>
            <option value="">{t('f.choose')}</option>
            {parties.map((p) => <option key={p.id} value={p.id}>{p.label} ({p.entityLabel})</option>)}
          </select>
        </label>
        {!partyId && (
          <label>{t('f.partyName')}
            <input value={partyName} maxLength={160} onChange={(e) => setPartyName(e.target.value)} />
          </label>
        )}
        {categories.length > 0 && (
          <label>{t('f.category')}
            <select value={category} onChange={(e) => setCategory(e.target.value)}>
              <option value="">{t('f.choose')}</option>
              {categories.map((c) => <option key={c.code} value={c.code}>{c.label}</option>)}
            </select>
          </label>
        )}
        <label>{t('f.mode')}
          <select value={mode} onChange={(e) => setMode(e.target.value)}>
            {PAYMENT_MODES.map((m) => <option key={m} value={m}>{t(`money.mode.${m}` as MessageKey)}</option>)}
          </select>
        </label>
        <label className="wide">{t('f.notes')}
          <input value={notes} maxLength={500} onChange={(e) => setNotes(e.target.value)} />
        </label>
      </div>
      <ErrorMessage error={error} />
      {done && <p className="alert success" role="status">{t('money.recorded')}</p>}
      <div className="actions"><button type="submit" className="primary" disabled={!amount}>{t('f.save')}</button></div>
    </form>
  );
}
