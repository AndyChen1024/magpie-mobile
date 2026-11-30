import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';

const script = readFileSync(new URL('../page.js', import.meta.url), 'utf8');

function openPage(magpie) {
  const message = { textContent: '正在打开连接手机…' };
  const retry = { hidden: true, addEventListener: (_, click) => { retry.click = click; } };
  const navigations = [];
  let timeout;
  const opened = runInNewContext(script, {
    magpie,
    document: { querySelector: (selector) => ({ '#message': message, '#retry': retry })[selector] },
    location: { replace: (url) => navigations.push(url), reload: () => navigations.push('reload') },
    setTimeout: (callback) => { timeout = callback; },
    clearTimeout: () => { timeout = undefined; },
  });
  return { opened, message, retry, navigations, expire: () => timeout() };
}

test('a failed desktop navigation eventually shows an error and a retry', async () => {
  const page = openPage({ ready: Promise.resolve(), options: { get: async () => ({ port: 18657 }) } });
  await page.opened;
  assert.deepEqual(page.navigations, ['http://127.0.0.1:18657/']);
  assert.equal(page.retry.hidden, true);

  // WebKit leaves the original document in place without reporting the failed navigation.
  page.expire();
  assert.match(page.message.textContent, /暂时无法打开连接手机/);
  assert.equal(page.retry.hidden, false);
  page.retry.click();
  assert.equal(page.navigations.at(-1), 'reload');
});

test('the web proxy URL is sufficient even if plugin options are unavailable', async () => {
  const service = 'http://127.0.0.1:18654/_magpie/plugin/example/_magpie/service/';
  const page = openPage({ ready: Promise.resolve(), service });
  await page.opened;
  assert.deepEqual(page.navigations, [service]);
});

test('a late desktop options reply does not navigate after the page times out', async () => {
  const options = Promise.withResolvers();
  const page = openPage({ ready: Promise.resolve(), options: { get: () => options.promise } });
  await Promise.resolve();
  page.expire();
  options.resolve({});
  await page.opened;
  assert.match(page.message.textContent, /暂时无法打开连接手机/);
  assert.deepEqual(page.navigations, []);
});

test('a rejected bridge handshake shows an error immediately', async () => {
  const page = openPage({ ready: Promise.reject(new Error('bridge unavailable')) });
  await page.opened;
  assert.match(page.message.textContent, /暂时无法打开连接手机/);
  assert.equal(page.retry.hidden, false);
});
