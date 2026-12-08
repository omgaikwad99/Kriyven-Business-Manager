import { expect, test, type APIRequestContext, type Page } from '@playwright/test';

/**
 * Full-stack business features against a running API (mock AI + mock payments + log messaging). Opt-in:
 *   start the API on :8080 with the local profile, then  KRIYVEN_LIVE=1 npx playwright test e2e/live-business.spec.ts
 */
test.skip(!process.env.KRIYVEN_LIVE, 'Set KRIYVEN_LIVE=1 with the API running on :8080');

interface Owner {
  token: string;
  businessId: string;
}

async function registerOwner(request: APIRequestContext, templateKey = 'other'): Promise<Owner> {
  const res = await request.post('/api/auth/register', {
    data: {
      email: `owner-${Date.now()}-${Math.floor(Math.random() * 1000)}@example.test`,
      password: 'live-test-pass-1', displayName: 'Live Owner', businessName: 'Asha Enterprises', templateKey,
    },
  });
  expect(res.status()).toBe(201);
  const body = await res.json();
  return { token: body.token, businessId: body.business.id };
}

async function api(request: APIRequestContext, owner: Owner, method: 'post' | 'put', path: string, data: unknown) {
  const res = await request[method](`/api/businesses/${owner.businessId}${path}`, {
    data, headers: { Authorization: `Bearer ${owner.token}` },
  });
  expect(res.ok(), `${path}: ${await res.text()}`).toBeTruthy();
  return res.json();
}

async function signIn(page: Page, owner: Owner, path: string) {
  await page.addInitScript((token) => localStorage.setItem('kriyven.token', token), owner.token);
  await page.goto(`/app/${owner.businessId}${path}`);
}

for (const profile of ['printing', 'construction', 'retail', 'other']) {
  test(`${profile} stock purchase prompts for price and reconciles with the dashboard`, async ({ page, request }) => {
    const owner = await registerOwner(request, profile);
    const unit = profile === 'construction' ? 'nos' : 'pcs';
    await api(request, owner, 'post', '/items', { sku: 'QA-01', name: 'QA Supplies', unit });
    const base = `/app/${owner.businessId}`;
    await signIn(page, owner, '/inventory');
    const item = page.getByRole('row', { name: /QA Supplies/ });
    await item.getByRole('button', { name: /movement/i }).click();
    await page.getByLabel('Quantity', { exact: true }).fill('10');
    await page.getByRole('button', { name: 'Record purchase', exact: true }).click();
    await expect(page.getByLabel(/^Qty/)).toHaveValue('10');
    await page.getByLabel('Supplier', { exact: true }).fill('QA Supplier');
    const rate = page.getByRole('spinbutton', { name: /^Rate/ });
    await expect(rate).toHaveAttribute('required', '');
    await rate.fill('20');
    await page.getByLabel(/^Paid now/).fill('80');
    await page.getByRole('button', { name: 'Confirm purchase' }).click();
    await expect(page.getByRole('status').filter({ hasText: 'Supplier bill recorded' })).toBeVisible();
    await page.goto(base + '/inventory');
    await expect(item.getByText(/^10\s/)).toBeVisible();
    await page.goto(base);
    const cash = page.locator('dl.cash-strip');
    await expect(cash.locator('div').filter({ has: page.getByText('Money out', { exact: true }) }).locator('dd')).toHaveText('₹80.00');
    await expect(cash.locator('div').filter({ has: page.getByText('To pay', { exact: true }) }).locator('dd')).toHaveText('₹120.00');
  });
}

test('a delivered print job opens its receipt and the ledger tracks the remaining balance', async ({ page, request }) => {
  const owner = await registerOwner(request, 'printing');
  const base = `/app/${owner.businessId}`;
  const customer = await api(request, owner, 'post', '/entities/customer/records', { data: { name: 'QA Customer' } });
  const job = await api(request, owner, 'post', '/entities/job/records', {
    data: { title: 'QA Visiting Cards', customer: customer.id, quotedAmount: 2500, designApproved: true },
  });
  for (const to of ['quoted', 'advanceReceived', 'designing', 'customerApproval', 'printing', 'delivered']) {
    await api(request, owner, 'post', `/entities/job/records/${job.id}/transitions`, to === 'delivered' ? { to, materials: {} } : { to });
  }
  await api(request, owner, 'post', '/entities/payment/records', {
    data: { receiptNo: 'QA-1', job: job.id, amount: 2000, paidOn: new Date().toISOString().slice(0, 10) },
  });
  await signIn(page, owner, '/money');
  const collect = page.locator('.stat').filter({ has: page.getByText('To collect', { exact: true }) });
  await expect(collect).toContainText('₹500.00');
  const path = `${base}/e/job/${job.id}`;
  await page.goto(path);
  await page.locator('.transition-list').getByRole('link', { name: 'Record payment received' }).click();
  await expect(page.getByLabel(/^Print job/)).toHaveValue(job.id);
  await expect(page.getByLabel(/^Amount/)).toHaveValue('500');
  await page.getByLabel(/^Receipt no/).fill('QA-2');
  await page.getByRole('button', { name: 'Create', exact: true }).click();
  await expect(page).toHaveURL(path);
  await expect(page.getByRole('button', { name: 'Mark fully paid' })).toBeEnabled();
  await page.goto(base + '/money');
  await expect(collect).toContainText('₹0.00');
});

