import { cpSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = new URL('../', import.meta.url);
const dist = fileURLToPath(new URL('../dist', import.meta.url));
const stage = `${dist}.${process.pid}.tmp`;
const manifest = JSON.parse(readFileSync(new URL('package.json', root)));
delete manifest.private;
delete manifest.scripts;
mkdirSync(stage, { recursive: true });
try {
  for (const file of [...manifest.files, 'README.md', 'node_modules']) {
    cpSync(new URL(file, root), `${stage}/${file}`, { recursive: true, verbatimSymlinks: true });
  }
  cpSync(new URL('../LICENSE', root), `${stage}/LICENSE`);
  writeFileSync(`${stage}/package.json`, JSON.stringify(manifest, null, 2) + '\n');
  rmSync(dist, { recursive: true, force: true });
  renameSync(stage, dist);
} finally {
  rmSync(stage, { recursive: true, force: true });
}
