import { spawn, spawnSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { randomBytes } from 'node:crypto';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const frontendDirectory = path.dirname(fileURLToPath(import.meta.url));
const repositoryRoot = path.resolve(frontendDirectory, '../..');
const backendDirectory = path.join(repositoryRoot, 'backend', 'investiq-backend');
const targetDirectory = path.join(backendDirectory, 'target');
const classpathFile = path.join(targetDirectory, 'test-classpath.txt');
const frontendPort = process.env.INVESTIQ_E2E_FRONTEND_PORT ?? '4300';
const bffPort = process.env.INVESTIQ_E2E_BFF_PORT ?? '8180';
const localBackendPort = process.env.INVESTIQ_E2E_LOCAL_BACKEND_PORT ?? '8181';
const providerPort = process.env.INVESTIQ_E2E_PROVIDER_PORT ?? '8182';
const frontendOrigin = `http://127.0.0.1:${frontendPort}`;
const localBackendOrigin = `http://127.0.0.1:${localBackendPort}`;
const providerOrigin = `http://127.0.0.1:${providerPort}`;
const mavenCandidates = [
  process.env.MAVEN_CMD,
  'C:\\Tools\\apache-maven-3.9.11\\bin\\mvn.cmd',
  'mvn.cmd'
].filter(Boolean);
const mavenCommand = mavenCandidates.find(candidate =>
  candidate === 'mvn.cmd' || existsSync(candidate)
);

if (!mavenCommand) {
  throw new Error('Maven was not found. Set MAVEN_CMD to the Maven executable.');
}

const maven = spawnSync(
  mavenCommand,
  [
    '-o',
    '-f',
    path.join(backendDirectory, 'pom.xml'),
    'test-compile',
    'dependency:build-classpath',
    `-Dmdep.outputFile=${classpathFile}`,
    '-Dmdep.includeScope=test'
  ],
  {
    cwd: repositoryRoot,
    encoding: 'utf8',
    shell: process.platform === 'win32',
    stdio: 'inherit'
  }
);

if (maven.status !== 0) {
  process.exit(maven.status ?? 1);
}

const dependencyClasspath = readFileSync(classpathFile, 'utf8').trim();
const classpath = [
  path.join(targetDirectory, 'test-classes'),
  path.join(targetDirectory, 'classes'),
  dependencyClasspath
].join(path.delimiter);
const javaCommand = process.env.JAVA_CMD ?? 'java';
const isolatedStateDirectory = mkdtempSync(path.join(tmpdir(), 'investiq-e2e-'));
const vaultDatabasePath = path.join(isolatedStateDirectory, 'broker-vault.sqlite3');
const vaultKeyFilePath = path.join(
  isolatedStateDirectory,
  'vault-key',
  'broker-vault.key'
);
const vaultKey = randomBytes(32).toString('base64');
const testEnvironment = { ...process.env };
for (const name of [
  'INVESTIQ_BROKER_VAULT_ENABLED',
  'INVESTIQ_BROKER_VAULT_DATABASE_PATH',
  'INVESTIQ_BROKER_VAULT_KEY_BASE64',
  'INVESTIQ_BROKER_OAUTH_FRONTEND_RETURN_URI',
  'INVESTIQ_UPSTOX_CLIENT_ID',
  'INVESTIQ_UPSTOX_CLIENT_SECRET',
  'INVESTIQ_UPSTOX_REDIRECT_URI',
  'INVESTIQ_ZERODHA_CLIENT_ID',
  'INVESTIQ_ZERODHA_CLIENT_SECRET',
  'INVESTIQ_ZERODHA_REDIRECT_URI',
  'INVESTIQ_DHAN_CLIENT_ID',
  'INVESTIQ_DHAN_APP_ID',
  'INVESTIQ_DHAN_APP_SECRET',
  'INVESTIQ_DHAN_REDIRECT_URI',
  'GEMINI_API_KEY',
  'OPENAI_API_KEY',
  'ANTHROPIC_API_KEY'
]) {
  delete testEnvironment[name];
}
const mockProvider = createServer(async (request, response) => {
  const url = new URL(request.url ?? '/', providerOrigin);
  response.setHeader('Cache-Control', 'no-store');
  if (request.method === 'GET' && url.pathname === '/authorize') {
    const redirectUri = url.searchParams.get('redirect_uri');
    const state = url.searchParams.get('state');
    if (!redirectUri || !state) {
      response.writeHead(400).end('Missing test authorization parameters.');
      return;
    }
    const callback = new URL(redirectUri);
    callback.searchParams.set('code', 'e2e-synthetic-authorization-code');
    callback.searchParams.set('state', state);
    response.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }).end(
      `<main><h1>Test-only broker authorization</h1>
      <p>No live broker sign-in or account was used.</p>
      <a href="${callback.toString().replaceAll('&', '&amp;')}">
        Authorize the synthetic test account
      </a></main>`
    );
    return;
  }
  if (request.method === 'POST' && url.pathname === '/token') {
    let body = '';
    for await (const chunk of request) {
      body += chunk.toString();
    }
    const form = new URLSearchParams(body);
    if (
      form.get('code') !== 'e2e-synthetic-authorization-code'
      || form.get('client_id') !== 'e2e-synthetic-client'
      || form.get('client_secret') !== 'e2e-synthetic-secret'
    ) {
      response.writeHead(400).end();
      return;
    }
    response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({
      access_token: 'e2e-synthetic-access-token',
      refresh_token: 'e2e-synthetic-refresh-token',
      expires_in: 3600
    }));
    return;
  }
  if (request.method === 'GET' && url.pathname === '/v2/user/get-funds-and-margin') {
    response.writeHead(200, { 'Content-Type': 'application/json' }).end(
      JSON.stringify({ data: { equity: { available_margin: 1250 } } })
    );
    return;
  }
  if (request.method === 'GET' && url.pathname === '/v2/user/profile') {
    response.writeHead(200, { 'Content-Type': 'application/json' }).end(
      JSON.stringify({
        data: {
          user_name: 'Synthetic E2E Account',
          user_id: 'synthetic-e2e-account'
        }
      })
    );
    return;
  }
  if (request.method === 'GET' && url.pathname === '/v2/portfolio/short-term-positions') {
    response.writeHead(200, { 'Content-Type': 'application/json' }).end(
      JSON.stringify({ data: [] })
    );
    return;
  }
  if (request.method === 'GET' && url.pathname === '/v2/portfolio/long-term-holdings') {
    response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({
      data: [{
        trading_symbol: 'E2E',
        instrument_token: 'NSE_EQ|INE000A01000',
        quantity: 2,
        average_price: 100,
        last_price: 100
      }]
    }));
    return;
  }
  if (request.method === 'GET' && url.pathname === '/v3/market-quote/ltp') {
    const key = url.searchParams.get('instrument_key') ?? '';
    const instrumentKey = key.split(',')[0] ?? '';
    response.writeHead(200, { 'Content-Type': 'application/json' }).end(
      JSON.stringify({
        data: {
          'NSE_EQ:E2E': {
            last_price: 110,
            instrument_token: instrumentKey
          }
        }
      })
    );
    return;
  }
  response.writeHead(404).end();
});
await new Promise((resolve, reject) => {
  mockProvider.once('error', reject);
  mockProvider.listen(Number(providerPort), '127.0.0.1', resolve);
});
console.log(`Loopback mock broker provider: ${providerOrigin}`);
const localBackendEnvironment = {
  ...testEnvironment,
  INVESTIQ_BROKER_VAULT_ENABLED: 'true',
  INVESTIQ_BROKER_VAULT_DATABASE_PATH: vaultDatabasePath,
  INVESTIQ_BROKER_VAULT_KEY_BASE64: vaultKey
};
const children = [
  spawn(javaCommand, [
    `-Dinvestiq.e2e.bff-port=${bffPort}`,
    `-Dinvestiq.e2e.frontend-port=${frontendPort}`,
    '-cp',
    classpath,
    'com.investiq.security.MockBffTestApplication'
  ], {
    cwd: backendDirectory,
    stdio: 'inherit',
    env: testEnvironment
  }),
  spawn(javaCommand, [
    `-Dinvestiq.brokers.vault.key-file=${vaultKeyFilePath}`,
    '-cp',
    classpath,
    'com.investiq.InvestiqBackendApplication',
    '--spring.profiles.active=local',
    '--server.address=127.0.0.1',
    `--server.port=${localBackendPort}`,
    '--investiq.scheduling.enabled=false',
    `--investiq.security.allowed-origins[0]=${frontendOrigin}`,
    `--investiq.security.allowed-origins[1]=http://localhost:${frontendPort}`,
    `--investiq.brokers.oauth.frontend-return-uri=${frontendOrigin}/dashboard`,
    `--investiq.brokers.oauth.upstox.redirect-uri=${localBackendOrigin}/api/v1/brokers/UPSTOX/oauth/callback`,
    `--investiq.brokers.oauth.upstox.authorization-uri=${providerOrigin}/authorize`,
    `--investiq.brokers.oauth.upstox.token-uri=${providerOrigin}/token`,
    `--investiq.brokers.oauth.upstox.api-base-uri=${providerOrigin}/v2`
  ], {
    cwd: backendDirectory,
    stdio: 'inherit',
    env: localBackendEnvironment
  })
];

