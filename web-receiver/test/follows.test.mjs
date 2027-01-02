import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';

const f = createRequire(import.meta.url)('../follows.js');

const at = (minutes) => new Date(Date.UTC(2026, 0, 5, 12, minutes)).toISOString();
const says = (text, minutes, more) => ({ system: 'Sample', text, switchedAt: at(minutes), ...more });
const told = (...payloads) => payloads.reduce(
  ({ follow }, payload, i) => f.receive(follow, payload, i), { follow: { system: 'Sample' } });
const texts = (follow) => f.historyOf(follow).map((e) => e.text);

test('the latest switch shows, and what came before is kept', () => {
  const { follow, news } = told(says('Alex is fronting', 1), says('Bea is fronting', 2));
  assert.equal(news, true);
  assert.equal(follow.lastText, 'Bea is fronting');
  assert.deepEqual(texts(follow), ['Bea is fronting', 'Alex is fronting']);
});

test('one told twice is kept once, and a late one is kept without replacing the latest', () => {
  const alex = says('Alex is fronting', 1);
  const bea = says('Bea is fronting', 2);
  for (const [payloads, history] of [
    [[alex, bea, bea], ['Bea is fronting', 'Alex is fronting']],
    [[alex, bea, alex], ['Bea is fronting', 'Alex is fronting']],
    [[bea, alex], ['Alex is fronting', 'Bea is fronting']],
  ]) {
    const { follow, news } = told(...payloads);
    assert.equal(news, false);
    assert.equal(follow.lastText, 'Bea is fronting');
    assert.deepEqual(texts(follow), history);
  }
});

test('a correction shows though it is of an older switch, each time it is made', () => {
  const fix = (id) => says('Correction: Alex is fronting', 1, { id });
  const { follow, news } = told(says('Bea is fronting', 2), fix('a'), fix('b'));
  assert.equal(news, true);
  assert.equal(follow.lastText, 'Correction: Alex is fronting');
  assert.equal(texts(follow).length, 3);
});

test('a test only shows that the code got there', () => {
  const { follow } = told(says('Test from PluralWare.', 1, { test: true }));
  assert.deepEqual([follow.reached, follow.lastText, texts(follow)], [true, undefined, []]);
});

test('with no history shared only what the card shows is kept, and the card is the same', () => {
  const pushes = [
    says('Test from PluralWare.', 11, { test: true }),
    says('Bea is fronting', 12),
    says('Cam is fronting', 11),
    says('Bea is fronting', 12),
    says('Correction: Dee is fronting', 12, { id: 'a' }),
    says('Bea is fronting', 12),
    // That switch was deleted, then sent again.
    says('Correction: Eli is fronting', 9, { id: 'b' }),
    says('Gus is fronting', 12),
    // A correction to a later time and back, around one held up between them.
    says('Correction: Hal is fronting', 13, { id: 'c' }),
    says('Correction: Ira is fronting', 9, { id: 'd' }),
    says('Jo is fronting', 13),
    says('Switched out', 14),
  ];
  let { follow: on } = told(says('Alex is fronting', 10));
  let off = on;
  for (const push of pushes) {
    const a = f.receive(on, push, 0);
    const b = f.receive(off, { ...push, history: false }, 0);
    [on, off] = [a.follow, b.follow];
    assert.equal(b.news, a.news, push.text);
    assert.equal(off.lastText, on.lastText, push.text);
    assert.deepEqual(texts(off), [off.lastText]);
    assert.equal(off.noHistory, true);
  }
  const again = f.receive(off, says('Fay is fronting', 15), 0).follow;
  assert.deepEqual([again.noHistory, texts(again)], [false, ['Fay is fronting', 'Switched out']]);
});

test('a switch kept before this was known stays told once history is not shared', () => {
  const { follow } = told(says('Bea is fronting', 12), says('Correction: Alex is fronting', 10));
  delete follow.newestAt;
  const off = f.receive(follow, says('Test', 13, { test: true, history: false }), 0).follow;
  const again = f.receive(off, says('Bea is fronting', 12, { history: false }), 0);
  assert.deepEqual([again.news, texts(again.follow)], [false, ['Correction: Alex is fronting']]);
});

