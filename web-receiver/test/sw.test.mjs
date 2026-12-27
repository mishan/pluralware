import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

/** Runs sw.js as a followed system's worker, hands it one push, and says what it kept and showed. */
async function push(payload) {
  const handlers = {};
  const shown = [];
  let kept = { system: 'Sample' };
  let done;
  vm.runInNewContext(readFileSync(new URL('../sw.js', import.meta.url), 'utf8'), {
    URL,
    importScripts() {},
    BroadcastChannel: class { postMessage() {} },
    PwDb: {
      get: async () => kept,
      update: async (id, change) => { kept = change(kept); },
    },
    self: {
      addEventListener: (type, handler) => { handlers[type] = handler; },
      registration: {
        scope: 'https://example.org/follow/abc/',
        showNotification: async (title, options) => { shown.push(options.body); },
      },
    },
  });
  handlers.push({ data: { json: () => payload }, waitUntil: (work) => { done = work; } });
  await done;
  return { shown, last: kept.lastText };
}

test('a switch is shown and kept; a test is only shown', async () => {
  const cases = [
    [{ text: 'Alex is fronting' }, 'Alex is fronting'],
    [{ text: 'Test from PluralWare.', test: true }, undefined],
  ];
  for (const [payload, last] of cases) {
    assert.deepEqual(await push(payload), { shown: [payload.text], last });
  }
});
