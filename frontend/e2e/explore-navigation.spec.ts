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
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/explore/mutual-funds');

  const exploreNavigation = page.getByRole('navigation', { name: 'Explore navigation' });
  await expect(exploreNavigation).toBeVisible();
  await expect(page.getByRole('status')).toHaveText('Coming soon.');
  await expect(
    exploreNavigation.getByRole('link', { name: 'Mutual Funds' })
  ).toHaveAttribute('href', '/explore/mutual-funds');

  const desktopWidths = await exploreNavigation.locator('a').evaluateAll(links =>
    links.map(link => Math.round(link.getBoundingClientRect().width))
  );
  expect(desktopWidths).toHaveLength(4);
  expect(Math.max(...desktopWidths) - Math.min(...desktopWidths)).toBeLessThanOrEqual(1);
  await page.screenshot({
    path: 'test-results/playwright/explore-navigation-desktop.png',
    fullPage: true
  });

  await page.setViewportSize({ width: 390, height: 844 });
  const mobileLayout = await exploreNavigation.evaluate(element => ({
    widths: Array.from(element.querySelectorAll('a'))
      .map(link => Math.round(link.getBoundingClientRect().width)),
    documentWidth: document.documentElement.scrollWidth,
    viewportWidth: window.innerWidth
  }));
  expect(Math.max(...mobileLayout.widths) - Math.min(...mobileLayout.widths))
    .toBeLessThanOrEqual(1);
  expect(mobileLayout.documentWidth).toBeLessThanOrEqual(mobileLayout.viewportWidth);
  await page.screenshot({
    path: 'test-results/playwright/explore-navigation-mobile.png',
    fullPage: true
  });

  await page.goto('/mutual-funds');
  await expect(page.getByRole('heading', { name: 'Mutual Funds', level: 1 })).toBeVisible();
});
