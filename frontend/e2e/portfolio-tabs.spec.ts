import { expect, test } from './fixtures';

type FixtureHolding = {
  symbol: string;
  assetType: 'Equity' | 'Trading' | 'Mutual fund';
  quantity: number;
  averageCost: number;
  marketPrice: number;
  marketValue: number;
  profitLoss: number;
  returnPercentage: number;
  allocationPercentage: number;
  action?: string | null;
  dailyChangePercentage?: number | null;
  oneMonthChangePercentage?: number | null;
  threeMonthChangePercentage?: number | null;
  horizon?: string | null;
  positiveChecks?: number | null;
  gateReason?: string | null;
  fno?: boolean | null;
  instrumentKey?: string | null;
  researchStatus?: string | null;
  researchBatchId?: string | null;
  researchPublishedAt?: string | null;
  researchUpdatedAt?: string | null;
  relativeVolume?: number | null;
  enrichment?: {
    action?: string | null;
    gateReason?: string | null;
    fno?: boolean | null;
    researchStatus?: string | null;
    researchBatchId?: string | null;
    researchPublishedAt?: string | null;
    researchUpdatedAt?: string | null;
    relativeVolume?: number | null;
    positiveChecks?: number | null;
    details?: {
      features?: Record<string, unknown>;
      fundamentals?: Record<string, unknown>;
      stage3Enrichment?: Record<string, unknown>;
    };
  } | null;
};

const tradingHoldings: FixtureHolding[] = Array.from({ length: 11 }, (_, index) => {
  const letter = String.fromCharCode('K'.charCodeAt(0) - index);
  const rsi = letter === 'A' ? 65.256 : letter === 'B' ? 75 : letter === 'C' ? 76 : 55;
  return {
    symbol: `TRADE-${letter}`,
    assetType: 'Trading',
    quantity: 2,
    averageCost: 100,
    marketPrice: 110,
    marketValue: 220,
    profitLoss: 20,
    returnPercentage: 10,
    allocationPercentage: 0,
    action: 'BUY',
    positiveChecks: 15,
    relativeVolume: 1.45,
    enrichment: {
      relativeVolume: 1.45,
      positiveChecks: 15,
      details: { features: { rsi_14: rsi, rvol_20: 1.45 } }
    }
  };
});

const populatedHoldings: FixtureHolding[] = [
  {
    symbol: 'SAMPLE-EQ',
    assetType: 'Equity',
    quantity: 1,
    averageCost: 100,
    marketPrice: 110,
    marketValue: 110,
    profitLoss: 10,
    returnPercentage: 10,
    allocationPercentage: 0,
    action: 'BUY'
  },
  ...tradingHoldings,
  {
    symbol: 'INDEX FUND',
    assetType: 'Mutual fund',
    quantity: 4,
    averageCost: 75,
    marketPrice: 100,
    marketValue: 400,
    profitLoss: 100,
    returnPercentage: 33.3333333333,
    allocationPercentage: 0,
    action: null
  }
];

