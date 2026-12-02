import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));

/** Local modules reachable from the files Magpie loads. */
function reachable(entries) {
  const seen = new Set();
  const visit = (file) => {
    if (seen.has(file)) return;
    seen.add(file);
    const source = readFileSync(join(root, file), 'utf8');
    for (const [, target] of source.matchAll(/from '\.\/([\w.-]+\.mjs)'/g)) visit(target);
  };
  entries.forEach(visit);
  return seen;
}

test('the packaged plugin contains every module the service imports', () => {
  const manifest = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'));
  for (const file of reachable([manifest.main, 'companion.mjs'])) {
    assert.ok(manifest.files.includes(file), `${file} is missing from package.json files`);
  }
});

// Magpie runs the plugin with its own Bun, so the service must load and work there too.
const bunRoot = join(homedir(), '.cache', 'magpie', 'bun');
const bun = process.env.MAGPIE_BUN ?? (existsSync(bunRoot)
  ? execFileSync('/usr/bin/find', [bunRoot, '-name', 'magpie-bun', '-type', 'f'], { encoding: 'utf8' }).trim().split('\n').filter(Boolean).sort().at(-1)
  : undefined);

test('the Codex service runs a deduplicated turn under Magpie\'s Bun', { skip: bun ? false : 'no Magpie Bun found; set MAGPIE_BUN' }, (t) => {
  const output = execFileSync(bun, [join(root, 'test/support/bun-smoke.mjs')], { encoding: 'utf8', timeout: 60000 });
  t.diagnostic(output.trim().split('\n').at(-1));
  assert.match(output, /"state":"completed".*"turnStarts":1/);
});