let stopping = false;
let pendingChildren = children.length;
let forceStopTimer;

function stopChildren(exitCode = 0) {
  if (stopping) {
    return;
  }
  stopping = true;
  process.exitCode = exitCode;
  forceStopTimer = setTimeout(() => {
    for (const child of children) {
      if (child.exitCode === null && child.signalCode === null) {
        child.kill('SIGKILL');
      }
    }
    mockProvider.close();
    rmSync(isolatedStateDirectory, { recursive: true, force: true });
    process.exit(exitCode);
  }, 5000);
  for (const child of children) {
    if (child.exitCode === null && child.signalCode === null) {
      child.kill();
    }
  }
  if (pendingChildren <= 0) {
    clearTimeout(forceStopTimer);
    mockProvider.close();
    rmSync(isolatedStateDirectory, { recursive: true, force: true });
    process.exit();
  }
}

for (const child of children) {
  child.on('error', () => stopChildren(1));
  child.on('exit', code => {
    pendingChildren--;
    if (!stopping) {
      stopChildren(code ?? 1);
    } else if (pendingChildren <= 0) {
      clearTimeout(forceStopTimer);
      mockProvider.close();
      rmSync(isolatedStateDirectory, { recursive: true, force: true });
      process.exit();
    }
  });
}

process.on('SIGINT', () => stopChildren(0));
process.on('SIGTERM', () => stopChildren(0));

async function waitForServer(url, expectedStatus, headers = {}) {
  const deadline = Date.now() + 90_000;
  let lastError;
  while (Date.now() < deadline) {
    try {
      const response = await fetch(url, { headers });
      if (response.status === expectedStatus) {
        return;
      }
      lastError = new Error(`${url} returned HTTP ${response.status}`);
    } catch (error) {
      lastError = error;
    }
    await new Promise(resolve => setTimeout(resolve, 200));
  }
  throw lastError ?? new Error(`Timed out waiting for ${url}`);
}

try {
  await Promise.all([
    waitForServer(
      `http://127.0.0.1:${bffPort}/api/v1/auth/session`,
      200,
      { Origin: frontendOrigin }
    ),
    waitForServer(
      `${localBackendOrigin}/api/v1/auth/session`,
      200,
      { Origin: frontendOrigin }
    )
  ]);
} catch (error) {
  console.error(error);
  stopChildren(1);
}
