import {
  assertNoBrowserTokenExposure,
  backendBaseUrl,
  expect,
  loginAs,
  readBrowserStorage,
  sessionStatus,
  test
} from './fixtures';

async function saveSettings(
  page: import('@playwright/test').Page,
  options: { email: boolean; whatsapp: boolean }
): Promise<void> {
  await page.goto('/settings');
  const email = page.getByRole('checkbox', {
    name: 'Email alerts (preference only; delivery disabled)'
  });
  const whatsapp = page.getByRole('checkbox', {
    name: 'WhatsApp alerts (preference only; delivery disabled)'
  });
  await expect(email).toBeVisible();
  if (await email.isChecked() !== options.email) {
    await email.click();
  }
  if (await whatsapp.isChecked() !== options.whatsapp) {
    await whatsapp.click();
  }
  await page.getByRole('button', { name: 'Save preferences' }).click();
  await expect(page.getByText('Preferences saved in this browser.')).toBeVisible();
}

test('keeps verified accounts isolated through reload, tabs, logout, and login switching', async ({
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
  await saveSettings(accountATab, { email: true, whatsapp: false });
  await accountATab.reload();
  await expect(accountATab.getByRole('checkbox', {
    name: 'Email alerts (preference only; delivery disabled)'
  })).toBeChecked();

  const accountBTab = await context.newPage();
  await accountBTab.goto('/');
  await expect(accountBTab.locator('.auth-status')).toHaveText('Signed in');
  await accountBTab.getByRole('button', { name: 'Sign out' }).click();
  await expect(accountATab.locator('.auth-status')).toHaveText('Sign-in required');
  await loginAs(accountBTab, request, 'synthetic-account-b');
  const accountB = (await sessionStatus(accountBTab)).data.storageScope;
  expect(accountB).toMatch(/^account-[a-f0-9]{64}$/);
  expect(accountB).not.toBe(accountA);
  await saveSettings(accountBTab, { email: false, whatsapp: true });

  await expect(accountATab.locator('.auth-status')).toHaveText('Signed in');
  expect((await sessionStatus(accountATab)).data.storageScope).toBe(accountB);
  await expect.soft(accountATab.getByRole('checkbox', {
    name: 'Email alerts (preference only; delivery disabled)'
  })).not.toBeChecked();
  await expect.soft(accountATab.getByRole('checkbox', {
    name: 'WhatsApp alerts (preference only; delivery disabled)'
  })).toBeChecked();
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
  expect(accountAData).toMatchObject({
    emailAlertsEnabled: true,
    whatsappAlertsEnabled: false
  });
  expect(accountBData).toMatchObject({
    emailAlertsEnabled: false,
    whatsappAlertsEnabled: true
  });

  await accountATab.getByRole('button', { name: 'Sign out' }).click();
  await expect(accountBTab.locator('.auth-status')).toHaveText('Sign-in required');
  const afterLogout = await readBrowserStorage(accountBTab);
  expect(afterLogout.databaseNames).toContain(`investiq-${accountA}`);
  expect(afterLogout.databaseNames).toContain(`investiq-${accountB}`);

  await loginAs(accountATab, request, 'synthetic-account-a');
  expect((await sessionStatus(accountATab)).data.storageScope).toBe(accountA);
  await saveSettings(accountATab, { email: true, whatsapp: false });
  await expect(accountATab.getByRole('checkbox', {
    name: 'Email alerts (preference only; delivery disabled)'
  })).toBeChecked();
  await assertNoBrowserTokenExposure(accountATab, browserRequestUrls);

  await accountBTab.close();
});
