// What a followed system has told us, and where the follow stands. The same
// rules as the apps' shared/.../notify/Following.kt and FollowStatus.kt.
// Loaded by the page and the service worker; also run under Node by the tests.
'use strict';

const MAX_HISTORY = 100;

/** What a followed system has told us, newest first. Follows from before history was kept have only the latest. */
function historyOf(follow) {
  if (follow.history) return follow.history;
  if (!follow.lastText) return [];
  return [{ text: follow.lastText, switchedAt: follow.lastSwitchedAt, receivedAt: Date.parse(follow.lastSwitchedAt) || 0 }];
}

/**
 * `follow` with a push's payload kept. `news` is false for one told already
 * (a retry, or the relay and an app both sending) or older than the latest.
 */
function receive(follow, payload, receivedAt) {
  // Any push shows that they have the current follow code.
  const reached = { ...follow, reached: true, codeChanged: false };
  // A test isn't a switch.
  if (payload.test) return { follow: reached, news: true };
  const event = { text: payload.text, switchedAt: payload.switchedAt, id: payload.id ?? null, receivedAt };
  const kept = historyOf(follow);
  const told = kept.some((e) => e.text === event.text && e.switchedAt === event.switchedAt && (e.id ?? null) === event.id);
  if (told) return { follow: reached, news: false };
  // A correction may well be older: deleting the latest switch goes back to the one before.
  const late = Date.parse(event.switchedAt) < Date.parse(follow.lastSwitchedAt) && !event.text.startsWith('Correction: ');
  const next = { ...reached, history: [event, ...kept].slice(0, MAX_HISTORY) };
  if (late) return { follow: next, news: false };
  return { follow: { ...next, lastText: event.text, lastSwitchedAt: event.switchedAt }, news: true };
}

/** Where a follow stands: 'stopped', 'code-changed', 'send-code' or 'live'. `endpoint`: where its pushes go now, or null. */
function stepOf(follow, endpoint) {
  if (!endpoint || endpoint !== follow.endpoint) return 'stopped';
  if (follow.codeChanged) return 'code-changed';
  if (!follow.lastText && !follow.reached) return 'send-code';
  return 'live';
}

/** "26m ago", in the apps' units (RelativeTime.kt). */
function ago(then, now) {
  const minutes = Math.floor((now - then) / 60000);
  if (minutes < 1) return 'just now';
  if (minutes < 60) return `${minutes}m ago`;
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return `${hours}h ago`;
  const days = Math.floor(hours / 24);
  return days < 7 ? `${days}d ago` : `${Math.floor(days / 7)}w ago`;
}

/** `history` as [[a time in the day, its events], ...], by the day each arrived here. */
function byDay(history) {
  const days = [];
  for (const event of history) {
    const last = days.at(-1);
    if (last && sameDay(last[0], event.receivedAt)) last[1].push(event);
    else days.push([event.receivedAt, [event]]);
  }
  return days;
}

function sameDay(a, b) {
  return new Date(a).toDateString() === new Date(b).toDateString();
}

if (typeof module !== 'undefined') {
  module.exports = { MAX_HISTORY, historyOf, receive, stepOf, ago, byDay, sameDay };
}
