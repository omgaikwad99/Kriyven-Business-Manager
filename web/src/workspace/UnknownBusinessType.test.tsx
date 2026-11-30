import { fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { BusinessConfig } from '../api/types';
import { renderWorkspace } from '../test/render';

/**
 * The UI has no code for any industry. This configuration describes a business type that exists nowhere in
 * the codebase; the same components must render and operate it.
 */
const BEEKEEPING: BusinessConfig = {
  schemaVersion: 1,
  businessType: 'beekeepingCooperative',
  modules: ['records', 'dashboards', 'reports', 'inventory'],
  terminology: { items: 'Jars & supplies', customers: 'Members' },
  units: [{ code: 'jar', label: 'Jar', decimals: 0 }],
  entities: [
    { key: 'hive', label: 'Hive', pluralLabel: 'Hives', titleField: 'code', workflow: 'hiveFlow', fields: [
      { key: 'code', label: 'Hive code', type: 'text', required: true, showInList: true },
      { key: 'location', label: 'Apiary', type: 'select', showInList: true,
        options: [{ value: 'north', label: 'North meadow' }, { value: 'river', label: 'Riverside' }] },
      { key: 'harvested', label: 'Honey harvested (kg)', type: 'rollup', rollup: { entity: 'harvest', via: 'hive', field: 'kg', fn: 'sum' } },
    ] },
    { key: 'harvest', label: 'Honey harvest', pluralLabel: 'Honey harvests', titleField: 'batch', fields: [
      { key: 'batch', label: 'Batch', type: 'text', required: true, showInList: true },
      { key: 'hive', label: 'Hive', type: 'reference', target: 'hive', required: true },
      { key: 'kg', label: 'Kilograms', type: 'number', min: 0, showInList: true },
    ] },
  ],
  workflows: [{ key: 'hiveFlow', label: 'Hive health', initialStage: 'healthy',
    stages: [{ key: 'healthy', label: 'Healthy' }, { key: 'inspection', label: 'Needs inspection' }],
    transitions: [{ from: 'healthy', to: 'inspection', label: 'Flag for inspection' }] }],
  dashboards: [{ key: 'main', label: 'Cooperative overview', widgets: [
    { key: 'hives', type: 'count', label: 'Hives', entity: 'hive' },
    { key: 'honey', type: 'sum', label: 'Honey collected', entity: 'harvest', field: 'kg' },
  ] }],
};

describe('A never-seen business type is rendered purely from configuration', () => {
  it('builds navigation, terminology, dashboard, lists, forms and workflow from the config', async () => {
    renderWorkspace(BEEKEEPING, {
      records: [
        { entity: 'hive', ref: 'h1', data: { code: 'H-01', location: 'north' } },
        { entity: 'harvest', data: { batch: 'Spring-1', hive: '$h1', kg: 12.5 } },
      ],
    });

    // Dashboard from config
    expect(await screen.findByRole('heading', { name: 'Cooperative overview' })).toBeInTheDocument();
    expect(await screen.findByText('12.5')).toBeInTheDocument();

    // Navigation from entities + terminology override
    const nav = screen.getByRole('navigation', { name: 'Main navigation' });
    expect(within(nav).getByRole('link', { name: 'Hives' })).toBeInTheDocument();
    expect(within(nav).getByRole('link', { name: 'Honey harvests' })).toBeInTheDocument();
    expect(within(nav).getByRole('link', { name: 'Jars & supplies' })).toBeInTheDocument();

    // List with configured columns, select labels and stage
    fireEvent.click(within(nav).getByRole('link', { name: 'Hives' }));
    expect(await screen.findByRole('link', { name: 'H-01' })).toBeInTheDocument();
    expect(screen.getByText('North meadow')).toBeInTheDocument();
    expect(screen.getAllByText('Healthy').length).toBeGreaterThan(0);

    // Generated form creates a record
    fireEvent.click(screen.getByRole('link', { name: 'New Hive' }));
    fireEvent.change(await screen.findByLabelText(/^Hive code/), { target: { value: 'H-02' } });
    fireEvent.change(screen.getByLabelText('Apiary'), { target: { value: 'river' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    expect(await screen.findByRole('heading', { name: 'H-02' })).toBeInTheDocument();

    // Configured workflow transition
    fireEvent.click(await screen.findByRole('button', { name: 'Flag for inspection' }));
    expect(await screen.findByText('Moved to Needs inspection.')).toBeInTheDocument();
  });
});
