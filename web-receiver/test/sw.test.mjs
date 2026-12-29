import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const read = (name) => readFileSync(new URL(`../${name}`, import.meta.url), 'utf8');

/** Runs sw.js as a followed system's worker, hands it one push, and says what it kept and showed. */
async function push(payload, before = {}) {
  const handlers = {};
  const shown = [];
  let kept = { system: 'Sample', ...before };
  let done;
  const worker = vm.createContext({
    URL,
    importScripts: (...names) => names.filter((n) => n !== 'db.js').forEach((n) => vm.runInContext(read(n), worker)),
    BroadcastChannel: class { postMessage() {} },
    PwDb: {
      get: async () => kept,
      update: async (id, change) => { kept = change(kept); },
    },
    self: {
      addEventListener: (type, handler) => { handlers[type] = handler; },
      registration: {
        scope: 'https://example.org/follow/abc/',
        showNotification: async (title, options) => { shown.push([options.body, options.tag, options.silent, options.renotify, options.timestamp]); },
      },
    },
  });
  vm.runInContext(read('sw.js'), worker);
  handlers.push({ data: { json: () => payload }, waitUntil: (work) => { done = work; } });
  await done;
  return { shown, last: kept.lastText, reached: kept.reached };
}

test('a switch is shown and kept; a test is shown beside it, and only shows the code got there', async () => {
  const cases = [
    [{ text: 'Alex is fronting' }, { tag: 'pluralware-abc', last: 'Alex is fronting', reached: true }],
    [{ text: 'Test from PluralWare.', test: true }, { tag: 'pluralware-abc-test', last: undefined, reached: true }],
  ];
  for (const [payload, { tag, ...kept }] of cases) {
    assert.deepEqual(await push(payload), { shown: [[payload.text, tag, false, true, undefined]], ...kept });
  }
});

test('a switch older than the one showing leaves it showing, quietly', async () => {
  const before = { lastText: 'Bea is fronting', lastSwitchedAt: '2026-01-05T12:02:00Z' };
  const { shown, last } = await push({ text: 'Alex is fronting', switchedAt: '2026-01-05T12:01:00Z' }, before);
  assert.deepEqual(shown, [['Bea is fronting', 'pluralware-abc', true, false, Date.parse(before.lastSwitchedAt)]]);
  assert.equal(last, 'Bea is fronting');
});

test('a tapped notification opens its system, in the page already open if there is one', async () => {
  for (const [open, expected] of [
    [[], [['open', 'https://example.org/#system=abc']]],
    [['https://example.org/'], [['message', { type: 'open', id: 'abc' }], ['focus']]],
  ]) {
    const did = [];
    const handlers = {};
    const worker = vm.createContext({
      URL,
      importScripts() {},
      self: {
        addEventListener: (type, handler) => { handlers[type] = handler; },
        registration: { scope: 'https://example.org/follow/abc/' },
        clients: {
          matchAll: async () => open.map((url) => ({
            url, postMessage: (m) => did.push(['message', { ...m }]), focus: async () => did.push(['focus']),
          })),
          openWindow: async (url) => did.push(['open', url]),
        },
      },
    });
    vm.runInContext(read('sw.js'), worker);
    let done;
    handlers.notificationclick({ notification: { close() {} }, waitUntil: (work) => { done = work; } });
    await done;
    assert.deepEqual(did, expected);
  }
});
