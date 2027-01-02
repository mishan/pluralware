import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRelay, sameSecret, MAX_SWITCH_AGE_MS } from '../src/relay.js';
import { b64urlEncode } from '../src/webpush.js';
import { announce } from '../src/announce.js';
import { discordPayload } from '../src/discord.js';
import { decrypt } from './receiver.mjs';

const ADMIN = 'admin-secret-0123456789';
const NOW = Date.parse('2026-09-27T14:02:30Z');
const subtle = globalThis.crypto.subtle;

function memoryStore() {
  const m = new Map();
  return {
    get: async (k) => (m.has(k) ? structuredClone(m.get(k)) : null),
    put: async (k, v) => { m.set(k, structuredClone(v)); },
    delete: async (k) => { m.delete(k); },
  };
}

async function receiverKeys(keep = () => {}) {
  const pair = await subtle.generateKey({ name: 'ECDH', namedCurve: 'P-256' }, true, ['deriveBits']);
  keep((await subtle.exportKey('jwk', pair.privateKey)).d);
  return {
    p256dh: b64urlEncode(new Uint8Array(await subtle.exportKey('raw', pair.publicKey))),
    auth: b64urlEncode(globalThis.crypto.getRandomValues(new Uint8Array(16))),
  };
}

async function vapidKeys() {
  const pair = await subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, true, ['sign']);
  return {
    publicKey: b64urlEncode(new Uint8Array(await subtle.exportKey('raw', pair.publicKey))),
    privateKey: (await subtle.exportKey('jwk', pair.privateKey)).d,
  };
}

// discord: Discord's answers in turn (a status, a Response, or an Error to throw); 204 after.
async function setup({ pushStatus = 201, enabled = true, extraFriends = [], discord = [] } = {}) {
  const sent = [];
  const fetch = async (url, init) => {
    sent.push({ url: String(url), init });
    if (String(url).startsWith('https://discord.com/')) {
      const answer = discord.shift() ?? 204;
      if (answer instanceof Error) throw answer;
      return answer instanceof Response ? answer : new Response(null, { status: answer });
    }
    if (pushStatus instanceof Response && String(url).startsWith('https://push.example/sam')) return pushStatus.clone();
    const status = String(url).startsWith('https://push.example/gone') ? 410 : String(url).startsWith('https://push.example') ? pushStatus : 200;
    return new Response(null, { status });
  };
  const store = memoryStore();
  const handle = createRelay({ store, adminSecret: ADMIN, fetch, now: () => NOW });
  const config = {
    v: 1,
    enabled,
    webhookPath: 'hook_abcdefghijklmnop',
    signingToken: 'pk-signing-token',
    title: 'Sample',
    names: { 'uuid-alex': 'Alex' },
    friends: [
      { type: 'private', id: 'p1', label: 'Sam', followCode: { name: 'Sam', endpoint: 'https://push.example/sam', ...(await receiverKeys()) } },
      { type: 'private', id: 'p2', label: 'Old', followCode: { name: 'Old', endpoint: 'https://push.example/gone', ...(await receiverKeys()) } },
      { type: 'simple', id: 's1', label: 'Kit', topic: 'pw_kit' },
      ...extraFriends,
    ],
    vapid: await vapidKeys(),
    ntfy: { baseUrl: 'https://ntfy.example.org/', accessToken: 'tk_x' },
  };
  const put = await handle(new Request('https://relay.example/config', {
    method: 'PUT',
    headers: { authorization: `Bearer ${ADMIN}` },
    body: JSON.stringify(config),
  }));
  assert.equal(put.response.status, 204);
  return { handle, sent, store, config };
}

function event(body, path = 'hook_abcdefghijklmnop') {
  return new Request(`https://relay.example/pk/${path}`, { method: 'POST', body: JSON.stringify(body) });
}

