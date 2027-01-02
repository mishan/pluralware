# Phone app: one home, settings in sections, per-friend sharing

The phone app grew screen by screen, and it shows: someone who installs it only to follow friends
meets a full-screen "connect your PluralKit token" first, the systems they follow sit on a screen
of their own, and sharing, ntfy and the relay share one long settings page. This redesign gives
every user one home screen, moves setup into settings sections, and lets each friend be shown
their own choice of members. Per-friend sharing is specified in docs/notifications-design.md §16.

Decisions from review: your system comes first on Home; a dismissed setup prompt leaves a
collapsed card, not nothing; a followed system's switch history is kept; a friend hears nothing
about a switch to members hidden from them, nor about a correction to one; adding a friend makes you
choose who they may be told about, with nothing chosen for you; a follow whose registration is
dropped is kept, marked as stopped, and the follower is told; notifications aren't held back for
an undo.

## 1. Navigation

One `NavHost` for everyone, no longer split into signed-out and signed-in graphs. A PluralKit
token only decides what the **Your system** card and its routes can do.

| Route | Screen |
|---|---|
| `home` | Your system, then Systems you follow |
| `pick`, `history`, `members/...` | As today; reachable only with a token |
| `connect` | As today's Connect screen, reached from the card or settings |
| `follow` | Follow someone: paste an invite; then on to `followed/{instance}` |
| `followed/{instance}` | One followed system: the step left to finish, who's fronting, and its switch history |
| `settings` | Sections (§4), each leading to a screen below |
| `settings/friends`, `settings/friends/add`, `settings/friends/{id}` | Friends, adding one, editing one |
| `settings/friends/code` | Paste a follow code |
| `settings/ntfy`, `settings/relay` | ntfy and relay setup |

- **Keyed on the token:** the `NavHost` stays inside `key(token)`, as today, with `home` as the
  start whether there's a token or not. A token change or sign-out therefore still releases every
  screen's ViewModel, and with them the repository.
- **The session:** `Session` (repository and ViewModel store) is unchanged. The routes that need
  it are only added when it exists.
- **Notifications:** a friend's notification opens `followed/{instance}` for that system, with a
  request code per system so each notification opens its own. A system no longer followed lands
  on `home`.
- **The widget:** its Switch button with no token opens `home`, where the Your system card offers
  to connect.

## 2. Home

1. **Your system** card.
   - Connected: today's home content in a card: who's fronting and since when, **History** and
     **Members**. Its other states are below.
   - Not connected, never dismissed: expanded, with one line on what connecting gives, and
     **Connect** and **Not now**.
   - Not connected, dismissed: collapsed to one row ("Your system: not connected"); tapping it
     expands it again with **Connect**. Dismissal is a local setting; connecting clears it.
2. **Systems you follow** heading, with **Follow someone**. One card per followed system: its
   name, the latest text ("Alex is fronting") and "Last update 3h ago", which stays true when later
   switches were hidden from them, as "since 10:00" wouldn't. A follow with a step left or a
   problem shows that instead (§3). Tapping opens `followed/{instance}`. With none, one line saying
   what following does.
3. **Switch**, a floating button at the bottom right, so it doesn't move as the front grows. Without
   a token, **Follow someone** takes its place.
4. **Notifications are off**, a card above the systems you follow when there are any and the app may
   not post notifications, with **Turn on**.

The Your system card keeps its loading and errors to itself, so the systems you follow always show:

| State | The card |
|---|---|
| Loading, nothing known yet | A progress line; **Switch** works, since the picker loads the front itself |
| Refresh failed, front known | The front, "Couldn't refresh" and **Retry** |
| Load failed, nothing known | "Couldn't reach PluralKit" and **Retry** |
| Token rejected | "PluralKit no longer accepts this token" and **Reconnect**: signs out as today, keeping sharing, then opens `connect`. It also clears a dismissal, so the prompt isn't collapsed |
| No switches yet | "No switches yet" |
| Switched out | "Nobody's fronting", and since when |

## 3. Followed systems

What a follow still needs is on its card on Home and at the top of `followed/{instance}`:

| State | Shown |
|---|---|
| Registering | "Setting up" |
| Code not sent | "Send them your follow code to finish" and **Send follow code**. Without this step nothing can arrive |
| Live | The latest text |
| Code changed | "Your follow code changed" and **Send new follow code** |
| Registration failed | The reason and **Try again** |
| Registration dropped | "Stopped receiving" and **Follow again** |

- "Code not sent" stays until the first push arrives, as today: the app can't know whether a code
  it offered to share was sent.
