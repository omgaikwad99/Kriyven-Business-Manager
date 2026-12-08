import { expect, test } from '@playwright/test';

/**
 * Full-stack check against a running API (not mocked). Opt-in:
 *   start the API on :8080 with the local profile, then  KRIYVEN_LIVE=1 npx playwright test e2e/live-api.spec.ts
 */
test.skip(!process.env.KRIYVEN_LIVE, 'Set KRIYVEN_LIVE=1 with the API running on :8080');

test('self-service sign-up for an unlisted business, AI setup, first record and AI customization', async ({ page }) => {
  const email = `owner-${Date.now()}@example.test`;
  await page.goto('/signup');
  await page.getByLabel('Your name').fill('Live Test Owner');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill('live-test-pass-1');
  await page.getByLabel('Business name').fill('Annapurna Tiffins');
  await page.getByRole('button', { name: 'Next' }).click();

  await page.getByText('Other business', { exact: true }).click();
  await page.getByRole('textbox', { name: 'Describe your business' }).fill(
    'We run a tiffin delivery service for office workers. Meals are packed in a box and customers pay monthly.');
  await page.getByRole('button', { name: 'Suggest a setup' }).click();
  await expect(page.getByRole('heading', { name: 'Proposed setup' })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Deliveries' })).toBeVisible();
  await page.getByRole('button', { name: 'Accept and create my business' }).click();

  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible();
  await page.getByRole('button', { name: /Menu/ }).click();
  await page.getByRole('link', { name: 'Deliveries' }).click();
  await page.getByRole('link', { name: 'New Delivery' }).click();
  await page.getByLabel(/^Title/).fill('Office lunch - Mehta & Co');
  await page.getByLabel('Amount (₹)').fill('1500');
  await page.getByLabel('Advance received (₹)').fill('500');
  await page.getByRole('button', { name: 'Create' }).click();
  await expect(page.getByRole('heading', { name: 'Office lunch - Mehta & Co' })).toBeVisible();
  await expect(page.getByText('₹1,000.00')).toBeVisible();

  await page.getByRole('button', { name: /Menu/ }).click();
  await page.getByRole('link', { name: 'Settings' }).click();
  await page.getByLabel('What would you like to change?').fill('add number field Spice level to Delivery');
  await page.getByRole('button', { name: 'Propose changes' }).click();
  await expect(page.getByText('entities.workItem.fields.spiceLevel')).toBeVisible();
  await page.getByRole('button', { name: 'Approve and activate' }).click();
  await expect(page.getByText(/is now active/)).toBeVisible();
});

test('seeded pilot owner sees the printing dashboard and staff cannot see margins', async ({ page }) => {
  await page.goto('/login');
  await page.getByLabel('Email').fill('owner@printing.demo');
  await page.getByLabel('Password').fill('demo-pass-123');
  await page.getByRole('button', { name: 'Log in' }).click();
  await expect(page.getByRole('heading', { name: 'Business overview' })).toBeVisible();
  await expect(page.getByRole('region', { name: 'Total margin' })).toBeVisible();

  await page.getByRole('button', { name: 'Log out' }).click();
  await page.getByLabel('Email').fill('staff@printing.demo');
  await page.getByLabel('Password').fill('demo-pass-123');
  await page.getByRole('button', { name: 'Log in' }).click();
  await expect(page.getByRole('heading', { name: 'Business overview' })).toBeVisible();
  await expect(page.getByRole('region', { name: 'Open jobs' })).toBeVisible();
  await expect(page.getByRole('region', { name: 'Total margin' })).toHaveCount(0);
});
