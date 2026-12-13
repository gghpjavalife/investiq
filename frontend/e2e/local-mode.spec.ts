import {
  backendBaseUrl,
  expect,
  readBrowserStorage,
  routeApplicationApiToLocalBackend,
  test
} from './fixtures';

const localBackendPort = process.env.INVESTIQ_E2E_LOCAL_BACKEND_PORT ?? '8181';
const localBackendUrl = `http://127.0.0.1:${localBackendPort}`;

test('keeps local no-login access loopback-bound and isolated from shared mode', async ({
  page
}) => {
  await routeApplicationApiToLocalBackend(page);

  await page.goto('/');
  await expect(page.getByRole('button', { name: 'Sign in' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Sign out' })).toHaveCount(0);
  await expect(page.locator('.auth-status')).toHaveCount(0);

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
        Origin: process.env.INVESTIQ_E2E_FRONTEND_ORIGIN
          ?? `http://127.0.0.1:${process.env.INVESTIQ_E2E_FRONTEND_PORT ?? '4300'}`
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
    name: 'I explicitly consent to save my private/confidential fields encrypted for future sessions.'
  }).click();
  await page.getByRole('button', { name: 'Save user settings' }).click();
  await expect(page.getByRole('button', { name: 'OK' })).toBeVisible();
  await page.getByRole('button', { name: 'OK' }).click();
  const storage = await readBrowserStorage(page);
  expect(storage.databaseNames).toEqual(['investiq-local']);
  expect(storage.databaseValues).toContain('"brokerCredentialStorageConsent":true');
});