const switchEvent = (members, timestamp = '2026-09-27T14:02:00Z', token = 'pk-signing-token') => ({
  type: 'CREATE_SWITCH',
  signing_token: token,
  system_id: 'system-uuid',
  id: 'switch-uuid',
  data: { id: 'switch-uuid', timestamp, members },
});

test('PluralKit PINGs: 200 with the right token, 401 without', async () => {
  const { handle } = await setup();
  assert.equal((await handle(event({ type: 'PING', signing_token: 'pk-signing-token' }))).response.status, 200);
  assert.equal((await handle(event({ type: 'PING', signing_token: 'wrong' }))).response.status, 401);
  assert.equal((await handle(event({ type: 'PING' }))).response.status, 401);
});

test('an unknown webhook path is a plain 404, token or not', async () => {
  const { handle } = await setup();
  assert.equal((await handle(event(switchEvent(['uuid-alex']), 'hook_guessedwrongpath00'))).response.status, 404);
});

test('a new switch goes to every friend, each their own way', async () => {
  const { handle, sent, store } = await setup();
  const { response, background } = await handle(event(switchEvent(['uuid-alex', 'uuid-hidden'])));
  assert.equal(response.status, 200);
  await background;

  const push = sent.find((s) => s.url === 'https://push.example/sam');
  assert.equal(push.init.headers['content-encoding'], 'aes128gcm');
  // The app's pushes share it, so its correction replaces a mistake a push service still holds.
  assert.equal(push.init.headers.topic, 'front');
  assert.match(push.init.headers.authorization, /^vapid t=.+, k=.+$/);
  assert.equal(push.init.body.length, 2048);

  const ntfy = sent.find((s) => s.url === 'https://ntfy.example.org/');
  assert.equal(ntfy.init.headers.authorization, 'Bearer tk_x');
  assert.deepEqual(JSON.parse(ntfy.init.body), { topic: 'pw_kit', title: 'Sample', message: 'Alex and someone else are fronting' });

  // The gone friend is remembered and skipped next time.
  assert.deepEqual(Object.keys(await store.get('gone')), ['p2']);
  sent.length = 0;
  await (await handle(event(switchEvent(['uuid-alex'])))).background;
  assert.ok(!sent.some((s) => s.url === 'https://push.example/gone'));
  assert.equal(sent.length, 2);
});

test('a friend who may not see history is sent a switch that says to keep none', async () => {
  const friends = [];
  for (const [id, more] of [['off', { history: false }], ['on', {}]]) {
    let secret;
    const keys = await receiverKeys((d) => { secret = d; });
    friends.push({ secret, friend: { type: 'private', id, label: id, followCode: { name: id, endpoint: `https://push.example/${id}`, ...keys }, ...more } });
  }
  const { handle, sent } = await setup({ extraFriends: friends.map((f) => f.friend) });
  await (await handle(event(switchEvent(['uuid-alex'])))).background;

  const base = { system: 'Sample', text: 'Alex is fronting', switchedAt: '2026-09-27T14:02:00Z', v: 1 };
  for (const [i, expected] of [{ ...base, history: false }, base].entries()) {
    const { secret, friend: { followCode } } = friends[i];
    const push = sent.find((s) => s.url === followCode.endpoint);
    const text = new TextDecoder().decode(await decrypt(push.init.body, followCode.p256dh, secret, followCode.auth));
    assert.deepEqual(JSON.parse(text), expected);
  }
});

test('old or future switches are not news', async () => {
  const { handle, sent } = await setup();
  const old = new Date(NOW - MAX_SWITCH_AGE_MS - 1000).toISOString();
  const future = new Date(NOW + 5 * 60 * 1000).toISOString();
  for (const ts of [old, future, 'not a date']) {
    const { response, background } = await handle(event(switchEvent(['uuid-alex'], ts)));
    assert.equal(response.status, 200);
    assert.equal(background, undefined);
  }
  assert.equal(sent.length, 0);
});