test('a retail order returns from stock review and from collecting a partial payment', async ({ page, request }) => {
  const owner = await registerOwner(request, 'retail');
  const customer = await api(request, owner, 'post', '/entities/customer/records', { data: { name: 'Ravi Stores' } });
  const order = await api(request, owner, 'post', '/entities/order/records', {
    data: { orderNo: 'O-42', customer: customer.id, amount: 500 },
  });
  const recordPath = `/e/order/${order.id}`;
  await signIn(page, owner, recordPath);
  await page.getByRole('button', { name: 'Pack', exact: true }).click();
  await page.getByRole('button', { name: /Deliver.*Select stock used/ }).click();
  await page.getByLabel('No additional stock to issue').check();
  await page.getByRole('button', { name: 'Deliver', exact: true }).click();
  await expect(page).toHaveURL(new RegExp(recordPath + '$'));
  await page.getByRole('link', { name: 'Record payment received' }).click();
  await expect(page.getByLabel(/^Amount/)).toHaveValue('500');
  await expect(page.getByLabel('Customer / supplier')).toHaveValue(customer.id);
  await page.getByLabel(/^Amount/).fill('200');
  await page.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(page).toHaveURL(new RegExp(recordPath + '$'));
  await expect(page.getByText('₹300.00', { exact: true })).toBeVisible();
});

test('a construction installment opens with the milestone, project and outstanding amount', async ({ page, request }) => {
  const owner = await registerOwner(request, 'construction');
  const project = await api(request, owner, 'post', '/entities/project/records', { data: { name: 'Villa', contractValue: 5000 } });
  const milestone = await api(request, owner, 'post', '/entities/milestone/records', {
    data: { name: 'Foundation', project: project.id, installmentDue: 1000 },
  });
  const recordPath = `/e/milestone/${milestone.id}`;
  await signIn(page, owner, recordPath);
  await page.getByRole('link', { name: 'Record payment received' }).click();
  await expect(page.getByLabel(/^Project/)).toHaveValue(project.id);
  await expect(page.getByLabel(/^Milestone/)).toHaveValue(milestone.id);
  await expect(page.getByLabel(/^Amount/)).toHaveValue('1000');
  await page.getByLabel(/^Receipt no/).fill('R-1');
  await page.getByRole('button', { name: 'Create', exact: true }).click();
  await expect(page).toHaveURL(new RegExp(recordPath + '$'));
  await expect(page.getByText('₹0.00', { exact: true })).toBeVisible();
});

test('an owner can add a second business from the workspace switcher', async ({ page, request }) => {
  const owner = await registerOwner(request);
  await signIn(page, owner, '');
  const switcher = page.getByRole('combobox', { name: 'Business', exact: true });
  await switcher.selectOption({ label: 'Create a business' });
  await expect(page.getByRole('link', { name: 'Asha Enterprises' })).toBeVisible();
  await page.getByLabel('Business name').fill('Second workshop');
  await page.getByRole('button', { name: 'Create', exact: true }).click();
  await expect(switcher.locator('option:checked')).toHaveText('Second workshop');
  await switcher.selectOption({ label: 'Asha Enterprises' });
  await expect(switcher).toHaveValue(owner.businessId);
});

