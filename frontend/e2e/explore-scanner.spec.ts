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
})).concat([{
  ticker: 'BSE_ONLY',
  instrumentKey: 'BSE_EQ|BSE_ONLY',
  exchange: 'BSE',
  sector: 'Industrials',
  isFno: false,
}]);

const row = (item: (typeof listings)[number], recommendation: string) => ({
  ...item,
  price: item.ticker === 'ALPHA' ? 1234567.895 : 120,
  dailyChangePct: item.ticker === 'DELTA' ? -2.345 : 1.2,
  oneMonthChangePct: 3.4,
  threeMonthChangePct: 5.6,
  relativeVolume: item.ticker === 'ALPHA' ? 1.49 : item.ticker === 'ZETA' ? null : 1.6,
  rsi14: 54,
  positiveChecks: 12,
  signalScore: 0.8,
  recommendation: item.ticker === 'ZETA' ? 'WATCH' : recommendation,
  horizon: item.ticker === 'BETA' ? '3–12M' : '3Y+',
  fundGrade: 'A',
  piotroskiF: item.ticker === 'GAMMA' ? 6 : 7,
  gateReason: 'JEV passed',
  stage2Passed: true,
  isLocked: false,
  historyBars: 120,
  updatedAt: '2025-01-01T10:00:00Z',
  instrument: { name: `${item.ticker} Industries` },
  quote: { last_price: item.ticker === 'ALPHA' ? 1234567.895 : 120 },
  features: { sma_50: 110 },
  fundamentals: { piotroski_f: 7 },
  decision: {
    passed: true,
    signal_tier: 'STRONG_BUY',
    score: 85.7,
    reject_reasons: [],
    features: { rsi_14: 54 },
  },
  enrichment: { source: 'published' },
  macro: {},
  macroFetchedAt: null,
});