const expandedDetailHoldings: FixtureHolding[] = [
  {
    symbol: 'RESEARCH-EQ',
    assetType: 'Equity',
    quantity: 5,
    averageCost: 120,
    marketPrice: 110,
    marketValue: 550,
    profitLoss: -50,
    returnPercentage: -8.3333333333,
    allocationPercentage: 0,
    action: 'BUY',
    dailyChangePercentage: 1.25,
    oneMonthChangePercentage: -2.5,
    threeMonthChangePercentage: 7.5,
    positiveChecks: 15,
    gateReason: 'All Gates Passed',
    fno: true,
    instrumentKey: 'NSE_EQ|RESEARCH-EQ',
    researchStatus: 'VERIFIED',
    researchBatchId: 'published-detail-e2e',
    researchPublishedAt: '2025-01-01T10:00:00+05:30',
    researchUpdatedAt: '2025-01-01T10:05:00+05:30',
    enrichment: {
      action: 'BUY',
      positiveChecks: 15,
      gateReason: 'All Gates Passed',
      fno: true,
      researchStatus: 'VERIFIED',
      researchBatchId: 'published-detail-e2e',
      researchPublishedAt: '2025-01-01T10:00:00+05:30',
      researchUpdatedAt: '2025-01-01T10:05:00+05:30',
      details: {
        features: {
          last_price: 110,
          atr_14: 5,
          sma_20: 100,
          rsi_14: 60,
          squeeze_alert: false
        },
        fundamentals: {
          values: {
            piotroski_f_score: 8,
            altman_z_score: 3.2,
            roe: 12.5,
            roce: 18.75,
            promoter_pledge_pct: 0
          }
        },
        stage3Enrichment: {
          derivatives: { pcr: 0.9, max_pain: 105, atm_iv: 18.2 },
          news_and_consensus: {
            analyst_consensus: 'Buy',
            recent_headlines: [{ title: 'Saved research headline' }]
          }
        }
      }
    }
  },
  {
    symbol: 'MISSING-EQ',
    assetType: 'Equity',
    quantity: 1,
    averageCost: 100,
    marketPrice: 100,
    marketValue: 100,
    profitLoss: 0,
    returnPercentage: 0,
    allocationPercentage: 0
  }
];

function portfolio(holdings: FixtureHolding[]) {
  const investedValue = holdings.reduce(
    (total, holding) => total + holding.quantity * holding.averageCost,
    0
  );
  const marketValue = holdings.reduce(
    (total, holding) => total + holding.marketValue,
    0
  );
  return {
    grossExposure: marketValue,
    netMarketValue: marketValue,
    investedValue,
    profitLoss: marketValue - investedValue,
    returnPercentage: investedValue === 0
      ? 0
      : (marketValue - investedValue) / investedValue * 100,
    holdings: holdings.map(holding => ({
      ...holding,
      allocationPercentage: marketValue === 0
        ? 0
        : holding.marketValue / marketValue * 100
    }))
  };
}

async function installApiFixtures(
  page: import('@playwright/test').Page,
  options: { brokerUnavailable?: boolean } = {}
) {
  const syncRequests: string[] = [];
  let useSavedSnapshot = false;
  await page.route('**/api/v1/**', async route => {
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
            displayName: 'Portfolio tabs fixture'
          }
        })
      });
      return;
    }
    if (pathname === '/api/v1/brokers' && options.brokerUnavailable) {
      await route.fulfill({
        status: 503,
        contentType: 'application/json',
        body: JSON.stringify({ success: false, message: 'Fixture broker API unavailable.' })
      });
      return;
    }
    if (pathname === '/api/v1/brokers') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: useSavedSnapshot
            ? [{
                id: 'UPSTOX',
                displayName: 'Upstox',
                authMethod: 'UPSTOX_OAUTH2',
                capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
                connectionStatus: 'CONNECTED',
                connectionMessage: 'Synthetic saved snapshot',
                configurationSaved: true,
                credentialStorageAvailable: true,
                authorizationAvailable: true
              }]
            : []
        })
      });
      return;
    }
    if (pathname.endsWith('/sync') && request.method() === 'POST') {
      syncRequests.push(pathname);
      await route.fulfill({
        status: 409,
        contentType: 'application/json',
        body: JSON.stringify({ success: false, message: 'Broker sync is disabled in this fixture.' })
      });
      return;
    }
    if (pathname === '/api/v1/portfolio/calculate' && request.method() === 'POST') {
      const body = request.postDataJSON() as { holdings?: FixtureHolding[] };
      const result = portfolio(body.holdings ?? []);
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ success: true, data: result })
      });
      return;
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ success: true, data: {} })
    });
  });
  return {
    syncRequests,
    enableSavedSnapshot: () => { useSavedSnapshot = true; }
  };
}

