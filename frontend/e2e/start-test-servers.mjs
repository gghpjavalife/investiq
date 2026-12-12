import { spawn, spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const frontendDirectory = path.dirname(fileURLToPath(import.meta.url));
const repositoryRoot = path.resolve(frontendDirectory, '../..');
const backendDirectory = path.join(repositoryRoot, 'backend', 'investiq-backend');
const targetDirectory = path.join(backendDirectory, 'target');
const classpathFile = path.join(targetDirectory, 'test-classpath.txt');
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
const children = [
  spawn(javaCommand, [
    '-cp',
    classpath,
    'com.investiq.security.MockBffTestApplication'
  ], {
    cwd: backendDirectory,
    stdio: 'inherit'
  }),
  spawn(javaCommand, [
    '-cp',
    classpath,
    'com.investiq.InvestiqBackendApplication',
    '--spring.profiles.active=local',
    '--server.address=127.0.0.1',
    '--server.port=8081',
    '--investiq.scheduling.enabled=false'
  ], {
    cwd: backendDirectory,
    stdio: 'inherit'
  })
];

let stopping = false;
let pendingChildren = children.length;

function stopChildren(exitCode = 0) {
  if (stopping) {
    return;
  }
  stopping = true;
  process.exitCode = exitCode;
  for (const child of children) {
    if (child.exitCode === null && child.signalCode === null) {
      child.kill();
    }
  }
  if (pendingChildren <= 0) {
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
      process.exit();
    }
  });
}

process.on('SIGINT', () => stopChildren(0));
process.on('SIGTERM', () => stopChildren(0));

async function waitForServer(url, expectedStatus) {
  const deadline = Date.now() + 90_000;
  let lastError;
  while (Date.now() < deadline) {
    try {
      const response = await fetch(url);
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
    waitForServer('http://127.0.0.1:8080/api/v1/auth/session', 200),
    waitForServer('http://127.0.0.1:8081/api/v1/auth/session', 401)
  ]);
} catch (error) {
  console.error(error);
  stopChildren(1);
}
