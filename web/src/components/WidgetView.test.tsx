import { screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { BusinessConfig } from '../api/types';
import { renderWithI18n } from '../test/render';
import { WidgetView } from './WidgetView';

const config: BusinessConfig = {
  schemaVersion: 1,
  businessType: 'x',
  entities: [{ key: 'job', label: 'Job', pluralLabel: 'Jobs', fields: [
    { key: 'amount', label: 'Amount', type: 'money' },
    { key: 'hours', label: 'Hours', type: 'number' },
  ] }],
};

describe('WidgetView', () => {
  it('formats sums of money fields in INR and counts as numbers', () => {
    renderWithI18n(<>
      <WidgetView config={config} def={{ key: 'a', type: 'sum', label: 'Revenue', entity: 'job', field: 'amount' }}
        widget={{ key: 'a', type: 'sum', label: 'Revenue', value: 123456.5 }} />
      <WidgetView config={config} def={{ key: 'b', type: 'count', label: 'Open jobs', entity: 'job' }}
        widget={{ key: 'b', type: 'count', label: 'Open jobs', value: 7 }} />
    </>);
    expect(within(screen.getByRole('region', { name: 'Revenue' })).getByText('₹1,23,456.50')).toBeInTheDocument();
    expect(within(screen.getByRole('region', { name: 'Open jobs' })).getByText('7')).toBeInTheDocument();
  });

  it('renders grouped values and low-stock items', () => {
    renderWithI18n(<>
      <WidgetView config={config} widget={{ key: 'g', type: 'groupCount', label: 'By stage',
        groups: [{ key: 'new', label: 'New', value: 3 }, { key: 'done', label: 'Done', value: 1 }] }} />
      <WidgetView config={config} widget={{ key: 'l', type: 'lowStock', label: 'Low stock', items: [
        { id: '1', sku: 'S', name: 'Shampoo', unit: 'bottle', category: null, lowStockThreshold: 2, balance: 1, lowStock: true, data: {} }] }} />
    </>);
    const groups = screen.getByRole('region', { name: 'By stage' });
    expect(within(groups).getByText('New')).toBeInTheDocument();
    expect(within(groups).getByText('3')).toBeInTheDocument();
    expect(screen.getByText('Shampoo')).toBeInTheDocument();
  });
});