test('Explore loads only the selected source universe and keeps table scrolling inside its panel', async ({
  page,
}, testInfo) => {
  const rowsRequests: string[][] = [];
  const rowsSettings: Array<Record<string, unknown>> = [];
  const prohibitedRequests: string[] = [];
  page.on('request', (request) => {
    const { pathname } = new URL(request.url());
    if (
      (request.method() === 'POST' && /\/cart(?:\/|$)/i.test(pathname))
      || /\/(?:ai|thesis)(?:\/|$)/i.test(pathname)
    ) {
      prohibitedRequests.push(`${request.method()} ${pathname}`);
    }
  });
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
    const body = route.request().postDataJSON() as {
      instrumentKeys: string[];
      jevSettings: Record<string, unknown>;
    };
    rowsRequests.push(body.instrumentKeys);
    rowsSettings.push(body.jevSettings);
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        success: true,
        data: {
          status: 'AVAILABLE',
          batchId: 'published-e2e',
          rows: listings
            .filter((item) => body.instrumentKeys.includes(item.instrumentKey))
            .map((item) => row(item, item.ticker === 'ALPHA' ? 'STRONG BUY' : 'BUY')),
          message: null,
        },
      }),
    });
  });
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/equities');
  const universe = page.getByRole('combobox', { name: 'Choose which stocks to scan' });
  await expect(page.getByRole('region', { name: 'Scanner universe and filters' })).toBeVisible();
  await expect(universe).toHaveValue('select');
  await expect(page.getByRole('heading', { name: 'Choose a research universe' })).toBeVisible();
  expect(rowsRequests).toEqual([]);

  await expect(universe.locator('option')).toHaveText([
    'Select stocks to scan',
    'All listed stocks (NSE + BSE)',
    'NSE-listed stocks',
    'BSE-listed stocks',
    'Portfolio holdings',
    'Pick individual stocks',
  ]);
  await universe.selectOption('portfolio');
  await expect(page.getByRole('heading', { name: 'No matching portfolio equities' })).toBeVisible();
  expect(rowsRequests).toEqual([]);

  await universe.selectOption('nse');
  await expect(page.getByRole('heading', { name: 'Published scanner results' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Refresh', exact: true })).toBeVisible();
  const nseListings = listings.filter((item) => item.exchange === 'NSE');
  expect(rowsRequests).toEqual([nseListings.map((item) => item.instrumentKey)]);
  await expect(page.getByText('Scanner snapshot: 01 Jan 2025, 15:30 IST')).toBeVisible();
  await expect(page.getByRole('button', { name: /Universe 12 \/ 12/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Live Pulse 12 \/ 12/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Technical Screen P12 \/ 12/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /Enrichment: 12 of 12/ })).toBeVisible();
  await expect(page.getByRole('button', { name: 'AI Thesis 12' })).toBeVisible();

  const enrichmentRequestsBefore = rowsRequests.length;
  await page.getByRole('button', { name: /Enrichment:/ }).click();
  await expect(page.getByRole('heading', { name: 'Published Stage 3 enrichment records' })).toBeVisible();
  await expect(page.getByText('12 published records from 12 Stage 2 eligible rows.')).toBeVisible();
  expect(rowsRequests).toHaveLength(enrichmentRequestsBefore + 1);
  await page.getByRole('button', { name: /Enrichment:/ }).click();
  await page.getByRole('button', { name: /Enrichment:/ }).click();
  expect(rowsRequests).toHaveLength(enrichmentRequestsBefore + 1);

  await expect(page.getByRole('button', { name: 'All Passed' })).toHaveClass(/active/);
  await page.getByRole('button', { name: 'Ready for AI' }).click();
  await expect(page.locator('.holdings-table tbody')).toContainText('ALPHA');
  await expect(page.locator('.holdings-table tbody')).not.toContainText('ZETA');
  await expect(page.getByText('Showing 1–10 of 11')).toBeVisible();
  await page.getByRole('button', { name: /High-Volume Breakouts/ }).click();
  await expect(page.locator('.holdings-table tbody')).not.toContainText('ALPHA');
  await expect(page.locator('.holdings-table tbody')).not.toContainText('ZETA');
  await expect(page.getByText('Showing 1–10 of 10')).toBeVisible();
  await page.getByRole('button', { name: /Long-Term Compounders/ }).click();
  await expect(page.locator('.holdings-table tbody')).not.toContainText('BETA');
  await expect(page.locator('.holdings-table tbody')).not.toContainText('GAMMA');
  await expect(page.getByText('Showing 1–10 of 10')).toBeVisible();
  await page.getByRole('button', { name: 'All Passed' }).click();

  const tickerFilter = page.locator('summary[aria-label="Filter STOCK"]');
  await tickerFilter.click();
  await page.getByRole('searchbox', { name: 'Filter STOCK' }).fill('BETA');
  await expect(page.locator('.holdings-table tbody')).toContainText('BETA');
  await expect(page.locator('.holdings-table tbody')).not.toContainText('ALPHA');
  await page.getByRole('button', { name: 'Clear filters' }).click();
  await expect(page.locator('.holdings-table tbody')).toContainText('ALPHA');
  await expect(page.getByText('Showing 1–10 of 12')).toBeVisible();
  const alphaRow = page.locator('.holdings-table tbody tr').filter({ hasText: 'ALPHA' });
  await expect(alphaRow).toContainText('₹12,34,567.90');
  await expect(alphaRow.locator('[data-financial-sign]').first()).toHaveAttribute(
    'data-financial-sign',
    'positive',
  );
  const deltaRow = page.locator('.holdings-table tbody tr').filter({ hasText: 'DELTA' });
  await expect(deltaRow.locator('[data-financial-sign]').first()).toHaveAttribute(
    'data-financial-sign',
    'negative',
  );
  await page.getByRole('searchbox', { name: 'Filter STOCK' }).fill('ZETA');
  const zetaRow = page.locator('.holdings-table tbody tr').filter({ hasText: 'ZETA' });
  await expect(zetaRow).toBeVisible();
  const volumeColumnIndex = await page
    .locator('.holdings-table thead tr:first-child th')
    .evaluateAll((headers) =>
      headers.findIndex((header) => header.textContent?.includes('REL VOL')),
    );
  await expect(zetaRow.locator('td').nth(volumeColumnIndex)).toHaveText('—');
  await page.getByRole('button', { name: 'Clear filters' }).click();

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
  await page.getByLabel('Records per page').selectOption('25');
  await expect(page.getByText('Showing 1–12 of 12')).toBeVisible();
  await page.getByLabel('Records per page').selectOption('10');
  await page.getByRole('button', { name: 'Next page' }).click();
  await page.getByRole('checkbox', { name: 'Select BETA' }).check();
  await page.getByRole('button', { name: 'Previous page' }).click();
  await page.getByRole('button', { name: 'Expand details for ALPHA' }).click();
  await expect(page.locator('.scanner-row-details')).toContainText('ALPHA Industries');
  const jevDetails = page.locator(
    '.scanner-row-details [data-detail-group="Jev screening"]',
  );
  await jevDetails.locator('summary').click();
  await expect(jevDetails).toContainText('STRONG_BUY · 85.7/100');
  await expect(jevDetails).toContainText('On · ₹20.00');
  await expect(jevDetails).toContainText('On · 0.75%');
  await expect(jevDetails).toContainText('On · 50,000 shares');
  await expect(jevDetails).toContainText('On · 18.0');
  await expect(jevDetails).toContainText('On · 61.8');
  await expect(jevDetails).toContainText('On · 4');
  await expect(jevDetails).toContainText('On · 1.81');
  await expect(jevDetails).toContainText('On · 25.00%');
  await expect(jevDetails).toContainText('Rejection reasons');
  await expect(jevDetails.locator('.scanner-detail-info').nth(1))
    .toHaveAttribute('title', 'Configured deterministic gatekeeper threshold.');
  await page.screenshot({
    path: testInfo.outputPath('explore-jev-screening-1440x900.png'),
    fullPage: true,
  });

  const rules = page.locator('details.jev-settings-popover');
  await page.locator('details.jev-settings-popover > summary[aria-label="Configure JEV settings"]').click();
  const dialog = page.getByRole('dialog', { name: 'JEV settings' });
  await expect(dialog).toBeVisible();
  await expect(dialog.locator('.jev-settings-grid .jev-setting-control')).toHaveCount(9);
  const historyBars = dialog.getByRole('spinbutton', { name: 'Required history bars' });
  await expect(historyBars).toHaveValue('50');
  await expect(historyBars).toHaveAttribute('min', '50');
  await expect(historyBars).toHaveAttribute('step', '10');
  const minPrice = dialog.getByRole('spinbutton', { name: 'Min price (₹) threshold' });
  await minPrice.fill('35');
  await minPrice.dispatchEvent('change');
  await expect(minPrice).toHaveValue('35');
  await historyBars.fill('60');
  await historyBars.dispatchEvent('change');
  await expect(historyBars).toHaveValue('60');
  const maxSpreadToggle = dialog.getByRole('checkbox', { name: 'Enable Max spread (%)' });
  await maxSpreadToggle.uncheck();
  await expect(dialog.getByRole('spinbutton', { name: 'Max spread (%) threshold' })).toBeDisabled();
  await expect(jevDetails).toContainText('Off · 0.75%');
  await maxSpreadToggle.check();
  await expect(dialog.getByRole('spinbutton', { name: 'Max spread (%) threshold' })).toBeEnabled();
  const priceInfo = dialog.locator('.jev-info-icon').first();
  await expect(priceInfo).toHaveAttribute('title', 'Reject stocks priced below this value.');
  await priceInfo.hover();
  await expect(dialog.getByRole('button', { name: 'Close JEV settings' })).toBeVisible();
  await dialog.getByRole('button', { name: 'Close JEV settings' }).click();
  await expect(rules).not.toHaveAttribute('open', '');
  await expect(jevDetails).toContainText('On · ₹35.00');
  await page.locator('details.jev-settings-popover > summary[aria-label="Configure JEV settings"]').click();
  const reopenedRules = page.getByRole('dialog', { name: 'JEV settings' });
  await expect(reopenedRules.getByRole('spinbutton', { name: 'Min price (₹) threshold' })).toHaveValue('35');
  await expect(reopenedRules.getByRole('spinbutton', { name: 'Required history bars' })).toHaveValue('60');
  await expect.poll(() => rowsSettings[rowsSettings.length - 1]?.minHistoryBars).toBe(60);
  expect(rowsSettings[rowsSettings.length - 1]).toMatchObject({
    minLastPrice: 35,
    minHistoryBars: 60,
    enableMaxSpreadPct: true,
  });
  await page.getByRole('button', { name: 'Close JEV settings' }).click();

  await universe.selectOption('bse');
  await expect(page.locator('.holdings-table tbody')).toContainText('BSE_ONLY');
  await expect(page.getByRole('button', { name: /Universe 1 \/ 1/ })).toBeVisible();
  await universe.selectOption('all');
  await expect(page.getByRole('button', { name: /Universe 13 \/ 13/ })).toBeVisible();
  await universe.selectOption('individual');
  await expect(page.getByRole('searchbox', { name: 'Find a published equity' })).toBeVisible();
  await page.getByRole('searchbox', { name: 'Find a published equity' }).fill('BETA');
  await page.getByRole('checkbox', { name: /BETA · NSE/ }).check();
  await expect(page.getByRole('button', { name: /Universe 1 \/ 1/ })).toBeVisible();

  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: testInfo.outputPath('explore-scanner-1440x900.png') });
  await page
    .locator('.table-container')
    .evaluate((element) => element.scrollIntoView({ block: 'center' }));
  await page.screenshot({ path: testInfo.outputPath('explore-scanner-1440x900-results.png') });

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.locator('.holdings-table tbody')).toContainText('BETA');
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.screenshot({ path: testInfo.outputPath('explore-scanner-390x844.png') });
  await page.locator('.table-container').scrollIntoViewIfNeeded();
  await expect(page.locator('.holdings-table tbody')).toContainText('BETA');
  await page.screenshot({ path: testInfo.outputPath('explore-scanner-390x844-results.png') });
  const dimensions = await page.evaluate(() => ({
    pageWidth: document.documentElement.scrollWidth,
    viewportWidth: document.documentElement.clientWidth,
    tableWidth: document.querySelector('.table-container')?.scrollWidth ?? 0,
    tableViewportWidth: document.querySelector('.table-container')?.clientWidth ?? 0,
  }));
  expect(dimensions.pageWidth).toBeLessThanOrEqual(dimensions.viewportWidth);
  expect(dimensions.tableWidth).toBeGreaterThan(dimensions.tableViewportWidth);
  expect(prohibitedRequests).toEqual([]);
});

