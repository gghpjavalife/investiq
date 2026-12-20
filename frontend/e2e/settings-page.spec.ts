import { expect, test } from './fixtures';

test('settings save, cancel, reload, and credential states use mocked APIs', async ({
  page,
  browserRequestUrls
}) => {
  let savedProfile = {
    name: '',
    email: '',
    phoneCountry: 'India',
    phoneNationalNumber: '',
    credentialStorageAvailable: true,
    stored: false
  };
  const profileWrites: Record<string, unknown>[] = [];
  const configurationWrites: string[] = [];
  const brokerStatuses = [
    {
      broker: 'UPSTOX',
      configured: true,
      credentialStorageAvailable: true,
      message: 'Configuration saved',
      callbackStatus: 'AVAILABLE',
      callbackUrl: 'http://127.0.0.1:8080/api/v1/brokers/UPSTOX/oauth/callback'
    },
    ...(['ZERODHA', 'ANGEL_ONE', 'DHAN'] as const).map(broker => ({
      broker,
      configured: false,
      credentialStorageAvailable: true,
      message: 'Not configured',
      callbackStatus: broker === 'ANGEL_ONE' ? 'NOT_APPLICABLE' : 'MISSING',
      callbackUrl: null
    }))
  ];

  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.route('**/api/v1/auth/session', route => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      success: true,
      data: {
        authenticated: true,
        mode: 'local',
        storageScope: 'local',
        displayName: 'Synthetic settings user'
      }
    })
  }));
  await page.route('**/api/v1/settings/profile', async route => {
    if (route.request().method() === 'GET') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ success: true, data: savedProfile })
      });
      return;
    }

    const body = route.request().postDataJSON() as Record<string, unknown>;
    profileWrites.push(body);
    if (body.consentToStoreSensitiveSettings === true) {
      savedProfile = {
        name: String(body.name ?? ''),
        email: String(body.email ?? ''),
        phoneCountry: String(body.phoneCountry ?? 'India'),
        phoneNationalNumber: String(body.phoneNationalNumber ?? ''),
        credentialStorageAvailable: true,
        stored: true
      };
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        success: true,
        data: {
          credentialStorageAvailable: true,
          stored: body.consentToStoreSensitiveSettings === true
        }
      })
    });
  });
  await page.route('**/api/v1/brokers/configuration', async route => {
    if (route.request().method() !== 'GET') {
      configurationWrites.push(route.request().method());
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ success: true, data: brokerStatuses })
    });
  });
  await page.route('**/api/v1/brokers/*/configuration', async route => {
    configurationWrites.push(route.request().method());
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        success: true,
        data: brokerStatuses.find(status =>
          route.request().url().includes(`/${status.broker}/configuration`)
        )
      })
    });
  });

  await page.goto('/settings');
  await expect(page.getByRole('heading', { name: 'User settings' })).toBeVisible();
  const tabs = page.locator('.settings-tabs button');
  const desktopTabWidths = await tabs.evaluateAll(items =>
    items.map(item => Math.round(item.getBoundingClientRect().width))
  );
  expect(Math.max(...desktopTabWidths) - Math.min(...desktopTabWidths))
    .toBeLessThanOrEqual(1);

  await page.getByRole('tab', { name: 'Profile' }).focus();
  await page.keyboard.press('ArrowRight');
  await expect(page.getByRole('tab', { name: 'Brokers' }))
    .toHaveAttribute('aria-selected', 'true');
  await page.getByRole('tab', { name: 'Brokers' }).click();
  const consentDisabledZerodha = page.locator('details.broker-expander')
    .filter({ hasText: 'Zerodha credentials' });
  await consentDisabledZerodha.locator('summary').click();
  await consentDisabledZerodha.getByRole('button', { name: 'Add credentials' }).click();
  await expect(consentDisabledZerodha.getByRole('button', {
    name: 'Save configuration'
  })).toBeDisabled();
  await consentDisabledZerodha.getByRole('button', {
    name: 'Cancel',
    exact: true
  }).click();
  await page.getByRole('tab', { name: 'Profile' }).click();

  const profileName = page.getByLabel('Your name');
  await profileName.fill('Unsaved Synthetic Profile');
  await page.locator('.settings-footer')
    .getByRole('button', { name: 'Discard changes', exact: true })
    .click();
  expect(profileWrites).toHaveLength(0);
  await expect(page.getByLabel('Your name')).toHaveValue('');

  await page.goto('/settings');
  await expect(page.getByLabel('Your name')).toHaveValue('');
  await page.getByLabel('Your name').fill('Saved Synthetic Profile');
  await page.getByLabel('Email address').fill('saved@example.test');
  await page.getByRole('checkbox', {
    name: /explicitly consent to save my private\/confidential fields/
  }).check();
  await page.locator('.settings-footer')
    .getByRole('button', { name: 'Save user settings' })
    .click();
  await expect(page.getByRole('button', { name: 'OK' })).toBeVisible();
  expect(profileWrites).toHaveLength(1);
  expect(profileWrites[0].consentToStoreSensitiveSettings).toBe(true);

  await page.reload();
  await expect(page.getByLabel('Your name')).toHaveValue('Saved Synthetic Profile');
  await expect(page.getByLabel('Email address')).toHaveValue('saved@example.test');

  await page.getByRole('tab', { name: 'Brokers' }).click();
  const upstox = page.locator('details.broker-expander')
    .filter({ hasText: 'Upstox credentials' });
  await upstox.locator('summary').click();
  await expect(upstox).toContainText('Configured · Saved securely');
  await expect(upstox.locator('input')).toHaveCount(0);
  const connectionSetup = upstox.locator('details.connection-help');
  await expect(connectionSetup).toBeVisible();
  await expect(connectionSetup).not.toHaveAttribute('open');
  await upstox.getByRole('button', { name: 'Replace credentials' }).click();
  await expect(upstox.locator('input')).not.toHaveCount(0);
  await expect(upstox.locator('input').first()).toHaveValue('');
  await upstox.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(upstox.locator('input')).toHaveCount(0);

  const zerodha = page.locator('details.broker-expander')
    .filter({ hasText: 'Zerodha credentials' });
  await zerodha.locator('summary').click();
  await expect(zerodha).toContainText('Not configured');
  await expect(zerodha.locator('input')).toHaveCount(0);
  await zerodha.getByRole('button', { name: 'Add credentials' }).click();
  await expect(zerodha.locator('input')).not.toHaveCount(0);
  await zerodha.getByRole('button', { name: 'Cancel', exact: true }).click();
  expect(configurationWrites).toHaveLength(0);

  await page.screenshot({
    path: 'test-results/playwright/settings-brokers-desktop.png',
    fullPage: true
  });
  await page.setViewportSize({ width: 390, height: 844 });
  const mobileLayout = await page.evaluate(() => ({
    viewport: window.innerWidth,
    document: document.documentElement.scrollWidth,
    tabWidths: Array.from(document.querySelectorAll('.settings-tabs button'))
      .map(button => Math.round(button.getBoundingClientRect().width))
  }));
  expect(mobileLayout.document).toBeLessThanOrEqual(mobileLayout.viewport);
  expect(Math.max(...mobileLayout.tabWidths) - Math.min(...mobileLayout.tabWidths))
    .toBeLessThanOrEqual(1);
  await page.screenshot({
    path: 'test-results/playwright/settings-brokers-mobile.png',
    fullPage: true
  });

  expect(browserRequestUrls.some(url => {
    const pathname = new URL(url).pathname;
    return pathname === '/api/v1/intelligence/analyze'
      || pathname === '/api/v1/intelligence/portfolio-thesis';
  })).toBe(false);
});
