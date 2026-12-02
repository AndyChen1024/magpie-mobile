// Local management for the phone service on this Mac, over its private control socket.
import { writeFileSync } from 'node:fs';
import { request } from 'node:http';
import { resolve } from 'node:path';
import { macCompanion } from '../launch-agent.mjs';

const usage = `Usage: node tools/host-control.mjs (--socket PATH | --config-dir DIR) ACTION
  status                      service, paired devices and Codex state
  issue --out FILE            write a two-minute pairing link to FILE (mode 0600)
  revoke DEVICE_ID
  codex.enable [--bin PATH]   let paired phones read Codex sessions and send read-only follow-ups
  codex.disable`;

function call(socketPath, body) {
  return new Promise((done, fail) => {
    const payload = JSON.stringify(body);
    const req = request({ socketPath, path: '/', method: 'POST', headers: { 'Content-Length': Buffer.byteLength(payload) } }, (res) => {
      let content = '';
      res.setEncoding('utf8');
      res.on('data', (chunk) => { content += chunk; });
      res.on('error', fail);
      res.on('end', () => { try { done(JSON.parse(content)); } catch (error) { fail(error); } });
    });
    req.setTimeout(5000, () => req.destroy(new Error('Local service timed out')));
    req.on('error', fail);
    req.end(payload);
  });
}

const args = process.argv.slice(2);
const option = (name) => {
  const index = args.indexOf(name);
  return index === -1 ? undefined : args.splice(index, 2)[1];
};
const socket = option('--socket');
const configDirectory = option('--config-dir');
const out = option('--out');
const bin = option('--bin');
const [action, id] = args;
const socketPath = socket ?? (configDirectory ? macCompanion(resolve(configDirectory)).socketPath : undefined);

if (!socketPath || !['status', 'issue', 'revoke', 'codex.enable', 'codex.disable'].includes(action) ||
    (action === 'issue' && !out) || (action === 'revoke' && !id)) {
  console.error(usage);
  process.exitCode = 2;
} else {
  try {
    const result = await call(socketPath, { action, ...(id ? { id } : {}), ...(bin ? { bin: resolve(bin) } : {}) });
    if (action === 'issue' && result.link) {
      // The link carries a one-time ticket, so it goes to a private file.
      writeFileSync(out, `${result.link}\n`, { mode: 0o600, flag: 'wx' });
      console.log(JSON.stringify({ expiresAt: result.expiresAt, written: out }));
    } else {
      console.log(JSON.stringify(result, null, 2));
    }
    if (result.error) process.exitCode = 1;
  } catch {
    console.error('Could not reach the local phone service.');
    process.exitCode = 1;
  }
}
