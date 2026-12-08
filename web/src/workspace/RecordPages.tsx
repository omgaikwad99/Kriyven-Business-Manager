import { useState, type FormEvent } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { isApiError } from '../api/client';
import type { EntityDef, RecordDto } from '../api/types';
import { canEntity, entityWorkflow, findEntity, findStage, isReadOnlyField, listFields, receiptDefaults, stageLabel } from '../config/helpers';
import { DynamicForm } from '../components/DynamicForm';
import { ErrorMessage } from '../components/ErrorMessage';
import { FieldValue } from '../components/FieldValue';
import { newIdempotencyKey, useAsync } from '../hooks';
import { useI18n } from '../i18n/I18nContext';
import { useWorkspace } from './WorkspaceContext';
import { todayIso, useCanMoney } from '../features/common';

const PAGE_SIZE = 25;

function useEntity(): EntityDef | undefined {
  const { entity } = useParams();
  const { workspace } = useWorkspace();
  return findEntity(workspace.config, entity);
}

export function EntityListPage() {
  const { t } = useI18n();
  const entity = useEntity();
  const { ds, workspace, base } = useWorkspace();
  const [stage, setStage] = useState('');
  const [search, setSearch] = useState('');
  const [q, setQ] = useState('');
  const [page, setPage] = useState(0);
  const list = useAsync(
    () => (entity ? ds.listRecords(entity.key, { stage, q, page, size: PAGE_SIZE, sort: '-createdAt' }) : Promise.resolve(undefined)),
    [ds, entity?.key, stage, q, page],
  );
  if (!entity) return <p>{t('app.notFound')}</p>;
  const wf = entityWorkflow(workspace.config, entity.key);
  const columns = listFields(entity);
  const pages = Math.max(1, Math.ceil((list.data?.total ?? 0) / PAGE_SIZE));

  const onSearch = (e: FormEvent) => {
    e.preventDefault();
    setPage(0);
    setQ(search.trim());
  };

  return (
    <div className="page">
      <div className="page-head">
        <h1>{entity.pluralLabel}</h1>
        {canEntity(workspace.permissions, entity.key, 'create') && (
          <Link to={`${base}/e/${entity.key}/new`} className="button primary">
            {t('list.new', { entity: entity.label })}
          </Link>
        )}
      </div>
      <form className="toolbar" onSubmit={onSearch} role="search">
        <label className="visually-hidden" htmlFor="list-search">{t('list.search', { entities: entity.pluralLabel })}</label>
        <input id="list-search" type="search" value={search} onChange={(e) => setSearch(e.target.value)}
          placeholder={t('list.search', { entities: entity.pluralLabel })} />
        {wf && (
          <>
            <label className="visually-hidden" htmlFor="list-stage">{t('list.stage')}</label>
            <select id="list-stage" value={stage} onChange={(e) => { setStage(e.target.value); setPage(0); }}>
              <option value="">{t('list.allStages')}</option>
              {wf.stages.map((s) => (
                <option key={s.key} value={s.key}>{s.label}</option>
              ))}
            </select>
          </>
        )}
        <button type="submit">{t('common.search')}</button>
      </form>
      <ErrorMessage error={list.error} />
      {list.loading && !list.data && <p aria-busy="true">{t('common.loading')}</p>}
      {list.data && list.data.items.length === 0 && <p className="muted">{t('list.empty', { entities: entity.pluralLabel })}</p>}
      {list.data && list.data.items.length > 0 && (
        <>
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th scope="col">{findEntityTitleLabel(entity, t('list.title'))}</th>
                  {wf && <th scope="col">{t('list.stage')}</th>}
                  {columns.map((f) => (
                    <th scope="col" key={f.key}>{f.label}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {list.data.items.map((r) => (
                  <tr key={r.id}>
                    <td data-label={findEntityTitleLabel(entity, t('list.title'))}>
                      <Link to={`${base}/e/${entity.key}/${r.id}`}>{r.title}</Link>
                    </td>
                    {wf && (
                      <td data-label={t('list.stage')}>
                        <span className="badge">{stageLabel(workspace.config, entity.key, r.stage)}</span>
                        {r.pendingApproval && <span className="badge warn">{t('record.needsApproval')}</span>}
                      </td>
                    )}
                    {columns.map((f) => (
                      <td key={f.key} data-label={f.label}>
                        <FieldValue config={workspace.config} entityKey={entity.key} field={f} value={r.data[f.key]} />
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <nav className="pagination" aria-label={t('common.pagination')}>
            <button type="button" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>{t('common.previous')}</button>
            <span>{t('common.page', { page: page + 1, pages })} · {t('list.total', { count: list.data.total })}</span>
            <button type="button" disabled={page + 1 >= pages} onClick={() => setPage((p) => p + 1)}>{t('common.next')}</button>
          </nav>
        </>
      )}
    </div>
  );
}

function findEntityTitleLabel(entity: EntityDef, fallback: string): string {
  return entity.fields.find((f) => f.key === entity.titleField)?.label ?? fallback;
}

export function RecordNewPage() {
  const { t } = useI18n();
  const entity = useEntity();
  const { ds, workspace, base } = useWorkspace();
  const navigate = useNavigate();
  const [idempotencyKey] = useState(newIdempotencyKey);
  const [params] = useSearchParams();
  const source = params.get('source') ?? (params.has('job') ? 'job' : null);
  const parentId = params.get('record') ?? params.get('job');
  const parent = useAsync(() => source && parentId ? ds.getRecord(source, parentId) : Promise.resolve(undefined), [ds, source, parentId]);
  if (source && parentId && parent.error) return <ErrorMessage error={parent.error} />;
  if (source && parentId && parent.data?.id !== parentId) return <p>{t('common.loading')}</p>;
  const parentEntity = findEntity(workspace.config, source ?? undefined);
  if (!entity) return <p>{t('app.notFound')}</p>;
  const receipt = parent.data && parentEntity && receiptDefaults(parent.data, parentEntity, entity, todayIso());
  const parentUrl = `${base}/e/${source}/${parentId}`;
  const fields = entity.fields.filter((f) => !isReadOnlyField(f));
  return (
    <div className="page narrow">
      <h1>{t('record.newTitle', { entity: entity.label })}</h1>
      {receipt && <p><Link to={parentUrl}>{parent.data?.title}</Link></p>}
      <DynamicForm key={parentId ?? entity.key} initialData={receipt?.data} fields={fields} config={workspace.config} entityKey={entity.key} ds={ds} submitLabel={t('common.create')}
        onCancel={() => receipt ? navigate(parentUrl, { replace: true }) : navigate(-1)}
        onSubmit={async (data) => {
          const created = await ds.createRecord(entity.key, data, idempotencyKey);
          navigate(receipt && data[receipt.via] === parentId ? parentUrl : `${base}/e/${entity.key}/${created.id}`, { replace: true });
        }} />
    </div>
  );
}

export function RecordPage() {
  const { t } = useI18n();
  const entity = useEntity();
  const { id = '' } = useParams();
  const { ds, workspace, base } = useWorkspace();
  const navigate = useNavigate();
  const canRecordMoney = useCanMoney('record');
  const [editing, setEditing] = useState(false);
  const [notice, setNotice] = useState<string>();
  const [actionError, setActionError] = useState<unknown>();
  const [comment, setComment] = useState('');
  const record = useAsync(() => (entity ? ds.getRecord(entity.key, id) : Promise.resolve(undefined)), [ds, entity?.key, id]);
  const transitions = useAsync(
    () => (entity && entityWorkflow(workspace.config, entity.key) ? ds.getTransitions(entity.key, id) : Promise.resolve([])),
    [ds, entity?.key, id, record.data?.version],
  );
  const history = useAsync(() => (entity ? ds.getHistory(entity.key, id) : Promise.resolve([])), [ds, entity?.key, id, record.data?.version]);
  const related = useAsync(() => (entity ? ds.getRelated(entity.key, id) : Promise.resolve([])), [ds, entity?.key, id]);

  if (!entity) return <p>{t('app.notFound')}</p>;
  if (record.error) return <ErrorMessage error={record.error} />;
  const r: RecordDto | undefined = record.data;
  if (!r) return <p aria-busy="true">{t('common.loading')}</p>;
  const perms = workspace.permissions;
  const config = workspace.config;
  const visibleFields = entity.fields.filter((f) => f.key in r.data || !f.restricted);
  const mapping = r.payment === undefined ? entity.payment : r.payment;
  const paymentFields = visibleFields.filter(f => f.key === mapping?.total || f.key === mapping?.received || f.key === mapping?.balance);
  const detailFields = visibleFields.filter(f => !paymentFields.includes(f));
  const rollup = entity.fields.find(f => f.key === mapping?.received)?.rollup;
  const query = new URLSearchParams({ source: entity.key, record: id });
  const receiptUrl = rollup ? `${base}/e/${rollup.entity}/new?${query}` : `${base}/money?${query}`;
  const deliveryUrl = (to: string) => `${base}/inventory/delivery/${entity.key}/${id}/${to}`;
  const canTakePayment = r.canRecordPayment ?? (rollup ? canEntity(perms, rollup.entity, 'create')
    : canRecordMoney && (!mapping || canEntity(perms, entity.key, 'update')));
  const paymentLabel = t(mapping?.outgoing ? 'money.kind.PAYMENT_OUT' : 'inv.recordPayment');
  async function move(to: string) {
    setActionError(undefined);
    setNotice(undefined);
    try {
      const result = await ds.transition(entity!.key, id, to, comment);
      setComment('');
      setNotice(result.approval ? t('record.sentForApproval') : t('record.moved', { stage: stageLabel(config, entity!.key, to) }));
      await record.reload();
    } catch (e) {
      if (isApiError(e)) {
        if (e.code === 'PAYMENT_OUTSTANDING' && canTakePayment) { navigate(receiptUrl); return; }
        if (e.fieldErrors.some(issue => issue.path === 'materials')) {
          navigate(deliveryUrl(to), { state: { comment } }); return;
        }
      }
      setActionError(e);
    }
  }

  async function remove() {
    if (!window.confirm(t('record.deleteConfirm'))) return;
    try {
      await ds.deleteRecord(entity!.key, id);
      navigate(`${base}/e/${entity!.key}`);
    } catch (e) {
      setActionError(e);
    }
  }

  return (
    <div className="page">
      <p><Link to={`${base}/e/${entity.key}`}>← {entity.pluralLabel}</Link></p>
      <div className="page-head">
        <h1>{r.title}</h1>
        {r.stage && <span className="badge large">{stageLabel(config, entity.key, r.stage)}</span>}
      </div>
      {r.pendingApproval && (
        <p className="alert info">{t('record.pendingApproval', { stage: stageLabel(config, entity.key, r.pendingApproval.toStage) })}</p>
      )}
      {notice && <p className="alert success" role="status">{notice}</p>}
      <ErrorMessage error={actionError} />

      {!editing && paymentFields.length > 0 && (
        <dl className="cash-strip job-amounts" aria-label={t('record.paymentSummary')}>
          {paymentFields.map((f) => (
            <div key={f.key}>
              <dt>{f.label}</dt>
              <dd><FieldValue config={config} entityKey={entity.key} field={f} value={r.data[f.key]} /></dd>
            </div>
          ))}
        </dl>
      )}
      {!editing && (mapping || entity.workflow) && canTakePayment && <p>
        <Link to={receiptUrl} className="button">{paymentLabel}</Link>
      </p>}
      <div className="detail-grid">
        <section className="card">
          <div className="section-head">
            <h2>{t('record.details')}</h2>
            {!editing && canEntity(perms, entity.key, 'update') && (
              <button type="button" onClick={() => { setEditing(true); setNotice(undefined); }}>{t('common.edit')}</button>
            )}
          </div>
          {editing ? (
            <DynamicForm fields={visibleFields.filter((f) => !isReadOnlyField(f))} config={config} entityKey={entity.key} ds={ds}
              initialData={r.data} submitLabel={t('common.save')} onCancel={() => setEditing(false)}
              onSubmit={async (data) => {
                try {
                  await ds.updateRecord(entity.key, id, data, r.version);
                  setEditing(false);
                  setNotice(t('record.saved'));
                  await record.reload();
                } catch (e) {
                  if (isApiError(e) && e.status === 409) {
                    setEditing(false);
                    setNotice(t('record.conflict'));
                    await record.reload();
                    return;
                  }
                  throw e;
                }
              }} />
          ) : (
            <dl className="field-values">
              {detailFields.map((f) => (
                <div key={f.key}>
                  <dt>{f.label}</dt>
                  <dd><FieldValue config={config} entityKey={entity.key} field={f} value={r.data[f.key]} /></dd>
                </div>
              ))}
            </dl>
          )}
          {canEntity(perms, entity.key, 'delete') && !editing && (
            <button type="button" className="danger" onClick={remove}>{t('common.delete')}</button>
          )}
        </section>

        {entityWorkflow(config, entity.key) && (
          <section className="card">
            <h2>{t('record.transitions')}</h2>
            {transitions.data && transitions.data.length === 0 && <p className="muted">{t('record.noTransitions')}</p>}
            {transitions.data && transitions.data.length > 0 && (
              <>
                <label htmlFor="transition-comment">{t('common.comment')}</label>
                <input id="transition-comment" value={comment} onChange={(e) => setComment(e.target.value)} maxLength={500} />
                <ul className="transition-list">
                  {transitions.data.map((tr) => {
                    const missing = tr.missingFields.map((k) => entity.fields.find((f) => f.key === k)?.label ?? k);
                    const materials = tr.reviewMaterials;
                    const stageAction = findStage(config, entity.key, tr.to)?.action;
                    const settles = stageAction ? stageAction === 'settle' : ['paid', 'fullyPaid', 'settled'].includes(tr.to);
                    const payment = tr.paymentRequired ?? (settles && mapping && (Number(r.data[mapping.balance]) > 0 || !Number(r.data[mapping.total])));
                    const needsQuote = payment && mapping && Number(r.data[mapping.total] ?? 0) <= 0;
                    const openPayment = payment && !needsQuote && canTakePayment && !r.pendingApproval;
                    return (
                      <li key={tr.to}>
                        {openPayment ? <Link className="button primary" to={receiptUrl}>{paymentLabel}</Link> : <button type="button" className="primary"
                          disabled={!tr.allowed || (missing.length > 0 && !payment) || !!r.pendingApproval
                            || (payment && (needsQuote ? !canEntity(perms, entity.key, 'update') : !canTakePayment))}
                          onClick={() => {
                            if (materials) navigate(deliveryUrl(tr.to), { state: { comment } });
                            else if (needsQuote) setEditing(true);
                            else void move(tr.to);
                          }}>
                          {materials ? t('delivery.select', { action: tr.label }) : needsQuote
                            ? t('delivery.enterQuote', { field: entity.fields.find(f => f.key === mapping?.total)?.label ?? t('f.amount') })
                            : payment ? paymentLabel : tr.label}
                        </button>}
                        {tr.requiresApproval && <span className="badge warn">{t('record.needsApproval')}</span>}
                        {!tr.allowed && !openPayment && <small className="muted">{t('record.notAllowed')}</small>}
                        {missing.length > 0 && <small className="muted">{t('record.missingFields', { fields: missing.join(', ') })}</small>}
                      </li>
                    );
                  })}
                </ul>
              </>
            )}
          </section>
        )}

        <section className="card">
          <h2>{t('record.related')}</h2>
          {related.data && related.data.every((g) => g.records.length === 0) && <p className="muted">{t('record.noRelated')}</p>}
          {related.data?.filter((g) => g.records.length > 0).map((g) => {
            const other = findEntity(config, g.entity);
            const via = other?.fields.find((f) => f.key === g.via)?.label ?? g.via;
            return (
              <div key={`${g.entity}.${g.via}`}>
                <h3>{other?.pluralLabel ?? g.entity} <small className="muted">{t('record.via', { field: via })}</small></h3>
                <ul className="plain-list">
                  {g.records.map((rr) => (
                    <li key={rr.id}>
                      <Link to={`${base}/e/${g.entity}/${rr.id}`}>{rr.title}</Link>
                      {rr.stage && <span className="badge">{stageLabel(config, g.entity, rr.stage)}</span>}
                    </li>
                  ))}
                </ul>
              </div>
            );
          })}
        </section>

        <section className="card">
          <h2>{t('record.history')}</h2>
          {history.data && history.data.length === 0 && <p className="muted">{t('record.noHistory')}</p>}
          <ol className="history">
            {history.data?.map((h, i) => (
              <li key={h.id ?? i}>
                <strong>{h.action ?? h.type}</strong>{' '}
                {h.details && typeof h.details === 'object' && 'to' in h.details && (
                  <span>→ {stageLabel(config, entity.key, String(h.details.to))} </span>
                )}
                <small className="muted">{h.createdAt ? new Date(h.createdAt).toLocaleString('en-IN') : ''}</small>
              </li>
            ))}
          </ol>
        </section>
      </div>
    </div>
  );
}