test('other events are acknowledged and ignored', async () => {
  const { handle, sent } = await setup();
  for (const type of ['UPDATE_SWITCH', 'DELETE_SWITCH', 'UPDATE_MEMBER', 'CREATE_MESSAGE']) {
    const { response, background } = await handle(event({ type, signing_token: 'pk-signing-token', data: {} }));
    assert.equal(response.status, 200);
    assert.equal(background, undefined);
  }
  assert.equal(sent.length, 0);
});

test('a relay that isn\'t enabled validates but doesn\'t send', async () => {
  const { handle, sent } = await setup({ enabled: false });
  const { response, background } = await handle(event(switchEvent(['uuid-alex'])));
  assert.equal(response.status, 200);
  assert.equal(background, undefined);
  assert.equal(sent.length, 0);
});

test('config and status need the admin secret', async () => {
  const { handle } = await setup();
  for (const [method, path] of [['PUT', '/config'], ['DELETE', '/config'], ['GET', '/status']]) {
    const r = await handle(new Request(`https://relay.example${path}`, { method, headers: { authorization: 'Bearer nope' }, body: method === 'PUT' ? '{}' : undefined }));
    assert.equal(r.response.status, 401, `${method} ${path}`);
  }
  const status = await handle(new Request('https://relay.example/status', { headers: { authorization: `Bearer ${ADMIN}` } }));
  const body = await status.response.json();
  assert.equal(body.configured, true);
  assert.equal(body.enabled, true);
});

test('a malformed config is refused with the reason', async () => {
  const { handle } = await setup();
  const r = await handle(new Request('https://relay.example/config', {
    method: 'PUT',
    headers: { authorization: `Bearer ${ADMIN}` },
    body: JSON.stringify({ webhookPath: 'short', signingToken: 't', names: {}, friends: [] }),
  }));
  assert.equal(r.response.status, 400);
  assert.equal((await r.response.json()).error, 'bad webhookPath');
});

test('deleting the config signs the relay out', async () => {
  const { handle } = await setup();
  await handle(new Request('https://relay.example/config', { method: 'DELETE', headers: { authorization: `Bearer ${ADMIN}` } }));
  assert.equal((await handle(event({ type: 'PING', signing_token: 'pk-signing-token' }))).response.status, 404);
});

test('secrets compare equal only when equal', () => {
  assert.ok(sameSecret('abc', 'abc'));
  assert.ok(!sameSecret('abc', 'abd'));
  assert.ok(!sameSecret('abc', 'abcd'));
  assert.ok(!sameSecret('abc', undefined));
});

test('a short admin secret is refused at startup', () => {
  assert.throws(() => createRelay({ store: memoryStore(), adminSecret: 'short' }));
});

test('push endpoints and ntfy servers must be public https hosts', async () => {
  const { handle, config } = await setup();
  const put = (c) => handle(new Request('https://relay.example/config', {
    method: 'PUT',
    headers: { authorization: `Bearer ${ADMIN}` },
    body: JSON.stringify(c),
  }));
  for (const endpoint of ['https://10.0.0.5/x', 'https://localhost:8443/x', 'https://[::1]/x', 'https://router.lan/x', 'http://push.example/x']) {
    const friends = [{ ...config.friends[0], followCode: { ...config.friends[0].followCode, endpoint } }];
    const r = await put({ ...config, friends });
    assert.equal(r.response.status, 400, endpoint);
  }
  const r = await put({ ...config, ntfy: { baseUrl: 'http://ntfy.example.org' } });
  assert.equal(r.response.status, 400);
});

