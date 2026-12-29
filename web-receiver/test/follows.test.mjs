import { test } from 'node:test';
import assert from 'node:assert/strict';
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
