// Types mirroring docs/api.md and docs/configuration-schema.md (v1 contract).

export type FieldType =
  | 'text'
  | 'longText'
  | 'email'
  | 'phone'
  | 'number'
  | 'money'
  | 'date'
  | 'boolean'
  | 'select'
  | 'multiSelect'
  | 'reference'
  | 'computed'
  | 'rollup';

export const FIELD_TYPES: readonly FieldType[] = [
  'text', 'longText', 'email', 'phone', 'number', 'money', 'date', 'boolean',
  'select', 'multiSelect', 'reference', 'computed', 'rollup',
];

export interface FieldOption {
  value: string;
  label: string;
}

export interface RollupDef {
  entity: string;
  via: string;
  field?: string;
  fn: 'sum' | 'count';
}

export interface FieldDef {
  key: string;
  label: string;
  type: FieldType;
  required?: boolean;
  helpText?: string;
  restricted?: boolean;
  showInList?: boolean;
  defaultValue?: unknown;
  maxLength?: number;
  min?: number;
  max?: number;
  unit?: string;
  options?: FieldOption[];
  target?: string;
  formula?: string;
  rollup?: RollupDef;
}

export interface PaymentDef {
  total: string;
  received: string;
  balance: string;
  outgoing?: boolean;
}

export interface EntityDef {
  payment?: PaymentDef;
  key: string;
  label: string;
  pluralLabel: string;
  titleField?: string;
  workflow?: string;
  fields: FieldDef[];
}

export interface StageDef {
  action?: 'deliver' | 'settle' | 'none';
  key: string;
  label: string;
  terminal?: boolean;
}

export interface TransitionDef {
  from: string;
  to: string;
  label?: string;
  roles?: string[];
  requiredFields?: string[];
  approval?: { approverRoles: string[] } | null;
}

export interface WorkflowDef {
  key: string;
  label: string;
  initialStage: string;
  stages: StageDef[];
  transitions: TransitionDef[];
}

export type FilterOp = 'eq' | 'neq' | 'gt' | 'gte' | 'lt' | 'lte' | 'empty' | 'notEmpty' | 'in';

export interface FilterDef {
  field: string;
  op: FilterOp;
  value?: unknown;
}

export type WidgetType = 'count' | 'sum' | 'avg' | 'groupCount' | 'groupSum' | 'recent' | 'lowStock';

export interface WidgetDef {
  key: string;
  type: WidgetType;
  label: string;
  entity?: string;
  field?: string;
  groupBy?: string;
  limit?: number;
  filters?: FilterDef[];
}

export interface DashboardDef {
  key: string;
  label: string;
  widgets: WidgetDef[];
}

export type AggregateFn = 'sum' | 'avg' | 'count' | 'min' | 'max';

export interface ReportDef {
  key: string;
  label: string;
  entity: string;
  columns: string[];
  filters?: FilterDef[];
  groupBy?: string;
  aggregates?: { field: string; fn: AggregateFn }[];
}

export interface AutomationDef {
  key: string;
  label: string;
  trigger: { type: 'recordCreated' | 'recordUpdated' | 'stageChanged' | 'stockLow'; entity?: string; toStage?: string };
  conditions?: FilterDef[];
  actions: (
    | { type: 'notify'; roles: string[]; message: string; channels?: MessageChannel[] }
    | { type: 'setField'; field: string; value: unknown }
    | { type: 'sendMessage'; channel: MessageChannel; to: string; message: string }
  )[];
}

export type MessageChannel = 'email' | 'sms' | 'whatsapp';
export type EntityPermission = 'read' | 'create' | 'update' | 'delete' | 'transition';
export type InventoryPermission = 'read' | 'move' | 'manage';
export type MoneyPermission = 'read' | 'record' | 'invoice';

export interface RoleDef {
  key: string;
  label: string;
  permissions: Record<string, EntityPermission[]>;
  inventory?: InventoryPermission[];
  money?: MoneyPermission[];
  viewRestricted?: boolean;
}

export interface UnitDef {
  code: string;
  label: string;
  decimals?: number;
}