test('a gone friend is retried after a day, and a delivery clears the mark', async () => {
  let now = NOW;
  const sent = [];
  let goneStatus = 410;
  const fetch = async (url) => {
    sent.push(String(url));
    return new Response(null, { status: String(url).includes('/sam') ? goneStatus : 201 });
  };
  const store = memoryStore();
  const handle = createRelay({ store, adminSecret: ADMIN, fetch, now: () => now });
  const { config } = await setup();
  await handle(new Request('https://relay.example/config', { method: 'PUT', headers: { authorization: `Bearer ${ADMIN}` }, body: JSON.stringify({ ...config, friends: [config.friends[0]] }) }));
  const at = (t) => new Date(t - 1000).toISOString();

  await (await handle(event(switchEvent(['uuid-alex'], at(now))))).background; // 410: gone
  assert.deepEqual(Object.keys(await store.get('gone')), ['p1']);

  now += 60 * 60 * 1000;
  sent.length = 0;
  await (await handle(event(switchEvent(['uuid-alex'], at(now))))).background;
  assert.equal(sent.length, 0, 'skipped within the day');

  now += 24 * 60 * 60 * 1000;
  goneStatus = 201;
  await (await handle(event(switchEvent(['uuid-alex'], at(now))))).background;
  assert.equal(sent.length, 1, 'retried after a day');
  assert.deepEqual(await store.get('gone'), {});
});

// --- Discord channels (docs/notifications-design.md §15) ----------------------------------------

const DISCORD = { type: 'discord', id: 'd1', label: 'Server', webhookId: '123456789012345678', webhookToken: 'tok_en' };
const DISCORD_URL = 'https://discord.com/api/webhooks/123456789012345678/tok_en?wait=true';

test('a switch is posted to a Discord channel as the system, waiting for Discord to keep it', async () => {
  const { handle, sent } = await setup({ extraFriends: [DISCORD] });
  const { background } = await handle(event(switchEvent(['uuid-alex'])));
  await background;

  const post = sent.find((s) => s.url.startsWith('https://discord.com/'));
  assert.equal(post.url, DISCORD_URL);
  assert.equal(post.init.method, 'POST');
  assert.deepEqual(JSON.parse(post.init.body), discordPayload('Sample', 'Alex is fronting'));
});

test('a Discord webhook deleted or reset is gone, and not tried again even after a day', async () => {
  for (const status of [404, 401]) {
    const { handle, sent, store } = await setup({ extraFriends: [DISCORD], discord: [status] });
    await (await handle(event(switchEvent(['uuid-alex'])))).background;
    assert.ok((await store.get('gone')).d1, `HTTP ${status}`);

    const later = '2026-09-28T14:02:00Z';
    const posts = () => sent.filter((s) => s.url.startsWith('https://discord.com/')).length;
    const before = posts();
    const fetch = async (url, init) => { sent.push({ url: String(url), init }); return new Response(null, { status: 204 }); };
    const relay = createRelay({ store, adminSecret: ADMIN, fetch, now: () => Date.parse(later) + 30_000 });
    await (await relay(event(switchEvent(['uuid-alex'], later)))).background;
    assert.equal(posts(), before, `HTTP ${status}: not posted to again`);
    assert.deepEqual(Object.keys((await store.get('last')).outcomes).includes('d1'), false);
  }
});

test('a poster name Discord refuses is left off, and the post sent once more', async () => {
  const refused = new Response('{"code":50035,"errors":{"username":{"_errors":[]}}}', { status: 400 });
  const { handle, sent, store } = await setup({ extraFriends: [DISCORD], discord: [refused, 200] });
  await (await handle(event(switchEvent(['uuid-alex'])))).background;

  const posts = sent.filter((s) => s.url.startsWith('https://discord.com/')).map((s) => JSON.parse(s.init.body));
  assert.deepEqual(posts.map((p) => 'username' in p), [true, false]);
  assert.equal((await store.get('last')).outcomes.d1, 'delivered');
});

test('any other Discord refusal is a failure, sent once, that never shows the webhook token', async () => {
  for (const status of [400, 429, 500]) {
    const { handle, sent, store } = await setup({ extraFriends: [DISCORD], discord: [status] });
    await (await handle(event(switchEvent(['uuid-alex'])))).background;

    assert.equal(sent.filter((s) => s.url.startsWith('https://discord.com/')).length, 1, `HTTP ${status}`);
    const outcome = (await store.get('last')).outcomes.d1;
    assert.equal(outcome, `failed: HTTP ${status}`);
  }
  const { handle, store } = await setup({ extraFriends: [DISCORD], discord: [new Error('connect ECONNREFUSED https://discord.com/api/webhooks/123456789012345678/tok_en')] });
  await (await handle(event(switchEvent(['uuid-alex'])))).background;
  assert.ok(!JSON.stringify(await store.get('last')).includes('tok_en'));
});

