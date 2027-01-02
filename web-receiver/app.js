// PluralWare's web receiver: follow a system from an invite, hand back a follow
// code, and show what arrives. See docs/notifications-design.md §4.5.
'use strict';

const $ = (id) => document.getElementById(id);

// --- what this browser can do ---

const isIos = /iPad|iPhone|iPod/.test(navigator.userAgent) ||
  (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
const isStandalone = window.matchMedia('(display-mode: standalone)').matches || navigator.standalone === true;

function pushSupport() {
  if (!('serviceWorker' in navigator)) return 'This browser has no service workers.';
  if (isIos && !isStandalone) return 'ios-install';
  if (!('PushManager' in window) || !('Notification' in window)) {
    return 'This browser doesn\'t support web push notifications.';
  }
  if (!window.isSecureContext) return 'Notifications need a secure (https) page.';
  return null;
}

// --- following ---

function scopeFor(id) {
  return new URL(`follow/${id}/`, location.href).href;
}

/**
 * Resolves once a new registration's worker is active, so it can subscribe.
 * Rejects if it fails to install (it goes "redundant", e.g. a script failed to
 * load) or takes too long, so the Follow button never stays stuck.
 */
function activated(registration, timeoutMs = 30000) {
  const worker = registration.installing || registration.waiting || registration.active;
  if (!worker || worker.state === 'activated') return Promise.resolve(registration);
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('The notification worker took too long to start. Try again.')), timeoutMs);
    worker.addEventListener('statechange', () => {
      if (worker.state === 'activated') {
        clearTimeout(timer);
        resolve(registration);
      } else if (worker.state === 'redundant') {
        clearTimeout(timer);
        reject(new Error('The notification worker failed to start. Check your connection and try again.'));
      }
    });
  });
}

/** Subscribes to pushes signed with `vapid`, on this follow's own registration. */
async function subscribe(id, vapid) {
  // Must run inside the tap: browsers only prompt for permission on a user gesture.
  if (await Notification.requestPermission() !== 'granted') {
    throw new Error('Notifications are blocked for this page. Allow them in your browser settings, then try again.');
  }
  const registration = await navigator.serviceWorker.register('sw.js', { scope: scopeFor(id) });
  await activated(registration);
  return registration.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: b64urlDecode(vapid) });
}

function followCodeFor(subscription, myName) {
  const { endpoint, keys } = subscription.toJSON();
  return encodeFollowCode({ name: myName || 'A friend', endpoint, p256dh: keys.p256dh, auth: keys.auth });
}

async function dropRegistration(id) {
  const registration = await navigator.serviceWorker.getRegistration(scopeFor(id));
  // getRegistration falls back to a wider scope's; unregistering drops the
  // push subscription, and the sender sees 404/410 next time.
  if (registration?.scope === scopeFor(id)) await registration.unregister();
}

async function follow(invite, myName) {
  const id = crypto.randomUUID();
  try {
    const followCode = followCodeFor(await subscribe(id, invite.vapid), myName);
    await PwDb.put({ id, system: invite.system, vapid: invite.vapid, myName, followCode, lastText: null, lastSwitchedAt: null });
  } catch (e) {
    // Don't leave a half-made follow behind (e.g. an invite whose key isn't a
    // valid point); its registration would linger with no entry to remove it.
    await dropRegistration(id).catch(() => {});
    throw e;
  }
  return id;
}

/** Subscribes again after the browser dropped it. The old code is dead, so they need the new one. */
async function followAgain(f) {
  const followCode = followCodeFor(await subscribe(f.id, f.vapid), f.myName);
  await PwDb.update(f.id, (now) => ({
    ...now,
    followCode,
    // They have the old one only if they've used it.
    codeChanged: now.codeChanged || (now.followCode !== followCode && Boolean(now.lastText || now.reached)),
  }));
}

async function unfollow(id) {
  await dropRegistration(id);
  await PwDb.remove(id);
}

