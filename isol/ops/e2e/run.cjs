const { spawnSync } = require('node:child_process');
const { join } = require('node:path');

const cases = [
  ['mission-and-shell.cjs', {}],
  ['identity-flows.cjs', {}],
  ['payment-flows.cjs', { ISOL_E2E_BROWSER: 'chromium' }],
  ['payment-flows.cjs', { ISOL_E2E_BROWSER: 'webkit' }],
  ['learning-market-flows.cjs', {}],
];

for (const [file, settings] of cases) {
  const result = spawnSync(process.execPath, [join(__dirname, file)], {
    stdio: 'inherit',
    env: { ...process.env, ...settings },
  });
  if (result.error) throw result.error;
  if (result.status !== 0) process.exitCode = result.status ?? 1;
}
