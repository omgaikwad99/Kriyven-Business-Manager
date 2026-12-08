import { ApiError } from '../api/client';
import type {
  Approval,
  AuditEvent,
  BusinessConfig,
  BusinessSummary,
  ConfigVersion,
  CreateItemRequest,
  DashboardData,
  EntityDef,
  FilterDef,
  Item,
  Member,
  Movement,
  MovementRequest,
  MovementResult,
  NotificationDto,
  Page,
  Proposal,
  RecordDto,
  RecordQuery,
  Referrals,
  RelatedGroup,
  ReportData,
  TemplateSummary,
  TransitionOption,
  TransitionResult,
  WidgetData,
  Workspace,
} from '../api/types';
import { evaluateFormula } from '../config/formula';
import { stockDecimals } from '../config/stockUnits';
import { entityWorkflow, findEntity, optionLabel, stageLabel } from '../config/helpers';
import type { DataSource } from './DataSource';

interface StoredRecord {
  id: string;
  entity: string;
  stage: string | null;
  data: Record<string, unknown>;
  version: number;
  createdAt: string;
  updatedAt: string;
}

export interface DemoSeed {
  records?: { entity: string; ref?: string; stage?: string; data: Record<string, unknown> }[];
  items?: { sku: string; name: string; unit: string; category?: string; lowStockThreshold?: number; balance: number }[];
}

const unsupported = () => new ApiError(400, 'DEMO_UNSUPPORTED', 'Not available in the demo');
const isEmpty = (v: unknown) => v === null || v === undefined || v === '' || (Array.isArray(v) && v.length === 0);

/**
 * In-browser implementation of the workspace API for the interactive demo. It applies the same configuration
 * semantics (validation, computed/rollup fields, workflows, automations, dashboards, reports) to local data.
 */
export class DemoDataSource implements DataSource {
  private records: StoredRecord[] = [];
  private items: Item[] = [];
  private movements: Movement[] = [];
  private notifications: NotificationDto[] = [];
  private history = new Map<string, AuditEvent[]>();
  private movementKeys = new Map<string, MovementResult>();
  private seq = 0;

  constructor(private readonly config: BusinessConfig, private readonly businessName: string, seed: DemoSeed = {}) {
    const refs = new Map<string, string>();
    for (const r of seed.records ?? []) {
      const data: Record<string, unknown> = {};
      for (const [k, v] of Object.entries(r.data)) {
        data[k] = typeof v === 'string' && v.startsWith('$') && refs.has(v.slice(1)) ? refs.get(v.slice(1)) : v;
      }
      const seededAt = new Date(Date.now() - (1000 - this.seq) * 60_000).toISOString();
      const stored = this.store(r.entity, data, r.stage, seededAt);
      if (r.ref) refs.set(r.ref, stored.id);
    }
    for (const i of seed.items ?? []) {
      const item: Item = { id: this.id(), sku: i.sku, name: i.name, unit: i.unit, category: i.category ?? null,
        lowStockThreshold: i.lowStockThreshold ?? null, balance: i.balance, lowStock: false, data: {} };
      item.lowStock = item.lowStockThreshold !== null && item.balance <= item.lowStockThreshold;
      this.items.push(item);
    }
  }

  private id(): string {
    this.seq += 1;
    return `demo-${this.seq.toString().padStart(6, '0')}`;
  }

  private store(entity: string, data: Record<string, unknown>, stage?: string, now = new Date().toISOString()): StoredRecord {
    const r: StoredRecord = { id: this.id(), entity, stage: stage ?? entityWorkflow(this.config, entity)?.initialStage ?? null,
      data, version: 1, createdAt: now, updatedAt: now };
    this.records.push(r);
    this.log(r.id, 'RECORD_CREATED');
    return r;
  }

  private log(id: string, action: string, details?: Record<string, unknown>) {
    const list = this.history.get(id) ?? [];
    list.push({ id: this.id(), action, createdAt: new Date().toISOString(), details: details ?? null });
    this.history.set(id, list);
  }

  private entity(key: string): EntityDef {
    const e = findEntity(this.config, key);
    if (!e) throw new ApiError(404, 'NOT_FOUND', 'Entity not found');
    return e;
  }

  private find(entity: string, id: string): StoredRecord {
    const r = this.records.find((x) => x.id === id && x.entity === entity);
    if (!r) throw new ApiError(404, 'NOT_FOUND', 'Record not found');
    return r;
  }

