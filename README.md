<p align="center"><img src="docs/icon/icon-round.png" width="128" alt="The PluralWare icon: one member at the top of a ring, two more on it"></p>

# PluralWare

See and set who's fronting from your phone or your wrist. PluralWare is an
Android and Wear OS app for [PluralKit](https://pluralkit.me) systems. The
watch is optional: the phone app does everything on its own, and lets friends
know when you switch.

<p align="center">
  <img src="docs/screenshots/phone-home.png" width="200" alt="The phone's home screen: Alex and Dani fronting, for 2 and 5 hours, and below them a followed system where Wren is fronting">
  <img src="docs/screenshots/phone-picker.png" width="200" alt="Choosing fronters on the phone: Dani first, then Alex, with Deselect all at the top and Confirm switch at the bottom">
  <img src="docs/screenshots/phone-history.png" width="200" alt="Recent switches on the phone, with how long ago and when">
</p>
<p align="center">
  <img src="docs/screenshots/watch-home.png" width="170" alt="The watch's home screen: Alex and Dani fronting, for 2 and 5 hours, above a Switch button">
  <img src="docs/screenshots/watch-picker.png" width="170" alt="Choosing fronters on the watch, with Deselect all above the members">
  <img src="docs/screenshots/watch-history.png" width="170" alt="Recent switches on the watch">
  <img src="docs/screenshots/watch-tile.png" width="170" alt="The watch's tile: who's fronting, above a Switch button">
</p>

It's free, open source (AGPL-3.0) and early: it's being tested with plural
folks now. Bug reports and ideas are welcome in
[Issues](https://github.com/mishan/pluralware/issues).

## What it does

**On your phone, and on your watch if you have one**

- See who's fronting and for how long.
- Switch: pick one or more members, or switch out.
- Browse recent switches.

**On your watch**

- Add a **complication** showing the current fronter to your watch face, or
  a **tile** you can swipe to.

**On your phone**

- Connect your PluralKit account, and send it to your watch if you have one.
- Add a **home-screen widget** showing who's fronting and since when; the
  wider size has a Switch button.
- **Manage your system**: edit members' names, pronouns, colors and more,
  and fix a switch from History by changing its time or deleting it.
- **Share with friends**: when you switch, friends you choose get a
  notification. You decide which members may be named; anyone else shows up
  as "someone else".
- **Follow friends' systems**: get notified when they switch, and look back at
  what they told you. It needs no PluralKit account.

## What you need

- An **Android phone** (Android 8.0 or later).
- Optionally, a watch running **Wear OS 3 or later**, paired with that phone.
  iPhones can't pair with Wear OS watches.
- A PluralKit system, unless you're only following friends.

## Install

PluralWare isn't on the Play Store. Each
[release](https://github.com/mishan/pluralware/releases) has a phone app
and a watch app. If you use both, install them from the same release.

**Phone**: use [Obtainium](https://github.com/ImranR98/Obtainium), which
keeps it up to date.

1. In Obtainium, tap **Add App** and enter `https://github.com/mishan/pluralware`.
2. Under **Filter APKs by regular expression**, enter `pluralware-mobile`, so
   Obtainium ignores the watch app.
3. Tap **Add**, then install.

**Watch** (optional): download `pluralware-wear-X.Y.Z.apk` from the same release and
install it over wireless debugging, with a Wear OS installer app or `adb`
on a computer:

1. On the watch, turn on **Developer options**: in Settings → System →
   About (sometimes under Versions), tap **Build number** seven times. Then
   turn on **Wireless debugging**. The watch and your phone or computer must
   be on the same Wi-Fi.
2. From a computer: `adb pair IP:PORT` with the pairing code the watch
   shows, then `adb connect IP:PORT` and `adb install pluralware-wear-X.Y.Z.apk`.
3. Turn **Wireless debugging** off again when you're done.

Each release's notes list the signing certificate's SHA-256 fingerprint,
for checking the apps with a tool such as AppVerifier.

## Get started

1. Get your PluralKit token: in any channel the PluralKit bot can see, or in
   a DM with it, send `pk;token`. PluralKit DMs you the token.
2. Open PluralWare on your phone, tap **Connect**, paste the token and tap
   **Connect** again. It shows your current fronters.
3. If you have a watch, open PluralWare on it. The phone sent it your token,
   so it shows your fronters too.

If your watch didn't get the token, keep it near your phone and tap **Send
to watch** under **Settings → Watch** on the phone.

To sign out, tap **Disconnect** in the phone's settings. That signs the watch
out too.
If you regenerate your PluralKit token, the watch asks you to connect again
from your phone.

## Letting friends know when you switch

On your phone, open **Settings** (the gear) and choose **Who may be named**.
Then, back in Settings, open **Friends**, tap **Add a friend** and pick one of
three ways.

**Private (encrypted)**, recommended. Only your friend can read the
notifications.

1. Tap **Invite a friend** and have them scan the QR code, or send them the
   link.
2. They open it in a browser, which works on iPhones and computers too, or
   tap **Follow someone** in their own PluralWare and paste it.
3. They send you back a **follow code**. Under **Friends**, tap
   **Enter a follow code** and paste it.

They see your latest switch. To let their app list past ones too, open their page
under **Friends** and turn on **Can see history**.

**Simple (ntfy)**, for friends who already use the
[ntfy](https://ntfy.sh) app. You pick **The ntfy app**, enter an ntfy server and send your friend
the topic to subscribe to. Whoever runs that ntfy server can read the
messages.

**Discord channel**: each switch is posted to a channel. In Discord, make a
webhook for the channel (channel settings, **Integrations**, **Webhooks**),
copy its link, pick **A Discord channel** and paste it. PluralWare posts
a test message first and adds the channel once Discord takes it. Discord and
everyone in the channel can read the posts.

By default, friends hear about switches you make **in PluralWare**, on your
phone or your watch. To
include switches made in Discord, on the dashboard or in other apps, you can
host a small [relay](relay/README.md) and connect it under **Settings →
Relay**. That takes some technical setup.

## Following friends

**On Android**: tap **Follow someone** in PluralWare and paste your friend's
invite. You need a push app to receive notifications; the
[ntfy](https://ntfy.sh) app works. PluralWare gives you a follow code to
send back to your friend.

**On iPhone or a computer**: open the invite link in your browser and follow
the steps. On an iPhone or iPad (iOS 16.4 or later), add the page to your
Home Screen first, as the page explains; only Home Screen web apps can
receive notifications.

## Privacy

No accounts, ads or analytics, and nothing is sent to the developer. What the apps handle, and
where it goes, is in the [privacy policy](PRIVACY.md).

## For developers

Building, the code layout and design notes are in
[docs/development.md](docs/development.md).

## License

[GNU Affero General Public License v3.0](LICENSE)
