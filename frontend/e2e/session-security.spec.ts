import {
  assertNoBrowserTokenExposure,
  backendBaseUrl,
  expect,
  loginAs,
  sessionStatus,
  test
} from './fixtures';

async function csrfToken(page: import('@playwright/test').Page): Promise<string> {
  const response = await page.request.get(`${backendBaseUrl}/api/v1/auth/csrf`);
  expect(response.status()).toBe(200);
  expect(response.headers()['cache-control']).toContain('no-store');
  const payload = await response.json();
  expect(payload.data.headerName).toBe('X-CSRF-TOKEN');
  return payload.data.token as string;
}

test('enforces CSRF, expires logout session, and rejects reuse of its cookie', async ({
  page,
  request,
  browserRequestUrls
}) => {
  await page.goto('/');
  await loginAs(page, request, 'logout-account');
  const authenticatedCookie = (await page.context().cookies(backendBaseUrl))
    .find(cookie => cookie.name === 'INVESTIQSESSION')?.value;
  expect(authenticatedCookie).toBeTruthy();

  const logoutUrl = `${backendBaseUrl}/api/v1/auth/logout`;
  expect((await page.request.post(logoutUrl)).status()).toBe(403);
  expect((await page.request.post(logoutUrl, {
    headers: { 'X-CSRF-TOKEN': 'invalid-test-csrf-token' }
  })).status()).toBe(403);

  const csrf = await csrfToken(page);
  const expireAbsolute = await page.request.post(
    `${backendBaseUrl}/api/v1/test/browser/session/expire-absolute`,
    { headers: { 'X-CSRF-TOKEN': csrf } }
  );
  expect(expireAbsolute.status()).toBe(204);
  const expiredSessionResponse = await page.request.get(
    `${backendBaseUrl}/api/v1/test/browser/owner/account-test`
  );
  expect(expiredSessionResponse.status()).toBe(401);
  expect((await sessionStatus(page)).data.authenticated).toBe(false);

  await page.goto('/');
  await loginAs(page, request, 'logout-account');
  const freshCookie = (await page.context().cookies(backendBaseUrl))
    .find(cookie => cookie.name === 'INVESTIQSESSION')?.value;
  expect(freshCookie).toBeTruthy();

  const validCsrf = await csrfToken(page);
  const missingCsrfLogout = await page.request.post(logoutUrl);
  const invalidCsrfLogout = await page.request.post(logoutUrl, {
    headers: { 'X-CSRF-TOKEN': 'still-invalid' }
  });
  expect(validCsrf).toBeTruthy();
  expect(missingCsrfLogout.status()).toBe(403);
  expect(invalidCsrfLogout.status()).toBe(403);

  const logoutResponse = page.waitForResponse(response =>
    response.url() === logoutUrl && response.status() === 204
  );
  await page.getByRole('button', { name: 'Sign out' }).click();
  await logoutResponse;
  await expect(page.locator('.auth-status')).toHaveText('Sign-in required');
  expect((await sessionStatus(page)).data.authenticated).toBe(false);
  expect((await page.context().cookies(backendBaseUrl))
    .some(cookie => cookie.name === 'INVESTIQSESSION')).toBe(false);

  const reusedCookie = await page.request.get(
    `${backendBaseUrl}/api/v1/test/browser/owner/account-test`,
    { headers: { Cookie: `INVESTIQSESSION=${freshCookie}` } }
  );
  expect(reusedCookie.status()).toBe(401);

  await assertNoBrowserTokenExposure(page, browserRequestUrls);
});

test('expires idle and absolute sessions without changing production timeout values', async ({
  page,
  request,
  browserRequestUrls
}) => {
  await page.goto('/');
  await loginAs(page, request, 'timeout-account');
  const csrf = await csrfToken(page);
  const idleExpiry = await page.request.post(
    `${backendBaseUrl}/api/v1/test/browser/session/expire-idle`,
    { headers: { 'X-CSRF-TOKEN': csrf } }
  );
  expect(idleExpiry.status()).toBe(204);

  const idleDeadline = Date.now() + 1_500;
  await page.waitForFunction(deadline => Date.now() >= deadline, idleDeadline, {
    timeout: 5_000
  });
  const protectedAfterIdleExpiry = await page.request.get(
    `${backendBaseUrl}/api/v1/test/browser/owner/account-test`
  );
  expect(protectedAfterIdleExpiry.status()).toBe(401);
  expect((await sessionStatus(page)).data.authenticated).toBe(false);
  await assertNoBrowserTokenExposure(page, browserRequestUrls);
});