/** Every follow, with the step it's at. */
async function follows() {
  return Promise.all((await PwDb.all()).map(async (f) => {
    const endpoint = decodeTagged(f.followCode, FOLLOW_PREFIX)?.endpoint;
    // Only a clear answer that it's gone counts: failing to ask doesn't.
    const now = await endpointNow(f.id).catch(() => endpoint);
    return { ...f, step: stepOf({ ...f, endpoint }, now) };
  }));
}

async function endpointNow(id) {
  const registration = await navigator.serviceWorker.getRegistration(scopeFor(id));
  if (registration?.scope !== scopeFor(id)) return null;
  return (await registration.pushManager.getSubscription())?.endpoint;
}

async function sendCode(f) {
  const text = `Here's my PluralWare follow code. In PluralWare, open Settings and paste it where you add friends.\n\n${f.followCode}`;
  if (navigator.share) {
    try {
      await navigator.share({ text });
      return codeSent(f);
    } catch (e) {
      if (e.name === 'AbortError') return;
    }
  }
  await navigator.clipboard.writeText(text);
  alert('Copied. Paste it to them in a private chat.');
  await codeSent(f);
}

/** Unless there's a newer code by now: another tab can renew it while this one is still sharing. */
const codeSent = (f) => PwDb.update(f.id, (now) => (now.followCode === f.followCode ? { ...now, codeChanged: false } : now));

// --- rendering ---

const STEPS = {
  stopped: {
    headline: 'Stopped receiving',
    detail: 'Your browser dropped this system, so their switches don\'t reach you. Follow again, then send them the new code.',
    action: 'Follow again',
    run: followAgain,
  },
  'code-changed': {
    headline: 'Your follow code changed',
    detail: 'Until they have the new one, their switches won\'t reach you.',
    action: 'Send new follow code',
    run: sendCode,
  },
  'send-code': {
    headline: 'One step left: send your follow code',
    detail: 'They can\'t reach you until they have it. Send it only to them: anyone with it can send you notifications.',
    action: 'Send follow code',
    run: sendCode,
  },
  live: {},
};

const time = (at) => new Date(at).toLocaleTimeString([], { timeStyle: 'short' });
const dateTime = (at) => new Date(at).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' });
/** The day is left out when it's the same as `day`. */
const timeOn = (at, day) => (sameDay(at, day) ? time(at) : dateTime(at));

function dayName(day) {
  const yesterday = new Date();
  yesterday.setDate(yesterday.getDate() - 1);
  if (sameDay(day, Date.now())) return 'Today';
  return sameDay(day, yesterday) ? 'Yesterday' : new Date(day).toLocaleDateString([], { dateStyle: 'medium' });
}

/** A fronter's avatar, ringed in their color, over their initial; without a fronter, someone not named. */
function face(fronter, i) {
  const el = document.createElement('span');
  el.className = fronter ? 'face' : 'face nobody';
  el.ariaHidden = 'true';
  // A redraw never turns one face into another: the old picture would stay until the new one loads.
  el.dataset.key = JSON.stringify([i, fronter?.name, fronter?.color, fronter?.avatar]);
  if (!fronter) return el;
  // Not an attribute, which the page's own rules refuse.
  if (fronter.color) el.style.setProperty('--member', `#${fronter.color}`);
  el.textContent = [...fronter.name.trim()][0]?.toUpperCase() ?? '';
  if (fronter.avatar) {
    const img = document.createElement('img');
    img.alt = '';
    img.onerror = () => img.remove();
    img.src = fronter.avatar;
    el.append(img);
  }
  return el;
}

function profileLink(kind, pk, text, label) {
  const a = document.createElement('a');
  a.className = 'profile';
  a.href = `https://dash.pluralkit.me/profile/${kind}/${pk}`;
  a.target = '_blank';
  a.rel = 'noreferrer';
  a.textContent = text;
  if (label) a.ariaLabel = label;
  return a;
}

