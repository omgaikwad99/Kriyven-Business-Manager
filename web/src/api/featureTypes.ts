/** DTOs for money, invoicing, purchases, payments, billing, assistant, voice and platform analytics (see docs/api.md). */

export type MoneyKind = 'INCOME' | 'EXPENSE' | 'PAYMENT_IN' | 'PAYMENT_OUT' | 'INVOICE' | 'BILL';
export type PaymentMode = 'cash' | 'upi' | 'bank' | 'card' | 'cheque' | 'online' | 'other';
export const PAYMENT_MODES: PaymentMode[] = ['cash', 'upi', 'bank', 'card', 'cheque', 'other'];
export const MANUAL_KINDS: MoneyKind[] = ['INCOME', 'EXPENSE', 'PAYMENT_IN', 'PAYMENT_OUT', 'BILL'];

export interface MoneyEntry {
  id: string;
  kind: MoneyKind;
  date: string;
  amount: number;
  partyRecordId: string | null;
  partyName: string | null;
  partyKey: string | null;
  recordId: string | null;
  invoiceId: string | null;
  purchaseReceiptId: string | null;
  category: string | null;
  mode: string | null;
  reference: string | null;
  notes: string | null;
  externalRef: string | null;
  voided: boolean;
  voidReason: string | null;
  createdBy: string;
  createdAt: string;
}

export interface MoneyEntryInput {
  kind: MoneyKind;
  date?: string;
  amount: number;
  partyRecordId?: string;
  partyName?: string;
  recordId?: string;
  invoiceId?: string;
  category?: string;
  mode?: string;
  reference?: string;
  notes?: string;
}

export interface PartyBalance {
  partyKey: string;
  partyRecordId: string | null;
  partyName: string;
  invoiced: number;
  received: number;
  billed: number;
  paid: number;
  receivable: number;
  payable: number;
}

export interface MoneySummary {
  from: string;
  to: string;
  cashIn: number;
  jobPaymentsIn: number;
  cashOut: number;
  net: number;
  income: number;
  expenses: number;
  invoiced: number;
  billed: number;
  expensesByCategory: Record<string, number>;
  incomeByCategory: Record<string, number>;
  totalReceivable: number;
  totalPayable: number;
}

export interface BusinessProfile {
  businessName?: string;
  legalName: string | null;
  gstin: string | null;
  address: string | null;
  stateCode: string | null;
  phone: string | null;
  email: string | null;
  upiId: string | null;
  invoicePrefix: string | null;
  invoiceTerms: string | null;
}

export interface InvoiceBuyer {
  partyRecordId?: string | null;
  name: string;
  gstin?: string | null;
  address?: string | null;
  phone?: string | null;
  email?: string | null;
  stateCode?: string | null;
}

export interface InvoiceLineInput {
  itemId?: string;
  description?: string;
  hsnSac?: string;
  quantity: number;
  unit?: string;
  unitPrice: number;
  discount?: number;
  gstRate?: number;
}

export interface InvoiceInput {
  buyer: InvoiceBuyer;
  invoiceDate?: string;
  dueDate?: string;
  recordId?: string;
  notes?: string;
  deductStock?: boolean;
  lines: InvoiceLineInput[];
}

export interface InvoiceLine {
  lineNo: number;
  itemId: string | null;
  description: string;
  hsnSac: string | null;
  quantity: number;
  unit: string | null;
  unitPrice: number;
  discount: number;
  taxableValue: number;
  gstRate: number;
  cgst: number;
  sgst: number;
  igst: number;
  lineTotal: number;
}

export interface Invoice {
  id: string;
  number: string;
  title: 'Tax Invoice' | 'Bill of Supply';
  status: 'ISSUED' | 'CANCELLED';
  invoiceDate: string;
  dueDate: string | null;
  seller: BusinessProfile;
  buyer: InvoiceBuyer;
  placeOfSupply: string | null;
  intraState: boolean;
  lines: InvoiceLine[];
  taxableTotal: number;
  cgstTotal: number;
  sgstTotal: number;
  igstTotal: number;
  roundOff: number;
  grandTotal: number;
  amountInWords: string;
  paid: number;
  balanceDue: number;
  notes: string | null;
  publicUrl: string;
  paymentLinkUrl: string | null;
  recordId: string | null;
  createdAt: string;
  cancelledAt: string | null;
}

export interface InvoiceSummary {
  id: string;
  number: string;
  status: 'ISSUED' | 'CANCELLED';
  invoiceDate: string;
  dueDate: string | null;
  buyerName: string;
  grandTotal: number;
  paid: number;
  balanceDue: number;
}