test('a switch told late does not change whether history is kept', () => {
  for (const history of [true, false]) {
    const { follow } = told(
      says('Alex is fronting', 10, { history: !history }), says('Test', 11, { test: true, history }),
      says('Bea is fronting', 9, { history: !history }), says('Alex is fronting', 10, { history: !history }));
    assert.equal(follow.noHistory, !history);
  }
});

test('history stops growing, dropping the oldest', () => {
  const { follow } = told(...Array.from({ length: f.MAX_HISTORY + 1 }, (_, i) => says(`${i}`, i)));
  assert.equal(texts(follow).length, f.MAX_HISTORY);
  assert.equal(texts(follow).at(-1), '1');
});

test('a follow from before history was kept starts with its latest switch', () => {
  const old = { system: 'Sample', lastText: 'Alex is fronting', lastSwitchedAt: at(1) };
  assert.deepEqual(texts(old), ['Alex is fronting']);
  assert.deepEqual(texts(f.receive(old, says('Bea is fronting', 2), 0).follow), ['Bea is fronting', 'Alex is fronting']);
});

test('a follow says what it needs until pushes arrive', () => {
  const fresh = { endpoint: 'here' };
  const arrived = f.receive({ ...fresh, codeChanged: true }, says('Alex is fronting', 1), 0).follow;
  for (const [follow, endpoint, step] of [
    [fresh, 'here', 'send-code'],
    [{ ...fresh, codeChanged: true, lastText: 'Alex is fronting' }, 'here', 'code-changed'],
    [arrived, 'here', 'live'],
    [arrived, null, 'stopped'],
    [arrived, 'elsewhere', 'stopped'],
  ]) assert.equal(f.stepOf(follow, endpoint), step);
});

test('history is grouped by the day it arrived', () => {
  const noon = new Date(2026, 0, 5, 12).getTime();
  const events = [noon + 1, noon, noon - 86400000].map((receivedAt) => ({ receivedAt }));
  assert.deepEqual(f.byDay(events).map(([, e]) => e.length), [2, 1]);
});

test('times read as they do in the apps', () => {
  const now = Date.now();
  for (const [minutes, text] of [[0, 'just now'], [26, '26m ago'], [180, '3h ago'], [2880, '2d ago'], [20160, '2w ago']]) {
    assert.equal(f.ago(now - minutes * 60000, now), text);
  }
});

// Shared with FrontTest.kt.
const fronts = JSON.parse(readFileSync(new URL('./fixtures/fronts.json', import.meta.url)));

test('only what a payload should hold of a front is shown', () => {
  for (const { case: name, payload, shown } of fronts) {
    const plain = (front) => JSON.parse(JSON.stringify(front ?? null));
    assert.deepEqual(plain(f.shownFront(payload)), shown && { more: false, ...shown }, name);
  }
});

test('the faces shown are always those of the words shown', () => {
  const front = (who) => ({ front: [{ name: who, pk: 'abcde' }], pk: 'exmpl' });
  const pushes = [
    says('Alex is fronting', 10, front('Alex')),
    says('Test from PluralWare.', 11, { test: true }),
    says('Bea is fronting', 12, front('Bea')),
    // Held up, and told again.
    says('Cam is fronting', 11, front('Cam')),
    says('Alex is fronting', 10, front('Alex')),
    says('Correction: Dee is fronting', 9, { id: 'a', ...front('Dee') }),
    // From a sender that shares only words.
    says('Eli is fronting', 13),
    says('Fay is fronting', 14, front('Fay')),
    says('Switched out', 15),
  ];
  for (const history of [true, false]) {
    let follow = { system: 'Sample' };
    for (const push of pushes) {
      follow = f.receive(follow, { ...push, history }, 0).follow;
      const told = pushes.find((p) => p.text === follow.lastText);
      assert.equal(follow.front?.named[0].name, told.front?.[0].name, push.text);
    }
    assert.equal(follow.lastText, 'Switched out');
  }
});
