import { apiRequest, apiUpload } from './client';
import type {
  AssistantAnswer,
  BillingView,
  BusinessProfile,
  ConfirmPurchase,
  DocumentMeta,
  Invoice,
  InvoiceInput,
  InvoiceSummary,
  MessageLog,
  MoneyEntry,
  MoneyEntryInput,
  MoneySummary,
  PartyBalance,
  PaymentStatus,
  Plan,
  PlatformAnalytics,
  PurchaseDraft,
  PurchaseReceipt,
  VoiceDraft,
} from './featureTypes';
import type { MeResponse } from './types';

const enc = encodeURIComponent;

/** Business-scoped endpoints for money, invoices, purchases, payments, billing, assistant and voice. */
export function featureApi(businessId: string) {
  const b = `/businesses/${enc(businessId)}`;
  return {
    uploadDocument: (blob: Blob, fileName: string, kind = 'receipt', queueWhenOffline = false) =>
      apiUpload<DocumentMeta>(`${b}/documents`, { part: 'file', blob, fileName }, { kind },
        queueWhenOffline ? `Upload ${fileName}` : undefined),
    documentUrl: (id: string) => `/api${b}/documents/${enc(id)}/content`,

    createPurchaseDraft: (documentId?: string) =>
      apiRequest<PurchaseDraft>(`${b}/purchases/drafts`, { method: 'POST', body: { documentId } }),
    purchaseDrafts: () => apiRequest<PurchaseDraft[]>(`${b}/purchases/drafts`),
    purchaseDraft: (id: string) => apiRequest<PurchaseDraft>(`${b}/purchases/drafts/${enc(id)}`),
    discardDraft: (id: string) => apiRequest<PurchaseDraft>(`${b}/purchases/drafts/${enc(id)}/discard`, { method: 'POST' }),
    confirmDraft: (id: string, body: ConfirmPurchase) =>
      apiRequest<PurchaseReceipt>(`${b}/purchases/drafts/${enc(id)}/confirm`, { method: 'POST', body }),
    purchases: () => apiRequest<PurchaseReceipt[]>(`${b}/purchases`),

    moneyEntries: (query: { from?: string; to?: string; kind?: string; party?: string; recordId?: string } = {}) =>
      apiRequest<MoneyEntry[]>(`${b}/money/entries`, { query }),
    createMoneyEntry: (body: MoneyEntryInput, idempotencyKey: string) =>
      apiRequest<MoneyEntry>(`${b}/money/entries`, {
        method: 'POST',
        body,
        headers: { 'Idempotency-Key': idempotencyKey },
        offline: `${body.kind} ₹${body.amount}`,
      }),
    voidMoneyEntry: (id: string, reason: string) =>
      apiRequest<MoneyEntry>(`${b}/money/entries/${enc(id)}/void`, { method: 'POST', body: { reason } }),
    parties: () => apiRequest<PartyBalance[]>(`${b}/money/parties`),
    moneySummary: (from?: string, to?: string) => apiRequest<MoneySummary>(`${b}/money/summary`, { query: { from, to } }),

    profile: () => apiRequest<BusinessProfile>(`${b}/profile`),
    saveProfile: (body: Partial<BusinessProfile>) => apiRequest<BusinessProfile>(`${b}/profile`, { method: 'PUT', body }),
    invoices: (status?: string, q?: string) => apiRequest<InvoiceSummary[]>(`${b}/invoices`, { query: { status, q } }),
    invoice: (id: string) => apiRequest<Invoice>(`${b}/invoices/${enc(id)}`),
    createInvoice: (body: InvoiceInput, idempotencyKey: string) =>
      apiRequest<Invoice>(`${b}/invoices`, { method: 'POST', body, headers: { 'Idempotency-Key': idempotencyKey } }),
    cancelInvoice: (id: string, reason: string) =>
      apiRequest<Invoice>(`${b}/invoices/${enc(id)}/cancel`, { method: 'POST', body: { reason } }),
    sendInvoice: (id: string, channels: string[], phone?: string, email?: string) =>
      apiRequest<{ queued: string[]; skipped: string[] }>(`${b}/invoices/${enc(id)}/send`, {
        method: 'POST',
        body: { channels, phone: phone || undefined, email: email || undefined },
      }),
    paymentLink: (id: string) =>
      apiRequest<{ url: string; provider: string }>(`${b}/invoices/${enc(id)}/payment-link`, { method: 'POST' }),

    paymentStatus: () => apiRequest<PaymentStatus>(`${b}/payments/status`),
    connectRazorpay: (keyId: string, keySecret: string, webhookSecret: string) =>
      apiRequest<PaymentStatus>(`${b}/payments/razorpay`, { method: 'PUT', body: { keyId, keySecret, webhookSecret } }),
    disconnectRazorpay: () => apiRequest<PaymentStatus>(`${b}/payments/razorpay`, { method: 'DELETE' }),

    billing: () => apiRequest<BillingView>(`${b}/billing`),
    checkout: (planKey: string) =>
      apiRequest<{ checkoutUrl: string; subscriptionId: string }>(`${b}/billing/checkout`, { method: 'POST', body: { planKey } }),
    mockCompleteCheckout: (subscriptionId: string) =>
      apiRequest<BillingView>(`${b}/billing/mock-complete`, { method: 'POST', body: { subscriptionId } }),
    cancelSubscription: () => apiRequest<BillingView>(`${b}/billing/cancel`, { method: 'POST' }),

    ask: (question: string, language: string) =>
      apiRequest<AssistantAnswer>(`${b}/ai/assistant`, { method: 'POST', body: { question, language } }),
    voiceText: (text: string, language: string) =>
      apiRequest<VoiceDraft>(`${b}/ai/voice`, { method: 'POST', body: { text, language } }),
    voiceAudio: (blob: Blob, language: string) =>
      apiUpload<VoiceDraft>(`${b}/ai/voice`, { part: 'audio', blob, fileName: 'voice.webm' }, { language }),

    messages: () => apiRequest<MessageLog[]>(`${b}/messages`),
  };
}

export type FeatureApi = ReturnType<typeof featureApi>;

/** Account and public endpoints used by the new pages. */
export const accountApi = {
  requestPasswordReset: (email: string) =>
    apiRequest<void>('/auth/password-reset/request', { method: 'POST', body: { email }, auth: false }),
  confirmPasswordReset: (token: string, password: string) =>
    apiRequest<void>('/auth/password-reset/confirm', { method: 'POST', body: { token, password }, auth: false }),
  requestVerification: () => apiRequest<void>('/auth/verify-email/request', { method: 'POST' }),
  confirmVerification: (token: string) =>
    apiRequest<void>('/auth/verify-email/confirm', { method: 'POST', body: { token }, auth: false }),
  updateMe: (body: { displayName?: string; phone?: string }) =>
    apiRequest<MeResponse>('/auth/me', { method: 'PATCH', body }),
  plans: () => apiRequest<Plan[]>('/public/plans', { auth: false }),
  publicInvoice: (token: string) => apiRequest<Invoice>(`/public/invoices/${enc(token)}`, { auth: false }),
  mockPayment: (linkId: string) =>
    apiRequest<{ invoiceNumber: string; businessName: string; amountDue: number; status: string }>(
      `/public/mock-payments/${enc(linkId)}`,
      { auth: false },
    ),
  payMock: (linkId: string) =>
    apiRequest<{ status: string; amount: number }>(`/public/mock-payments/${enc(linkId)}/pay`, { method: 'POST', auth: false }),
  platformAnalytics: () => apiRequest<PlatformAnalytics>('/platform/analytics'),
};