  /** Data plus rollup and computed values, as the server would return it. */
  private derived(r: StoredRecord): Record<string, unknown> {
    const e = this.entity(r.entity);
    const data: Record<string, unknown> = { ...r.data };
    for (const f of e.fields) {
      if (f.type === 'rollup' && f.rollup) {
        const children = this.records.filter((c) => c.entity === f.rollup!.entity && c.data[f.rollup!.via] === r.id);
        data[f.key] = f.rollup.fn === 'count' ? children.length
          : children.reduce((s, c) => s + (Number(c.data[f.rollup!.field ?? '']) || 0), 0);
      }
    }
    for (let pass = 0; pass < 3; pass++) {
      for (const f of e.fields) {
        if (f.type === 'computed' && f.formula) {
          const vars = Object.fromEntries(Object.entries(data).map(([k, v]) => [k, isEmpty(v) ? 0 : v]));
          const value = evaluateFormula(f.formula, vars);
          data[f.key] = value === null ? null : Math.round(value * 100) / 100;
        }
      }
    }
    return data;
  }

  private dto(r: StoredRecord): RecordDto {
    const e = this.entity(r.entity);
    const data = this.derived(r);
    const tf = e.fields.find((f) => f.key === e.titleField);
    const raw = e.titleField ? data[e.titleField] : undefined;
    const title = isEmpty(raw) ? '(untitled)' : tf?.type === 'select' ? optionLabel(tf, raw) : String(raw);
    return { id: r.id, entity: r.entity, title, stage: r.stage, data, pendingApproval: null, version: r.version,
      createdAt: r.createdAt, updatedAt: r.updatedAt, createdBy: 'demo-owner' };
  }

  private matches(filters: FilterDef[] | undefined, data: Record<string, unknown>): boolean {
    return (filters ?? []).every((f) => {
      const a = data[f.field];
      switch (f.op) {
        case 'eq': return String(a) === String(f.value);
        case 'neq': return String(a) !== String(f.value);
        case 'gt': return Number(a) > Number(f.value);
        case 'gte': return Number(a) >= Number(f.value);
        case 'lt': return Number(a) < Number(f.value);
        case 'lte': return Number(a) <= Number(f.value);
        case 'empty': return isEmpty(a);
        case 'notEmpty': return !isEmpty(a);
        case 'in': return Array.isArray(f.value) && f.value.map(String).includes(String(a));
        default: return true;
      }
    });
  }

  private validate(e: EntityDef, data: Record<string, unknown>) {
    const errors = e.fields
      .filter((f) => f.required && f.type !== 'computed' && f.type !== 'rollup' && isEmpty(data[f.key]))
      .map((f) => ({ path: `data.${f.key}`, message: 'is required' }));
    if (errors.length) throw new ApiError(422, 'VALIDATION_FAILED', 'Validation failed', errors);
  }

  // ------------------------------------------------------------------ DataSource

  async listBusinesses(): Promise<BusinessSummary[]> {
    return [{ id: 'demo', name: this.businessName, businessType: this.config.businessType, role: 'OWNER' }];
  }

  async getWorkspace(): Promise<Workspace> {
    const all = ['read', 'create', 'update', 'delete', 'transition'] as const;
    return {
      business: { id: 'demo', name: this.businessName, businessType: this.config.businessType, currency: 'INR',
        timezone: 'Asia/Kolkata', referralCode: 'DEMO' },
      role: 'OWNER',
      configVersion: 1,
      config: this.config,
      permissions: {
        entities: Object.fromEntries(this.config.entities.map((e) => [e.key, [...all]])),
        inventory: ['read', 'move', 'manage'],
        canManageConfig: true,
        canViewRestricted: true,
        canManageMembers: true,
      },
    };
  }

  async listRecords(entity: string, query: RecordQuery = {}): Promise<Page<RecordDto>> {
    this.entity(entity);
    let list = this.records.filter((r) => r.entity === entity).map((r) => this.dto(r));
    if (query.stage) list = list.filter((r) => r.stage === query.stage);
    if (query.q) list = list.filter((r) => r.title.toLowerCase().includes(query.q!.toLowerCase()));
    for (const [k, v] of Object.entries(query.filters ?? {})) list = list.filter((r) => String(r.data[k]) === v);
    const sort = query.sort ?? '-createdAt';
    const desc = sort.startsWith('-');
    const key = desc ? sort.slice(1) : sort;
    const val = (r: RecordDto) => (key === 'title' ? r.title : key === 'createdAt' ? r.createdAt : String(r.data[key] ?? ''));
    list.sort((a, b) => (desc ? -1 : 1) * val(a).localeCompare(val(b)));
    const size = query.size ?? 50;
    const page = query.page ?? 0;
    return { items: list.slice(page * size, page * size + size), total: list.length, page, size };
  }