/** Everyone a system named, a row each. */
function frontRows({ named, more }) {
  const list = document.createElement('ul');
  list.className = 'front';
  list.append(...[...named, ...(more ? [null] : [])].map((fronter, i) => {
    const row = document.createElement('li');
    const who = document.createElement('span');
    const name = document.createElement('strong');
    name.textContent = fronter?.name ?? 'Someone else';
    who.append(name);
    if (fronter?.pronouns) {
      const pronouns = document.createElement('span');
      pronouns.className = 'soft';
      pronouns.textContent = fronter.pronouns;
      who.append(pronouns);
    }
    row.append(face(fronter, i), who);
    if (fronter?.pk) row.append(profileLink('m', fronter.pk, 'PluralKit', `${fronter.name} in PluralKit`));
    return row;
  }));
  return list;
}

/** The first few faces, for beside the words. */
function smallFaces({ named, more }) {
  const el = document.createElement('div');
  el.className = 'faces';
  el.append(...[...named, ...(more ? [null] : [])].slice(0, 3).map(face));
  return el;
}

/** What a system last said, or the step that's in the way, with its button. */
function card(f, link) {
  const { headline, detail, action } = STEPS[f.step];
  const el = $('follow-card').content.firstElementChild.cloneNode(true);
  const at = (part) => el.querySelector(part);
  el.dataset.key = f.id;
  const system = at('.system');
  system.textContent = f.system;
  if (link) system.href = `#system=${f.id}`;
  else system.remove();
  at('.headline').textContent = headline ?? f.lastText ?? 'Connected. Waiting for their first switch.';
  const front = f.step === 'live' && f.front?.named.length > 0 ? f.front : null;
  if (front && link) {
    el.classList.add('pictured');
    // Last, so the rest stay where they were, and keep the focus.
    el.append(smallFaces(front));
  } else if (front) at('.headline').replaceWith(frontRows(front));
  const since = Date.parse(f.lastSwitchedAt);
  if (Number.isNaN(since)) at('.since').remove();
  else if (f.step === 'live') at('.since').textContent = `Since ${timeOn(since, Date.now())}, ${ago(since, Date.now())}`;
  else at('.since').textContent = `Last heard ${ago(since, Date.now())}: ${f.lastText}`;
  if (detail) at('.detail').textContent = detail;
  else at('.detail').remove();
  if (f.step === 'live') at('.action').remove();
  else {
    if (f.step !== 'send-code') at('.detail').classList.add('error');
    el.classList.add('needs-you');
    at('.action').textContent = action;
    at('.action').dataset.follow = f.id;
    if (busy.has(f.id)) at('.action').ariaBusy = 'true';
  }
  return el;
}

/**
 * Makes `parent` hold `nodes`, changing what's there in place, so focus stays on what someone is using or reading.
 * One with a `data-key` only ever becomes the node with the same key, wherever that has moved to.
 */
function fill(parent, nodes) {
  nodes.forEach((node, i) => {
    const key = node.dataset?.key;
    let old = parent.childNodes[i];
    if (old && old.dataset?.key !== key) {
      // Those before it are done: one with no key is never looked for among them.
      const same = [...parent.childNodes].slice(i).find((child) => child.dataset?.key === key) ?? node;
      const focused = document.activeElement;
      parent.insertBefore(same, old);
      // Moving it takes the focus away.
      if (same.contains(focused)) focused.focus({ preventScroll: true });
      old = same;
    }
    if (old === node) return;
    if (!old) parent.append(node);
    else if (old.nodeName !== node.nodeName) old.replaceWith(node);
    else if (node.nodeType === Node.TEXT_NODE) {
      if (old.data !== node.data) old.data = node.data;
    } else {
      for (const { name } of [...old.attributes]) if (!node.hasAttribute(name)) old.removeAttribute(name);
      for (const { name, value } of node.attributes) if (old.getAttribute(name) !== value) old.setAttribute(name, value);
      fill(old, [...node.childNodes]);
    }
  });
  while (parent.childNodes.length > nodes.length) parent.lastChild.remove();
}