export interface DocumentMeta {
  id: string;
  kind: string;
  fileName: string;
  contentType: string;
  sizeBytes: number;
  sha256: string;
  createdAt: string;
  duplicate: boolean;
}

export interface DraftLine {
  description: string;
  quantity: number | null;
  unit: string | null;
  unitPrice: number | null;
  lineTotal: number | null;
  itemId: string | null;
  itemName: string | null;
  itemSku: string | null;
  itemUnit: string | null;
  match: 'sku' | 'name' | 'similar' | 'none';
}

export interface PurchaseDraft {
  id: string;
  status: 'DRAFT' | 'CONFIRMED' | 'DISCARDED';
  documentId: string | null;
  provider: string;
  supplierName: string | null;
  supplierGstin: string | null;
  partyRecordId: string | null;
  invoiceNumber: string | null;
  invoiceDate: string | null;
  total: number | null;
  linesTotal: number;
  lines: DraftLine[];
  uncertain: string[];
  warnings: string[];
  note: string | null;
  resultId: string | null;
  createdAt: string;
}

export interface ConfirmLine {
  itemId?: string;
  newItem?: { sku?: string; name: string; unit: string; category?: string };
  description?: string;
  quantity: number;
  unitPrice?: number;
}

export interface ConfirmPurchase {
  supplierName: string;
  supplierGstin?: string;
  partyRecordId?: string;
  invoiceNumber?: string;
  invoiceDate?: string;
  total?: number;
  lines: ConfirmLine[];
  paidAmount?: number;
  paymentMode?: string;
}

export interface PurchaseReceipt {
  id: string;
  supplierName: string;
  supplierGstin: string | null;
  invoiceNumber: string | null;
  invoiceDate: string | null;
  total: number;
  documentId: string | null;
  lines: { lineNo: number; itemId: string; itemName: string; description: string | null; quantity: number;
    unitPrice: number | null; lineTotal: number | null }[];
  billRecorded: boolean;
  createdAt: string;
}

export interface PaymentStatus {
  provider: 'mock' | 'razorpay';
  connected: boolean;
  keyId: string | null;
  webhookUrl: string | null;
}

export interface Plan {
  key: string;
  name: string;
  priceInr: number;
  maxUsers: number;
  maxRecordsPerMonth: number | null;
}

export interface BillingView {
  planKey: string;
  planName: string;
  status: 'ACTIVE' | 'PENDING' | 'PAST_DUE' | 'CANCELLED';
  pendingPlanKey: string | null;
  currentPeriodEnd: string | null;
  usage: { members: number; recordsThisMonth: number };
  limits: Plan;
  plans: Plan[];
  provider: 'mock' | 'razorpay';
}

export interface AssistantAnswer {
  answer: string;
  facts: string[];
  toolsUsed: string[];
  provider: string;
}

export interface VoiceDraft {
  transcript: string;
  type: 'stockMovement' | 'moneyEntry' | 'record' | 'unknown';
  movementType: 'RECEIPT' | 'ISSUE' | null;
  itemId: string | null;
  itemName: string | null;
  quantity: number | null;
  unit: string | null;
  kind: MoneyKind | null;
  amount: number | null;
  partyRecordId: string | null;
  partyName: string | null;
  category: string | null;
  mode: string | null;
  notes: string | null;
  entity: string | null;
  title: string | null;
  warnings: string[];
  provider: string;
}

export interface MessageLog {
  id: string;
  channel: 'EMAIL' | 'SMS' | 'WHATSAPP';
  recipient: string;
  subject: string | null;
  status: 'QUEUED' | 'SENT' | 'FAILED';
  provider: string | null;
  attempts: number;
  lastError: string | null;
  createdAt: string;
  sentAt: string | null;
}

export interface PlatformAnalytics {
  users: number;
  verifiedUsers: number;
  businesses: number;
  dailyActiveUsers: number;
  weeklyActiveUsers: number;
  monthlyActiveUsers: number;
  activeBusinesses30d: number;
  signupsByWeek: { weekStart: string; count: number }[];
  activationPercent: number;
  activationDefinition: string;
  cohorts: { weekStart: string; size: number; retainedPercent: number[] }[];
  churnPercent30d: number;
  businessesByType: Record<string, number>;
  plans: Record<string, number>;
  monthlyRecurringRevenue: number;
  referredBusinesses: number;
  referringBusinesses: number;
  generatedAt: string;
}
