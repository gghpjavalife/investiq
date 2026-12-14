import { expect, test } from './fixtures';

const listings = [
  {
    ticker: 'ALPHA',
    instrumentKey: 'NSE_EQ|ALPHA',
    exchange: 'NSE',
    sector: 'Technology',
    isFno: false,
  },
  {
    ticker: 'BETA',
    instrumentKey: 'NSE_EQ|BETA',
    exchange: 'NSE',
    sector: 'Industrials',
    isFno: true,
  },
];

const row = (ticker: string, recommendation: string) => ({
  ...listings.find((item) => item.ticker === ticker)!,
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
  instrument: { name: `${ticker} Industries` },
  quote: { last_price: 120 },
  features: { sma50: 110 },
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
          totalSymbols: 2813,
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
          rows: [row('ALPHA', 'STRONG BUY'), row('BETA', 'BUY')],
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
  expect(rowsRequests).toEqual([['NSE_EQ|ALPHA', 'NSE_EQ|BETA']]);
  await expect(page.getByRole('button', { name: 'All Passed' })).toHaveClass(/active/);
  await page.getByRole('button', { name: 'Ready for AI' }).click();
  await expect(page.getByText('ALPHA Industries')).toBeVisible();

  await page.getByText('Add Filters', { exact: false }).click();
  await page.getByLabel('Stock / ticker').fill('BETA');
  await expect(page.getByText('BETA Industries')).toBeVisible();
  await page.getByRole('button', { name: 'Clear Filters' }).click();
  await expect(page.getByText('ALPHA Industries')).toBeVisible();
  await expect(page.getByText('BETA Industries')).toBeVisible();
  await page.locator('.column-filter-panel summary').click();
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: 'test-results/explore-scanner-1440x900.png' });
  await page
    .locator('.table-scroll')
    .evaluate((element) => element.scrollIntoView({ block: 'center' }));
  await page.screenshot({ path: 'test-results/explore-scanner-1440x900-results.png' });

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByText('ALPHA Industries')).toBeVisible();
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: 'test-results/explore-scanner-390x844.png' });
  await page.locator('.table-scroll').scrollIntoViewIfNeeded();
  await expect(page.getByText('ALPHA Industries')).toBeVisible();
  await page.screenshot({ path: 'test-results/explore-scanner-390x844-results.png' });
  const dimensions = await page.evaluate(() => ({
    pageWidth: document.documentElement.scrollWidth,
    viewportWidth: document.documentElement.clientWidth,
    tableWidth: document.querySelector('.table-scroll')?.scrollWidth ?? 0,
    tableViewportWidth: document.querySelector('.table-scroll')?.clientWidth ?? 0,
  }));
  expect(dimensions.pageWidth).toBeLessThanOrEqual(dimensions.viewportWidth);
  expect(dimensions.tableWidth).toBeGreaterThan(dimensions.tableViewportWidth);
});
