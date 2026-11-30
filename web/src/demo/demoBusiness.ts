import type { BusinessConfig } from '../api/types';
import type { DemoSeed } from '../data/DemoDataSource';

/**
 * A fictional business used by the interactive demo. It is pure configuration data – deliberately a business
 * type that has no template – rendered by exactly the same components as real workspaces.
 */
export const DEMO_BUSINESS_NAME = 'Chakra Cycle Works (demo)';

export const DEMO_CONFIG: BusinessConfig = {
  schemaVersion: 1,
  businessType: 'bicycleRepair',
  businessLabel: 'Bicycle repair and spare parts workshop',
  modules: ['records', 'inventory', 'automations', 'dashboards', 'reports'],
  terminology: { customer: 'Rider', customers: 'Riders', item: 'Spare part', items: 'Spare parts' },
  units: [
    { code: 'pcs', label: 'Piece', decimals: 0 },
    { code: 'm', label: 'Metre', decimals: 2 },
  ],
  categories: [
    { code: 'tyres', label: 'Tyres & tubes' },
    { code: 'brakes', label: 'Brakes' },
    { code: 'drivetrain', label: 'Chains & gears' },
  ],
  entities: [
    {
      key: 'rider',
      label: 'Rider',
      pluralLabel: 'Riders',
      titleField: 'name',
      fields: [
        { key: 'name', label: 'Name', type: 'text', required: true, showInList: true },
        { key: 'phone', label: 'Phone', type: 'phone', showInList: true },
      ],
    },
    {
      key: 'repair',
      label: 'Repair job',
      pluralLabel: 'Repair jobs',
      titleField: 'summary',
      workflow: 'repairFlow',
      fields: [
        { key: 'summary', label: 'Summary', type: 'text', required: true, showInList: true },
        { key: 'rider', label: 'Rider', type: 'reference', target: 'rider', required: true },
        {
          key: 'bikeType', label: 'Bike type', type: 'select', showInList: true,
          options: [
            { value: 'road', label: 'Road' },
            { value: 'mtb', label: 'Mountain' },
            { value: 'city', label: 'City' },
            { value: 'kids', label: 'Kids' },
          ],
        },
        { key: 'promisedOn', label: 'Promised on', type: 'date', showInList: true },
        { key: 'labour', label: 'Labour', type: 'money', min: 0 },
        { key: 'parts', label: 'Parts', type: 'money', min: 0 },
        { key: 'total', label: 'Total', type: 'computed', formula: 'labour + parts', showInList: true },
        { key: 'paid', label: 'Paid', type: 'boolean' },
      ],
    },
  ],
  workflows: [
    {
      key: 'repairFlow',
      label: 'Repair flow',
      initialStage: 'received',
      stages: [
        { key: 'received', label: 'Received' },
        { key: 'repairing', label: 'Repairing' },
        { key: 'ready', label: 'Ready for pickup' },
        { key: 'collected', label: 'Collected', terminal: true },
      ],
      transitions: [
        { from: 'received', to: 'repairing', label: 'Start repair' },
        { from: 'repairing', to: 'ready', label: 'Mark ready', requiredFields: ['labour'] },
        { from: 'ready', to: 'collected', label: 'Hand over', requiredFields: ['paid'] },
      ],
    },
  ],
  automations: [
    {
      key: 'ready',
      label: 'Tell the owner when a bike is ready',
      trigger: { type: 'stageChanged', entity: 'repair', toStage: 'ready' },
      actions: [{ type: 'notify', roles: ['OWNER'], message: '{{summary}} is ready for pickup (₹{{total}})' }],
    },
  ],
  dashboards: [
    {
      key: 'main',
      label: 'Workshop today',
      widgets: [
        { key: 'open', type: 'count', label: 'Bikes in the workshop', entity: 'repair',
          filters: [{ field: 'stage', op: 'neq', value: 'collected' }] },
        { key: 'value', type: 'sum', label: 'Work value', entity: 'repair', field: 'total' },
        { key: 'byStage', type: 'groupCount', label: 'Jobs by stage', entity: 'repair', groupBy: 'stage' },
        { key: 'recent', type: 'recent', label: 'Latest jobs', entity: 'repair', limit: 5 },
        { key: 'low', type: 'lowStock', label: 'Parts running low' },
      ],
    },
  ],
  reports: [
    { key: 'byType', label: 'Work by bike type', entity: 'repair', columns: ['title', 'bikeType', 'stage', 'total'],
      groupBy: 'bikeType', aggregates: [{ field: 'total', fn: 'sum' }] },
  ],
  inventory: { allowNegativeStock: false, itemFields: [] },
};

export const DEMO_SEED: DemoSeed = {
  records: [
    { entity: 'rider', ref: 'asha', data: { name: 'Asha Joshi', phone: '+91 90000 11111' } },
    { entity: 'rider', ref: 'kabir', data: { name: 'Kabir Shah', phone: '+91 90000 22222' } },
    { entity: 'repair', data: { summary: 'Puncture + brake pads', rider: '$asha', bikeType: 'city', labour: 150, parts: 320,
      promisedOn: '2026-12-02' }, stage: 'repairing' },
    { entity: 'repair', data: { summary: 'Full service', rider: '$kabir', bikeType: 'road', labour: 600, parts: 0 }, stage: 'received' },
    { entity: 'repair', data: { summary: 'Kids bike chain', rider: '$asha', bikeType: 'kids', labour: 80, parts: 250, paid: true },
      stage: 'ready' },
  ],
  items: [
    { sku: 'TUBE-26', name: 'Inner tube 26"', unit: 'pcs', category: 'tyres', lowStockThreshold: 5, balance: 3 },
    { sku: 'PAD-V', name: 'V-brake pads (pair)', unit: 'pcs', category: 'brakes', lowStockThreshold: 4, balance: 12 },
    { sku: 'CABLE', name: 'Brake cable', unit: 'm', category: 'brakes', lowStockThreshold: 2, balance: 15.5 },
  ],
};
