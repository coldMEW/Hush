# Security

## Reporting a vulnerability

Please report security problems privately through GitHub:
**Security → Report a vulnerability** on this repository. Do not open a public issue for them.
You will get an answer as soon as possible, and a fix will be released before details are made
public.

## Design

Hush holds two powerful capabilities: adb-level rights (through its own helper, or Shizuku) and a
VPN. It is built so that neither can be turned against the phone.

**Hush's helper**
- Hush pairs with Wireless debugging like a computer would, with its own key. The private key is
  generated on the phone, stored only in Hush's private storage and encrypted with a key held by
  the Android Keystore. Pairing uses Android's own protocol (TLS 1.3 and SPAKE2 with the six-digit
  code); the code never leaves the phone.
- Hush connects only to `127.0.0.1`, starts the helper (`app_process` from Hush's own installed
  APK) and closes the connection once the helper has answered. The helper has the same rights as
  `adb shell`, no more.
- The helper hands its Binder to Hush through Hush's content provider together with a random
  token, and Hush accepts it only from the shell user with the token it stored. The helper in turn
  answers only calls from Hush's app uid.
- It has no "run a command" call. It knows a fixed list of actions (stop Spotify, start or reopen
  it, allow its background audio, press play, open a Spotify link, read which app is in front and
  whether Spotify is muted or frozen, mute or unmute Spotify's playback, read whether Android Auto
  is using Spotify, read whether Spotify runs its playback service, whether it may run in the
  background and why it last closed, allow it to run in the background, turn the music volume back on, grant Hush `WRITE_SECURE_SETTINGS`, read and allow
  Xiaomi's Autostart switch for Hush and Spotify only (MIUI / HyperOS), check whether Spotify is playing sound on the phone, and remove a copy
  of Hush that an older update put into another Android user) and builds every command itself
  from an action number and validated arguments. The user-related actions only ever name Hush's
  own package, and removing a copy is refused for the user Hush runs in.
- `WRITE_SECURE_SETTINGS` is granted only to Hush, and Hush uses it only to switch Wireless
  debugging (`adb_wifi_enabled`): on, when its helper has to be started again (after a reboot,
  when Wi-Fi is back, or when you tap "Skipping paused"), and, if you turned on automatic restart
  and the phone passed the test, off again right after. It never changes USB debugging or
  Developer options.
- adb over TCP is opened by Hush only if you turn on "Restart without Wi-Fi", which
  explains the trade-off first: adbd then listens on every network the phone is on, not only on the
  phone itself, until the next reboot (Hush opens it again after each reboot) or until you turn it
  off, which closes it at once. Hush opens it on a random port (not 5555, the port scanners and adb
  worms try) with adbd's own `tcpip:` service over its Wireless debugging connection, as
  `adb tcpip` does; the shell may not set that port itself. Every connection still has to sign
  adbd's challenge with an allowed key. With an unlocked bootloader or a debug build, adbd may let
  anyone in without a key (`ro.adb.secure`): Hush checks that before it opens the port, and again
  right after by connecting itself; if adb doesn't ask for a key, Hush closes the port at once and
  turns the option off. If Hush's key is no longer
  allowed, Hush shows Android's "Allow USB debugging?" prompt only within 15 seconds after you
  switched USB debugging on, so a prompt at any other moment is not Hush's.
- Rooted phones can start the helper with root instead of Wireless debugging (setup screen, "Use
  root"). Root is used for that one start only: Hush asks the root app to run the start command as
  the shell user (`su 2000`), and the helper gives up root itself if it was started as root
  anyway, before it does anything else. It then has exactly the rights and actions described
  here; no other command goes through su.
- The helper exits when Hush is uninstalled. You can revoke Hush's pairing at any time under
  Wireless debugging → Paired devices.
- Limitation: Android's adb daemon writes the command that starts the helper, token included, to
  the system log. Reading that log needs the same adb rights the helper already has, so this gives
  nothing to an app that does not already have them.

**Privileged shell (Shizuku or the helper)**
- The only commands Hush runs are fixed: force-stop and start Spotify, return to the previous app
  or the home screen, press play or pause, open a Spotify playlist or album link, allow Spotify's
  background-audio app-ops (back to Android's own default mode for them when Hush is turned off,
  once Spotify is not playing; 2.0.7 also does this once with Hush off, to repair phones older
  versions left silent), mute and unmute Spotify's
  playback (the `PLAY_AUDIO` app-op, only during an ad while Android Auto is connected), give the
  restarted Spotify a 30-second battery allowlist entry so it can start its playback service,
  allow Spotify to run in the background (`RUN_ANY_IN_BACKGROUND`, only when Hush finds it
  restricted), turn the music volume back on after a muted ad (only if it is still muted), and read
  media, audio, task, service and content-provider state, and why Spotify last closed.
- Every value inserted into a command (package and component names, Spotify URIs) is checked
  against a strict allow-list pattern and single-quoted. Anything else is rejected; unit tests
  cover injection attempts.
- No component accepts commands from other apps. Hush's broadcast receiver is not exported, and
  all `PendingIntent`s are immutable.

**DNS filter**
- The VPN applies to Spotify only and carries only DNS traffic.
- Queries are forwarded from a protected socket to one IPv4 resolver. A reply is accepted only if
  it comes from that resolver's address and port 53 and carries the query's ID, so other hosts
  cannot inject answers.
- Rules are validated when saved and again when loaded; invalid lines are ignored. The upstream
  must be an IPv4 literal, so no lookup happens while choosing it.
- Malformed or oversized DNS packets are dropped, and the number of lookups in flight is bounded.

**Data**
- Settings, DNS rules and the activity log are stored in the app's private storage and excluded
  from cloud backup and device transfer. The activity log is capped in size.
- Release builds contain no debug or info logging; nothing about what you play is written to the
  system log.
- Hush has no analytics, no crash reporting and no network access beyond forwarding Spotify's DNS
  lookups and, unless turned off, one request a day to GitHub's public "latest release" API to see
  if there is a newer Hush (nothing about the user or the phone is sent).
- Updates are installed only if the APK matches the SHA-256 GitHub publishes for it, is Hush, is
  newer than the installed version and is signed with the same key. Through Hush's helper this
  runs `pm install -r` with the verified file, for Hush's own Android user only; the helper
  accepts it only from Hush.

**Build**
- Release APKs are minified and signed with APK Signature Scheme v2 and v3. The signing key is not
  stored in this repository.
- The Gradle wrapper distribution is pinned by SHA-256 and validated in CI.

## Verifying a release

Each release lists the SHA-256 of the APK and of the signing certificate. Check them with:

```
sha256sum Hush-<version>.apk
apksigner verify --print-certs Hush-<version>.apk
```