const showError = (e) => { $('error').textContent = e.message || String(e); };

// What's being done, by the follow it's for or else its button: a redraw in the meantime goes by this.
const busy = new Set();

/** Runs what a button asked for, once at a time, and says so if it fails. */
async function attempt(button, work) {
  const key = button.dataset.follow ?? button.id;
  if (busy.has(key)) return;
  $('error').textContent = '';
  busy.add(key);
  button.ariaBusy = 'true';
  try {
    await work();
  } catch (e) {
    showError(e);
  }
  busy.delete(key);
  button.ariaBusy = null;
  await redraw();
}

function historyDay([day, events]) {
  const el = document.createElement('section');
  const heading = document.createElement('h2');
  heading.className = 'day';
  heading.textContent = dayName(day);
  el.append(heading, ...events.map((event) => {
    const p = document.createElement('p');
    p.className = 'event';
    const when = document.createElement('span');
    when.className = 'soft';
    const at = Date.parse(event.switchedAt);
    // It can be from another day than it arrived on.
    when.textContent = Number.isNaN(at) ? '' : timeOn(at, day);
    p.append(event.text, when);
    return p;
  }));
  return el;
}

// Where in the page this is lives in the address, so Back works: #follow,
// #system=<id>, an invite from a link, or home.
let invite = null;
let shown = null;
// As last drawn, so a tap can act on it at once: browsers only allow some things straight after one.
let known = [];
let drawing = 0;

async function render() {
  const turn = ++drawing;
  const unsupported = pushSupport();
  const all = unsupported ? [] : await follows();
  // A push or a tap may have started a newer one meanwhile.
  if (turn !== drawing) return;
  known = all;
  const system = all.find((f) => location.hash === `#system=${f.id}`);
  const adding = !system && (location.hash === '#follow' || invite !== null || all.length === 0);
  const installing = unsupported === 'ios-install';

  $('unsupported').hidden = !unsupported || installing;
  $('unsupported-why').textContent = unsupported ?? '';
  $('install').hidden = !installing;
  $('install-copy').hidden = !invite;
  $('home').hidden = Boolean(unsupported || system || adding);
  $('system').hidden = !system;
  $('follow').hidden = Boolean(unsupported) || !adding;
  $('follow-paste').hidden = invite !== null;
  $('follow-invite').hidden = invite === null;
  $('invite-system').textContent = invite?.system ?? '';
  $('back').hidden = !system && !(adding && !unsupported && (all.length > 0 || invite));

  const off = all.length > 0 && Notification.permission !== 'granted';
  $('notifications-off').hidden = !off;
  if (off) {
    const denied = Notification.permission === 'denied';
    $('notifications-on').hidden = denied;
    const where = isIos ? 'Settings, Notifications, PluralWare' : 'your browser\'s settings for this page';
    $('notifications-how').textContent = `Switches can't reach you.${denied ? ` Turn them on in ${where}.` : ''}`;
  }

  const title = system?.system ?? (installing && invite ? `Follow ${invite.system}` : adding && !unsupported ? 'Follow a system' : 'PluralWare');
  $('title').textContent = title;

  if (system) {
    fill($('system-status'), [card(system, false)]);
    const pk = system.step === 'live' && system.front?.pk;
    fill($('system-profile'), pk ? [profileLink('s', pk, 'View system in PluralKit')] : []);
    $('resend').hidden = system.step !== 'live';
    $('resend').onclick = () => attempt($('resend'), () => sendCode(system));
    $('unfollow').onclick = () => attempt($('unfollow'), async () => {
      const sure = confirm(`Unfollow ${system.system}? Their switches stop reaching you, and what they've told you ` +
        'so far is deleted. To follow them again you\'ll need an invite.');
      if (!sure) return;
      await unfollow(system.id);
      goHome();
    });
    const history = system.noHistory ? [] : historyOf(system);
    $('no-history').textContent = system.noHistory
      ? "They've chosen to share only their latest switch."
      : 'Their switches will be listed here as they arrive.';
    $('no-history').hidden = history.length > 0;
    fill($('history'), byDay(history).map(historyDay));
  } else {
    // What needs you first, then the latest switch.
    all.sort((a, b) => (a.step === 'live') - (b.step === 'live') ||
      (Date.parse(b.lastSwitchedAt) || 0) - (Date.parse(a.lastSwitchedAt) || 0));
    fill($('follows'), all.map((f) => card(f, true)));
  }

  // On moving to another screen, start at its top, and have a screen reader read its title.
  const screen = system?.id ?? (adding ? (invite ? 'invite' : 'follow') : 'home');
  if (shown !== null && shown !== screen) {
    $('error').textContent = '';
    window.scrollTo(0, 0);
    $('title').focus();
  }
  shown = screen;
}

