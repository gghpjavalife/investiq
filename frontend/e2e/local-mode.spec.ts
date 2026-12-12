import {
  backendBaseUrl,
  expect,
  readBrowserStorage,
  test
} from './fixtures';

const localBackendUrl = 'http://127.0.0.1:8081';

test('keeps local no-login access loopback-bound and isolated from shared mode', async ({
  page
}) => {
  await page.route(
    url => url.hostname === '127.0.0.1'
      && url.port === '8080'
      && url.pathname.startsWith('/api/'),
    async route => {
      const target = new URL(route.request().url());
      target.port = '8081';
      await route.continue({ url: target.toString() });
    }
  );

  await page.goto('/');
  await expect(page.locator('.auth-status')).toHaveText('Local access active');
  await expect(page.getByRole('button', { name: 'Sign in' })).toHaveCount(0);

  const localSession = await page.evaluate(async url => {
    const response = await fetch(url, { credentials: 'include' });
    return { status: response.status, body: await response.json() };
  }, `${localBackendUrl}/api/v1/auth/session`);
  expect(localSession.status).toBe(200);
  expect(localSession.body.data).toMatchObject({
    authenticated: true,
    mode: 'local',
    storageScope: 'local'
  });

  const trustedProtectedRequest = await page.evaluate(async url => {
    const response = await fetch(url, { credentials: 'include' });
    return response.status;
  }, `${localBackendUrl}/api/v1/market-data/status`);
  expect(trustedProtectedRequest).toBe(200);

  const untrustedOrigin = await page.request.get(
    `${localBackendUrl}/api/v1/auth/session`,
    { headers: { Origin: 'https://untrusted.example' } }
  );
  expect(untrustedOrigin.status()).toBe(403);

  const untrustedHost = await page.request.get(
    `${localBackendUrl}/api/v1/auth/session`,
    {
      headers: {
        Host: 'untrusted.example',
        Origin: 'http://127.0.0.1:4200'
      }
    }
  );
  expect(untrustedHost.status()).toBe(401);

  const sharedProtectedRequest = await page.request.get(
    `${backendBaseUrl}/api/v1/market-data/status`
  );
  expect(sharedProtectedRequest.status()).toBe(401);

  await page.goto('/settings');
  await page.getByRole('checkbox', {
    name: 'Email alerts (preference only; delivery disabled)'
  }).click();
  await page.getByRole('button', { name: 'Save preferences' }).click();
  await expect(page.getByText('Preferences saved in this browser.')).toBeVisible();
  const storage = await readBrowserStorage(page);
  expect(storage.databaseNames).toEqual(['investiq-local']);
  expect(storage.databaseValues).toContain('"emailAlertsEnabled":true');
});