test('GST invoice → shared link → online payment updates the balance', async ({ page, request }) => {
  const owner = await registerOwner(request);
  await api(request, owner, 'put', '/profile', { legalName: 'Asha Enterprises', gstin: '27ABCDE1234F1Z0', upiId: 'asha@upi' });
  await api(request, owner, 'post', '/entities/customer/records', { data: { name: 'Ravi Stores', phone: '9876543210' } });

  await signIn(page, owner, '/invoices/new');
  await page.getByLabel('Customer / supplier').selectOption({ label: 'Ravi Stores (Customer)' });
  await page.getByLabel('Description').fill('Design work');
  await page.getByLabel('Qty').fill('2');
  await page.getByLabel('Rate (₹)').fill('1000');
  await page.getByLabel('GST %').selectOption('18');
  await page.getByRole('button', { name: 'Create invoice' }).click();

  const doc = page.getByRole('article', { name: /Tax Invoice AE|Tax Invoice INV/ });
  await expect(doc).toBeVisible();
  await expect(doc.getByText('Rupees Two Thousand Three Hundred Sixty Only')).toBeVisible();
  await expect(doc.getByText('CGST')).toBeVisible();
  await expect(doc.locator('.upi img')).toBeVisible();

  await page.getByRole('button', { name: 'Create payment link' }).click();
  const payHref = await page.getByRole('link', { name: 'Pay online' }).getAttribute('href');
  const payPath = new URL(payHref!).pathname;
  await page.goto(payPath);
  await expect(page.getByText('₹2,360.00')).toBeVisible();
  await page.getByRole('button', { name: 'Pay now' }).click();
  await expect(page.getByText('Payment received. Thank you!')).toBeVisible();

  await page.goBack();
  await page.reload();
  const paidDoc = page.getByRole('article');
  await expect(paidDoc.getByText('Paid', { exact: true })).toBeVisible();
  await expect(paidDoc.getByText('₹0.00')).toBeVisible();
  // Nothing is due any more, so the UPI QR is no longer shown.
  await expect(paidDoc.locator('.upi img')).toHaveCount(0);
});

test('photo of a bill becomes stock after review; assistant and voice entry use the same data', async ({ page, request }) => {
  const owner = await registerOwner(request);
  await api(request, owner, 'post', '/items', { sku: 'SUG-1', name: 'Sugar', unit: 'pcs', lowStockThreshold: 20 });

  await signIn(page, owner, '/purchases');
  await page.locator('input[type=file]').setInputFiles({
    name: 'bill.txt', mimeType: 'text/plain',
    buffer: Buffer.from('Supplier: Shree Traders\nInvoice: ST-77\nDate: 2025-12-01\n10 pcs Sugar @ 42\n5 pcs Tea pack @ 120\nTotal: 1020\n'),
  });
  await expect(page.getByRole('heading', { name: 'Check and confirm' })).toBeVisible();
  await expect(page.getByLabel('Supplier', { exact: true })).toHaveValue('Shree Traders');
  await page.getByRole('button', { name: 'Confirm purchase' }).click();
  await expect(page.getByText('Added to stock: 2 lines, total ₹1020.')).toBeVisible();

  await page.goto(`/app/${owner.businessId}/inventory`);
  await expect(page.getByRole('row', { name: /Sugar/ })).toContainText('10');
  await expect(page.getByRole('row', { name: /Tea pack/ })).toContainText('5');

  await page.goto(`/app/${owner.businessId}/assistant`);
  await page.getByRole('button', { name: 'What are my dues this month?' }).click();
  await expect(page.getByText(/You owe Rs 1020 to suppliers \(Shree Traders Rs 1020\)/)).toBeVisible();

  await page.goto(`/app/${owner.businessId}/money`);
  await page.getByRole('textbox', { name: /received 10 kg sugar/ }).fill('paid 300 for rent');
  await page.getByRole('button', { name: 'Understand' }).click();
  await expect(page.getByText('Expense: ₹300 · rent')).toBeVisible();
  await page.getByRole('button', { name: 'Save', exact: true }).first().click();
  await expect(page.getByText('Saved.', { exact: true })).toBeVisible();
  await expect(page.getByRole('cell', { name: 'Rent' })).toBeVisible();
});

test('entries made offline are kept on the device and synced when back online', async ({ page, request, context }) => {
  const owner = await registerOwner(request);
  await signIn(page, owner, '/money');
  await expect(page.getByRole('heading', { name: 'Record money' })).toBeVisible();

  await context.setOffline(true);
  await page.getByLabel('Amount (₹)').fill('250');
  await page.getByLabel('Category').selectOption({ label: 'Rent' });
  await page.getByRole('button', { name: 'Save', exact: true }).last().click();
  await expect(page.getByText('Saved on this device. It will be sent automatically when you are back online.')).toBeVisible();
  await expect(page.getByText('1 change(s) waiting to sync')).toBeVisible();

  await context.setOffline(false);
  await expect(page.getByText('1 change(s) waiting to sync')).toHaveCount(0, { timeout: 15_000 });
  await page.reload();
  await expect(page.getByRole('cell', { name: '₹250.00' })).toBeVisible();
});