async function seedPortfolioSnapshot(
  page: import('@playwright/test').Page,
  holdings: FixtureHolding[],
  broker: 'UPSTOX' | 'ZERODHA' = 'UPSTOX'
) {
  const calculatedHoldings = portfolio(holdings).holdings;
  await page.evaluate(async items => {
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
    const snapshotPortfolio = {
      grossExposure: items.reduce((sum, item) => sum + item.marketValue, 0),
      netMarketValue: items.reduce((sum, item) => sum + item.marketValue, 0),
      investedValue: items.reduce((sum, item) => sum + item.quantity * item.averageCost, 0),
      profitLoss: items.reduce((sum, item) => sum + item.profitLoss, 0),
      returnPercentage: items.reduce((sum, item) => sum + item.profitLoss, 0)
        / Math.max(1, items.reduce((sum, item) => sum + item.quantity * item.averageCost, 0))
        * 100,
      holdings: items
    };
    const fetchedAt = new Date().toISOString();
    const nextAutoRefreshAt = new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString();
    const accountIdentity = {
      displayName: `Synthetic ${broker} portfolio fixture`,
      identifier: `${broker.toLowerCase()}-portfolio-tabs-fixture`
    };
    const feedDiagnostics = {};
    const snapshotKey = `broker-sync:${broker}:${encodeURIComponent(accountIdentity.identifier)}`;
    const snapshot = {
      broker,
      availableCash: 0,
      holdings: snapshotPortfolio,
      positions: { ...snapshotPortfolio, holdings: [] },
      mutualFunds: { ...snapshotPortfolio, holdings: [] },
      portfolio: snapshotPortfolio,
      fetchedAt,
      accountIdentity,
      attemptedAt: fetchedAt,
      lastSuccessfulSyncAt: fetchedAt,
      nextAutoRefreshAt,
      feedDiagnostics
    };
    transaction.objectStore('portfolio').put(items, 'holdings');
    transaction.objectStore('portfolio').put(snapshot, snapshotKey);
    transaction.objectStore('portfolio').put({
      metadata: {
        broker,
        accountIdentity,
        fetchedAt,
        attemptedAt: fetchedAt,
        lastSuccessfulSyncAt: fetchedAt,
        nextAutoRefreshAt,
        feedDiagnostics
      },
      snapshotKey
    }, `broker-sync-metadata:${broker}`);
    await new Promise<void>((resolve, reject) => {
      transaction.oncomplete = () => resolve();
      transaction.onerror = () => reject(transaction.error);
      transaction.onabort = () => reject(transaction.error);
    });
    database.close();
  }, calculatedHoldings);
}

async function openSavedPortfolio(
  page: import('@playwright/test').Page,
  holdings: FixtureHolding[]
) {
  const api = await installApiFixtures(page);
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/dashboard');
  await page.locator('app-dashboard').waitFor();
  await seedPortfolioSnapshot(page, holdings);
  api.enableSavedSnapshot();
  await page.reload();
  await expect(page.locator('.connection-status[data-status="connected"]')).toBeVisible();
  return api.syncRequests;
}

