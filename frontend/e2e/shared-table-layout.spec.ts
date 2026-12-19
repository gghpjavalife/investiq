import { expect, test } from './fixtures';

const listings = ['ALPHA', 'BETA'].map((ticker, index) => ({
  ticker,
  instrumentKey: `NSE_EQ|${ticker}`,
  exchange: 'NSE',
  sector: index === 0 ? 'Technology' : 'Industrials',
  isFno: ticker === 'BETA',
}));

const scannerRows = listings.map((item) => ({
  ...item,
  price: 120,
  dailyChangePct: 1.2,
  oneMonthChangePct: 3.4,
  threeMonthChangePct: 5.6,
  relativeVolume: item.ticker === 'ALPHA' ? null : 1.6,
  rsi14: 54,
  positiveChecks: 12,
  signalScore: 0.8,
  recommendation: 'BUY',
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
}));

const portfolioHolding = {
  symbol: 'SAMPLE',
  exchange: 'NSE',
  assetType: 'Equity' as const,
  quantity: 10,
  averageCost: 100,
  marketPrice: 110,
  marketValue: 1100,
  profitLoss: 100,
  returnPercentage: 10,
  allocationPercentage: 100,
  action: 'BUY',
  dailyChangePercentage: 1.2,
  oneMonthChangePercentage: 3.4,
  threeMonthChangePercentage: 5.6,
  horizon: '3Y+',
  positiveChecks: 12,
  gateReason: 'JEV passed',
  aiReview: 'Not requested',
  fno: true,
  researchStatus: 'VERIFIED',
  enrichment: {
    details: {
      features: { last_price: 110, atr_14: 5, sma_20: 100 },
      fundamentals: { values: { piotroski_f_score: 8, roe: 12.5 } },
      stage3Enrichment: {
        derivatives: { pcr: 0.9 },
        news_and_consensus: {
          analyst_consensus: 'Buy',
          recent_headlines: [{ title: 'Saved fixture headline' }],
        },
      },
    },
  },
};

const mutualFundHolding = {
  ...portfolioHolding,
  symbol: 'INDEX FUND',
  assetType: 'Mutual fund' as const,
  quantity: 4,
  averageCost: 75,
  marketPrice: 100,
  marketValue: 400,
  profitLoss: 100,
  returnPercentage: 33.33,
  allocationPercentage: 0,
  action: null,
  researchStatus: null,
  enrichment: null,
};

async function seedPortfolioHoldings(page: import('@playwright/test').Page) {
  await page.evaluate(
    async (holdings) => {
      const opening = indexedDB.open('investiq-local');
      const database = await new Promise<IDBDatabase>((resolve, reject) => {
        opening.onsuccess = () => resolve(opening.result);
        opening.onerror = () => reject(opening.error);
      });
      if (!database.objectStoreNames.contains('portfolio')) {
        database.close();
        throw new Error('The local portfolio store was not initialized.');
      }
      const transaction = database.transaction('portfolio', 'readwrite');
      const portfolio = {
        grossExposure: 1100,
        netMarketValue: 1100,
        investedValue: 1000,
        profitLoss: 100,
        returnPercentage: 10,
        holdings,
      };
      const fetchedAt = '2025-01-01T10:00:00Z';
      const accountIdentity = {
        displayName: 'Synthetic layout fixture',
        identifier: 'layout-fixture',
      };
      const feedDiagnostics = {};
      const snapshotKey = 'broker-sync:UPSTOX:layout-fixture';
      const snapshot = {
        broker: 'UPSTOX',
        availableCash: 0,
        holdings: portfolio,
        positions: { ...portfolio, holdings: [] },
        mutualFunds: { ...portfolio, holdings: [] },
        portfolio,
        fetchedAt,
        accountIdentity,
        attemptedAt: fetchedAt,
        lastSuccessfulSyncAt: fetchedAt,
        nextAutoRefreshAt: fetchedAt,
        feedDiagnostics,
      };
      transaction.objectStore('portfolio').put(holdings, 'holdings');
      transaction.objectStore('portfolio').put(snapshot, snapshotKey);
      transaction.objectStore('portfolio').put(
        {
          metadata: {
            broker: 'UPSTOX',
            accountIdentity,
            fetchedAt,
            attemptedAt: fetchedAt,
            lastSuccessfulSyncAt: fetchedAt,
            nextAutoRefreshAt: fetchedAt,
            feedDiagnostics,
          },
          snapshotKey,
        },
        'broker-sync-metadata:UPSTOX',
      );
      await new Promise<void>((resolve, reject) => {
        transaction.oncomplete = () => resolve();
        transaction.onerror = () => reject(transaction.error);
        transaction.onabort = () => reject(transaction.error);
      });
      database.close();
    },
    [portfolioHolding, mutualFundHolding],
  );
}