export interface CategoryDef {
  code: string;
  label: string;
  parent?: string | null;
}

export type ModuleKey = 'records' | 'inventory' | 'money' | 'approvals' | 'automations' | 'dashboards' | 'reports';

export const TERMINOLOGY_KEYS = [
  'item', 'items', 'stock', 'unit', 'category', 'categories', 'dashboard', 'approvals',
  'notifications', 'reports', 'settings', 'customer', 'customers', 'supplier', 'suppliers',
] as const;
export type TermKey = (typeof TERMINOLOGY_KEYS)[number];

export interface BusinessConfig {
  schemaVersion: number;
  businessType: string;
  businessLabel?: string;
  modules?: ModuleKey[];
  terminology?: Partial<Record<TermKey, string>>;
  units?: UnitDef[];
  categories?: CategoryDef[];
  roles?: RoleDef[];
  entities: EntityDef[];
  workflows?: WorkflowDef[];
  automations?: AutomationDef[];
  dashboards?: DashboardDef[];
  reports?: ReportDef[];
  inventory?: { allowNegativeStock?: boolean; itemFields?: FieldDef[] };
  money?: { partyEntities?: string[]; expenseCategories?: CategoryDef[]; incomeCategories?: CategoryDef[] };
}

// ---- API payloads ----

export interface ProblemFieldError {
  path: string;
  message: string;
}

export interface Problem {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  code?: string;
  errors?: ProblemFieldError[];
}

export interface User {
  id: string;
  email: string;
  displayName: string;
  emailVerified?: boolean;
  phone?: string | null;
  platformAdmin?: boolean;
}

export type Role = 'OWNER' | string;

export interface Membership {
  businessId: string;
  businessName: string;
  businessType: string;
  role: Role;
}

export interface BusinessSummary {
  id: string;
  name: string;
  businessType: string;
  role: Role;
}

export interface Business {
  id: string;
  name: string;
  businessType: string;
  currency?: string;
  timezone?: string;
  referralCode?: string;
}

export interface AuthResponse {
  token: string;
  user: User;
  business?: Business;
}

export interface RegisterRequest {
  email: string;
  password: string;
  displayName: string;
  businessName: string;
  templateKey?: string;
  config?: BusinessConfig;
  referralCode?: string;
}

export interface MeResponse {
  user: User;
  memberships: Membership[];
}

export interface TemplateSummary {
  key: string;
  name: string;
  description: string;
  industry: string;
  entityLabels: string[];
}

export interface TemplateDetail {
  key: string;
  name: string;
  description: string;
  industry: string;
  config: BusinessConfig;
}

export interface WorkspacePermissions {
  entities: Record<string, EntityPermission[]>;
  inventory: InventoryPermission[];
  money?: MoneyPermission[];
  canManageConfig: boolean;
  canViewRestricted: boolean;
  canManageMembers: boolean;
}

export interface Workspace {
  business: Business;
  role: Role;
  configVersion: number;
  config: BusinessConfig;
  permissions: WorkspacePermissions;
}

export interface Member {
  userId: string;
  email: string;
  displayName: string;
  role: Role;
}

export interface AddMemberRequest {
  email: string;
  displayName: string;
  password: string;
  role: Role;
}

export interface Referrals {
  referralCode: string;
  referredCount: number;
  referred: { businessName: string; createdAt: string }[];
}

export type ConfigStatus = 'PROPOSED' | 'ACTIVE' | 'SUPERSEDED' | 'REJECTED';
export type ConfigSource = 'TEMPLATE' | 'MANUAL' | 'AI' | 'RESTORE' | 'ONBOARDING';

export interface ConfigVersion {
  version: number;
  status: ConfigStatus;
  source: ConfigSource;
  summary: string;
  baseVersion: number | null;
  createdBy: string;
  createdAt: string;
  decidedBy: string | null;
  decidedAt: string | null;
  config?: BusinessConfig;
}

export interface ConfigDiffEntry {
  path: string;
  change: 'added' | 'removed' | 'changed' | 'reordered';
  before?: unknown;
  after?: unknown;
}

