import { render } from '@testing-library/react';
import type { ReactElement } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import type { BusinessConfig } from '../api/types';
import { AuthProvider } from '../auth/AuthContext';
import { DemoDataSource, type DemoSeed } from '../data/DemoDataSource';
import { I18nProvider, type Language } from '../i18n/I18nContext';
import { WorkspaceProvider } from '../workspace/WorkspaceContext';
import { WorkspaceRoutes } from '../workspace/WorkspaceRoutes';

export function renderWithI18n(ui: ReactElement, lang: Language = 'en') {
  return render(
    <I18nProvider initial={lang}>
      <MemoryRouter>{ui}</MemoryRouter>
    </I18nProvider>,
  );
}

/** Renders the real workspace UI for any configuration, backed by the in-memory data source. */
export function renderWorkspace(config: BusinessConfig, seed: DemoSeed = {}, path = '/w') {
  const ds = new DemoDataSource(config, 'Test business', seed);
  const utils = render(
    <I18nProvider initial="en">
      <AuthProvider>
        <MemoryRouter initialEntries={[path]}>
          <Routes>
            <Route path="/w/*" element={
              <WorkspaceProvider ds={ds} base="/w" demo>
                <WorkspaceRoutes />
              </WorkspaceProvider>
            } />
          </Routes>
        </MemoryRouter>
      </AuthProvider>
    </I18nProvider>,
  );
  return { ...utils, ds };
}
