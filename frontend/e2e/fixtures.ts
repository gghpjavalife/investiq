import {
  APIRequestContext,
  expect,
  Page,
  Route,
  test as base
} from '@playwright/test';

const backendPort = process.env.INVESTIQ_E2E_BFF_PORT ?? '8180';
const frontendPort = process.env.INVESTIQ_E2E_FRONTEND_PORT ?? '4300';
const appApiOrigin = 'http://127.0.0.1:8080';
const backendUrl = `http://127.0.0.1:${backendPort}`;
const frontendOrigin = `http://127.0.0.1:${frontendPort}`;

export const test = base.extend<{ browserRequestUrls: string[] }>({
  browserRequestUrls: async ({ page }, use) => {
    const requestUrls: string[] = [];
    const context = page.context();
    context.on('request', request => requestUrls.push(request.url()));
    await context.addInitScript(() => {
      const target = window as typeof window & {
        __INVESTIQ_TEST_DEVTOOLS_STATES__?: unknown[];
        __REDUX_DEVTOOLS_EXTENSION__?: unknown;
      };
      const states: unknown[] = [];
      target.__INVESTIQ_TEST_DEVTOOLS_STATES__ = states;
      const connection = {
        init: (state: unknown) => states.push(state),
        send: (_action: unknown, state: unknown) => states.push(state),
        subscribe: () => undefined,
        unsubscribe: () => undefined,
        error: () => undefined
      };
      target.__REDUX_DEVTOOLS_EXTENSION__ = {
        connect: () => connection,
        send: (_action: unknown, state: unknown) => states.push(state)
      };
    });
    await context.route('**/*', async route => {
      const url = new URL(route.request().url());
      if (url.protocol !== 'http:' || url.hostname !== '127.0.0.1') {
        await route.abort();
        return;
      }
      if (url.origin === appApiOrigin) {
        const target = new URL(url);
        target.port = backendPort;
        await route.continue({ url: target.toString() });
        return;
      }
      await route.fallback();
    });
    await use(requestUrls);
  }
});

export { expect };

export async function loginAs(
  page: Page,
  request: APIRequestContext,
  subject: string,
  options: { invalidState?: boolean } = {}
): Promise<string> {
  let preAuthenticationSessionId = '';
  let authorizationHandled = false;
  const context = page.context();
  const authorizationMatcher = '**/oauth2/authorization/investiq';
  const authorizationHandler = async (route: Route) => {
    const response = await route.fetch({ maxRedirects: 0 });
    expect(response.status()).toBe(302);
    const location = response.headers().location;
    expect(location).toBeTruthy();
    const authorization = new URL(location!);
    expect(authorization.pathname).toBe('/authorize');
    expect(authorization.searchParams.get('response_type')).toBe('code');
    expect(authorization.searchParams.get('scope')).toContain('openid');
    expect(authorization.searchParams.get('state')).toBeTruthy();
    expect(authorization.searchParams.get('nonce')).toBeTruthy();
    expect(authorization.searchParams.get('code_challenge_method')).toBe('S256');
    expect(authorization.searchParams.get('code_challenge')).toMatch(
      /^[A-Za-z0-9_-]{43}$/
    );

    if (!options.invalidState) {
      const control = await request.post(
        `${authorization.origin}/__test/identity`,
        {
          params: {
            state: authorization.searchParams.get('state')!,
            subject
          }
        }
      );
      expect(control.status()).toBe(204);
    } else {
      authorization.searchParams.set(
        'state',
        `${authorization.searchParams.get('state') ?? ''}-invalid`
      );
    }

    const cookies = await context.cookies(backendUrl);
    preAuthenticationSessionId =
      cookies.find(cookie => cookie.name === 'INVESTIQSESSION')?.value ?? '';
    await route.fulfill({
      response,
      headers: { location: authorization.toString() }
    });
    authorizationHandled = true;
  };

  await context.route(authorizationMatcher, authorizationHandler);
  try {
    await page.goto(`${backendUrl}/oauth2/authorization/investiq`);
  } finally {
    await context.unroute(authorizationMatcher, authorizationHandler);
  }
  expect(authorizationHandled).toBe(true);

  if (options.invalidState) {
    await expect(page).toHaveURL(/auth=failed/);
    await expect(page.getByRole('button', { name: 'Sign in' })).toBeVisible();
  } else {
    await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
    expect(preAuthenticationSessionId).not.toBe('');
  }

  return preAuthenticationSessionId;
}

export async function sessionStatus(page: Page) {
  const response = await page.request.get(`${backendUrl}/api/v1/auth/session`);
  expect(response.status()).toBe(200);
  expect(response.headers()['cache-control']).toContain('no-store');
  return response.json() as Promise<{
    data: {
      authenticated: boolean;
      mode: 'local' | 'oidc';
      storageScope: string | null;
    };
  }>;
}

export async function readBrowserStorage(page: Page) {
  return page.evaluate(async () => {
    const databaseNames = (await indexedDB.databases())
      .map(database => database.name)
      .filter((name): name is string => Boolean(name));
    const values: unknown[] = [];
    for (const name of databaseNames) {
      const database = await new Promise<IDBDatabase>((resolve, reject) => {
        const opening = indexedDB.open(name);
        opening.onsuccess = () => resolve(opening.result);
        opening.onerror = () => reject(opening.error);
      });
      const records = await Promise.all(
        Array.from(database.objectStoreNames, storeName =>
          new Promise<unknown[]>((resolve, reject) => {
            const transaction = database.transaction(storeName, 'readonly');
            const reading = transaction.objectStore(storeName).getAll();
            reading.onsuccess = () => resolve(reading.result);
            reading.onerror = () => reject(reading.error);
          })
        )
      );
      values.push(...records);
      database.close();
    }
    return {
      localStorage: Object.keys(localStorage),
      sessionStorage: Object.keys(sessionStorage),
      databaseNames,
      databaseValues: JSON.stringify(values)
    };
  });
}

export async function assertNoBrowserTokenExposure(
  page: Page,
  requestUrls: string[]
): Promise<void> {
  const storage = await readBrowserStorage(page);
  const devtoolsStates = await page.evaluate(() => {
    const target = window as typeof window & {
      __INVESTIQ_TEST_DEVTOOLS_STATES__?: unknown[];
    };
    return JSON.stringify(target.__INVESTIQ_TEST_DEVTOOLS_STATES__ ?? []);
  });
  const browserData = [
    storage.databaseValues,
    JSON.stringify(storage.localStorage),
    JSON.stringify(storage.sessionStorage),
    devtoolsStates
  ].join('\n');

  expect(storage.localStorage).toEqual([]);
  expect(storage.sessionStorage).toEqual([]);
  expect(browserData).not.toMatch(/access[_-]?token|refresh[_-]?token|id[_-]?token/i);
  expect(browserData).not.toMatch(/\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\./);
  expect(requestUrls.some(url => new URL(url).pathname === '/token')).toBe(false);
  expect(requestUrls.join('\n')).not.toMatch(/INVESTIQSESSION=|;jsessionid=/i);
}

export const backendBaseUrl = backendUrl;
export const appOrigin = frontendOrigin;

export async function routeApplicationApiToLocalBackend(page: Page): Promise<void> {
  const localBackendPort =
    process.env.INVESTIQ_E2E_LOCAL_BACKEND_PORT ?? '8181';
  await page.route(
    url => url.hostname === '127.0.0.1'
      && url.port === '8080'
      && url.pathname.startsWith('/api/'),
    async route => {
      const target = new URL(route.request().url());
      target.port = localBackendPort;
      await route.continue({ url: target.toString() });
    }
  );
}