export interface Proposal {
  proposal: ConfigVersion;
  diff: ConfigDiffEntry[];
  warnings: string[];
}

export interface RecordDto {
  payment?: PaymentDef | null;
  canRecordPayment?: boolean;
  id: string;
  entity: string;
  title: string;
  stage: string | null;
  data: Record<string, unknown>;
  pendingApproval: { id: string; toStage: string } | null;
  version: number;
  createdAt: string;
  updatedAt: string;
  createdBy: string;
}

export interface Page<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}

export interface RecordQuery {
  stage?: string;
  q?: string;
  sort?: string;
  page?: number;
  size?: number;
  filters?: Record<string, string>;
}

export interface TransitionOption {
  paymentRequired?: boolean;
  reviewMaterials?: boolean;
  to: string;
  label: string;
  requiresApproval: boolean;
  allowed: boolean;
  missingFields: string[];
}

export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED';

export interface Approval {
  id: string;
  recordId: string;
  entity: string;
  recordTitle: string;
  fromStage: string;
  toStage: string;
  status: ApprovalStatus;
  requestedBy: string;
  requestedAt: string;
  decidedBy: string | null;
  decidedAt: string | null;
  comment: string | null;
  decisionComment?: string | null;
}

export interface TransitionResult {
  record: RecordDto;
  approval: Approval | null;
}

/**
 * The contract does not define AuditEvent; these are the fields the UI understands.
 * Unknown shapes are rendered defensively.
 */
export interface AuditEvent {
  id?: string;
  action?: string;
  type?: string;
  actor?: string;
  actorName?: string;
  userId?: string;
  createdAt?: string;
  at?: string;
  summary?: string;
  comment?: string | null;
  details?: Record<string, unknown> | null;
}

export interface RelatedGroup {
  entity: string;
  via: string;
  records: RecordDto[];
}

export interface NotificationDto {
  id: string;
  message: string;
  recordId: string | null;
  entity: string | null;
  createdAt: string;
  read: boolean;
}

export interface Item {
  id: string;
  sku: string;
  name: string;
  unit: string;
  category: string | null;
  lowStockThreshold: number | null;
  balance: number;
  lowStock: boolean;
  data: Record<string, unknown>;
  barcode?: string | null;
}

export interface ItemQuery {
  q?: string;
  category?: string;
  lowOnly?: boolean;
  barcode?: string;
}

export interface CreateItemRequest {
  sku?: string;
  name: string;
  unit: string;
  category?: string;
  lowStockThreshold?: number;
  barcode?: string;
  data?: Record<string, unknown>;
}

export type MovementType = 'RECEIPT' | 'ISSUE' | 'ADJUSTMENT' | 'COUNT';

export interface MovementRequest {
  expectedBalance?: number;
  itemId: string;
  type: MovementType;
  quantity: number;
  reason?: string;
  recordId?: string;
}

export interface Movement {
  id: string;
  itemId: string;
  type: MovementType;
  quantity: number;
  balanceAfter?: number;
  reason: string | null;
  recordId: string | null;
  createdBy: string;
  createdAt: string;
}

export interface MovementResult {
  movement: Movement;
  balance: number;
}

export interface WidgetData {
  key: string;
  type: WidgetType;
  label: string;
  value?: number | null;
  groups?: { key: string; label: string; value: number }[];
  records?: RecordDto[];
  items?: Item[];
}

export interface DashboardData {
  key: string;
  label: string;
  widgets: WidgetData[];
}

export interface ReportColumn {
  key: string;
  label: string;
  type: string;
}

export interface ReportData {
  key: string;
  label: string;
  columns: ReportColumn[];
  rows: Record<string, unknown>[];
  groups: { key: string; label: string; count: number; aggregates: Record<string, number | null> }[];
  totals: Record<string, number | null>;
  truncated?: boolean;
}

export interface OnboardingSuggestion {
  templateKey: string | null;
  rationale: string;
  config: BusinessConfig;
  provider: string;
}

export interface SupportAnswer {
  answer: string;
  sources: string[];
  provider: string;
}
