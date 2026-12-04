import { useRef, useState, type FormEvent } from 'react';
import type { VoiceDraft } from '../api/featureTypes';
import { ErrorMessage } from '../components/ErrorMessage';
import { newIdempotencyKey } from '../hooks';
import { useI18n, type Language } from '../i18n/I18nContext';
import type { MessageKey } from '../i18n/messages.en';
import { useWorkspace } from '../workspace/WorkspaceContext';
import { useCanMoney, useFeatureApi } from './common';
import { RecordPurchaseButton } from './ScanBillPage';
import { canInventory } from '../config/helpers';

interface SpeechRecognitionLike {
  lang: string;
  interimResults: boolean;
  maxAlternatives: number;
  onresult: ((e: { results: ArrayLike<ArrayLike<{ transcript: string }>> }) => void) | null;
  onerror: (() => void) | null;
  onend: (() => void) | null;
  start: () => void;
  stop: () => void;
}

const SPEECH_LANG: Record<Language, string> = { en: 'en-IN', hi: 'hi-IN', mr: 'mr-IN' };

function speechRecognition(): (new () => SpeechRecognitionLike) | null {
  const w = window as unknown as Record<string, unknown>;
  return (w.SpeechRecognition ?? w.webkitSpeechRecognition ?? null) as (new () => SpeechRecognitionLike) | null;
}

/**
 * Speak or type a short sentence ("received 10 kg sugar", "Ramesh ko 500 diye"); the server turns it into a draft,
 * and nothing is saved until the person taps Save — which goes through the normal, validated APIs.
 */
export function VoiceEntry({ onSaved }: { onSaved?: () => void }) {
  const { t, lang } = useI18n();
  const { ds, workspace } = useWorkspace();
  const api = useFeatureApi();
  const canRecordMoney = useCanMoney('record');
  const [text, setText] = useState('');
  const [draft, setDraft] = useState<VoiceDraft>();
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const [listening, setListening] = useState(false);
  const [saved, setSaved] = useState(false);
  const [key, setKey] = useState(newIdempotencyKey);
  const recognizer = useRef<SpeechRecognitionLike | null>(null);
  const Speech = speechRecognition();

  async function understand(input: string) {
    if (!input.trim()) return;
    setBusy(true);
    setError(undefined);
    setSaved(false);
    try {
      setDraft(await api.voiceText(input.trim(), lang));
      setKey(newIdempotencyKey());
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  function listen() {
    if (!Speech) return;
    const r = new Speech();
    r.lang = SPEECH_LANG[lang];
    r.interimResults = false;
    r.maxAlternatives = 1;
    r.onresult = (e) => {
      const heard = e.results[0]?.[0]?.transcript ?? '';
      setText(heard);
      void understand(heard);
    };
    r.onerror = () => setListening(false);
    r.onend = () => setListening(false);
    recognizer.current = r;
    setListening(true);
    r.start();
  }

  async function save() {
    if (!draft) return;
    setBusy(true);
    setError(undefined);
    try {
      if (draft.type === 'stockMovement' && draft.itemId && draft.quantity && draft.movementType) {
        await ds.createMovement({ itemId: draft.itemId, type: draft.movementType, quantity: draft.quantity,
          reason: `Voice: ${draft.transcript}`.slice(0, 300) }, key);
      } else if (draft.type === 'moneyEntry' && draft.kind && draft.amount) {
        await api.createMoneyEntry({
          kind: draft.kind,
          amount: draft.amount,
          partyRecordId: draft.partyRecordId ?? undefined,
          partyName: draft.partyRecordId ? undefined : draft.partyName ?? undefined,
          category: draft.category ?? undefined,
          mode: draft.mode ?? undefined,
          notes: draft.notes ?? undefined,
        }, key);
      } else if (draft.type === 'record' && draft.entity && draft.title) {
        const entity = workspace.config.entities.find((e) => e.key === draft.entity);
        if (entity?.titleField) await ds.createRecord(entity.key, { [entity.titleField]: draft.title }, key);
      }
      setSaved(true);
      setDraft(undefined);
      setText('');
      onSaved?.();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  function describe(d: VoiceDraft): string {
    if (d.type === 'stockMovement') {
      return t('voice.stock', {
        movement: t(d.movementType === 'ISSUE' ? 'voice.stockOut' : 'voice.stockIn'),
        quantity: d.quantity ?? '?', unit: d.unit ?? '', item: d.itemName ?? '?',
      });
    }
    if (d.type === 'moneyEntry') {
      const party = d.partyName ? ` · ${d.partyName}` : '';
      const category = d.category ? ` · ${d.category}` : '';
      return `${t('voice.money', { kind: t(`money.kind.${d.kind}` as MessageKey), amount: d.amount ?? '?' })}${party}${category}`;
    }
    if (d.type === 'record') {
      const label = workspace.config.entities.find((e) => e.key === d.entity)?.label ?? d.entity ?? '';
      return t('voice.record', { entity: label, title: d.title ?? '' });
    }
    return '';
  }

  const canSave = !!draft && draft.type !== 'unknown'
    && (draft.type !== 'stockMovement' || (!!draft.itemId && !!draft.quantity))
    && (draft.type !== 'moneyEntry' || !!draft.amount);
  const receipt = draft?.type === 'stockMovement' && draft.movementType === 'RECEIPT';

  return (
    <section className="card voice-entry" aria-labelledby="voice-title">
      <h2 id="voice-title">{t('voice.title')}</h2>
      <form onSubmit={(e: FormEvent) => { e.preventDefault(); void understand(text); }} className="inline-form">
        {Speech ? (
          <button type="button" onClick={listen} disabled={listening || busy} aria-live="polite">
            {listening ? t('voice.listening') : t('voice.button')}
          </button>
        ) : null}
        <label htmlFor="voice-text" className="visually-hidden">{t('voice.placeholder')}</label>
        <input id="voice-text" value={text} maxLength={500} placeholder={t('voice.placeholder')}
          onChange={(e) => setText(e.target.value)} />
        <button type="submit" disabled={busy || !text.trim()}>{t('voice.go')}</button>
      </form>
      {!Speech && <p className="muted small">{t('voice.noSpeech')}</p>}
      <ErrorMessage error={error} />
      {saved && <p className="alert success" role="status">{t('voice.saved')}</p>}
      {draft && (
        <div className="draft" role="status">
          <p className="muted">{t('voice.heard', { text: draft.transcript })}</p>
          {draft.type !== 'unknown' && <p><strong>{describe(draft)}</strong></p>}
          {draft.warnings.length > 0 && (
            <ul className="warnings">{draft.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
          )}
          <div className="actions">
            {canSave && receipt && canRecordMoney && canInventory(workspace.permissions, 'move') && draft.itemId &&
              <RecordPurchaseButton itemId={draft.itemId} quantity={draft.quantity ?? undefined} disabled={busy} />}
            {canSave && <button type="button" className={receipt && canRecordMoney ? undefined : 'primary'} onClick={() => void save()} disabled={busy}>
              {t(receipt ? 'purchase.saveQuantity' : 'voice.save')}
            </button>}
            <button type="button" onClick={() => setDraft(undefined)}>{t('f.discard')}</button>
          </div>
        </div>
      )}
    </section>
  );
}