  async getRecord(entity: string, id: string) {
    return this.dto(this.find(entity, id));
  }

  async createRecord(entity: string, data: Record<string, unknown>) {
    const e = this.entity(entity);
    const clean = Object.fromEntries(Object.entries(data).filter(([, v]) => v !== null));
    for (const f of e.fields) if (f.defaultValue !== undefined && !(f.key in clean)) clean[f.key] = f.defaultValue;
    this.validate(e, clean);
    return this.dto(this.store(entity, clean));
  }

  async updateRecord(entity: string, id: string, data: Record<string, unknown>, version: number) {
    const r = this.find(entity, id);
    if (r.version !== version) throw new ApiError(409, 'CONFLICT', 'Changed by someone else');
    const merged = { ...r.data };
    for (const [k, v] of Object.entries(data)) {
      if (v === null) delete merged[k];
      else merged[k] = v;
    }
    this.validate(this.entity(entity), merged);
    r.data = merged;
    r.version += 1;
    r.updatedAt = new Date().toISOString();
    this.log(id, 'RECORD_UPDATED');
    return this.dto(r);
  }

  async deleteRecord(entity: string, id: string) {
    this.find(entity, id);
    this.records = this.records.filter((r) => r.id !== id);
  }

  async getTransitions(entity: string, id: string): Promise<TransitionOption[]> {
    return this.transitionOptions(entity, id);
  }

  private transitionOptions(entity: string, id: string): TransitionOption[] {
    const r = this.find(entity, id);
    const wf = entityWorkflow(this.config, entity);
    const data = this.derived(r);
    return (wf?.transitions ?? []).filter((t) => t.from === r.stage).map((t) => ({
      to: t.to,
      label: t.label ?? stageLabel(this.config, entity, t.to),
      requiresApproval: false,
      allowed: true,
      reviewMaterials: this.config.modules?.includes('inventory') && this.stageAction(entity, t.to) === 'deliver',
      paymentRequired: this.stageAction(entity, t.to) === 'settle' && this.outstanding(entity, data),
      missingFields: (t.requiredFields ?? []).filter((k) => isEmpty(data[k]) || data[k] === false),
    }));
  }

  private stageAction(entity: string, key: string) {
    const stage = entityWorkflow(this.config, entity)?.stages.find(s => s.key === key);
    if (stage?.action) return stage.action;
    if (['paid', 'fullyPaid', 'settled'].includes(key)) return 'settle';
    if (['cancelled','canceled','rejected','failed','void','voided','lost','archived'].includes(key)) return 'none';
    return stage?.terminal || ['delivered','completed','done','fulfilled'].includes(key) ? 'deliver' : 'none';
  }

  private outstanding(entity: string, data: Record<string, unknown>) {
    const mapping = this.entity(entity).payment;
    return !!mapping && (!(Number(data[mapping.total]) > 0) || Number(data[mapping.received] ?? 0) < Number(data[mapping.total]));
  }

