import { apiRequest } from '../api/client';
import { publicApi } from '../api/public';
import type {
  AddMemberRequest,
  Approval,
  AuditEvent,
  ConfigVersion,
  CreateItemRequest,
  DashboardData,
  Item,
  ItemQuery,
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
  TransitionOption,
  TransitionResult,
  Workspace,
} from '../api/types';
import type { DataSource } from './DataSource';

const enc = encodeURIComponent;

/** DataSource backed by the Kriyven REST API (docs/api.md). */
export class ApiDataSource implements DataSource {
  private readonly base: string;

  constructor(readonly businessId: string) {
    this.base = `/businesses/${enc(businessId)}`;
  }

  private rec(entity: string, id?: string, suffix = ''): string {
    return `${this.base}/entities/${enc(entity)}/records${id ? `/${enc(id)}` : ''}${suffix}`;
  }

  listBusinesses = () => publicApi.listBusinesses();
  getWorkspace = () => apiRequest<Workspace>(`${this.base}/workspace`);

  listRecords(entity: string, query: RecordQuery = {}): Promise<Page<RecordDto>> {
    const q: Record<string, string | number | undefined> = {
      stage: query.stage,
      q: query.q,
      sort: query.sort,
      page: query.page,
      size: query.size,
    };
    for (const [k, v] of Object.entries(query.filters ?? {})) q[`f.${k}`] = v;
    return apiRequest(this.rec(entity), { query: q });
  }
  getRecord = (entity: string, id: string) => apiRequest<RecordDto>(this.rec(entity, id));
  createRecord(entity: string, data: Record<string, unknown>, idempotencyKey?: string) {
    return apiRequest<RecordDto>(this.rec(entity), {
      method: 'POST',
      body: { data },
      headers: idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : undefined,
      offline: `New ${entity}`,
    });
  }
  updateRecord = (entity: string, id: string, data: Record<string, unknown>, version: number) =>
    apiRequest<RecordDto>(this.rec(entity, id), { method: 'PATCH', body: { data, version } });
  deleteRecord = (entity: string, id: string) => apiRequest<void>(this.rec(entity, id), { method: 'DELETE' });
  getTransitions = (entity: string, id: string) =>
    apiRequest<TransitionOption[]>(this.rec(entity, id, '/transitions'));
  transition = (entity: string, id: string, to: string, comment?: string, materials?: Record<string, number>) =>
    apiRequest<TransitionResult>(this.rec(entity, id, '/transitions'), {
      method: 'POST',
      body: { to, comment: comment || undefined, materials },
    });
  getHistory = (entity: string, id: string) => apiRequest<AuditEvent[]>(this.rec(entity, id, '/history'));
  getRelated = (entity: string, id: string) => apiRequest<RelatedGroup[]>(this.rec(entity, id, '/related'));

  getDashboard = (key: string) => apiRequest<DashboardData>(`${this.base}/dashboards/${enc(key)}`);
  getReport = (key: string) => apiRequest<ReportData>(`${this.base}/reports/${enc(key)}`);

  listApprovals = (status = 'PENDING') =>
    apiRequest<Approval[]>(`${this.base}/approvals`, { query: { status } });
  decideApproval = (id: string, decision: 'approve' | 'reject', comment?: string) =>
    apiRequest<Approval>(`${this.base}/approvals/${enc(id)}/${decision}`, {
      method: 'POST',
      body: { comment: comment || undefined },
    });
  listNotifications = (unreadOnly = false) =>
    apiRequest<NotificationDto[]>(`${this.base}/notifications`, { query: { unreadOnly: unreadOnly || undefined } });
  markNotificationRead = (id: string) =>
    apiRequest<void>(`${this.base}/notifications/${enc(id)}/read`, { method: 'POST' });

  listItems = (query: ItemQuery = {}) =>
    apiRequest<Item[]>(`${this.base}/items`, {
      query: { q: query.q, category: query.category, lowOnly: query.lowOnly || undefined, barcode: query.barcode },
    });
  getItem = (id: string) => apiRequest<Item>(`${this.base}/items/${enc(id)}`);
  createItem = (body: CreateItemRequest) => apiRequest<Item>(`${this.base}/items`, { method: 'POST', body });
  createMovement = (body: MovementRequest, idempotencyKey: string) =>
    apiRequest<MovementResult>(`${this.base}/stock/movements`, {
      method: 'POST',
      body,
      headers: { 'Idempotency-Key': idempotencyKey },
      offline: `Stock ${body.type.toLowerCase()} ${body.quantity}`,
    });
  listMovements = (itemId?: string) =>
    apiRequest<Movement[]>(`${this.base}/stock/movements`, { query: { itemId } });

  listConfigVersions = () => apiRequest<ConfigVersion[]>(`${this.base}/config/versions`);
  getConfigVersion = (n: number) => apiRequest<ConfigVersion>(`${this.base}/config/versions/${n}`);
  getProposal = (n: number) => apiRequest<Proposal>(`${this.base}/config/proposals/${n}`);
  approveProposal = (n: number) =>
    apiRequest<ConfigVersion>(`${this.base}/config/proposals/${n}/approve`, { method: 'POST' });
  rejectProposal = (n: number) =>
    apiRequest<ConfigVersion>(`${this.base}/config/proposals/${n}/reject`, { method: 'POST' });
  restoreVersion = (n: number) =>
    apiRequest<Proposal>(`${this.base}/config/versions/${n}/restore`, { method: 'POST' });
  proposeTemplate = (templateKey: string) =>
    apiRequest<Proposal>(`${this.base}/config/template-proposals`, { method: 'POST', body: { templateKey } });
  proposeWithAi = (request: string) =>
    apiRequest<Proposal>(`${this.base}/ai/config-proposals`, { method: 'POST', body: { request } });
  listTemplates = () => publicApi.listTemplates();

  listMembers = () => apiRequest<Member[]>(`${this.base}/members`);
  addMember = (body: AddMemberRequest) => apiRequest<Member>(`${this.base}/members`, { method: 'POST', body });
  getReferrals = () => apiRequest<Referrals>(`${this.base}/referrals`);
}