async function installDisconnectFixtures(page: import('@playwright/test').Page) {
  const syncRequests: string[] = [];
  let brokersVisible = false;
  let upstoxConnected = true;
  const disconnectRequests: string[] = [];
  await page.route('**/api/v1/**', async route => {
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
            displayName: 'Disconnect fixture'
          }
        })
      });
      return;
    }
    if (pathname === '/api/v1/brokers' && request.method() === 'GET') {
      const descriptors = [
        {
          id: 'UPSTOX',
          displayName: 'Upstox',
          authMethod: 'UPSTOX_OAUTH2',
          capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
          connectionStatus: upstoxConnected ? 'CONNECTED' : 'DISCONNECTED',
          connectionMessage: upstoxConnected ? 'Connected.' : 'Disconnected.',
          configurationSaved: true,
          credentialStorageAvailable: true,
          authorizationAvailable: true
        },
        {
          id: 'ZERODHA',
          displayName: 'Zerodha',
          authMethod: 'ZERODHA_REQUEST_TOKEN',
          capabilities: ['ACCOUNT', 'HOLDINGS', 'POSITIONS'],
          connectionStatus: 'CONNECTED',
          connectionMessage: 'Connected.',
          configurationSaved: true,
          credentialStorageAvailable: true,
          authorizationAvailable: true
        }
      ];
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: brokersVisible
            ? descriptors.filter(broker => broker.id !== 'UPSTOX' || upstoxConnected)
            : []
        })
      });
      return;
    }
    if (pathname === '/api/v1/brokers/UPSTOX' && request.method() === 'DELETE') {
      disconnectRequests.push(pathname);
      await new Promise(resolve => setTimeout(resolve, 200));
      upstoxConnected = false;
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: {
            broker: 'UPSTOX',
            status: 'DISCONNECTED',
            message: 'Disconnected.'
          }
        })
      });
      return;
    }
    if (pathname.endsWith('/sync') && request.method() === 'POST') {
      syncRequests.push(pathname);
      await route.fulfill({
        status: 409,
        contentType: 'application/json',
        body: JSON.stringify({
          success: false,
          message: 'Broker sync is disabled in this fixture.'
        })
      });
      return;
    }
    if (pathname === '/api/v1/portfolio/calculate' && request.method() === 'POST') {
      const body = request.postDataJSON() as { holdings?: FixtureHolding[] };
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          success: true,
          data: portfolio(body.holdings ?? [])
        })
      });
      return;
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ success: true, data: {} })
    });
  });
  return {
    syncRequests,
    disconnectRequests,
    enableBrokers: () => { brokersVisible = true; },
    reconnectUpstox: () => { upstoxConnected = true; }
  };
}

test('disconnects one broker, preserves both snapshots, and restores on reconnect', async ({ page }) => {
  const api = await installDisconnectFixtures(page);
  const upstoxHolding: FixtureHolding = {
    symbol: 'UPSTOX-SNAP',
    assetType: 'Equity',
    quantity: 1,
    averageCost: 50,
    marketPrice: 60,
    marketValue: 60,
    profitLoss: 10,
    returnPercentage: 20,
    allocationPercentage: 100
  };
  const zerodhaHolding: FixtureHolding = {
    ...upstoxHolding,
    symbol: 'ZERODHA-SNAP'
  };
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/dashboard');
  await page.locator('app-dashboard').waitFor();
  await seedPortfolioSnapshot(page, [upstoxHolding], 'UPSTOX');
  await seedPortfolioSnapshot(page, [zerodhaHolding], 'ZERODHA');
  api.enableBrokers();
  await page.reload();

  await expect(page.locator('.connected-broker-name')).toHaveText('Upstox');
  await expect(page.locator('.holdings-table tbody')).toContainText('UPSTOX-SNAP');
  await expect(page.getByRole('button', { name: /Disconnect this broker/ }))
    .toBeEnabled();
  await page.getByRole('button', { name: /Disconnect this broker/ }).click();
  await expect(page.locator('.connection-status[data-status="disconnecting"]'))
    .toHaveText('Disconnecting');
  await expect(page.locator('.connected-broker-name')).toHaveText('Zerodha');
  await expect(page.locator('.holdings-table tbody')).toContainText('ZERODHA-SNAP');
  expect(api.disconnectRequests).toEqual(['/api/v1/brokers/UPSTOX']);
  expect(api.syncRequests).toEqual([]);

  api.reconnectUpstox();
  await page.reload();
  await expect(page.locator('.connected-broker-name')).toHaveText('Zerodha');
  await page.getByRole('combobox', { name: 'Select connected broker' })
    .selectOption('UPSTOX');
  await expect(page.locator('.holdings-table tbody')).toContainText('UPSTOX-SNAP');
  expect(api.syncRequests).toEqual([]);

  const desktopNavWidths = await page.locator('.primary-navigation > a')
    .evaluateAll(anchors => anchors.map(anchor =>
      Math.round(anchor.getBoundingClientRect().width)
    ));
  expect(desktopNavWidths).toHaveLength(5);
  expect(Math.max(...desktopNavWidths) - Math.min(...desktopNavWidths))
    .toBeLessThanOrEqual(1);
  const desktopSegmentWidths = await page.locator(
    '.holdings-tab-list button'
  ).evaluateAll(buttons => buttons.map(button =>
    Math.round(button.getBoundingClientRect().width)
  ));
  expect(desktopSegmentWidths).toHaveLength(5);
  expect(Math.max(...desktopSegmentWidths) - Math.min(...desktopSegmentWidths))
    .toBeLessThanOrEqual(1);
  await page.screenshot({
    path: 'test-results/playwright/navigation-broker-desktop.png',
    fullPage: true
  });

  await page.setViewportSize({ width: 390, height: 844 });
  const mobileWidth = await page.evaluate(() => ({
    viewport: window.innerWidth,
    document: document.documentElement.scrollWidth,
    navigationOverflow: document.querySelector('.primary-navigation')!.scrollWidth
      > document.querySelector('.primary-navigation')!.clientWidth
  }));
  expect(mobileWidth.document).toBeLessThanOrEqual(mobileWidth.viewport);
  expect(mobileWidth.navigationOverflow).toBe(false);
  await page.screenshot({
    path: 'test-results/playwright/navigation-broker-mobile.png',
    fullPage: true
  });
});

