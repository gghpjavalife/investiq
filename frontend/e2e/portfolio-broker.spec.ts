import {
  assertNoBrowserTokenExposure,
  expect,
  readBrowserStorage,
  routeApplicationApiToLocalBackend,
  test
} from './fixtures';

test('configures a consented broker, completes mocked OAuth, then refreshes read-only holdings', async ({
  page,
  browserRequestUrls
}) => {
  const syncRequests: string[] = [];
  page.on('request', request => {
    const url = new URL(request.url());
    if (
      request.method() === 'POST'
      && url.pathname === '/api/v1/brokers/UPSTOX/sync'
    ) {
      syncRequests.push(url.pathname);
    }
  });
  await routeApplicationApiToLocalBackend(page);
  await page.goto('/settings');

  await page.getByRole('checkbox', {
    name: 'I explicitly consent to save my private/confidential fields encrypted for future sessions.'
  }).check();
  await page.getByRole('tab', { name: 'Brokers' }).click();

  const upstoxConfiguration = page
    .locator('details.broker-expander')
    .filter({ hasText: 'Upstox credentials' });
  await upstoxConfiguration.locator('summary').click();
  await upstoxConfiguration.getByRole('textbox', { name: /API key/ })
    .fill('e2e-synthetic-client');
  await upstoxConfiguration.getByRole('textbox', { name: /API secret/ })
    .fill('e2e-synthetic-secret');
  await upstoxConfiguration.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(upstoxConfiguration.locator('.summary-status'))
    .toContainText('Configuration saved');

  await page.getByRole('button', { name: 'Save user settings' }).click();
  await page.getByRole('button', { name: 'OK' }).click();
  await page.goto('/dashboard');
  await page.getByRole('combobox', { name: 'Select a broker' }).selectOption({
    label: 'Upstox'
  });

  const connectButton = page.getByRole('button', { name: /Connect with Upstox/ });
  await expect(connectButton).toBeEnabled();
  await expect(page.getByText('Connect securely with Upstox.')).toBeVisible();

  await page.getByRole('button', { name: 'Connect with Upstox' }).click();
  await expect(page).toHaveURL(/127\.0\.0\.1:\d+\/authorize\?/);
  await expect(page.getByRole('heading', {
    name: 'Test-only broker authorization'
  })).toBeVisible();
  await page.getByRole('link', {
    name: 'Authorize the synthetic test account'
  }).click();

  await expect(page).toHaveURL(/\/dashboard\?broker=UPSTOX&brokerConnection=connected/);
  await expect(page.locator('.connection-status[data-status="connected"]'))
    .toContainText('Upstox connected');
  await expect(page.locator('.broker-connection-message')).toHaveCount(0);
  await expect(page.getByText('Broker authorization completed.', { exact: false }))
    .toHaveCount(0);
  await expect(page.getByRole('switch', { name: 'Auto' })).toBeChecked();
  await expect(page.locator('.metric-grid app-metric-card')).toHaveCount(4);
  await expect(page.getByRole('tab')).toHaveCount(4);
  await expect(page.getByRole('button', { name: 'Refresh' })).toBeEnabled();
  await page.getByRole('switch', { name: 'Auto' }).uncheck();
  await expect(page.getByRole('switch', { name: 'Auto' })).not.toBeChecked();
  await page.getByRole('switch', { name: 'Auto' }).check();
  await page.getByRole('button', { name: 'Refresh' }).click();
  await expect(page.locator('.broker-account-label'))
    .toContainText('Synthetic E2E Account');
  await expect(page.locator('.broker-account-label'))
    .toContainText('Account ****ount');
  await expect(page.locator('.sync-status')).toContainText('Last synced');
  await expect(page.locator('.stale')).toHaveCount(0);
  await expect(page.locator('.holdings-table tbody')).toContainText('E2E');
  const syncCountBeforeReload = syncRequests.length;
  expect(syncCountBeforeReload).toBeGreaterThan(0);
  await page.goto('/dashboard');
  await expect(page.locator('.connection-status[data-status="connected"]'))
    .toContainText('Upstox connected');
  await expect(page.locator('.holdings-table tbody')).toContainText('E2E');
  await expect.poll(() => syncRequests.length).toBe(syncCountBeforeReload);
  const navLayout = await page.locator('.primary-navigation a').first()
    .evaluate(anchor => {
      const icon = anchor.querySelector('svg')?.getBoundingClientRect();
      const label = anchor.querySelector('.mdc-button__label > span')?.getBoundingClientRect();
      return {
        display: getComputedStyle(anchor).display,
        inline: Boolean(icon && label && icon.right <= label.left),
        aligned: Boolean(icon && label
          && Math.abs((icon.top + icon.bottom) / 2 - (label.top + label.bottom) / 2) <= 1)
      };
    });
  expect(navLayout.display).toMatch(/flex/);
  expect(navLayout.inline).toBe(true);
  expect(navLayout.aligned).toBe(true);
  const settingsLayout = await page.getByRole('link', { name: 'User settings' })
    .evaluate(anchor => {
      const icon = anchor.querySelector('svg')?.getBoundingClientRect();
      const label = anchor.querySelector('.mdc-button__label > span')?.getBoundingClientRect();
      return {
        display: getComputedStyle(anchor).display,
        inline: Boolean(icon && label && icon.right <= label.left),
        aligned: Boolean(icon && label
          && Math.abs((icon.top + icon.bottom) / 2 - (label.top + label.bottom) / 2) <= 1)
      };
    });
  expect(settingsLayout.display).toMatch(/flex/);
  expect(settingsLayout.inline).toBe(true);
  expect(settingsLayout.aligned).toBe(true);
  await expect(page.locator('.exchange-badge')).toHaveText('NSE');
  await expect(page.locator('.holdings-table thead tr:first-child th')).toHaveCount(17);
  const tickerLayout = await page.locator('.ticker-cell .ticker-content').first()
    .evaluate(element => ({
      display: getComputedStyle(element).display,
      flexWrap: getComputedStyle(element).flexWrap,
      badgeIsInline: element.querySelector('.exchange-badge')?.parentElement === element
    }));
  expect(tickerLayout).toEqual({
    display: 'inline-flex',
    flexWrap: 'nowrap',
    badgeIsInline: true
  });
  const equityRowHeight = await page.locator(
    '.holdings-table tbody tr:not(.holding-details-row)'
  ).first().evaluate(row => row.getBoundingClientRect().height);
  expect(equityRowHeight).toBeLessThanOrEqual(48);
  await expect(page.getByRole('button', { name: 'Portfolio AI Thesis' })).toBeEnabled();
  const thesisButton = page.getByRole('button', { name: 'Portfolio AI Thesis' });
  await expect(thesisButton.locator('.mdc-button__label'))
    .toHaveCSS('font-family', /Source Sans Pro/);
  const expectThesisButtonAlignment = async () => {
    const placement = await thesisButton.evaluate(button => {
      const section = button.closest('.portfolio-thesis');
      if (!(section instanceof HTMLElement)) {
        throw new Error('Portfolio AI Thesis section was not found.');
      }
      const buttonBounds = button.getBoundingClientRect();
      const sectionBounds = section.getBoundingClientRect();
      return {
        buttonWidth: buttonBounds.width,
        sectionWidth: sectionBounds.width,
        rightGap: Math.abs(sectionBounds.right - buttonBounds.right)
      };
    });
    expect(placement.buttonWidth).toBe(placement.sectionWidth);
    expect(placement.rightGap).toBeLessThanOrEqual(1);
  };
  await page.setViewportSize({ width: 1440, height: 900 });
  await expectThesisButtonAlignment();
  const desktopPageWidth = await page.evaluate(() => ({
    documentWidth: document.documentElement.scrollWidth,
    viewportWidth: window.innerWidth
  }));
  expect(desktopPageWidth.documentWidth).toBeLessThanOrEqual(desktopPageWidth.viewportWidth);
  await page.setViewportSize({ width: 390, height: 844 });
  await expectThesisButtonAlignment();
  const brokerControls = await page.locator('.broker-status-grid').evaluate(element => ({
    display: getComputedStyle(element).display,
    flexWrap: getComputedStyle(element).flexWrap,
    width: element.getBoundingClientRect().width
  }));
  expect(brokerControls.display).toBe('flex');
  expect(brokerControls.flexWrap).toBe('wrap');
  expect(brokerControls.width).toBeLessThanOrEqual(390);
  const mobileTableLayout = await page.evaluate(() => {
    const table = document.querySelector('.table-container');
    return {
      documentWidth: document.documentElement.scrollWidth,
      viewportWidth: window.innerWidth,
      tableWidth: table?.clientWidth ?? 0,
      tableScrollWidth: table?.scrollWidth ?? 0
    };
  });
  expect(mobileTableLayout.documentWidth).toBeLessThanOrEqual(mobileTableLayout.viewportWidth);
  expect(mobileTableLayout.tableScrollWidth).toBeGreaterThan(mobileTableLayout.tableWidth);
  if (process.env.INVESTIQ_CAPTURE_PORTFOLIO_SCREENSHOT === '1') {
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.locator('app-gghp-data-table').scrollIntoViewIfNeeded();
    await page.screenshot({
      path: 'test-results/playwright/portfolio-connected-1440x900.png'
    });
    await page.setViewportSize({ width: 390, height: 844 });
    await page.locator('app-gghp-data-table').scrollIntoViewIfNeeded();
    await page.screenshot({
      path: 'test-results/playwright/portfolio-connected-390x844.png'
    });
  }
  await expect(page.getByRole('button', {
    name: 'Disconnect this broker and connect another account'
  })).toBeEnabled();
  const metricTypography = await page.locator('.portfolio-metric').first().evaluate(card => {
    const label = card.querySelector('mat-card-title');
    const value = card.querySelector('mat-card-content');
    if (!label || !value) {
      throw new Error('Portfolio metric label and value were not rendered.');
    }
    return {
      label: Number.parseFloat(getComputedStyle(label).fontSize),
      value: Number.parseFloat(getComputedStyle(value).fontSize),
      valueWhiteSpace: getComputedStyle(value).whiteSpace
    };
  });
  expect(metricTypography.label).toBeGreaterThanOrEqual(14);
  expect(metricTypography.value).toBeGreaterThanOrEqual(18);
  expect(metricTypography.valueWhiteSpace).toBe('nowrap');
  await expect(page.locator('.holdings-table')).toHaveCSS(
    'font-family',
    /Source Sans Pro/
  );
  const tableAlignment = await page.locator('.holdings-table').evaluate(table => ({
    heading: table.querySelector('thead th.financial-column')
      ? getComputedStyle(table.querySelector('thead th.financial-column')!).textAlign
      : null,
    filter: table.querySelector('thead .column-filter-row th.financial-column')
      ? getComputedStyle(table.querySelector('thead .column-filter-row th.financial-column')!).textAlign
      : null,
    value: table.querySelector('tbody td.financial-cell')
      ? getComputedStyle(table.querySelector('tbody td.financial-cell')!).textAlign
      : null
  }));
  expect(tableAlignment).toEqual({
    heading: 'left',
    filter: 'left',
    value: 'left'
  });
  await expect(page.locator('.holdings-table tbody td[data-action]').first())
    .toHaveCSS('text-align', 'left');
  const tableHeaderTypography = await page.locator('.holdings-table thead th')
    .first().evaluate(header => ({
      size: Number.parseFloat(getComputedStyle(header).fontSize),
      weight: Number.parseInt(getComputedStyle(header).fontWeight, 10)
    }));
  expect(tableHeaderTypography.size).toBeGreaterThanOrEqual(11);
  expect(tableHeaderTypography.weight).toBeLessThanOrEqual(700);
  await expect(page.locator(
    '.holdings-table tbody td[data-financial-sign="positive"]'
  )).toHaveCount(2);
  await expect(page.locator(
    '.holdings-table tbody td[data-financial-sign="positive"]'
  ).first()).toHaveCSS('color', 'rgb(34, 197, 94)');
  await page.getByRole('button', { name: 'Add to cart' }).click();
  const cartNotice = page.getByRole('alertdialog', { name: 'Add to cart notification' });
  await expect(cartNotice)
    .toContainText('Select at least one stock to add to your cart.');
  await cartNotice.getByRole('button', { name: 'OK', exact: true }).click();
  await page.getByRole('checkbox', { name: 'Select E2E' }).check();
  const selectedHoldingRow = page.locator('.holdings-table tbody tr[data-selected="true"]');
  await expect(selectedHoldingRow).toHaveCount(1);
  await expect(selectedHoldingRow.locator('td').first())
    .toHaveCSS('background-color', 'rgba(201, 162, 39, 0.18)');
  await page.getByRole('button', { name: 'Add to cart' }).click();
  await expect(page.locator('.connected-note[role="status"]'))
    .toContainText('1 holding added to Cart as research-only rows.');

  await page.getByRole('button', { name: 'Add filters' }).click();
  await expect(page.getByRole('dialog', { name: 'Choose columns' })).toBeVisible();
  await page.getByRole('button', { name: 'Cancel' }).click();
  const weightFilterSummary = page.locator('summary[aria-label="Filter WEIGHT %"]');
  await weightFilterSummary.click();
  await page.getByLabel('Comparison for WEIGHT %').selectOption('greaterThan');
  await page.getByLabel('Greater than WEIGHT %').fill('14');
  await expect(page.locator('.holdings-table tbody')).toContainText('E2E');
  await page.getByRole('button', { name: 'Clear filters' }).click();
  const tickerFilterSummary = page.locator('summary[aria-label="Filter TICKER"]');
  const tickerFilterInput = page.getByRole('searchbox', { name: 'Filter TICKER' });
  await expect(tickerFilterInput).toBeHidden();
  await tickerFilterSummary.click();
  await expect(tickerFilterInput).toBeVisible();
  await tickerFilterInput.fill('e2e');
  await expect(page.locator('.holdings-table tbody')).toContainText('E2E');
  await page.getByRole('button', { name: 'Clear filters' }).click();
  await expect(tickerFilterInput).toHaveValue('');
  await tickerFilterInput.fill('no-matching-holding');
  await expect(page.getByText('No holdings match the current filters.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Clear filters' })).toBeVisible();
  await page.getByRole('button', { name: 'Clear filters' }).click();
  await expect(page.locator('.holdings-table tbody')).toContainText('E2E');

  await page.getByRole('button', { name: 'Expand details for E2E' }).click();
  await expect(page.getByRole('region', { name: 'Details for E2E' })).toBeVisible();
  await page.getByRole('tab', { name: 'Technicals & Gate' }).click();
  await expect(page.getByRole('tabpanel').getByText('Unavailable').first())
    .toBeVisible();
  await page.getByRole('tab', { name: /Trading/ }).click();
  await expect(page.getByText('The broker returned no open trading positions.'))
    .toBeVisible();
  await page.getByRole('tab', { name: /F&O/ }).click();
  await expect(page.getByText(
    'Options and futures are not separately classified by the connected broker yet.'
  )).toBeVisible();
  await page.getByRole('tab', { name: /Equities/ }).click();
  await expect(page.locator('.holdings-table tbody')).toContainText('E2E');

  const browserStorage = await readBrowserStorage(page);
  expect(browserStorage.databaseNames).toEqual(['investiq-local']);
  expect(browserStorage.databaseValues).toContain('"symbol":"E2E"');
  expect(browserStorage.databaseValues).not.toContain('e2e-synthetic-client');
  expect(browserStorage.databaseValues).not.toContain('e2e-synthetic-secret');
  await assertNoBrowserTokenExposure(page, browserRequestUrls);
  expect(browserRequestUrls.some(url => new URL(url).pathname === '/token')).toBe(false);
  await page.getByRole('button', {
    name: 'Disconnect this broker and connect another account'
  }).click();
  await expect(page.locator('.connection-status[data-status="connected"]')).toHaveCount(0);
});