- **Registration dropped:** today the follow is deleted without a word. It's kept instead, with its
  history, and marked as stopped, and a notification says so once. **Follow again** registers again
  under the same follow, and then the new code has to be sent. Unfollowing is the only thing that
  deletes a follow.
- `followed/{instance}` also has **Resend follow code**, and **Unfollow**, which asks first since it
  deletes the history.

### Their history

Each received push is kept, per followed system, as a `FollowEvent(text, switchedAt, receivedAt)`:
the payload has no member list, only the worded announcement, so history is that text over time.

- Kept in the encrypted following store beside the follows, ordered by `receivedAt`, newest first,
  and capped at 100 events per system. Unfollowing deletes them. Each shows its `switchedAt`.
  Received time orders the list, because a correction's `switchedAt` can be older than what came
  before it. A push whose `switchedAt`, text and correction `id` match one already kept
  (a retry, or the relay and an app both sending) isn't added again.
- A system can ask for no history: then only the latest is kept, and the page says so
  (docs/notifications-design.md §4.2).
- `followed/{instance}` shows the latest at the top as on the card, then the list, under a heading
  for each day. Corrections ("Correction: ...") appear as their own entries.
- `Follow.lastText` and `lastSwitchedAt` stay as the card's source, so drawing Home doesn't read
  the history. A switch no newer than one already told doesn't update them, so a late delivery can't take
  the card back in time, unless it's a correction: deleting the latest switch goes back to an older
  one.
- A system can share more than words: pictures, pronouns, colors and links to PluralKit, for its latest
  switch only (docs/notifications-design.md §17).

## 4. Settings, in sections

1. **Your system**: connected as (system name), **Disconnect**, and today's **Refresh while open**;
   or **Connect**.
2. **Watch**: today's watch status and **Send to watch**, shown only with Wear OS on the phone.
3. **Sharing your switches**: the notification title; **Friends** (count) to `settings/friends`; a
   failed push of sharing to the watch. Until slice 3, today's global **Who may be named** stays here.
   - **ntfy server** and **Relay**, each a row with its state ("Not set up", "ntfy.example.org",
     "Connected", the relay's error) leading to its screen. Their content is today's sections, moved.
   - Without a token (follow-only, or after signing out a rejected token) this section says "Connect
     your system to share your switches". Sharing needs your members, and friends kept for a
     reconnect are listed but can't be edited.
   - **Relays still holding your settings** move to the Relay screen, with **Retry** and **Forget**.
     While there are any, the Relay row shows and says so, token or not: such a relay may still be
     sending.
4. **About**: version, privacy policy, source code.

`settings/friends` lists friends as today's Friends section does (method, problem line, last
failure), with **Add a friend** and **Enter a follow code**, which often comes back hours after the
invite. Today's warning that your front is private in PluralKit shows here and on **Add a friend**.

`settings/friends/{id}`:
- What they were last sent and when, or the last failure in plain words. In slice 3, also "Not told
  about the latest switch: nobody they may be told about is fronting", so hidden doesn't look broken.
- **Send a test**, for every kind of friend.
- **Enter a new follow code**, replacing theirs.
- Rename, **Who may be named** for this friend (slice 3), and remove, which asks first (with the
  Discord note).

`settings/friends/add` is the flow in §16.3 of the notifications design. In slice 2 it holds today's
three ways to add a friend, behind the choice of method.

## 5. Slices

1. **One home.** The single nav graph, the Your system card (connected, expanded prompt,
   collapsed, and its loading and error states), the floating **Switch**, Systems you follow with
   cards, the Follow screen, and `followed/{instance}` with every state in §3 and the kept history.
   Following's screen is removed.
2. **Settings in sections.** The four sections; ntfy, relay and friends move to their own
   screens; pasting a follow code; friend detail with last delivery, test, new code, rename and
   remove. No change to what's shared yet.
3. **Per-friend sharing** (notifications-design §16), receivers first, so each part can be
   reverted alone:
   - 3a, no behavior change: the relay accepts `labels` and per-friend lists and reports its
     version, and PluralWare's Following and the browser follow page keep and echo `i`. The
     follow page is published on merge, ahead of app releases, which is fine since `i` is
     optional.
   - 3b: the watch applies per-friend lists, falling back to the global one, with the compact copy.
   - 3c: the phone's model, migration, announce rule, pending friends, the add and paste flows, and
     the upload with `labels`.

Tests: the phone's UI tests render each new screen's `...Content`; the history store and the
dedupe in `:shared`; slice 3's rules on both sides, as §16.6 lists.