  async transition(entity: string, id: string, to: string, comment?: string, materials?: Record<string, number>): Promise<TransitionResult> {
    const options = this.transitionOptions(entity, id);
    const option = options.find((o) => o.to === to);
    if (!option) throw new ApiError(422, 'TRANSITION_NOT_ALLOWED', 'Transition not allowed');
    if (option.missingFields.length) {
      throw new ApiError(422, 'TRANSITION_NOT_ALLOWED', 'Fill in the required fields first',
        option.missingFields.map((k) => ({ path: `data.${k}`, message: 'is required' })));
    }
    const r = this.find(entity, id);
    if (option.paymentRequired) throw new ApiError(422, 'PAYMENT_OUTSTANDING', 'Record the outstanding payment first');
    if (option.reviewMaterials && !materials) throw new ApiError(422, 'VALIDATION_FAILED', 'Review the materials used');
    const lines = Object.entries(materials ?? {});
    if (lines.length && !option.reviewMaterials) throw new ApiError(422, 'VALIDATION_FAILED', 'Materials require delivery');
    for (const [itemId, qty] of lines) {
      const item = this.findItem(itemId);
      const unit = this.config.units?.find(u => u.code === item.unit);
      const decimals = stockDecimals(item.unit, unit?.decimals);
      if (!(qty > 0) || !Number.isFinite(qty) || Number(qty.toFixed(decimals)) !== qty
        || (!this.config.inventory?.allowNegativeStock && qty > item.balance)) {
        throw new ApiError(422, 'INVALID_QUANTITY', 'Check the quantity and available stock');
      }
    }
    for (const [itemId, quantity] of lines) {
      this.applyMovement({itemId, quantity, type: 'ISSUE', recordId: id}, `delivery:${id}:${r.version}:${itemId}`);
    }
    const from = r.stage;
    r.stage = to;
    r.version += 1;
    r.updatedAt = new Date().toISOString();
    this.log(id, 'STAGE_CHANGED', { from, to, comment });
    const dto = this.dto(r);
    for (const a of this.config.automations ?? []) {
      if (a.trigger.type !== 'stageChanged' || a.trigger.entity !== entity || (a.trigger.toStage && a.trigger.toStage !== to)) continue;
      if (!this.matches(a.conditions, { ...dto.data, stage: to })) continue;
      for (const action of a.actions) {
        if (action.type === 'notify') {
          const message = action.message.replace(/\{\{\s*(\w+)\s*}}/g, (_, k: string) =>
            k === 'title' ? dto.title : String(dto.data[k] ?? ''));
          this.notifications.unshift({ id: this.id(), message, recordId: id, entity, createdAt: new Date().toISOString(), read: false });
        }
      }
    }
    return { record: dto, approval: null };
  }

  async getHistory(_entity: string, id: string) {
    return [...(this.history.get(id) ?? [])];
  }

  async getRelated(entity: string, id: string): Promise<RelatedGroup[]> {
    const out: RelatedGroup[] = [];
    for (const other of this.config.entities) {
      for (const f of other.fields) {
        if (f.type === 'reference' && f.target === entity) {
          out.push({ entity: other.key, via: f.key,
            records: this.records.filter((r) => r.entity === other.key && r.data[f.key] === id).map((r) => this.dto(r)) });
        }
      }
    }
    return out;
  }

  async getDashboard(key: string): Promise<DashboardData> {
    const def = this.config.dashboards?.find((d) => d.key === key);
    if (!def) throw new ApiError(404, 'NOT_FOUND', 'Dashboard not found');
    const widgets: WidgetData[] = def.widgets.map((w) => {
      if (w.type === 'lowStock') return { key: w.key, type: w.type, label: w.label, items: this.items.filter((i) => i.lowStock) };
      const rows = this.records.filter((r) => r.entity === w.entity).map((r) => this.dto(r))
        .filter((r) => this.matches(w.filters, { ...r.data, stage: r.stage }));
      const nums = rows.map((r) => Number(r.data[w.field ?? ''])).filter((n) => Number.isFinite(n));
      switch (w.type) {
        case 'count': return { key: w.key, type: w.type, label: w.label, value: rows.length };
        case 'sum': return { key: w.key, type: w.type, label: w.label, value: nums.reduce((a, b) => a + b, 0) };
        case 'avg': return { key: w.key, type: w.type, label: w.label, value: nums.length ? nums.reduce((a, b) => a + b, 0) / nums.length : null };
        case 'recent': return { key: w.key, type: w.type, label: w.label,
          records: [...rows].sort((a, b) => b.createdAt.localeCompare(a.createdAt)).slice(0, w.limit ?? 5) };
        default: {
          const groups = new Map<string, number>();
          if (w.groupBy === 'stage') entityWorkflow(this.config, w.entity!)?.stages.forEach((s) => groups.set(s.key, 0));
          for (const r of rows) {
            const g = String((w.groupBy === 'stage' ? r.stage : r.data[w.groupBy ?? '']) ?? '');
            groups.set(g, (groups.get(g) ?? 0) + (w.type === 'groupSum' ? Number(r.data[w.field ?? '']) || 0 : 1));
          }
          const field = findEntity(this.config, w.entity)?.fields.find((f) => f.key === w.groupBy);
          return { key: w.key, type: w.type, label: w.label, groups: [...groups].map(([k, v]) => ({
            key: k, value: v,
            label: w.groupBy === 'stage' ? stageLabel(this.config, w.entity!, k) : field ? optionLabel(field, k) : k })) };
        }
      }
    });
    return { key: def.key, label: def.label, widgets };
  }

