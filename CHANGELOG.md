# Changelog

All notable changes to Hush are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- **Restart without Wi-Fi** (Settings, opt-in): after USB debugging was switched off and on again,
  skipping comes back by itself, also on mobile data. Hush opens adb over TCP (on a random port, as
  `adb tcpip` does) once after each reboot on Wi-Fi, and starts its helper through it as soon as
  USB debugging is back on. A port you opened yourself with `adb tcpip 5555` is used too. Hush
  won't open it on a phone where adb lets anyone in without a key (possible with an unlocked
  bootloader or a custom ROM): it checks before opening the port and again right after.
- If Android has forgotten Hush's key (after 7 days unused), adb over TCP asks you to allow it again
  with Android's own prompt, right after you switch USB debugging on, instead of pairing again.

### Fixed
- Switching USB debugging off a few times within 10 minutes (with Wireless debugging off) no longer
  ends in "Skipping helper keeps stopping": Android stopping its debugging service on purpose isn't
  counted as the helper crashing.

## [2.0.7] - 2026-11-08

### Fixed
- After Hush was turned off, Spotify could stay completely silent on newer Android versions, even
  at full volume, until Hush was turned on again (#13). Turning Hush off gave Spotify's
  background-audio permissions the wrong mode, which Android treats as "not allowed", so the volume
  buttons couldn't help either. Hush now puts back the exact mode Android uses on that phone.
- Phones already left silent by an older version are repaired by themselves: the first time 2.0.7
  starts with Hush off, it starts its helper once to put Spotify's audio settings right (switching
  Wireless debugging on for a moment only where Hush is allowed to, and back off right after) and
  notes it in **Recent activity**.

## [2.0.6] - 2026-11-07

### Fixed
- Xiaomi, Redmi and POCO: after Xiaomi's cleaner closed Hush (for example when you swiped it away
  from recent apps), Hush stopped noticing ads, and opening Hush didn't fix it (#12). Hush now
  reconnects its ad detection whenever it starts or is opened, and allows Xiaomi's **Autostart** for
  itself and Spotify. Xiaomi forgets that Autostart at the next restart, so Hush also shows an
  **Allow Autostart** row: switch Hush on there once and it comes back by itself after restarts.
  While ad detection is reconnecting, the main screen says **Reconnecting…** instead of **Active**.
