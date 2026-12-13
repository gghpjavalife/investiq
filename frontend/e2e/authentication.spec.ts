import {
  appOrigin,
  assertNoBrowserTokenExposure,
  backendBaseUrl,
  expect,
  loginAs,
  sessionStatus,
  test
} from './fixtures';

test('completes synthetic OIDC login with PKCE and protects owner APIs', async ({
  page,
  request,
  browserRequestUrls
}) => {
  await page.goto('/');
  await expect(page.getByRole('button', { name: 'Sign in' })).toBeVisible();

  const anonymousResponse = await page.request.get(
    `${backendBaseUrl}/api/v1/test/browser/owner/account-test`,
    { maxRedirects: 0, timeout: 5_000 }
  );
  expect(anonymousResponse.status()).toBe(401);

  const oldSessionId = await loginAs(page, request, 'account-a');
  const session = await sessionStatus(page);
  expect(session.data).toMatchObject({
    authenticated: true,
    mode: 'oidc'
  });
  expect(session.data.storageScope).toMatch(/^account-[a-f0-9]{64}$/);

  const cookies = await page.context().cookies(backendBaseUrl);
  const sessionCookie = cookies.find(cookie => cookie.name === 'INVESTIQSESSION');
  expect(sessionCookie).toBeDefined();
  expect(sessionCookie?.httpOnly).toBe(true);
  expect(sessionCookie?.secure).toBe(true);
  expect(sessionCookie?.sameSite).toBe('Lax');
  expect(sessionCookie?.path).toBe('/');
  expect(sessionCookie?.value).not.toBe(oldSessionId);

  const ownerResponse = await page.request.get(
    `${backendBaseUrl}/api/v1/test/browser/owner/${session.data.storageScope}`
  );
  expect(ownerResponse.status()).toBe(200);
  expect((await ownerResponse.json()).scope).toBe(session.data.storageScope);

  const csrfResponse = await page.request.get(`${backendBaseUrl}/api/v1/auth/csrf`);
  expect(csrfResponse.status()).toBe(200);
  expect(csrfResponse.headers()['cache-control']).toContain('no-store');

  await assertNoBrowserTokenExposure(page, browserRequestUrls);
  expect(browserRequestUrls.every(url => new URL(url).origin === appOrigin
    || new URL(url).hostname === '127.0.0.1')).toBe(true);
});

test('rejects a tampered OAuth state and leaves the browser unauthenticated', async ({
  page,
  request,
  browserRequestUrls
}) => {
  await page.goto('/');
  await loginAs(page, request, 'invalid-state-account', { invalidState: true });
  const session = await sessionStatus(page);
  expect(session.data).toMatchObject({
    authenticated: false,
    mode: 'oidc',
    storageScope: null
  });
  const protectedResponse = await page.request.get(
    `${backendBaseUrl}/api/v1/test/browser/owner/account-test`,
    { maxRedirects: 0, timeout: 5_000 }
  );
  expect(protectedResponse.status()).toBe(401);
  await expect(page.getByRole('button', { name: 'Sign in' })).toBeVisible();
  await assertNoBrowserTokenExposure(page, browserRequestUrls);
});