test('Portfolio Trading, Mutual Funds, and F&O tabs match saved GGHP behavior', async ({
  page
}, testInfo) => {
  const syncRequests = await openSavedPortfolio(page, populatedHoldings);
  await expect(page.getByRole('tab', { name: /Trading/ })).toBeVisible();
  await expect(page.getByRole('tab', { name: /Mutual Funds/ })).toBeVisible();
  await expect(page.getByRole('tab', { name: 'F&O' })).toBeVisible();

  await page.getByRole('tab', { name: /Trading/ }).click();
  const table = page.locator('.holdings-table');
  await expect(table).toBeVisible();
  await expect(table.locator('thead')).toContainText('Open P&L');
  await expect(table.locator('thead')).toContainText('RSI 14');
  await expect(table.locator('thead')).toContainText('Volume');
  await expect(table.locator('thead')).toContainText('Strength');
  await expect(table.locator('tbody tr')).toHaveCount(10);
  await expect(page.locator('.holdings-table-footer')).toContainText('Page 1 of 2');

  await page.getByRole('button', { name: 'Sort by Stock' }).click();
  await expect(table.locator('tbody tr').first()).toContainText('TRADE-A');
  const rsiCell = table.locator('tbody tr').filter({ hasText: 'TRADE-A' }).locator('td').nth(9);
  await expect(rsiCell).toContainText('65.26');
  await expect(rsiCell).toHaveAttribute('data-financial-sign', 'positive');
  await expect(rsiCell).toHaveCSS('color', 'rgb(34, 197, 94)');
  await expect(table.locator('tbody tr').filter({ hasText: 'TRADE-B' }).locator('td').nth(9))
    .toHaveAttribute('data-financial-sign', 'warning');
  await expect(table.locator('tbody tr').filter({ hasText: 'TRADE-B' }).locator('td').nth(9))
    .toHaveCSS('color', 'rgb(234, 179, 8)');
  await expect(table.locator('tbody tr').filter({ hasText: 'TRADE-C' }).locator('td').nth(9))
    .toHaveAttribute('data-financial-sign', 'negative');
  await expect(table.locator('tbody tr').filter({ hasText: 'TRADE-C' }).locator('td').nth(9))
    .toHaveCSS('color', 'rgb(248, 113, 113)');
  await expect(table.locator('tbody tr').filter({ hasText: 'TRADE-A' })).toContainText('1.45x');
  await expect(table.locator('tbody tr').filter({ hasText: 'TRADE-A' })
    .locator('.technical-score-meter')).toContainText('15/22');
  await page.screenshot({ path: testInfo.outputPath('portfolio-trading-desktop.png') });
  await page.getByRole('button', { name: 'Sort by Stock' }).click();
  await expect(table.locator('tbody tr').first()).toContainText('TRADE-K');
  await page.getByRole('button', { name: 'Sort by Stock' }).click();

  await page.getByRole('button', { name: 'Add filters' }).click();
  await page.locator('summary[aria-label="Filter Stock"]').click();
  await page.getByRole('searchbox', { name: 'Filter Stock' }).fill('TRADE-A');
  await expect(table.locator('tbody tr')).toHaveCount(1);
  await expect(page.locator('.holdings-table-footer')).toContainText('Showing 1–1 of 1');
  await page.getByRole('button', { name: 'Clear filters' }).click();
  await page.getByRole('button', { name: 'Next', exact: true }).click();
  await expect(page.locator('.holdings-table-footer')).toContainText('Page 2 of 2');
  await expect(table.locator('tbody tr')).toHaveCount(1);

  await page.getByRole('tab', { name: /Mutual Funds/ }).click();
  const fundRow = table.locator('tbody tr').filter({ hasText: 'INDEX FUND' });
  await expect(fundRow).toContainText('Not rated');
  await expect(fundRow).toContainText('₹400.00');
  await expect(fundRow).toContainText('₹100.00');
  await expect(fundRow).toContainText('+33.33%');
  await expect(fundRow).toHaveAttribute('data-return-tint', 'strong-gain');
  await page.screenshot({ path: testInfo.outputPath('portfolio-mutual-funds-desktop.png') });

  await page.setViewportSize({ width: 390, height: 844 });
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth))
    .toBeLessThanOrEqual(390);
  const mobileTableLayout = await page.locator('.table-container').evaluate(element => ({
    clientWidth: element.clientWidth,
    scrollWidth: element.scrollWidth
  }));
  expect(mobileTableLayout.clientWidth).toBeLessThanOrEqual(390);
  expect(mobileTableLayout.scrollWidth).toBeGreaterThan(mobileTableLayout.clientWidth);
  await page.locator('.holdings-table-card').scrollIntoViewIfNeeded();
  await page.locator('.holdings-table-card')
    .screenshot({ path: testInfo.outputPath('portfolio-mutual-funds-mobile.png') });

  await page.getByRole('tab', { name: 'F&O' }).click();
  await expect(page.locator('.holdings-panel > .empty')).toContainText(
    'Options and futures are not separately classified by the connected broker yet.'
  );
  expect(syncRequests).toEqual([]);
});