/** Without leaving this screen for the browser's own Back to return to. */
function goHome() {
  history.replaceState(null, '', location.pathname);
  onAddress();
}

/** An invite out of `text`, wherever in it, taken as what to follow. */
function take(text) {
  const found = parseInvite(text);
  if (found) invite = found;
  return found !== null;
}

/** Follows what was taken, unless that's already followed: then its card says what's needed, if anything. */
async function followTaken() {
  const already = known.find((f) => f.vapid === invite.vapid);
  if (already?.step === 'stopped') await followAgain(already);
  const id = already?.id ?? await follow(invite, $('my-name').value.trim());
  // Out of the address bar, so a reload doesn't follow twice.
  history.replaceState(null, '', location.pathname);
  location.hash = `#system=${id}`;
}

function onAddress() {
  // Off the invite once followed or gone Back from.
  invite = null;
  $('invite').value = '';
  take(location.hash);
  redraw();
}

/** For when nobody pressed anything. */
const redraw = () => render().catch(showError);

function main() {
  $('copy-invite').addEventListener('click', () => attempt($('copy-invite'), async () => {
    await navigator.clipboard.writeText(location.hash.slice(1));
    $('copy-invite').textContent = 'Copied';
  }));
  $('paste').addEventListener('click', () => attempt($('paste'), async () => {
    const text = await navigator.clipboard.readText().catch(() => {
      throw new Error('This browser won\'t let the page paste. Paste the invite in the box instead.');
    });
    if (!take(text)) throw new Error('What you copied isn\'t a PluralWare invite.');
  }));
  $('invite').addEventListener('input', () => {
    const text = $('invite').value;
    $('error').textContent = '';
    if (take(text)) redraw();
    else if (text.trim()) $('error').textContent = 'That isn\'t a PluralWare invite.';
  });
  $('follow-button').addEventListener('click', () => attempt($('follow-button'), followTaken));
  $('notifications-on').addEventListener('click', () => attempt($('notifications-on'), () => Notification.requestPermission()));

  document.addEventListener('click', ({ target }) => {
    const f = known.find(({ id }) => id === target.dataset.follow);
    if (f && STEPS[f.step].run) attempt(target, () => STEPS[f.step].run(f));
  });
  $('back').addEventListener('click', goHome);
  window.addEventListener('hashchange', onAddress);
  new BroadcastChannel('pluralware').addEventListener('message', redraw);
  document.addEventListener('visibilitychange', () => { if (!document.hidden) redraw(); });
  // The times say how long ago.
  setInterval(() => { if (!document.hidden) redraw(); }, 60000);
  if ('serviceWorker' in navigator) {
    // A tapped notification, with the page already open.
    navigator.serviceWorker.addEventListener('message', ({ data }) => {
      if (data?.type === 'open') location.hash = `#system=${data.id}`;
    });
    // Each follow's worker is only updated when asked: the page isn't in its scope.
    navigator.serviceWorker.getRegistrations().then((all) => all.forEach((r) => r.update().catch(() => {})));
  }
  onAddress();
}

main();
