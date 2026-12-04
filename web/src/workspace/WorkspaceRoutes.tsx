import { Route, Routes } from 'react-router-dom';
import { AssistantPage } from '../features/AssistantPage';
import { InvoiceDetailPage, InvoicesPage, NewInvoicePage } from '../features/InvoicesPage';
import { MoneyPage } from '../features/MoneyPage';
import { ScanBillPage } from '../features/ScanBillPage';
import { DeliveryPage } from './DeliveryMaterials';
import { DashboardPage } from './DashboardPage';
import { ApprovalsPage, NotificationsPage } from './InboxPages';
import { InventoryPage } from './InventoryPage';
import { EntityListPage, RecordNewPage, RecordPage } from './RecordPages';
import { ReportsPage } from './ReportsPage';
import { SettingsPage } from './SettingsPage';
import { WorkspaceHome, WorkspaceLayout } from './WorkspaceLayout';

/** The same routes serve the live app (/app/:id) and the demo sandbox (/demo). */
export function WorkspaceRoutes() {
  return (
    <Routes>
      <Route element={<WorkspaceLayout />}>
        <Route index element={<WorkspaceHome />} />
        <Route path="dashboards/:key" element={<DashboardPage />} />
        <Route path="e/:entity" element={<EntityListPage />} />
        <Route path="e/:entity/new" element={<RecordNewPage />} />
        <Route path="e/:entity/:id" element={<RecordPage />} />
        <Route path="approvals" element={<ApprovalsPage />} />
        <Route path="notifications" element={<NotificationsPage />} />
        <Route path="reports" element={<ReportsPage />} />
        <Route path="reports/:key" element={<ReportsPage />} />
        <Route path="inventory/delivery/:entity/:id/:to" element={<DeliveryPage />} />
        <Route path="inventory/delivery/:id" element={<DeliveryPage />} />
        <Route path="inventory" element={<InventoryPage />} />
        <Route path="purchases" element={<ScanBillPage />} />
        <Route path="money" element={<MoneyPage />} />
        <Route path="invoices" element={<InvoicesPage />} />
        <Route path="invoices/new" element={<NewInvoicePage />} />
        <Route path="invoices/:id" element={<InvoiceDetailPage />} />
        <Route path="assistant" element={<AssistantPage />} />
        <Route path="settings" element={<SettingsPage />} />
        <Route path="*" element={<WorkspaceHome />} />
      </Route>
    </Routes>
  );
}