async function measureTable(page: import('@playwright/test').Page) {
  return page.locator('app-gghp-data-table .table-container').evaluate((element) => {
    const container = element as HTMLElement;
    const table = container.querySelector('table') as HTMLTableElement;
    const header = table.tHead?.rows[0];
    const filter = table.tHead?.rows[1];
    const row = table.tBodies[0]?.rows[0];
    const footer = table.parentElement?.parentElement?.querySelector('.holdings-table-footer');
    const rectangle = (item: Element | undefined) => {
      if (!item) {
        return null;
      }
      const bounds = item.getBoundingClientRect();
      return { width: Math.round(bounds.width), height: Math.round(bounds.height) };
    };
    const textAlignments = (elements: Element[]) =>
      elements.map((element) => getComputedStyle(element).textAlign);
    const leftOffsets = (selector: string) =>
      Array.from(table.querySelectorAll(selector)).map((control) => {
        const cell = control.closest('th, td');
        if (!cell) {
          return Number.NaN;
        }
        const cellBounds = cell.getBoundingClientRect();
        const contentLeft = cellBounds.left + Number.parseFloat(getComputedStyle(cell).paddingLeft);
        return Math.round((control.getBoundingClientRect().left - contentLeft) * 100) / 100;
      });
    const headerButtons = Array.from(header?.querySelectorAll('button') ?? []);
    return {
      viewportWidth: document.documentElement.clientWidth,
      pageWidth: document.documentElement.scrollWidth,
      table: rectangle(table),
      container: {
        width: container.clientWidth,
        scrollWidth: container.scrollWidth,
        overflowX: getComputedStyle(container).overflowX,
      },
      header: rectangle(header),
      filter: rectangle(filter),
      row: rectangle(row),
      pagination: rectangle(footer ?? undefined),
      paginationButtonHeights: Array.from(
        footer?.querySelectorAll('.pagination-controls button') ?? [],
      ).map((button) => Math.round(button.getBoundingClientRect().height)),
      footerButtonHeights: Array.from(footer?.querySelectorAll('button') ?? []).map((button) =>
        Math.round(button.getBoundingClientRect().height),
      ),
      headerWidths: Array.from(header?.cells ?? []).map((cell) =>
        Math.round(cell.getBoundingClientRect().width),
      ),
      filterWidths: Array.from(filter?.cells ?? []).map((cell) =>
        Math.round(cell.getBoundingClientRect().width),
      ),
      rowWidths: Array.from(row?.cells ?? []).map((cell) =>
        Math.round(cell.getBoundingClientRect().width),
      ),
      columns: Array.from(header?.cells ?? []).map((cell) => ({
        label: cell.textContent?.trim().replace(/\s+/g, ' ') ?? '',
        width: Math.round(cell.getBoundingClientRect().width),
      })),
      alignment: {
        headerCells: textAlignments(Array.from(table.querySelectorAll('thead tr:first-child th'))),
        headerButtons: headerButtons.map((button) => ({
          textAlign: getComputedStyle(button).textAlign,
          justifyContent: getComputedStyle(button).justifyContent,
        })),
        filterCells: textAlignments(Array.from(table.querySelectorAll('.column-filter-row th'))),
        filterLabels: textAlignments(
          Array.from(table.querySelectorAll('.column-filter-details > summary')),
        ),
        filterControls: textAlignments(
          Array.from(
            table.querySelectorAll(
              '.column-filter input, .column-filter select, .cart-stepper input',
            ),
          ),
        ),
        filterContainers: Array.from(table.querySelectorAll('.column-filter')).map(
          (element) => getComputedStyle(element).justifyContent,
        ),
        dataCells: textAlignments(Array.from(table.querySelectorAll('tbody td'))),
        missingValues: textAlignments(
          Array.from(table.querySelectorAll('tbody td')).filter(
            (cell) => cell.textContent?.trim() === '—',
          ),
        ),
        selectionOffsets: leftOffsets('.selection-cell input'),
        expansionOffsets: leftOffsets('.expansion-cell .expansion-toggle'),
        cartControlGroups: Array.from(
          table.querySelectorAll('.cart-quantities, .cart-row-actions'),
        ).map((element) => getComputedStyle(element).justifyContent),
      },
    };
  });
}

