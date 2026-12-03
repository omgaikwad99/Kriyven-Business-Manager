import { useMemo } from 'react';
import { BrowserRouter, Route, Routes } from 'react-router-dom';
import { AuthProvider } from './auth/AuthContext';
import { DemoDataSource } from './data/DemoDataSource';
import { DEMO_BUSINESS_NAME, DEMO_CONFIG, DEMO_SEED } from './demo/demoBusiness';
import {
  ForgotPasswordPage,
  MockCheckoutPage,
  MockPayPage,
  PlatformPage,
  PublicInvoicePage,
  ResetPasswordPage,
  VerifyEmailPage,
} from './features/AccountPages';
import { I18nProvider, useI18n } from './i18n/I18nContext';
import { BusinessesPage, LiveWorkspace } from './pages/AppPages';
import { LoginPage, SignupPage } from './pages/AuthPages';
import { LandingPage } from './pages/LandingPage';
import { TutorialsPage } from './pages/TutorialsPage';
import { WorkspaceProvider } from './workspace/WorkspaceContext';
import { WorkspaceRoutes } from './workspace/WorkspaceRoutes';

function DemoWorkspace() {
  const ds = useMemo(() => new DemoDataSource(DEMO_CONFIG, DEMO_BUSINESS_NAME, DEMO_SEED), []);
  return (
    <WorkspaceProvider ds={ds} base="/demo" demo>
      <WorkspaceRoutes />
    </WorkspaceProvider>
  );
}

function NotFound() {
  const { t } = useI18n();
  return (
    <main className="page narrow">
      <h1>{t('app.notFound')}</h1>
      <a href="/">{t('app.home')}</a>
    </main>
  );
}

export function AppRoutes() {
  return (
    <Routes>
      <Route path="/" element={<LandingPage />} />
      <Route path="/demo/*" element={<DemoWorkspace />} />
      <Route path="/signup" element={<SignupPage />} />
      <Route path="/login" element={<LoginPage />} />
      <Route path="/tutorials" element={<TutorialsPage />} />
      <Route path="/forgot-password" element={<ForgotPasswordPage />} />
      <Route path="/reset-password" element={<ResetPasswordPage />} />
      <Route path="/verify-email" element={<VerifyEmailPage />} />
      <Route path="/i/:token" element={<PublicInvoicePage />} />
      <Route path="/pay/mock/:linkId" element={<MockPayPage />} />
      <Route path="/billing/mock-checkout/:subscriptionId" element={<MockCheckoutPage />} />
      <Route path="/platform" element={<PlatformPage />} />
      <Route path="/app" element={<BusinessesPage />} />
      <Route path="/app/businesses" element={<BusinessesPage autoOpenSingle={false} />} />
      <Route path="/app/:businessId/*" element={<LiveWorkspace />} />
      <Route path="*" element={<NotFound />} />
    </Routes>
  );
}

export default function App() {
  return (
    <I18nProvider>
      <AuthProvider>
        <BrowserRouter>
          <AppRoutes />
        </BrowserRouter>
      </AuthProvider>
    </I18nProvider>
  );
}
