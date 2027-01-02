// What a followed system has told us, and where the follow stands. The same
// rules as the apps' shared/.../notify/Following.kt and FollowStatus.kt.
// Loaded by the page and the service worker; also run under Node by the tests.
'use strict';

const MAX_HISTORY = 100;
const PK_ID = /^[a-z]{5,6}$/;

/** What a followed system has told us, newest first. Follows from before history was kept have only the latest. */
function historyOf(follow) {
  if (follow.history) return follow.history;
  if (!follow.lastText) return [];
  return [{ text: follow.lastText, switchedAt: follow.lastSwitchedAt, receivedAt: Date.parse(follow.lastSwitchedAt) || 0 }];
}

/**
 * Who a payload's text names, without anything that isn't what it should be; undefined if that's nothing.
 * An avatar on any other server could tell whoever runs it when a follower looks, and where from.
 */
function shownFront(payload) {
  const only = (value, shape) => (typeof value === 'string' && shape.test(value) ? value : undefined);
  const named = (Array.isArray(payload.front) ? payload.front : []).filter((m) => typeof m?.name === 'string').map((m) => ({
    name: m.name,
    pronouns: only(m.pronouns, /\S/),
    color: only(m.color, /^[0-9a-f]{6}$/i),
    avatar: only(m.avatar, /^https:\/\/cdn\.pluralkit\.me\//),
    pk: only(m.pk, PK_ID),
  }));
  const pk = only(payload.pk, PK_ID);
  return named.length > 0 || pk ? { named, more: named.length > 0 && payload.more === true, pk } : undefined;
}

/** When the newest of all they've told happened, `history` and any no longer kept. */
function newest(follow, history) {
  const times = [follow.lastSwitchedAt, follow.newestAt, ...history.map((e) => e.switchedAt)].map((t) => Date.parse(t));
  return Math.max(...times.filter((t) => !Number.isNaN(t)));
}

/**
 * `follow` with a push's payload kept. `news` is false for one told already
 * (a retry, or the relay and an app both sending) or older than the latest.
 * A payload with `history: false` has only the latest kept, and any before it deleted.
 */
function receive(follow, payload, receivedAt) {
  // Any push shows that they have the current follow code.
  const reached = { ...follow, reached: true, codeChanged: false };
  const keep = (next, history, noHistory) => ({
    ...next,
    noHistory,
    newestAt: Number.isFinite(newest(follow, history)) ? new Date(newest(follow, history)).toISOString() : undefined,
    // The latest stays, to know it by if it's told again.
    history: noHistory
      ? history.filter((e) => e.text === next.lastText && e.switchedAt === next.lastSwitchedAt).slice(0, 1)
      : history.slice(0, MAX_HISTORY),
  });
  const kept = historyOf(follow);
  // A test isn't a switch.
  if (payload.test) return { follow: keep(reached, kept, payload.history === false), news: true };
  const event = { text: payload.text, switchedAt: payload.switchedAt, id: payload.id ?? null, receivedAt };
  const told = kept.some((e) => e.text === event.text && e.switchedAt === event.switchedAt && (e.id ?? null) === event.id);
  if (told) return { follow: keep(reached, kept, follow.noHistory ?? false), news: false };
  // No newer than one already told: held up, or that one has since been corrected or deleted. A
  // correction may well be older: deleting the latest switch goes back to the one before.
  const late = Date.parse(event.switchedAt) <= newest(follow, kept) && !event.text.startsWith('Correction: ');
  // One told late may be from before they changed what may be kept.
  if (late) return { follow: keep(reached, [event, ...kept], follow.noHistory ?? false), news: false };
  const next = { ...reached, lastText: event.text, lastSwitchedAt: event.switchedAt, front: shownFront(payload) };
  return { follow: keep(next, [event, ...kept], payload.history === false), news: true };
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
  module.exports = { MAX_HISTORY, historyOf, shownFront, receive, stepOf, ago, byDay, sameDay };
}
