import { expect, test } from './fixtures';

const listings = [
  'ALPHA',
  'BETA',
  'DELTA',
  'EPSILON',
  'GAMMA',
  'IOTA',
  'KAPPA',
  'LAMBDA',
  'OMEGA',
  'SIGMA',
  'THETA',
  'ZETA',
].map((ticker, index) => ({
  ticker,
  instrumentKey: `NSE_EQ|${ticker}`,
  exchange: 'NSE',
  sector: index % 2 === 0 ? 'Technology' : 'Industrials',
  isFno: ticker === 'BETA',
}));

const row = (item: (typeof listings)[number], recommendation: string) => ({
  ...item,
  price: 120,
  dailyChangePct: 1.2,
  oneMonthChangePct: 3.4,
  threeMonthChangePct: 5.6,
  relativeVolume: 1.6,
  rsi14: 54,
  positiveChecks: 12,
  signalScore: 0.8,
  recommendation,
  horizon: '3Y+',
  fundGrade: 'A',
  piotroskiF: 7,
  gateReason: 'JEV passed',
  stage2Passed: true,
  isLocked: false,
  historyBars: 120,
  updatedAt: '2025-01-01T10:00:00Z',
  instrument: { name: `${item.ticker} Industries` },
  quote: { last_price: 120 },
  features: { sma_50: 110 },
  fundamentals: { piotroski_f: 7 },
  decision: { features: { rsi_14: 54 } },
  enrichment: { source: 'published' },
  macro: {},
  macroFetchedAt: null,
});

test('Explore loads only the selected source universe and keeps table scrolling inside its panel', async ({
  page,
}) => {
  const rowsRequests: string[][] = [];
  await page.route('**/api/v1/auth/session', (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        success: true,
        data: {
          authenticated: true,
          mode: 'local',
          storageScope: 'local',
          displayName: 'Local test user',
        },
      }),
    }),
  );
  await page.route('**/api/v1/equities/scanner/snapshot/catalog', (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        success: true,
        data: {
          status: 'AVAILABLE',
          batchId: 'published-e2e',
          publishedAt: '2025-01-01T10:00:00Z',
          totalSymbols: listings.length,
          stats: {},
          listings,
          message: null,
        },
      }),
    }),
  );
  await page.route('**/api/v1/equities/scanner/snapshot/rows', async (route) => {
    const body = route.request().postDataJSON() as { instrumentKeys: string[] };
    rowsRequests.push(body.instrumentKeys);
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        success: true,
        data: {
          status: 'AVAILABLE',
          batchId: 'published-e2e',
          rows: listings.map((item) =>
            row(item, item.ticker === 'ALPHA' ? 'STRONG BUY' : 'BUY'),
          ),
          message: null,
        },
      }),
    });
  });
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/equities');
  await expect(page.getByRole('heading', { name: 'Equity Scanner' })).toBeVisible();
  await expect(page.getByRole('combobox', { name: 'Universe' })).toHaveValue('portfolio');
  await expect(page.getByRole('heading', { name: 'No matching portfolio equities' })).toBeVisible();
  expect(rowsRequests).toEqual([]);

  await page.getByRole('combobox', { name: 'Universe' }).selectOption('nse');
  await expect(page.getByRole('heading', { name: 'Published scanner results' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Refresh', exact: true })).toBeVisible();
  expect(rowsRequests).toEqual([listings.map((item) => item.instrumentKey)]);
  await expect(page.getByRole('button', { name: 'All Passed' })).toHaveClass(/active/);
  await page.getByRole('button', { name: 'Ready for AI' }).click();
  await expect(page.locator('.holdings-table tbody')).toContainText('ALPHA');
  await expect(page.getByText('Showing 1–10 of 12')).toBeVisible();
  const tickerFilter = page.locator('summary[aria-label="Filter STOCK"]');
  await tickerFilter.click();
  await page.getByRole('searchbox', { name: 'Filter STOCK' }).fill('BETA');
  await expect(page.locator('.holdings-table tbody')).toContainText('BETA');
  await expect(page.locator('.holdings-table tbody')).not.toContainText('ALPHA');
  await page.getByRole('button', { name: 'Clear filters' }).click();
  await expect(page.locator('.holdings-table tbody')).toContainText('ALPHA');
  await expect(page.getByText('Showing 1–10 of 12')).toBeVisible();

  await page.getByRole('button', { name: 'Add filters' }).click();
  await page.getByRole('searchbox', { name: 'Search fields' }).fill('Sma 50');
  await page.getByLabel('Features · Sma 50').check();
  await page.getByRole('button', { name: 'Apply selected columns' }).click();
  await expect(page.getByRole('button', { name: 'Sort by Features · Sma 50' })).toBeVisible();

  await page.getByRole('button', { name: 'Sort by PRICE' }).click();
  await expect(page.locator('th').filter({ has: page.getByRole('button', { name: 'Sort by PRICE' }) }))
    .toHaveAttribute('aria-sort', 'descending');

  await page.getByRole('button', { name: 'Next page' }).click();
  await expect(page.locator('.holdings-table tbody')).toContainText('BETA');
  await expect(page.getByText('Showing 11–12 of 12')).toBeVisible();
  await page.getByRole('checkbox', { name: 'Select BETA' }).check();
  await page.getByRole('button', { name: 'Add to Cart' }).click();
  await expect(page.getByRole('status')).toContainText('1 stock(s) added to Cart');
  await page.getByRole('button', { name: 'Expand details for ALPHA' }).click();
  await expect(page.locator('.scanner-row-details')).toContainText('ALPHA Industries');

  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: 'test-results/explore-scanner-1440x900.png' });
  await page
    .locator('.table-container')
    .evaluate((element) => element.scrollIntoView({ block: 'center' }));
  await page.screenshot({ path: 'test-results/explore-scanner-1440x900-results.png' });

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.locator('.holdings-table tbody')).toContainText('ALPHA');
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: 'test-results/explore-scanner-390x844.png' });
  await page.locator('.table-container').scrollIntoViewIfNeeded();
  await expect(page.locator('.holdings-table tbody')).toContainText('ALPHA');
  await page.screenshot({ path: 'test-results/explore-scanner-390x844-results.png' });
  const dimensions = await page.evaluate(() => ({
    pageWidth: document.documentElement.scrollWidth,
    viewportWidth: document.documentElement.clientWidth,
    tableWidth: document.querySelector('.table-container')?.scrollWidth ?? 0,
    tableViewportWidth: document.querySelector('.table-container')?.clientWidth ?? 0,
  }));
  expect(dimensions.pageWidth).toBeLessThanOrEqual(dimensions.viewportWidth);
  expect(dimensions.tableWidth).toBeGreaterThan(dimensions.tableViewportWidth);
});
