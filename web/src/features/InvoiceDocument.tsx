import { useEffect, useState } from 'react';
import type { Invoice } from '../api/featureTypes';
import { formatDate, formatMoney } from '../config/helpers';
import { useI18n } from '../i18n/I18nContext';

/** GST state codes (as used in GSTINs and place of supply). */
export const GST_STATES: Record<string, string> = {
  '01': 'Jammu & Kashmir', '02': 'Himachal Pradesh', '03': 'Punjab', '04': 'Chandigarh', '05': 'Uttarakhand',
  '06': 'Haryana', '07': 'Delhi', '08': 'Rajasthan', '09': 'Uttar Pradesh', '10': 'Bihar', '11': 'Sikkim',
  '12': 'Arunachal Pradesh', '13': 'Nagaland', '14': 'Manipur', '15': 'Mizoram', '16': 'Tripura', '17': 'Meghalaya',
  '18': 'Assam', '19': 'West Bengal', '20': 'Jharkhand', '21': 'Odisha', '22': 'Chhattisgarh', '23': 'Madhya Pradesh',
  '24': 'Gujarat', '26': 'Dadra & Nagar Haveli and Daman & Diu', '27': 'Maharashtra', '29': 'Karnataka', '30': 'Goa',
  '31': 'Lakshadweep', '32': 'Kerala', '33': 'Tamil Nadu', '34': 'Puducherry', '35': 'Andaman & Nicobar Islands',
  '36': 'Telangana', '37': 'Andhra Pradesh', '38': 'Ladakh', '97': 'Other Territory',
};

export function stateName(code: string | null | undefined): string {
  return code ? `${GST_STATES[code] ?? ''} (${code})`.trim() : '—';
}

/** UPI deep link (NPCI format) for the amount still due. */
export function upiLink(upiId: string, payee: string, amount: number, note: string): string {
  const params = new URLSearchParams({ pa: upiId, pn: payee, am: amount.toFixed(2), cu: 'INR', tn: note });
  return `upi://pay?${params.toString()}`;
}

function UpiQr({ link }: { link: string }) {
  const [src, setSrc] = useState<string>();
  useEffect(() => {
    let alive = true;
    import('qrcode')
      .then((qr) => qr.toDataURL(link, { margin: 1, width: 160 }))
      .then((url) => alive && setSrc(url))
      .catch(() => undefined);
    return () => {
      alive = false;
    };
  }, [link]);
  return src ? <img src={src} alt="" width={160} height={160} /> : null;
}

/** The printable invoice. Printing uses the browser (Print → Save as PDF), which renders Indian scripts correctly. */
export function InvoiceDocument({ invoice }: { invoice: Invoice }) {
  const { t } = useI18n();
  const seller = invoice.seller;
  const sellerName = seller.legalName || seller.businessName || '';
  const showUpi = !!seller.upiId && invoice.status === 'ISSUED' && invoice.balanceDue > 0;
  const tax = invoice.intraState ? ['cgst', 'sgst'] as const : ['igst'] as const;
  return (
    <article className="invoice-doc" aria-label={`${invoice.title} ${invoice.number}`}>
      <header className="invoice-head">
        <div>
          <h2>{sellerName}</h2>
          {seller.address && <p>{seller.address}</p>}
          {seller.gstin && <p>{t('inv.gstinLabel')}: {seller.gstin}</p>}
          {(seller.phone || seller.email) && <p>{[seller.phone, seller.email].filter(Boolean).join(' · ')}</p>}
        </div>
        <div className="invoice-meta">
          <h1>{invoice.title}</h1>
          {invoice.status === 'CANCELLED' && <p className="badge danger">{t('inv.status.CANCELLED')}</p>}
          <p>{t('inv.number')}: <strong>{invoice.number}</strong></p>
          <p>{t('inv.date')}: {formatDate(invoice.invoiceDate)}</p>
          {invoice.dueDate && <p>{t('inv.due')}: {formatDate(invoice.dueDate)}</p>}
          <p>{t('inv.placeOfSupply')}: {stateName(invoice.placeOfSupply)}</p>
        </div>
      </header>
      <section className="invoice-buyer">
        <h3>{t('inv.billTo')}</h3>
        <p><strong>{invoice.buyer.name}</strong></p>
        {invoice.buyer.address && <p>{invoice.buyer.address}</p>}
        {invoice.buyer.gstin && <p>{t('inv.gstinLabel')}: {invoice.buyer.gstin}</p>}
      </section>
      <div className="table-wrap">
        <table className="invoice-lines">
          <thead>
            <tr>
              <th>#</th><th>{t('inv.description')}</th><th>{t('inv.hsn')}</th><th className="num">{t('inv.qty')}</th>
              <th className="num">{t('inv.price')}</th><th className="num">{t('inv.taxable')}</th>
              <th className="num">{t('inv.gst')}</th><th className="num">{t('f.total')}</th>
            </tr>
          </thead>
          <tbody>
            {invoice.lines.map((l) => (
              <tr key={l.lineNo}>
                <td>{l.lineNo}</td>
                <td>{l.description}</td>
                <td>{l.hsnSac ?? ''}</td>
                <td className="num">{l.quantity} {l.unit ?? ''}</td>
                <td className="num">{formatMoney(l.unitPrice)}</td>
                <td className="num">{formatMoney(l.taxableValue)}</td>
                <td className="num">{l.gstRate}%</td>
                <td className="num">{formatMoney(l.lineTotal)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="invoice-foot">
        <div>
          <p><strong>{invoice.amountInWords}</strong></p>
          {seller.invoiceTerms && <p className="small">{seller.invoiceTerms}</p>}
          {invoice.notes && <p className="small">{invoice.notes}</p>}
          {showUpi && (
            <div className="upi">
              <UpiQr link={upiLink(seller.upiId!, sellerName, invoice.balanceDue, `Invoice ${invoice.number}`)} />
              <p className="small">{t('inv.upiScan')} · {seller.upiId}</p>
            </div>
          )}
        </div>
        <dl className="totals">
          <Row label={t('inv.taxable')} value={invoice.taxableTotal} />
          {tax.map((k) => (
            <Row key={k} label={t(`inv.${k}`)}
              value={k === 'cgst' ? invoice.cgstTotal : k === 'sgst' ? invoice.sgstTotal : invoice.igstTotal} />
          ))}
          {invoice.roundOff !== 0 && <Row label={t('inv.roundOff')} value={invoice.roundOff} />}
          <Row label={t('inv.grandTotal')} value={invoice.grandTotal} grand />
          {invoice.paid > 0 && <Row label={t('inv.paid')} value={invoice.paid} />}
          {invoice.status === 'ISSUED' && <Row label={t('inv.balance')} value={invoice.balanceDue} />}
        </dl>
      </div>
    </article>
  );
}

function Row({ label, value, grand = false }: { label: string; value: number; grand?: boolean }) {
  return (
    <div className={grand ? 'grand' : undefined}>
      <dt>{label}</dt>
      <dd>{formatMoney(value)}</dd>
    </div>
  );
}
