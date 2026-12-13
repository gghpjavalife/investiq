import {
  assertNoBrowserTokenExposure,
  backendBaseUrl,
  expect,
  loginAs,
  readBrowserStorage,
  sessionStatus,
  test
} from './fixtures';

async function saveProfile(
  page: import('@playwright/test').Page,
  name: string,
  email: string
): Promise<void> {
  await page.goto('/settings');
  await page.getByRole('textbox', { name: 'Your name' }).fill(name);
  await page.getByRole('textbox', { name: 'Email address' }).fill(email);
  await page.getByRole('button', { name: 'Save user settings' }).click();
  await expect(page.locator('.settings-success'))
    .toContainText('Settings saved successfully.');
  await page.getByRole('button', { name: 'OK' }).click();
  await page.getByRole('link', { name: 'User settings' }).click();
  await expect(page.getByRole('textbox', { name: 'Your name' })).toHaveValue(name);
  await expect(page.getByRole('textbox', { name: 'Email address' })).toHaveValue(email);
}

test('keeps session-only profiles isolated across reload, tabs, logout, and account switching', async ({
  context,
  page,
  request,
  browserRequestUrls
}) => {
  test.setTimeout(60_000);
  const accountATab = page;
  await accountATab.goto('/');
  await loginAs(accountATab, request, 'synthetic-account-a');
  const accountA = (await sessionStatus(accountATab)).data.storageScope;
  expect(accountA).toMatch(/^account-[a-f0-9]{64}$/);
  const accountAName = 'Synthetic Account A';
  const accountAEmail = 'account-a@example.test';
  await saveProfile(accountATab, accountAName, accountAEmail);
  await accountATab.reload();
  await accountATab.goto('/settings');
  await expect(accountATab.getByRole('textbox', { name: 'Your name' })).toHaveValue('');
  await expect(accountATab.getByRole('textbox', { name: 'Email address' })).toHaveValue('');
  await saveProfile(accountATab, accountAName, accountAEmail);

  const accountBTab = await context.newPage();
  await accountBTab.goto('/');
  await expect(accountBTab.getByRole('button', { name: 'Sign out' })).toBeVisible();
  await accountBTab.getByRole('button', { name: 'Sign out' }).click();
  await expect(accountATab.getByRole('button', { name: 'Sign in' })).toBeVisible();
  await loginAs(accountBTab, request, 'synthetic-account-b');
  const accountB = (await sessionStatus(accountBTab)).data.storageScope;
  expect(accountB).toMatch(/^account-[a-f0-9]{64}$/);
  expect(accountB).not.toBe(accountA);
  const accountBName = 'Synthetic Account B';
  const accountBEmail = 'account-b@example.test';
  await saveProfile(accountBTab, accountBName, accountBEmail);

  await expect(accountATab.getByRole('button', { name: 'Sign out' })).toBeVisible();
  expect((await sessionStatus(accountATab)).data.storageScope).toBe(accountB);
  await accountATab.goto('/settings');
  await expect(accountATab.getByRole('textbox', { name: 'Your name' }))
    .not.toHaveValue(accountAName);
  await expect(accountATab.getByRole('textbox', { name: 'Your name' }))
    .not.toHaveValue(accountBName);
  const crossAccountRead = await accountATab.request.get(
    `${backendBaseUrl}/api/v1/test/browser/owner/${accountA}`
  );
  expect(crossAccountRead.status()).toBe(403);

  const accountAData = await accountATab.evaluate(async databaseName => {
    const database = await new Promise<IDBDatabase>((resolve, reject) => {
      const opening = indexedDB.open(databaseName);
      opening.onsuccess = () => resolve(opening.result);
      opening.onerror = () => reject(opening.error);
    });
    const values = await new Promise<unknown>((resolve, reject) => {
      const reading = database.transaction('settings', 'readonly')
        .objectStore('settings')
        .get('application-preferences');
      reading.onsuccess = () => resolve(reading.result);
      reading.onerror = () => reject(reading.error);
    });
    database.close();
    return values;
  }, `investiq-${accountA}`);
  const accountBData = await accountBTab.evaluate(async databaseName => {
    const database = await new Promise<IDBDatabase>((resolve, reject) => {
      const opening = indexedDB.open(databaseName);
      opening.onsuccess = () => resolve(opening.result);
      opening.onerror = () => reject(opening.error);
    });
    const values = await new Promise<unknown>((resolve, reject) => {
      const reading = database.transaction('settings', 'readonly')
        .objectStore('settings')
        .get('application-preferences');
      reading.onsuccess = () => resolve(reading.result);
      reading.onerror = () => reject(reading.error);
    });
    database.close();
    return values;
  }, `investiq-${accountB}`);
  expect(JSON.stringify(accountAData)).not.toContain(accountAName);
  expect(JSON.stringify(accountBData)).not.toContain(accountBName);

  await accountATab.getByRole('button', {
    name: 'Cancel and close user settings'
  }).click();
  await accountATab.getByRole('button', { name: 'Sign out' }).click();
  await expect(accountBTab.getByRole('button', { name: 'Sign in' })).toBeVisible();
  const afterLogout = await readBrowserStorage(accountBTab);
  expect(afterLogout.databaseNames).toContain(`investiq-${accountA}`);
  expect(afterLogout.databaseNames).toContain(`investiq-${accountB}`);

  await loginAs(accountATab, request, 'synthetic-account-a');
  expect((await sessionStatus(accountATab)).data.storageScope).toBe(accountA);
  await accountATab.goto('/settings');
  await expect(accountATab.getByRole('textbox', { name: 'Your name' })).toHaveValue('');
  await saveProfile(accountATab, accountAName, accountAEmail);
  await assertNoBrowserTokenExposure(accountATab, browserRequestUrls);

  await accountBTab.close();
});