  async getReport(key: string): Promise<ReportData> {
    const def = this.config.reports?.find((r) => r.key === key);
    if (!def) throw new ApiError(404, 'NOT_FOUND', 'Report not found');
    const e = this.entity(def.entity);
    const rows = this.records.filter((r) => r.entity === def.entity).map((r) => this.dto(r))
      .filter((r) => this.matches(def.filters, { ...r.data, stage: r.stage }));
    const agg = (list: RecordDto[]) => Object.fromEntries((def.aggregates ?? []).map((a) => {
      const nums = list.map((r) => Number(r.data[a.field])).filter((n) => Number.isFinite(n));
      const sum = nums.reduce((x, y) => x + y, 0);
      const value = a.fn === 'count' ? list.length : a.fn === 'sum' ? sum : a.fn === 'avg' ? (nums.length ? sum / nums.length : null)
        : nums.length ? (a.fn === 'min' ? Math.min(...nums) : Math.max(...nums)) : null;
      return [a.fn === 'count' && !a.field ? 'count' : `${a.fn}_${a.field}`, value];
    }));
    const groupField = e.fields.find((f) => f.key === def.groupBy);
    const groups = def.groupBy
      ? [...new Set(rows.map((r) => String((def.groupBy === 'stage' ? r.stage : r.data[def.groupBy!]) ?? '')))].map((g) => {
          const list = rows.filter((r) => String((def.groupBy === 'stage' ? r.stage : r.data[def.groupBy!]) ?? '') === g);
          return { key: g, label: groupField ? optionLabel(groupField, g) : g, count: list.length, aggregates: agg(list) };
        })
      : [];
    return {
      key: def.key,
      label: def.label,
      columns: def.columns.map((c) => ({ key: c, label: c === 'title' ? 'Title' : c === 'stage' ? 'Stage'
        : e.fields.find((f) => f.key === c)?.label ?? c, type: e.fields.find((f) => f.key === c)?.type ?? 'text' })),
      rows: rows.map((r) => ({ id: r.id, ...Object.fromEntries(def.columns.map((c) => [c, c === 'title' ? r.title : c === 'stage' ? r.stage : r.data[c]])) })),
      groups,
      totals: agg(rows),
    };
  }

  async listApprovals(): Promise<Approval[]> {
    return [];
  }

  async decideApproval(): Promise<Approval> {
    throw unsupported();
  }

  async listNotifications(unreadOnly = false) {
    return this.notifications.filter((n) => !unreadOnly || !n.read);
  }

  async markNotificationRead(id: string) {
    const n = this.notifications.find((x) => x.id === id);
    if (n) n.read = true;
  }

  async listItems(query: { q?: string; category?: string; lowOnly?: boolean } = {}) {
    return this.items.filter((i) => (!query.lowOnly || i.lowStock) && (!query.category || i.category === query.category)
      && (!query.q || i.name.toLowerCase().includes(query.q.toLowerCase())));
  }

  async getItem(id: string) {
    return this.findItem(id);
  }

  private findItem(id: string) {
    const i = this.items.find((x) => x.id === id);
    if (!i) throw new ApiError(404, 'NOT_FOUND', 'Item not found');
    return i;
  }

  async createItem(body: CreateItemRequest) {
    const id = this.id();
    const sku = body.sku?.trim() || `MAT-${id.toUpperCase()}`;
    if (this.items.some((i) => i.sku === sku)) {
      throw new ApiError(422, 'VALIDATION_FAILED', 'Validation failed', [{ path: 'sku', message: 'already exists' }]);
    }
    const item: Item = { id, sku, name: body.name, unit: body.unit, category: body.category ?? null,
      lowStockThreshold: body.lowStockThreshold ?? null, balance: 0, lowStock: false, data: body.data ?? {} };
    item.lowStock = item.lowStockThreshold !== null && item.balance <= item.lowStockThreshold;
    this.items.push(item);
    return item;
  }

  async createMovement(body: MovementRequest, idempotencyKey: string): Promise<MovementResult> {
    return this.applyMovement(body, idempotencyKey);
  }

