import { expect, test } from './fixtures';

test('GGHP reference shell loads on loopback', async ({ page }) => {
  const response = await page.goto('/');

  expect(response?.status()).toBe(200);
  await expect(page.locator('app-root h1')).toHaveText('GGHP');
  await expect(page).toHaveTitle('GGHP | Governed Portfolio Companion');
  await expect(
    page.getByRole('navigation', { name: 'Primary navigation' })
  ).toBeVisible();
});