test('Portfolio tabs show populated-empty and broker-unavailable states without syncing', async ({
  page
}) => {
  const syncRequests = await openSavedPortfolio(page, []);
  await page.getByRole('tab', { name: /Trading/ }).click();
  await expect(page.locator('.holdings-panel > .empty')).toContainText(
    'The broker returned no open trading positions.'
  );
  await page.getByRole('tab', { name: /Mutual Funds/ }).click();
  await expect(page.locator('.holdings-panel > .empty')).toContainText(
    'No mutual-fund holdings were returned by the connected broker.'
  );
  await page.getByRole('tab', { name: 'F&O' }).click();
  await expect(page.locator('.holdings-panel > .empty')).toContainText(
    'Options and futures are not separately classified by the connected broker yet.'
  );
  expect(syncRequests).toEqual([]);
});

test('Portfolio expanded details show saved research and genuine missing states without syncing', async ({
  page
}, testInfo) => {
  const prohibitedRequests: string[] = [];
  page.on('request', request => {
    const { pathname } = new URL(request.url());
    if (/\/(?:ai|thesis|intelligence)(?:\/|$)/i.test(pathname)) {
      prohibitedRequests.push(`${request.method()} ${pathname}`);
    }
  });
  const syncRequests = await openSavedPortfolio(page, expandedDetailHoldings);
  const expandResearch = page.getByRole('button', { name: 'Expand details for RESEARCH-EQ' });
  await expect(expandResearch).toHaveAttribute('aria-expanded', 'false');
  await expandResearch.click();

  const researchDetails = page.getByRole('region', { name: 'Details for RESEARCH-EQ' });
  await expect(researchDetails).toBeVisible();
  const collapseResearch = page.getByRole('button', { name: 'Collapse details for RESEARCH-EQ' });
  await expect(collapseResearch).toHaveAttribute('aria-expanded', 'true');
  const researchPanel = researchDetails.getByRole('tabpanel');
  await expect(researchPanel).toContainText('Invested Value');
  await expect(researchPanel).toContainText('₹600.00');
  await expect(researchPanel).toContainText('Market Value');
  await expect(researchPanel).toContainText('₹550.00');
  await expect(researchPanel).toContainText('₹-50.00');
  await expect(researchPanel).toContainText('+1.25%');
  await expect(researchPanel).toContainText('-2.50%');
  await expect(researchPanel).toContainText('+7.50%');
  await expect(researchPanel).toContainText('₹100.00');
  await expect(researchDetails).toContainText(
    'Batch published-detail-e2e; updated 2025-01-01T10:05:00+05:30.'
  );
  await page.screenshot({
    path: testInfo.outputPath('portfolio-expanded-research-desktop.png'),
    fullPage: true
  });

  await researchDetails.getByRole('tab', { name: 'Technicals & Gate' }).click();
  await expect(researchPanel).toContainText('TECH SCORE (X/22)');
  await expect(researchPanel).toContainText('15/22');
  await expect(researchPanel).toContainText('All Gates Passed');
  const smaValue = researchPanel.locator('dt')
    .filter({ hasText: /^SMA 20$/ })
    .locator('xpath=following-sibling::dd');
  await expect(smaValue).toHaveText('100.00 · Positive');
  const rsiValue = researchPanel.locator('dt')
    .filter({ hasText: /^RSI 14$/ })
    .locator('xpath=following-sibling::dd');
  await expect(rsiValue).toHaveText('60.00 · Positive');

  await researchDetails.getByRole('tab', { name: 'Fundamentals' }).click();
  await expect(researchPanel).toContainText('Piotroski F-Score');
  await expect(researchPanel).toContainText('8');
  await expect(researchPanel).toContainText('Altman Z-Score');
  await expect(researchPanel).toContainText('3.2');
  await expect(researchPanel).toContainText('ROE');
  await expect(researchPanel).toContainText('12.5%');
  await expect(researchPanel).toContainText('Promoter Pledging %');

  await researchDetails.getByRole('tab', { name: 'Options & News' }).click();
  await expect(researchPanel).toContainText('PCR');
  await expect(researchPanel).toContainText('0.9');
  await expect(researchPanel).toContainText('Max Pain');
  await expect(researchPanel).toContainText('105');
  await expect(researchPanel).toContainText('ATM IV');
  await expect(researchPanel).toContainText('18.2%');
  await expect(researchPanel).toContainText('Analyst consensus');
  await expect(researchPanel).toContainText('Buy');
  await expect(researchPanel).toContainText('Saved research headline');

  await collapseResearch.click();
  await expect(researchDetails).toHaveCount(0);
  const expandMissing = page.getByRole('button', { name: 'Expand details for MISSING-EQ' });
  await expandMissing.click();
  const missingDetails = page.getByRole('region', { name: 'Details for MISSING-EQ' });
  await expect(missingDetails).toBeVisible();
  await expect(missingDetails).toContainText(
    'Research and enrichment fields are unavailable; no provider request was made.'
  );
  await missingDetails.getByRole('tab', { name: 'Technicals & Gate' }).click();
  await expect(missingDetails.getByRole('tabpanel')).toContainText('Unavailable');
  await expect(missingDetails.getByRole('tabpanel')).toContainText('—');

  await page.setViewportSize({ width: 390, height: 844 });
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth))
    .toBeLessThanOrEqual(390);
  await missingDetails.scrollIntoViewIfNeeded();
  await page.screenshot({
    path: testInfo.outputPath('portfolio-expanded-research-mobile.png'),
    fullPage: true
  });
  expect(syncRequests).toEqual([]);
  expect(prohibitedRequests).toEqual([]);
});

test('Portfolio shows broker API errors without initiating synchronization', async ({ page }) => {
  const api = await installApiFixtures(page, { brokerUnavailable: true });
  await page.goto('/dashboard');
  await expect(page.getByRole('alert')).toBeVisible();
  expect(api.syncRequests).toEqual([]);
});
