import { fireEvent, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import type { BusinessConfig, FieldDef } from '../api/types';
import { renderWithI18n } from '../test/render';
import { DynamicForm } from './DynamicForm';

const fields: FieldDef[] = [
  { key: 'name', label: 'Name', type: 'text', required: true },
  { key: 'notes', label: 'Notes', type: 'longText' },
  { key: 'email', label: 'Email', type: 'email' },
  { key: 'phone', label: 'Phone', type: 'phone' },
  { key: 'qty', label: 'Quantity', type: 'number', min: 1, max: 10 },
  { key: 'price', label: 'Price', type: 'money', min: 0 },
  { key: 'due', label: 'Due', type: 'date' },
  { key: 'urgent', label: 'Urgent', type: 'boolean' },
  { key: 'size', label: 'Size', type: 'select', options: [{ value: 's', label: 'Small' }, { value: 'l', label: 'Large' }] },
  { key: 'tags', label: 'Tags', type: 'multiSelect', options: [{ value: 'a', label: 'Alpha' }, { value: 'b', label: 'Beta' }] },
  { key: 'total', label: 'Total', type: 'computed', formula: 'qty * price' },
];
const config: BusinessConfig = { schemaVersion: 1, businessType: 'test', entities: [{ key: 'thing', label: 'Thing', pluralLabel: 'Things', fields }] };

function renderForm(onSubmit = vi.fn().mockResolvedValue(undefined)) {
  renderWithI18n(<DynamicForm fields={fields} config={config} entityKey="thing" submitLabel="Save" onSubmit={onSubmit} />);
  return onSubmit;
}

describe('DynamicForm', () => {
  it('renders the right control for every field type', () => {
    renderForm();
    expect(screen.getByLabelText(/^Name/)).toHaveAttribute('type', 'text');
    expect(screen.getByLabelText('Notes').tagName).toBe('TEXTAREA');
    expect(screen.getByLabelText('Email')).toHaveAttribute('type', 'email');
    expect(screen.getByLabelText('Phone')).toHaveAttribute('type', 'tel');
    expect(screen.getByLabelText('Quantity')).toHaveAttribute('type', 'number');
    expect(screen.getByLabelText('Price (₹)')).toHaveAttribute('step', '0.01');
    expect(screen.getByLabelText('Due')).toHaveAttribute('type', 'date');
    expect(screen.getByLabelText('Urgent')).toHaveAttribute('type', 'checkbox');
    expect(screen.getByLabelText('Size').tagName).toBe('SELECT');
    expect(screen.getByLabelText('Alpha')).toHaveAttribute('type', 'checkbox');
    expect(screen.getByText(/Calculated automatically/)).toBeInTheDocument();
  });

  it('validates required, min and max like the server before submitting', async () => {
    const onSubmit = renderForm();
    fireEvent.change(screen.getByLabelText('Quantity'), { target: { value: '20' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('This field is required.')).toBeInTheDocument();
    expect(screen.getByText('Must be at most 10.')).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('submits typed values and drops calculated fields', async () => {
    const onSubmit = renderForm();
    fireEvent.change(screen.getByLabelText(/^Name/), { target: { value: '  Widget ' } });
    fireEvent.change(screen.getByLabelText('Quantity'), { target: { value: '3' } });
    fireEvent.change(screen.getByLabelText('Size'), { target: { value: 'l' } });
    fireEvent.click(screen.getByLabelText('Beta'));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    const data = onSubmit.mock.calls[0][0];
    expect(data).toMatchObject({ name: 'Widget', qty: 3, size: 'l', tags: ['b'], urgent: false, price: null });
    expect(data).not.toHaveProperty('total');
  });

  it('shows server-side field errors next to the field', async () => {
    renderForm(vi.fn().mockRejectedValue(new ApiError(422, 'VALIDATION_FAILED', 'Validation failed',
      [{ path: 'data.size', message: 'must be one of the configured options' }])));
    fireEvent.change(screen.getByLabelText(/^Name/), { target: { value: 'x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('must be one of the configured options')).toBeInTheDocument();
  });
});
