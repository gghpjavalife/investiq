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
  await expect(page.getByText('Continue to Upstox secure sign-in.')).toBeVisible();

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
  await page.getByRole('button', { name: 'Refresh' }).click();
  await expect(page.locator('.broker-account-label'))
    .toContainText('Synthetic E2E Account');
  await expect(page.locator('.broker-account-label'))
    .toContainText('Account ****ount');
  await expect(page.locator('.sync-status')).toContainText('Last synced');
  await expect(page.locator('.stale')).toHaveCount(0);
  await expect(page.locator('.holdings-table tbody')).toContainText('E2E');
  await expect(page.locator('.exchange-badge')).toHaveText('NSE');
  await expect(page.getByRole('button', { name: 'Portfolio AI Thesis' })).toBeEnabled();
  const thesisButton = page.getByRole('button', { name: 'Portfolio AI Thesis' });
  const thesisButtonWidth = await thesisButton.evaluate(element =>
    getComputedStyle(element).width
  );
  const thesisSectionWidth = await page.locator('.portfolio-thesis').evaluate(element =>
    getComputedStyle(element).width
  );
  expect(thesisButtonWidth).toBe(thesisSectionWidth);
  if (process.env.INVESTIQ_CAPTURE_PORTFOLIO_SCREENSHOT === '1') {
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.screenshot({
      path: 'test-results/playwright/portfolio-connected-1440x900.png'
    });
    await page.setViewportSize({ width: 390, height: 844 });
    await page.screenshot({
      path: 'test-results/playwright/portfolio-connected-390x844.png'
    });
  }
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
    'No F&O positions are available from the connected broker adapter.'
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
