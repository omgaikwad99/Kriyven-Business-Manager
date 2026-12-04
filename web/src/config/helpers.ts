import type {
  BusinessConfig,
  EntityDef,
  EntityPermission,
  FieldDef,
  InventoryPermission,
  ModuleKey,
  RecordDto,
  StageDef,
  WorkflowDef,
  WorkspacePermissions,
} from '../api/types';
import { formulaFields } from './formula';

export function findEntity(config: BusinessConfig, key: string | undefined): EntityDef | undefined {
  return key ? config.entities.find((e) => e.key === key) : undefined;
}

/** Prefill a child receipt from its configured parent rollup, including related parties or projects. */
export function receiptDefaults(parent: RecordDto, parentEntity: EntityDef, child: EntityDef, today: string) {
  const payment = parent.payment === undefined ? parentEntity.payment : parent.payment;
  const rollup = parentEntity.fields.find(f => f.key === payment?.received)?.rollup;
  if (!payment || !rollup?.field || rollup.entity !== child.key) return undefined;
  const data: Record<string, unknown> = { [rollup.via]: parent.id };
  const balance = Number(parent.data[payment.balance]);
  if (balance > 0) data[rollup.field] = balance;
  const date = child.fields.find(f => f.type === 'date');
  if (date) data[date.key] = today;
  for (const field of child.fields.filter(f => f.type === 'reference' && f.key !== rollup.via)) {
    const matches = parentEntity.fields.filter(f => f.type === 'reference' && f.target === field.target);
    const uniqueTarget = matches.length === 1 && child.fields.filter(f => f.type === 'reference' && f.target === field.target).length === 1;
    const shared = matches.find(f => f.key === field.key) ?? (uniqueTarget ? matches[0] : undefined);
    if (shared && parent.data[shared.key]) data[field.key] = parent.data[shared.key];
  }
  return { data, via: rollup.via };
}

export function findWorkflow(config: BusinessConfig, key: string | undefined): WorkflowDef | undefined {
  return key ? config.workflows?.find((w) => w.key === key) : undefined;
}

export function entityWorkflow(config: BusinessConfig, entityKey: string): WorkflowDef | undefined {
  return findWorkflow(config, findEntity(config, entityKey)?.workflow);
}

export function findStage(config: BusinessConfig, entityKey: string, stage: string | null | undefined): StageDef | undefined {
  if (!stage) return undefined;
  return entityWorkflow(config, entityKey)?.stages.find((s) => s.key === stage);
}

export function stageLabel(config: BusinessConfig, entityKey: string, stage: string | null | undefined): string {
  if (!stage) return '';
  return findStage(config, entityKey, stage)?.label ?? stage;
}

/** Modules default to "all" when a configuration omits the list. */
export function hasModule(config: BusinessConfig, module: ModuleKey): boolean {
  return !config.modules || config.modules.includes(module);
}

export function canEntity(perms: WorkspacePermissions, entity: string, action: EntityPermission): boolean {
  const list = perms.entities[entity] ?? perms.entities['*'] ?? [];
  return list.includes(action);
}

export function canInventory(perms: WorkspacePermissions, action: InventoryPermission): boolean {
  return perms.inventory?.includes(action) ?? false;
}

export function isReadOnlyField(field: FieldDef): boolean {
  return field.type === 'computed' || field.type === 'rollup';
}

export function findField(entity: EntityDef | undefined, key: string): FieldDef | undefined {
  return entity?.fields.find((f) => f.key === key);
}

/**
 * Whether a field holds an INR amount. Computed fields are money when their formula uses money
 * fields; sum-rollups are money when the rolled-up field is. Pure schema inspection.
 */
export function isMoneyField(config: BusinessConfig, entityKey: string, fieldKey: string, depth = 0): boolean {
  if (depth > 8) return false;
  const entity = findEntity(config, entityKey);
  const field = findField(entity, fieldKey);
  if (!field) return false;
  if (field.type === 'money') return true;
  if (field.type === 'computed' && field.formula) {
    return formulaFields(field.formula).some((k) => isMoneyField(config, entityKey, k, depth + 1));
  }
  if (field.type === 'rollup' && field.rollup?.fn === 'sum' && field.rollup.field) {
    return isMoneyField(config, field.rollup.entity, field.rollup.field, depth + 1);
  }
  return false;
}

const moneyFormatter = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
const numberFormatter = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 6 });

export function formatMoney(value: unknown): string {
  const n = typeof value === 'number' ? value : Number(value);
  if (value === null || value === undefined || value === '' || !Number.isFinite(n)) return '—';
  return moneyFormatter.format(n);
}

export function formatNumber(value: unknown): string {
  const n = typeof value === 'number' ? value : Number(value);
  if (value === null || value === undefined || value === '' || !Number.isFinite(n)) return '—';
  return numberFormatter.format(n);
}

export function formatDate(value: unknown): string {
  if (typeof value !== 'string' || !value) return '—';
  const isDateOnly = /^\d{4}-\d{2}-\d{2}$/.test(value);
  const d = new Date(isDateOnly ? `${value}T00:00:00` : value);
  if (Number.isNaN(d.getTime())) return value;
  return new Intl.DateTimeFormat('en-IN', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    ...(isDateOnly ? {} : { hour: '2-digit', minute: '2-digit', timeZone: 'Asia/Kolkata' }),
  }).format(d);
}

export function unitLabel(config: BusinessConfig, code: string | undefined | null): string {
  if (!code) return '';
  return config.units?.find((u) => u.code === code)?.label ?? code;
}

export function categoryLabel(config: BusinessConfig, code: string | undefined | null): string {
  if (!code) return '—';
  return config.categories?.find((c) => c.code === code)?.label ?? code;
}

export function optionLabel(field: FieldDef, value: unknown): string {
  return field.options?.find((o) => o.value === value)?.label ?? String(value);
}

/**
 * Plain-text rendering of a field value (references are rendered by a component that
 * resolves the linked record's title).
 */
export function formatFieldValue(
  config: BusinessConfig,
  entityKey: string,
  field: FieldDef,
  value: unknown,
  yesNo: { yes: string; no: string },
): string {
  if (value === null || value === undefined || value === '') return '—';
  switch (field.type) {
    case 'money':
      return formatMoney(value);
    case 'number': {
      const u = field.unit ? ` ${field.unit}` : '';
      return `${formatNumber(value)}${u}`;
    }
    case 'computed':
    case 'rollup':
      return isMoneyField(config, entityKey, field.key) ? formatMoney(value) : formatNumber(value);
    case 'date':
      return formatDate(value);
    case 'boolean':
      return value ? yesNo.yes : yesNo.no;
    case 'select':
      return optionLabel(field, value);
    case 'multiSelect':
      return Array.isArray(value) && value.length ? value.map((v) => optionLabel(field, v)).join(', ') : '—';
    default:
      return String(value);
  }
}

export function listFields(entity: EntityDef): FieldDef[] {
  return entity.fields.filter((f) => f.showInList && f.key !== entity.titleField);
}

export function recordTitle(record: Pick<RecordDto, 'title' | 'id'>): string {
  return record.title || record.id;
}
