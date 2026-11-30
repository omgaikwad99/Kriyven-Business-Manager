import { screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { Invoice } from '../api/featureTypes';
import { renderWithI18n, renderWorkspace } from '../test/render';
import { InvoiceDocument, upiLink } from './InvoiceDocument';
import { DEMO_CONFIG } from '../demo/demoBusiness';

function invoice(overrides: Partial<Invoice> = {}): Invoice {
  return {
    id: 'i1', number: 'AE/2627/0001', title: 'Tax Invoice', status: 'ISSUED', invoiceDate: '2026-05-04', dueDate: null,
    seller: { businessName: 'Asha Enterprises', legalName: 'Asha Enterprises', gstin: '27ABCDE1234F1Z0',
      address: '12 Market Road, Pune', stateCode: '27', phone: null, email: null, upiId: 'asha@upi',
      invoicePrefix: 'AE', invoiceTerms: null },
    buyer: { name: 'Ravi Stores', stateCode: null },
    placeOfSupply: '27', intraState: true,
    lines: [{ lineNo: 1, itemId: null, description: 'Chair', hsnSac: '9401', quantity: 2, unit: 'pcs', unitPrice: 1000,
      discount: 0, taxableValue: 2000, gstRate: 18, cgst: 180, sgst: 180, igst: 0, lineTotal: 2360 }],
    taxableTotal: 2000, cgstTotal: 180, sgstTotal: 180, igstTotal: 0, roundOff: 0, grandTotal: 2360,
    amountInWords: 'Rupees Two Thousand Three Hundred Sixty Only', paid: 1000, balanceDue: 1360, notes: null,
    publicUrl: 'https://app.example.test/i/token', paymentLinkUrl: null, recordId: null, createdAt: '2026-05-04T10:00:00Z',
    cancelledAt: null,
    ...overrides,
  };
}

describe('invoice document', () => {
  it('shows CGST and SGST for supplies within the state, with amount in words and balance', () => {
    renderWithI18n(<InvoiceDocument invoice={invoice()} />);
    const doc = screen.getByRole('article', { name: 'Tax Invoice AE/2627/0001' });
    expect(within(doc).getByText('CGST')).toBeInTheDocument();
    expect(within(doc).getByText('SGST')).toBeInTheDocument();
    expect(within(doc).queryByText('IGST')).not.toBeInTheDocument();
    expect(within(doc).getByText('Rupees Two Thousand Three Hundred Sixty Only')).toBeInTheDocument();
    expect(within(doc).getByText('Balance due')).toBeInTheDocument();
    expect(within(doc).getByText(/Place of supply: Maharashtra \(27\)/)).toBeInTheDocument();
  });

  it('shows only IGST for inter-state supplies and marks cancelled invoices', () => {
    renderWithI18n(<InvoiceDocument invoice={invoice({ intraState: false, placeOfSupply: '29', cgstTotal: 0, sgstTotal: 0,
      igstTotal: 360, status: 'CANCELLED' })} />);
    expect(screen.getByText('IGST')).toBeInTheDocument();
    expect(screen.queryByText('CGST')).not.toBeInTheDocument();
    expect(screen.getByText('Cancelled')).toBeInTheDocument();
    expect(screen.queryByText('Balance due')).not.toBeInTheDocument();
  });

  it('builds a standard UPI payment link for the amount due', () => {
    expect(upiLink('asha@upi', 'Asha Enterprises', 1360, 'Invoice AE/2627/0001'))
      .toBe('upi://pay?pa=asha%40upi&pn=Asha+Enterprises&am=1360.00&cu=INR&tn=Invoice+AE%2F2627%2F0001');
  });
});

describe('live-only features in the demo', () => {
  it('explains how to unlock invoicing instead of failing', async () => {
    renderWorkspace({ ...DEMO_CONFIG, modules: [...(DEMO_CONFIG.modules ?? []), 'money'] }, {}, '/w/invoices');
    expect(await screen.findByRole('link', { name: 'Create a free account' })).toHaveAttribute('href', '/signup');
  });
});