- Playing on a speaker, TV or computer (Spotify Connect, Cast): a skip moved the music back to the
  phone (#10). Hush no longer restarts Spotify while it plays on another device. It turns that
  device's volume down for the ad when Android allows it. If Spotify plays the ad on the phone
  instead, Hush mutes only Spotify there, so other apps keep their sound.
- After Wireless debugging was switched back on, Hush could decide too early that its pairing was
  gone and ask to pair again (#12). It now tries three times over about 5 seconds first.
- If Hush itself was closed for more than about 30 seconds (by a cleaner, a crash or Force stop),
  its helper gave up, and skipping could then only come back on Wi-Fi: on mobile data, ads were
  muted until the next Wi-Fi (#12). The helper now waits for Hush and starts it again, so skipping
  comes back by itself, without Wi-Fi.
- When Hush started without Wi-Fi and its helper was gone, it said Wireless debugging was off and
  to tap to turn it on, which cannot help without Wi-Fi, and Recent activity said nothing. It now
  says that it needs Wi-Fi, resumes by itself when Wi-Fi is back, and logs it.
- Some phones (Xiaomi) switch Wireless debugging off when Wi-Fi drops and leave it off when Wi-Fi
  comes back, so skipping waited for a tap. If it was on before, Hush now turns it back on and
  resumes by itself.
- The playlist correction after a skip did not work on slower phones (seen on Xiaomi): Hush brought
  back the app you were in before Spotify had taken the link. It now waits until Spotify has
  switched (at most 3 seconds).
- A speaker muted for an ad could stay at volume 0 if the music was moved off it during the ad. Its
  volume is now given back the next time Spotify plays on it.
- Xiaomi: music came back about 2 seconds later than on other phones, because one of the ways Hush
  presses play is refused there. Hush now presses play the way that always works the moment Spotify
  is ready (measured: 6.1 s down to 3.4 s), and stops using the refused one.
- If Spotify comes back in an error state after a skip (#9), Hush now starts the playlist or album
  you were playing through its link before trying again, and Recent activity shows Spotify's own
  error message.
- **Test ad skip** with Spotify closed did nothing; it now asks you to play something first.
- With no internet at all (Wi-Fi off and no mobile data), a skipped ad left Spotify silent: a
  restarted Spotify can't load the next song. Hush now mutes only Spotify for those ads, and the
  music goes on from Spotify's cache. If the internet comes back during the ad break, Hush skips the
  rest of it. Mobile data counts as internet, so ads are still skipped on it.
- After Hush was force-stopped (App info or a cleaner app), its status notification with the
  **Turn off** button stayed gone until the next ad. It now comes back as soon as Hush starts.
- Just after Hush switched Wireless debugging on, a slow phone could report "Wireless debugging port
  not found" although skipping started a moment later. Hush now looks a second time first.
- When skipping was paused for another reason, the main screen said Wireless debugging was off even
  when it was on.

### Changed
- Music comes back a little sooner after a skip: play is pressed right after Spotify is stopped
  instead of after a few setup commands (0.1 to 0.2 s).
- Xiaomi: setup explains where to find the pairing code notification (Xiaomi shows no pop-up for it),
  the warning screen before notification access, and the battery setting to pick. **USB debugging
  (Security settings)** is needed only once: with it on when the helper starts, Hush can switch
  Wireless debugging and USB debugging by itself from then on, even after it is turned off again.
  If USB debugging is off and Hush can't turn it on, the main screen asks for it.
- A pairing code typed after pairing has timed out now says so instead of being ignored.
- **Copy diagnostics** also shows whether ad detection is connected and, on Xiaomi, the Autostart
  state.

## [2.0.5] - 2026-11-02

### Fixed
- After a skip, Spotify could play without its notification and lock-screen controls, and a few
  minutes later stop, pause by itself or disappear from the background (music only came back after
  opening Spotify). Android lets a restarted Spotify start its playback service only with a fresh
  battery allowlist entry, and Hush's entry did not count when one was already there (for example
  after a headset button press). Hush now renews the entry before Spotify starts, again once the
  music is back, and checks that Spotify's playback service is running.
- The in-app update could add a second Hush ("Hush Clone") on phones with an app-clone space,
  such as Samsung's Dual Messenger (#6). Updates now install only for your own user, and a copy
  that an earlier update created there is removed once after updating.
- Mute mode: Hush now checks that the music volume really came back on after a muted ad, and
  turns it on again by itself if it did not.
- Spotify sometimes crashes by itself in its first seconds after a restart, and the music then
  stopped. Hush now notices that and starts Spotify again (it leaves Spotify closed if you closed
  it yourself).

### New
- Rooted phones (Magisk, KernelSU, APatch) can start skipping with root instead of Wireless
  debugging: no pairing, no Wi-Fi, and nothing to redo after a restart. Root is used only to start
  Hush's helper, which then runs with the same limited rights as before.

### Changed
- Ads are stopped a little sooner: the skip now starts before Hush writes anything to its log, and
  an ad right after a skip is noticed within a quarter of a second.

## [2.0.4] - 2026-10-30

### Fixed
- Android Auto: a skip could restart Android Auto and reset navigation. Android Auto reads
  Spotify's media list right when an ad starts, and stopping Spotify in that moment made Android
  stop Android Auto too. Hush now waits until Android Auto is done (usually less than a second);
  if it is not done within 3 seconds, that ad is muted instead.
- Android Auto: **Mute** did nothing in the car, because Android Auto does not use the phone's
  music volume. While Android Auto is connected, Hush now mutes Spotify itself and turns it back on
  when the ad is over (needs Hush's helper or Shizuku).
- A skip or **Test ad skip** could fail with "Spotify did not resume playback" on phones that do
  not let apps start playing in the background (reported on Xiaomi). The second try now keeps
  Spotify open until the music plays, then returns to the app you were in.
- Hush now also finds the app you were in on phones where it could not read the list of recent
  apps (Recent activity said "in another app").
- Turning Hush off while music played could make Spotify go silent (Android 15 and later, seen
  in Android Auto). Hush now gives Spotify's background audio back to Android only once the music
  is paused or stopped.

### Changed
- A failed skip in Recent activity now lists the steps it went through, which makes bug reports
  easier to follow. On Xiaomi phones the "Spotify didn't resume" notice says to allow Autostart
  for Spotify and set its battery saver to No restrictions.

## [2.0.3] - 2026-10-29

### Fixed
- After picking a song from search, an artist's page or radio, an ad could make Spotify come back
  on the playlist you were playing before. Hush now remembers every kind of source, and never
  switches you back to an older playlist.
- Pairing: the box for the pairing code disappeared when you went back to Hush to type it, and
  Start skipping stayed grey. The code notification now pops up over Settings so the code can be
  typed without leaving the pairing popup, and Hush explains what to do if the popup was closed.
- Skipping stopped when Wi-Fi was turned off (mobile data), on phones with USB debugging off:
  Android then stops its debugging service and Hush's helper with it. With Skip selected, Hush now
  turns USB debugging on (shown in Recent activity). The main screen also no longer says "Tap
  Resume" when the real reason is no Wi-Fi.
- **Block ad servers** could switch itself on after a restart or update for people who had never
  touched it, and Hush then asked for VPN permission ("Needs attention"). It now stays as you set it.
- After a skip, the app you were in comes back exactly as it was (the same window, e.g. a running
  navigation), instead of being reopened from its icon.

### Added
- **Updates inside Hush.** Hush tells you once when a new version is out, with a one-line summary,
  and **Update Hush** installs the latest version: checked (SHA-256, same signing key) and, with
  Hush's helper, without any prompt. Settings and pairing are kept. **Tell me about updates** turns
  the daily check off.
- **In the car (Android Auto)**: choose Skip, Mute or Do nothing while Android Auto is connected.
  Skipping in the car no longer switches apps on the phone, which could restart Android Auto and
  reset navigation.
- If notification access stays off ("Restricted setting" on Android 13+ for apps installed outside
  the Play Store), Hush shows how to allow it, with a button to App info.
- **Copy diagnostics** also includes the Spotify version, Wi-Fi and Android Auto state, and the
  last problems Hush logged.
- Recent activity says when skipping is paused because Hush's helper needs Wi-Fi to start, and
  when it resumes.

## [2.0.2] - 2026-10-27

### Fixed
- With the DNS filter (**Block ad servers**) on, Spotify could hang and not load songs or album
  art on networks that block DNS to outside servers, such as a router running AdGuard Home or
  Pi-hole. When the filter's resolver does not answer, Hush now also asks the network's own DNS.
- The DNS filter handles more lookups at once, for quick song skipping.
- Edited DNS rules now take effect right away (they used to apply only after the filter restarted).

## [2.0.1] - 2026-10-26

### Fixed
- Switching to another playlist could bring you back to the previous one, when an ad came before
  the new playlist's first song. Hush now remembers the new playlist right away.
- With the sleep timer set to **End of song**, an ad right after the song was skipped and the next
  song played. Hush now pauses at the end of the song as expected.
- If Hush's helper stopped while the phone was not on Wi-Fi, skipping stayed paused after Wi-Fi came
  back. Hush now tries again by itself as soon as Wi-Fi is back.
- Pairing: if Hush did not notice the pairing code dialog right away, the **Pair** button stayed
  disabled until the search gave up. Pair now stays available (tapping it searches again), the
  search retries by itself, and it always ends after 3 minutes.
- After pairing, opening Hush from its icon could show the Settings page instead of Hush.
- A brief connection hiccup right after Wireless debugging was switched on could make Hush ask to
  pair again. Hush now tries once more before deciding the pairing is gone.
- After a lost pairing, the "ads are muted" notice now says that the pairing has to be renewed.

### Changed
- Clearer wording: Wi-Fi is needed only to pair and to start Hush's helper; skipping also works on
  mobile data.

## [2.0.0] - 2026-10-26

### Added
- Hush no longer needs Shizuku. It pairs with Android's Wireless debugging by itself (you type the
  six-digit code into Hush's notification, once) and starts its own small helper. The helper
  answers only Hush and can do only the few things skipping needs. Android 11 or newer; Wi-Fi is
  needed only to pair and to start the helper, skipping then also works on mobile data.
- Guided setup for pairing, with the one extra switch some phone makers need shown only on those
  phones (Xiaomi/Redmi/POCO, OPPO/OnePlus/realme, Meizu, Huawei/Honor).
- Self-healing: if the helper stops, Hush starts it again. If it can't (for example Wireless
  debugging was turned off), Hush mutes ads and shows one "Skipping paused" notification that says
  why; a tap resumes. Skipping never stops without you being told.
- After a reboot, one tap on Hush's notification turns Wireless debugging back on and resumes
  skipping. Optional: **Restart automatically after a reboot** does this by itself (Android 13+).
  With it on, Hush tests once whether the phone keeps its helper running with Wireless debugging
  off, keeps it off if so, and shows the result in settings. USB debugging and Developer options
  are never touched.
- **Copy diagnostics** for bug reports (nothing about what you listen to).

### Changed
- Ads stop sooner: Spotify is stopped 30 to 90 ms after an ad is detected (was 50 to 105 ms),
  because the helper calls Android directly instead of starting a shell for the first step.
- Shizuku is still supported: Hush uses it when its own helper is not set up, and on Android 8 to 10.
  Updating from 1.0.x keeps skipping through Shizuku; an optional **Skip without Shizuku** step
  switches to Hush's own helper, after which Shizuku can be uninstalled.
- Switching "When an ad plays" back to **Skip** starts the helper right away, so the next ad is
  skipped, not muted.
- If Hush's helper can't start, the reason is shown in **Recent activity**.
- The DNS filter (**Block ad servers**) is off for new installs: skipping doesn't need it, and it
  no longer asks for VPN permission during setup or takes the place of another VPN. Turn it on in
  settings to block video ads. Updating from 1.0.x keeps it as it was.

### Fixed
- On some Android versions the Developer options step of the setup never got ticked, because
  Android hides that setting from apps.
- Hush could crash if notification access was turned off at the moment it connected.
- Custom sleep timer: a number typed into the hours, minutes or seconds field was ignored if Start
  was pressed while the keyboard was still open.
- Sleep timer: pressing play within about 4 seconds after the timer paused Spotify could be undone
  by Hush. Hush now stops checking as soon as Spotify has paused.
- The status notification said "1 ad breaks skipped".

## [1.0.3] - 2026-10-24

### Changed
- Spotify no longer shows on screen during a skip. When Spotify is in the background, Hush now
  starts it the way a headset play button does (through Spotify's media-button receiver), so it
  resumes on its own and whatever you were doing stays in front. If you are in Spotify, its screen
  is reopened in the same moment, so the home screen only flashes briefly. If the button route
  does not bring Spotify back, Hush falls back to the previous method automatically.
- Spotify's notification and lock-screen controls are back with the music (about 1 s after the
  skip instead of about 20 s).
- Ads stop sooner (within about 0.1 s of being detected, usually before they are heard) and music
  comes back sooner: about 2 to 3 s of silence in real use, down from 3 to 5 s.

### Added
- Custom sleep timer: any time from 1 second to 23 h 59 min 59 s, picked as hours, minutes and
  seconds. Long timers do not keep the phone awake until their last hour.

### Fixed
- "End of song" could leave Spotify stuck loading the next song, so pressing play did nothing
  until the song was skipped. The pause now waits until the next song is playing.
- After the sleep timer paused Spotify, pressing play within 10 seconds could be undone by Hush.

## [1.0.2] - 2026-10-24

### Fixed
- Music could stop a while after a skip although Spotify still showed it as playing, and came back
  only on its own or after opening Spotify. Android froze the restarted Spotify as an idle
  background app. Hush now exempts the running Spotify process from the app freezer after each
  restart (Android 14+), and checks again once the skip is done.

### Changed
- PLAY is sent the moment the restarted Spotify is ready, and the background-audio setup now runs
  while Spotify starts instead of before it, so music comes back a little sooner.
- The reported "music back in" time is when the music actually started.
- Slow or failed skips show their timeline in the activity log (when Spotify started, was ready,
  and played), to make reports easier to act on.

## [1.0.1] - 2026-10-23

### Fixed
- Music no longer goes silent after a skip, in particular with the phone locked, where it stayed
  silent until the phone was unlocked. Android 15+ mutes media apps that play from the background
  before they register their playback service (enforced through the `CONTROL_AUDIO` app-ops);
  Hush now allows background audio for Spotify while Hush is on and restores Android's default
  when Hush is turned off.

### Removed
- The 1.0.0 workaround that briefly brought Spotify to the front after a skip.

## [1.0.0] - 2026-10-23

First public release.

### Added
- Ad-break skipping by restarting Spotify in the background; music is back in about 4 seconds.
- Ad detection from Spotify's ad media ID and the standard advertisement flag, which also catches
  the first ad of a multi-ad break; label matching in several languages as a fallback.
- The phone is left as it was: no screen wake-up, a locked phone stays locked, and the app in
  front stays in front.
- Restoring the previous playlist or album when Spotify resumes somewhere else.
- Sleep timer (5 minutes to 1 hour, or end of song) that survives ad skips.
- Mute mode, and automatic muting with a reminder when Shizuku is not running.
- Guided Shizuku setup.
- Spotify-only DNS filter with editable rules.
- Activity log, statistics, light and dark theme.

### Known issues
- A short audio gap can occur about 10 seconds after a skip while Android re-classifies the
  restarted Spotify as a background-playback app. Hush repairs it; a complete fix is planned for
  1.0.1.

[2.0.5]: https://github.com/coldMEW/Hush/releases/tag/v2.0.5
[2.0.4]: https://github.com/coldMEW/Hush/releases/tag/v2.0.4
[2.0.3]: https://github.com/coldMEW/Hush/releases/tag/v2.0.3
[2.0.2]: https://github.com/coldMEW/Hush/releases/tag/v2.0.2
[2.0.1]: https://github.com/coldMEW/Hush/releases/tag/v2.0.1
[2.0.0]: https://github.com/coldMEW/Hush/releases/tag/v2.0.0
[1.0.3]: https://github.com/coldMEW/Hush/releases/tag/v1.0.3
[1.0.2]: https://github.com/coldMEW/Hush/releases/tag/v1.0.2
[1.0.1]: https://github.com/coldMEW/Hush/releases/tag/v1.0.1
[1.0.0]: https://github.com/coldMEW/Hush/releases/tag/v1.0.0
