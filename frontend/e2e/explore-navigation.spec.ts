import { expect, test } from './fixtures';

test('Explore Mutual Funds uses Coming Soon without replacing standalone holdings', async ({
  page
}) => {
  await page.route('**/api/v1/auth/session', route => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      success: true,
      data: {
        authenticated: true,
        mode: 'local',
        storageScope: 'local',
        displayName: 'Local test user'
      }
    })
  }));
  await page.goto('/explore/mutual-funds');

  await expect(page.getByRole('navigation', { name: 'Explore navigation' })).toBeVisible();
  await expect(page.getByRole('status')).toHaveText('Coming soon.');
  await expect(
    page.getByRole('navigation', { name: 'Explore navigation' })
      .getByRole('link', { name: 'Mutual Funds' })
  ).toHaveAttribute('href', '/explore/mutual-funds');

  await page.goto('/mutual-funds');
  await expect(page.getByRole('heading', { name: 'Mutual Funds', level: 1 })).toBeVisible();
});
