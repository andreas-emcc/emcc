// Runs all tests: Maven (server/), the npm workspaces at the repository root (web client and plugin web parts),
// the data model tests (model/), the plugins' own Node checks (plugins/<id>/check/*.test.mjs) and the tests of these tools.
// The workspaces' checks (eslint, tsc) run several at a time; their test runs one after another (tools/web-tests.mjs).
// Integration tests in tests/integration/ belong to the ITA and are started by that role.
// Usage: node tools/test.mjs [--postgres <postgres.json>]
// The tests against a real PostgreSQL (the picture store, thinning, the upgrade's database steps) run only with
// --postgres, which names the ESA's postgres.json (server/README.md); without it they are skipped, and this says so
// (external review TEST-7, M12).
import { hasServer, hasWeb, modelSteps, pluginCheckFiles, root, runSteps, serverSteps, webSteps } from './lib.mjs';
import { runWebTests } from './web-tests.mjs';

if (!hasServer() && !hasWeb()) {
  console.log('Nothing to do: neither server/pom.xml nor the root package.json exists yet.');
  process.exit(0);
}
const at = process.argv.indexOf('--postgres');
const postgres = at >= 0 ? process.argv[at + 1] : undefined;
if (at >= 0 && !postgres) {
  console.error('--postgres needs the path of a postgres.json, e.g. the ESA\'s (server/README.md).');
  process.exit(2);
}
const skipped =
  'Note: the tests against PostgreSQL were SKIPPED (no --postgres <postgres.json>): the picture store\'s, thinning\'s and the upgrade\'s database tests did not run.';
runSteps(serverSteps(['verify', ...(postgres ? [`-Demc2.test.postgres=${postgres}`] : [])]));
if (hasServer()) console.log(postgres ? `\nThe tests against PostgreSQL were given ${postgres}.` : `\n${skipped}`);
if (hasWeb()) {
  runSteps(webSteps());
  const code = await runWebTests();
  if (code !== 0) {
    console.error(`\nFAILED: web tests (exit code ${code})`);
    process.exit(code);
  }
}
const checks = pluginCheckFiles();
runSteps([
  ...modelSteps(),
  // After the model's npm ci: the checks resolve Ajv from model/node_modules, as the data model's tests do.
  ...(checks.length > 0 ? [['plugin checks (node --test)', 'node', ['--test', ...checks], root]] : []),
  ['tools (node --test)', 'node', ['--test', 'tools/*.test.mjs', 'tools/demo/*.test.mjs'], root],
]);
if (hasServer() && !postgres) console.log(`\n${skipped}`);
console.log('\nOK');