test('shows missing broker fields inline without exposing values to persistent browser state', async ({
  page
}) => {
  await routeApplicationApiToLocalBackend(page);
  const configurationWrites: string[] = [];
  page.on('request', request => {
    const url = new URL(request.url());
    if (
      request.method() === 'PUT'
      && url.pathname === '/api/v1/brokers/ZERODHA/configuration'
    ) {
      configurationWrites.push(url.pathname);
    }
  });

  await page.goto('/settings');
  await page.getByRole('tab', { name: 'Brokers' }).click();
  await expect(page.locator('.broker-expander summary')
    .filter({ hasText: 'Dhan credentials' })).toBeVisible();

  await page.goto('/dashboard');
  await page.getByRole('combobox', { name: 'Select a broker' }).selectOption({
    label: 'Zerodha'
  });
  const settingsLink = page.getByRole('link', {
    name: 'User settings',
    exact: true
  });
  await expect(settingsLink).toHaveCSS('color', 'rgb(242, 201, 76)');
  await expect(settingsLink).toHaveCSS(
    'border-top-color',
    'rgba(192, 148, 62, 0.72)'
  );
  const setup = page.locator('.broker-credential-setup');
  await expect(setup).toBeVisible();
  await expect(setup.locator('input')).toHaveCount(2);
  const apiKeyInput = setup.locator('#portfolio-zerodha-api_key');
  const apiSecretInput = setup.locator('#portfolio-zerodha-api_secret');
  await expect(apiKeyInput).toHaveAttribute('type', 'password');
  await expect(apiSecretInput).toHaveAttribute('type', 'password');
  await expect(page.getByRole('button', { name: 'Save in encrypted vault' }))
    .toBeDisabled();
  await expect(page.getByRole('button', { name: 'Connect with Zerodha' }))
    .toBeDisabled();

  await apiKeyInput.fill('SYNTHETIC-E2E-ZERODHA-KEY');
  await apiSecretInput.fill('SYNTHETIC-E2E-ZERODHA-SECRET');
  await expect(page.getByRole('button', { name: 'Save in encrypted vault' }))
    .toBeDisabled();

  const storage = await readBrowserStorage(page);
  expect(storage.localStorage).toEqual([]);
  expect(storage.sessionStorage).toEqual([]);
  expect(storage.databaseValues).not.toContain('SYNTHETIC-E2E-ZERODHA-KEY');
  expect(storage.databaseValues).not.toContain('SYNTHETIC-E2E-ZERODHA-SECRET');
  const devtoolsStates = await page.evaluate(() => {
    const target = window as typeof window & {
      __INVESTIQ_TEST_DEVTOOLS_STATES__?: unknown[];
    };
    return JSON.stringify(target.__INVESTIQ_TEST_DEVTOOLS_STATES__ ?? []);
  });
  expect(devtoolsStates).not.toContain('SYNTHETIC-E2E-ZERODHA-KEY');
  expect(devtoolsStates).not.toContain('SYNTHETIC-E2E-ZERODHA-SECRET');
  expect(configurationWrites).toEqual([]);
});