test('Explore distinguishes a valid empty result from a failed published-row request', async ({
  page,
}) => {
  let failRows = false;
  let rowsRequestCount = 0;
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
          batchId: 'empty-and-error-e2e',
          publishedAt: '2025-01-01T10:00:00Z',
          totalSymbols: 2,
          stats: {},
          listings: [listings[0], listings[listings.length - 1]],
          message: null,
        },
      }),
    }),
  );
  await page.route('**/api/v1/equities/scanner/snapshot/rows', async (route) => {
    rowsRequestCount += 1;
    if (failRows) {
      await route.fulfill({
        status: 503,
        contentType: 'application/json',
        body: JSON.stringify({ message: 'Synthetic research-store outage' }),
      });
      return;
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        success: true,
        data: {
          status: 'AVAILABLE',
          batchId: 'empty-and-error-e2e',
          rows: [],
          message: null,
        },
      }),
    });
  });

  await page.goto('/equities');
  const universe = page.getByRole('combobox', { name: 'Choose which stocks to scan' });
  await universe.selectOption('all');
  await expect.poll(() => rowsRequestCount).toBe(1);
  await expect(page.getByRole('heading', { name: 'No published scanner rows' })).toBeVisible();
  await expect(page.getByRole('alert')).toHaveCount(0);

  failRows = true;
  await universe.selectOption('nse');
  await expect.poll(() => rowsRequestCount).toBe(2);
  await expect(page.getByRole('alert')).toBeVisible();
  await expect(page.getByRole('heading', { name: 'No published scanner rows' })).toBeVisible();
  await expect(page.getByText('Loading...', { exact: true })).toHaveCount(0);
});
