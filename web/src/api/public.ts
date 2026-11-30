import { apiRequest } from './client';
import type {
  AuthResponse,
  Business,
  BusinessSummary,
  MeResponse,
  OnboardingSuggestion,
  RegisterRequest,
  SupportAnswer,
  TemplateDetail,
  TemplateSummary,
} from './types';

/** Endpoints that are not scoped to a single business. */
export const publicApi = {
  listTemplates: () => apiRequest<TemplateSummary[]>('/templates', { auth: false }),
  getTemplate: (key: string) => apiRequest<TemplateDetail>(`/templates/${encodeURIComponent(key)}`, { auth: false }),
  register: (body: RegisterRequest) =>
    apiRequest<AuthResponse>('/auth/register', { method: 'POST', body, auth: false }),
  login: (email: string, password: string) =>
    apiRequest<AuthResponse>('/auth/login', { method: 'POST', body: { email, password }, auth: false }),
  me: () => apiRequest<MeResponse>('/auth/me'),
  listBusinesses: () => apiRequest<BusinessSummary[]>('/businesses'),
  createBusiness: (name: string, templateKey?: string) =>
    apiRequest<Business>('/businesses', { method: 'POST', body: { name, templateKey } }),
  suggestOnboarding: (description: string, language?: string) =>
    apiRequest<OnboardingSuggestion>('/ai/onboarding/suggest', {
      method: 'POST',
      body: { description, language },
      auth: false,
    }),
  askSupport: (question: string, language?: string) =>
    apiRequest<SupportAnswer>('/ai/support', { method: 'POST', body: { question, language }, auth: false }),
};
