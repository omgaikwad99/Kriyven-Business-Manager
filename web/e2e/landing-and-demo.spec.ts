import { expect, test } from '@playwright/test';

test.beforeEach(async ({ page }) => {
  await page.route('**/api/templates', (route) =>
    route.fulfill({ json: [
      { key: 'printing', name: 'Printing press', description: 'Print jobs', industry: 'Printing', entityLabels: ['Print jobs'] },
      { key: 'other', name: 'Other business', description: 'Any business', industry: 'Any', entityLabels: ['Orders'] },
    ] }));
});

test('landing page explains the product on a phone', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Run any business, your way.');
  await expect(page.getByText('Printing press')).toBeVisible();
  await expect(page.getByRole('heading', { name: "Don't see your business?" })).toBeVisible();
  await page.getByLabel('Language').first().selectOption('hi');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('कोई भी व्यवसाय, अपने तरीके से चलाइए।');
});

test('interactive demo works without an account', async ({ page }) => {
  await page.goto('/demo');
  await expect(page.getByRole('heading', { name: 'Workshop today' })).toBeVisible();
  await page.getByRole('button', { name: /Menu/ }).click();
  await page.getByRole('link', { name: 'Repair jobs' }).click();
  await page.getByRole('link', { name: 'Full service' }).click();
  await page.getByRole('button', { name: 'Start repair' }).click();
  await expect(page.getByText('Moved to Repairing.')).toBeVisible();
});