test('a Discord friend needs a webhook id and token in the shape Discord gives them', async () => {
  const { handle } = await setup();
  for (const friend of [
    { ...DISCORD, webhookId: '1234' },
    { ...DISCORD, webhookToken: 'tok/../en' },
    { ...DISCORD, webhookToken: undefined },
  ]) {
    const config = { ...(await setup()).config, friends: [friend] };
    const put = await handle(new Request('https://relay.example/config', { method: 'PUT', headers: { authorization: `Bearer ${ADMIN}` }, body: JSON.stringify(config) }));
    assert.equal(put.response.status, 400, JSON.stringify(friend));
  }
});

test('a friend of a type this relay doesn\'t know is kept but not sent to, and the rest still are', async () => {
  const { handle, sent, store } = await setup({ extraFriends: [{ type: 'pigeon', id: 'x1', label: 'Coo', loft: 'https://roof.example/' }] });
  await (await handle(event(switchEvent(['uuid-alex'])))).background;

  const ntfyPosts = sent.filter((s) => s.url.startsWith('https://ntfy.example.org'));
  assert.deepEqual(ntfyPosts.map((s) => JSON.parse(s.init.body).topic), ['pw_kit']);
  assert.ok(!sent.some((s) => s.url.startsWith('https://roof.example')));
  assert.ok(!('x1' in (await store.get('last')).outcomes));
});

// The wording, and what Discord is sent, from the fixtures :shared's tests read too.
const fixtures = JSON.parse(readFileSync(new URL('./fixtures/announcements.json', import.meta.url)));

test('each switch is worded, and posted to Discord, as the shared fixtures say', () => {
  for (const c of fixtures.announcements) {
    const names = Object.fromEntries(c.front.filter((m) => m.shared).map((m) => [m.uuid, m.label]));
    const text = announce(c.front.map((m) => m.uuid), names);
    assert.equal(text, c.text, c.case);
    assert.deepEqual(discordPayload(c.title, text), c.discord, c.case);
  }
});

test('a push service\'s refusal keeps its reason, when it names one', async () => {
  for (const [answer, outcome] of [
    [new Response('{"reason":"VapidPkHashMismatch"}', { status: 400 }), 'failed: HTTP 400 (VapidPkHashMismatch)'],
    [new Response('<html>no</html>', { status: 400 }), 'failed: HTTP 400'],
    // An answer that never ends: only its start is read.
    [new Response(new ReadableStream({ start(c) { c.enqueue(new TextEncoder().encode(`{"reason":"BadJwtToken"}${' '.repeat(2048)}`)); } }), { status: 400 }), 'failed: HTTP 400 (BadJwtToken)'],
  ]) {
    const { handle, store } = await setup({ pushStatus: answer });
    await (await handle(event(switchEvent(['uuid-alex'])))).background;
    assert.equal((await store.get('last')).outcomes.p1, outcome);
  }
});

test('a push to Apple carries no Topic header, which Apple refuses', async () => {
  const apple = { type: 'private', id: 'a1', label: 'Ash', followCode: { name: 'Ash', endpoint: 'https://web.push.apple.com/QMxyz', ...(await receiverKeys()) } };
  const { handle, sent } = await setup({ extraFriends: [apple] });
  await (await handle(event(switchEvent(['uuid-alex'])))).background;

  const toApple = sent.find((s) => s.url.startsWith('https://web.push.apple.com/'));
  assert.ok(toApple, 'sent to Apple');
  assert.equal('topic' in toApple.init.headers, false);
  assert.equal(sent.find((s) => s.url === 'https://push.example/sam').init.headers.topic, 'front');
});