test('measures rendered Portfolio, Explore, and Cart tables with isolated fixtures', async ({
  page,
}, testInfo) => {
  const syncRequests: string[] = [];
  let useSavedBrokerSnapshot = false;
  await page.route('**/api/v1/**', async (route) => {
    const request = route.request();
    const { pathname } = new URL(request.url());
    if (pathname === '/api/v1/auth/session') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: {
            authenticated: true,
            mode: 'local',
            storageScope: 'local',
            displayName: 'Local layout fixture',
          },
        }),
      });
      return;
    }
    if (pathname === '/api/v1/brokers') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: useSavedBrokerSnapshot
            ? [
                {
                  id: 'UPSTOX',
                  displayName: 'Upstox',
                  authMethod: 'UPSTOX_OAUTH2',
                  capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
                  connectionStatus: 'CONNECTED',
                  connectionMessage: 'Synthetic saved snapshot',
                  configurationSaved: true,
                  credentialStorageAvailable: true,
                  authorizationAvailable: true,
                },
              ]
            : [],
        }),
      });
      return;
    }
    if (pathname.endsWith('/sync') && request.method() === 'POST') {
      syncRequests.push(pathname);
      await route.fulfill({ status: 409, body: 'Broker sync is disabled in this fixture.' });
      return;
    }
    if (pathname === '/api/v1/portfolio/calculate' && request.method() === 'POST') {
      const body = request.postDataJSON() as {
        holdings: Array<Record<string, unknown>>;
      };
      const calculatedHoldings = body.holdings.map((holding) => {
        const quantity = Number(holding.quantity);
        const averageCost = Number(holding.averageCost);
        const marketPrice = Number(holding.marketPrice);
        const marketValue = quantity * marketPrice;
        const investedValue = quantity * averageCost;
        return {
          ...holding,
          marketValue,
          profitLoss: marketValue - investedValue,
          returnPercentage:
            investedValue === 0 ? 0 : ((marketValue - investedValue) / investedValue) * 100,
        };
      });
      const investedValue = calculatedHoldings.reduce(
        (total, holding) => total + Number(holding.quantity) * Number(holding.averageCost),
        0,
      );
      const marketValue = calculatedHoldings.reduce(
        (total, holding) => total + Number(holding.marketValue),
        0,
      );
      const holdings = calculatedHoldings.map((holding) => ({
        ...holding,
        allocationPercentage:
          marketValue === 0 ? 0 : Number(holding.marketValue) / marketValue * 100,
      }));
      const profitLoss = marketValue - investedValue;
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: {
            grossExposure: marketValue,
            netMarketValue: marketValue,
            investedValue,
            profitLoss,
            returnPercentage: investedValue === 0 ? 0 : (profitLoss / investedValue) * 100,
            holdings,
          },
        }),
      });
      return;
    }
    if (pathname === '/api/v1/equities/scanner/snapshot/catalog') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: {
            status: 'AVAILABLE',
            batchId: 'layout-fixture',
            publishedAt: '2025-01-01T10:00:00Z',
            totalSymbols: listings.length,
            stats: {},
            listings,
            message: null,
          },
        }),
      });
      return;
    }
    if (pathname === '/api/v1/equities/scanner/snapshot/rows') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: {
            status: 'AVAILABLE',
            batchId: 'layout-fixture',
            rows: scannerRows,
            message: null,
          },
        }),
      });
      return;
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ success: true, data: {} }),
    });
  });

  await page.setViewportSize({ width: 1920, height: 1128 });
  await page.goto('/dashboard');
  await page.locator('app-dashboard').waitFor();
  await seedPortfolioHoldings(page);
  useSavedBrokerSnapshot = true;
  await page.reload();
  await expect(page.locator('app-gghp-data-table .holdings-table tbody tr')).toContainText(
    'SAMPLE',
  );
  const portfolio = await measureTable(page);
  console.log('PORTFOLIO_LAYOUT_AFTER', JSON.stringify(portfolio));
  await page.screenshot({ path: testInfo.outputPath('portfolio-after.png') });
  await page.getByRole('button', { name: 'Expand details for SAMPLE' }).click();
  await expect(page.getByRole('region', { name: 'Details for SAMPLE' })).toBeVisible();
  await expect(page.locator('.holding-detail-panel')).toContainText('₹1,000.00');
  await expect(page.locator('.holding-detail-panel')).toContainText('₹1,100.00');
  await expect(page.locator('.holding-detail-panel')).toContainText('Portfolio Weight %');
  await expect(page.locator('.holding-detail-panel')).toContainText('3M %');
  await page.locator('.holding-detail-panel').scrollIntoViewIfNeeded();
  await page.screenshot({ path: testInfo.outputPath('portfolio-details-desktop.png') });
  await page.getByRole('tab', { name: 'Technicals & Gate' }).click();
  await expect(page.locator('.holding-detail-panel')).toContainText('100.00 · Positive');
  await page.getByRole('tab', { name: 'Fundamentals' }).click();
  await expect(page.locator('.holding-detail-panel')).toContainText('Piotroski F-Score');
  await page.getByRole('tab', { name: 'Options & News' }).click();
  await expect(page.locator('.holding-detail-panel')).toContainText('Saved fixture headline');
  await expect(page.locator('.holding-detail-panel')).toContainText('Analyst consensus');
  await page.getByRole('tab', { name: /Mutual Funds/ }).click();
  const fundRow = page
    .locator('.holdings-table tbody tr')
    .filter({ hasText: 'INDEX FUND' });
  await expect(fundRow).toContainText('Not rated');
  await expect(fundRow).toHaveAttribute('data-return-tint', 'strong-gain');
  await page.screenshot({ path: testInfo.outputPath('mutual-funds-portfolio-after.png') });
  await page.getByRole('tab', { name: /Equities/ }).click();
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByRole('region', { name: 'Details for SAMPLE' })).toBeVisible();
  await page.locator('.holding-detail-panel').scrollIntoViewIfNeeded();
  await page.screenshot({ path: testInfo.outputPath('portfolio-details-mobile.png') });
  await page.setViewportSize({ width: 1920, height: 1128 });

  await page.goto('/equities');
  await page.locator('.universe-control select').selectOption('nse');
  await expect(page.locator('app-gghp-data-table .holdings-table tbody')).toContainText('ALPHA');
  const explore = await measureTable(page);
  console.log('EXPLORE_LAYOUT_AFTER', JSON.stringify(explore));
  await page.screenshot({ path: testInfo.outputPath('explore-after.png') });
  await page.getByRole('checkbox', { name: 'Select ALPHA' }).check();
  await page.getByRole('button', { name: 'Add to Cart' }).click();
  await expect(page.getByRole('status')).toContainText('1 stock(s) added to Cart');

  await page.goto('/watchlists-cart');
  await expect(page.locator('app-gghp-data-table .holdings-table tbody')).toContainText('ALPHA');
  const cart = await measureTable(page);
  console.log('CART_LAYOUT_AFTER', JSON.stringify(cart));
  await page.screenshot({ path: testInfo.outputPath('cart-after.png') });

  expect(portfolio.table?.width ?? 0).toBeLessThan(1800);
  expect(explore.table?.width ?? 0).toBeLessThan(1450);
  expect(cart.table?.width ?? 0).toBeLessThanOrEqual(cart.container.width + 40);
  for (const layout of [portfolio, explore, cart]) {
    const startsAtLeft = (value: string) => ['flex-start', 'flow-start'].includes(value);
    expect(layout.rowWidths).toEqual(layout.headerWidths);
    if (layout.filterWidths.length > 0) {
      expect(layout.filterWidths).toEqual(layout.headerWidths);
    }
    expect(layout.alignment.headerCells.every((alignment) => alignment === 'left')).toBe(true);
    expect(
      layout.alignment.headerButtons.every(
        ({ textAlign, justifyContent }) => textAlign === 'left' && startsAtLeft(justifyContent),
      ),
    ).toBe(true);
    expect(layout.alignment.filterCells.every((alignment) => alignment === 'left')).toBe(true);
    expect(layout.alignment.filterLabels.every((alignment) => alignment === 'left')).toBe(true);
    expect(layout.alignment.filterControls.every((alignment) => alignment === 'left')).toBe(true);
    expect(layout.alignment.filterContainers.every(startsAtLeft)).toBe(true);
    expect(layout.alignment.dataCells.every((alignment) => alignment === 'left')).toBe(true);
    expect(layout.alignment.missingValues.every((alignment) => alignment === 'left')).toBe(true);
    expect(layout.alignment.selectionOffsets.every((offset) => Math.abs(offset) <= 1)).toBe(true);
    expect(layout.alignment.expansionOffsets.every((offset) => Math.abs(offset) <= 1)).toBe(true);
    expect(layout.alignment.cartControlGroups.every(startsAtLeft)).toBe(true);
  }
  expect(explore.alignment.selectionOffsets.length).toBeGreaterThan(0);
  expect(cart.alignment.expansionOffsets.length).toBeGreaterThan(0);
  expect(explore.alignment.missingValues.length).toBeGreaterThan(0);
  expect(cart.alignment.cartControlGroups.length).toBeGreaterThan(0);
  expect(portfolio.pagination?.height ?? 99).toBeLessThan(53);
  expect(portfolio.footerButtonHeights.every((height) => height <= 31)).toBe(true);
  expect(syncRequests).toEqual([]);
  await page.close();
});
