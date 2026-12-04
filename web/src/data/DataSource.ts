import type {
  AddMemberRequest,
  Approval,
  AuditEvent,
  BusinessSummary,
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
  TemplateSummary,
  TransitionOption,
  TransitionResult,
  Workspace,
} from '../api/types';

/**
 * Everything the business workspace UI needs. The live app uses the HTTP implementation;
 * the /demo sandbox uses an in-memory implementation – the UI components are identical.
 */
export interface DataSource {
  listBusinesses(): Promise<BusinessSummary[]>;
  getWorkspace(): Promise<Workspace>;

  listRecords(entity: string, query?: RecordQuery): Promise<Page<RecordDto>>;
  getRecord(entity: string, id: string): Promise<RecordDto>;
  createRecord(entity: string, data: Record<string, unknown>, idempotencyKey?: string): Promise<RecordDto>;
  updateRecord(entity: string, id: string, data: Record<string, unknown>, version: number): Promise<RecordDto>;
  deleteRecord(entity: string, id: string): Promise<void>;
  getTransitions(entity: string, id: string): Promise<TransitionOption[]>;
  transition(entity: string, id: string, to: string, comment?: string, materials?: Record<string, number>): Promise<TransitionResult>;
  getHistory(entity: string, id: string): Promise<AuditEvent[]>;
  getRelated(entity: string, id: string): Promise<RelatedGroup[]>;

  getDashboard(key: string): Promise<DashboardData>;
  getReport(key: string): Promise<ReportData>;

  listApprovals(status?: string): Promise<Approval[]>;
  decideApproval(id: string, decision: 'approve' | 'reject', comment?: string): Promise<Approval>;
  listNotifications(unreadOnly?: boolean): Promise<NotificationDto[]>;
  markNotificationRead(id: string): Promise<void>;

  listItems(query?: ItemQuery): Promise<Item[]>;
  getItem(id: string): Promise<Item>;
  createItem(body: CreateItemRequest): Promise<Item>;
  createMovement(body: MovementRequest, idempotencyKey: string): Promise<MovementResult>;
  listMovements(itemId?: string): Promise<Movement[]>;

  listConfigVersions(): Promise<ConfigVersion[]>;
  getConfigVersion(version: number): Promise<ConfigVersion>;
  getProposal(version: number): Promise<Proposal>;
  approveProposal(version: number): Promise<ConfigVersion>;
  rejectProposal(version: number): Promise<ConfigVersion>;
  restoreVersion(version: number): Promise<Proposal>;
  proposeTemplate(templateKey: string): Promise<Proposal>;
  proposeWithAi(request: string): Promise<Proposal>;
  listTemplates(): Promise<TemplateSummary[]>;

  listMembers(): Promise<Member[]>;
  addMember(body: AddMemberRequest): Promise<Member>;
  getReferrals(): Promise<Referrals>;
}