  private applyMovement(body: MovementRequest, idempotencyKey: string): MovementResult {
    const previous = this.movementKeys.get(idempotencyKey);
    const item = this.findItem(body.itemId);
    if (previous) {
      const movement = previous.movement;
      const original = movement.type === 'COUNT' ? movement.balanceAfter : movement.type === 'ISSUE' ? -movement.quantity : movement.quantity;
      if (movement.type !== body.type || movement.itemId !== body.itemId || original !== body.quantity) {
        throw new ApiError(409, 'CONFLICT', 'This key was already used for a different movement');
      }
      return { movement, balance: item.balance };
    }
    const unit = this.config.units?.find((u) => u.code === item.unit);
    if (body.type === 'COUNT' && body.expectedBalance !== undefined && item.balance !== body.expectedBalance) {
      throw new ApiError(409, 'CONFLICT', 'Stock changed since this count was opened. Check the current balance and enter a fresh count.');
    }
    const decimals = stockDecimals(item.unit, unit?.decimals);
    if ((body.type === 'RECEIPT' || body.type === 'ISSUE') && body.quantity <= 0)
      throw new ApiError(422, 'VALIDATION_FAILED', 'Receipt and issue quantities must be positive');
    if (body.type === 'ADJUSTMENT' && body.quantity === 0)
      throw new ApiError(422, 'VALIDATION_FAILED', 'Adjustment must change stock');
    if (body.type === 'COUNT' && body.quantity < 0) throw new ApiError(422, 'VALIDATION_FAILED', 'Remaining stock must be zero or positive');
    if (!Number.isFinite(body.quantity) || Number(body.quantity.toFixed(decimals)) !== body.quantity) {
      throw new ApiError(422, 'VALIDATION_FAILED', 'Invalid stock quantity', [
        { path: 'quantity', message: `unit '${item.unit}' allows at most ${decimals} decimal places` },
      ]);
    }
    const delta = body.type === 'COUNT' ? Number((body.quantity - item.balance).toFixed(decimals)) : body.type === 'ISSUE' ? -body.quantity : body.quantity;
    if (item.balance + delta < 0 && !this.config.inventory?.allowNegativeStock) {
      throw new ApiError(422, 'INSUFFICIENT_STOCK', `Only ${item.balance} ${item.unit} in stock`);
    }
    item.balance = Number((item.balance + delta).toFixed(decimals));
    item.lowStock = item.lowStockThreshold !== null && item.balance <= item.lowStockThreshold;
    const movement: Movement = { id: this.id(), itemId: item.id, type: body.type, quantity: delta, balanceAfter: item.balance,
      reason: body.reason ?? null, recordId: body.recordId ?? null, createdBy: 'demo-owner', createdAt: new Date().toISOString() };
    this.movements.unshift(movement);
    const result = { movement, balance: item.balance };
    this.movementKeys.set(idempotencyKey, result);
    return result;
  }

  async listMovements(itemId?: string) {
    return this.movements.filter((m) => !itemId || m.itemId === itemId);
  }

  private version(): ConfigVersion {
    return { version: 1, status: 'ACTIVE', source: 'TEMPLATE', summary: 'Demo setup', baseVersion: null,
      createdBy: 'demo-owner', createdAt: new Date().toISOString(), decidedBy: 'demo-owner',
      decidedAt: new Date().toISOString(), config: this.config };
  }

  async listConfigVersions() {
    return [this.version()];
  }

  async getConfigVersion() {
    return this.version();
  }

  async getProposal(): Promise<Proposal> {
    return { proposal: this.version(), diff: [], warnings: [] };
  }

  async approveProposal(): Promise<ConfigVersion> {
    throw unsupported();
  }

  async rejectProposal(): Promise<ConfigVersion> {
    throw unsupported();
  }

  async restoreVersion(): Promise<Proposal> {
    throw unsupported();
  }

  async proposeTemplate(): Promise<Proposal> {
    throw unsupported();
  }

  async proposeWithAi(): Promise<Proposal> {
    throw unsupported();
  }

  async listTemplates(): Promise<TemplateSummary[]> {
    return [];
  }

  async listMembers(): Promise<Member[]> {
    return [{ userId: 'demo-owner', email: 'owner@demo.example', displayName: 'Demo owner', role: 'OWNER' }];
  }

  async addMember(): Promise<Member> {
    throw unsupported();
  }

  async getReferrals(): Promise<Referrals> {
    return { referralCode: 'DEMO', referredCount: 0, referred: [] };
  }
}
