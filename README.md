# Spool

A Reels-only Android app for Facebook. It opens straight into the Reels feed, full screen,
with sound on, and nothing else of Facebook around it.

Spool is unofficial. It is not made, endorsed or reviewed by Meta, and it does not use
Facebook's name, logo or colours.

## Install

1. Copy `Spool.apk` to the phone and open it (allow "install unknown apps" for the
   file manager or browser you open it from).
2. Open Spool. A few reels play without an account; after that Facebook asks you to log in.
   Tap **Log in** (Facebook's own button, or the one in Spool's menu) and sign in on
   Facebook's page.

Needs Android 8.0 or later. Spool asks only for internet access; the Google Cast library
adds network-state and foreground-service permissions of its own. None of them prompts you.
It installs over 1.0.0 and keeps your sign-in.

## What it does

| | |
|---|---|
| Opens in Reels | Shows Facebook's mobile Reels viewer in a full-screen WebView. Once signed in, Facebook's home feed is swapped for Reels, so the app stays Reels-only. |
| Finds the reels | Signed-in and signed-out Facebook are different sites, and the address that plays reels for one can be blank for the other. Spool tries a short list of addresses, lets the page say whether a reel appeared, and remembers what worked. |
| Cast to TV | Sends the reel on screen to a Chromecast or Google TV and keeps the phone as a silent remote: swipe on the phone, the TV follows. Needs Google Play services. |
| Save a reel | A second floating button (download arrow) saves the reel on screen to the phone's `Movies/Spool` folder, where the gallery shows it. A ring runs round the button while it saves. Needs Android 10 or newer; the menu's "Save button" switch hides it. No extra permission. |
| Seek bar | A thin line along the bottom shows how far through the reel playback is. Drag sideways along the bottom edge to move through it; the line thickens and shows the time while you drag. Taps and upward swipes that start there still go to the page, so swiping to the next reel is unchanged. Menu > Seek bar hides it. |
| Send in Messenger | A third floating button (paper plane) hands the reel's public link to the Messenger app, which shows its own list of chats to send it to. Without Messenger installed it opens Android's share sheet instead. Spool never sees your chats. Menu > Messenger button hides it. |
| Diagnostics | Menu > Diagnostics shows what the WebView and the page did, to copy or share when something is wrong. Addresses appear without their query values; cookies, passwords and page text are never in it. |
| Clear view | On by default: Facebook's captions, buttons, header and prompts are hidden so only the video shows. Swiping and tap-to-pause still work. Switch it off in the menu to like, share or read a caption. |
| No "use the app" prompts | The "Open app" button is hidden and "Facebook is better on the app"-style pop-ups are closed, in either view. Found by their label text, so English only. |
| Skips sponsored reels | On by default: a reel carrying Facebook's "Ad" (or "Sponsored") label is taken out of the list, so one swipe goes from the reel before it to the reel after it and no blank reel is shown. Spool never scrolls for you. If Facebook's layout does not close up around a removed reel, the ad stays in place, blank and silent, with the line "Ad hidden · keep scrolling". English labels only. |
| Start with sound | Reels play with sound from the first one instead of waiting for "Tap to unmute". If you mute with Facebook's own control, Spool leaves it muted. |
| Auto-advance | Optional. When a reel ends, moves to the next. Pauses itself while you are touching the screen, typing, or have comments or a share sheet open. |
| Break reminder | Optional. After 15, 30 or 60 minutes of watching, asks whether to keep going. |
| Sharing out | Facebook's **Share > Copy link** lands on the Android clipboard, and its share button opens the Android share sheet. |
| Sharing in | Share a Facebook reel link to Spool from any app and it opens there. Spool can also be set as the handler for `facebook.com/reel/...` and `fb.watch` links (App info > Open by default > Add link). |
| Stays put | "Open app" buttons and `intent://` / `fb://` hand-offs no longer throw you out to the Play Store or the Facebook app. Links to other sites open in your browser, unwrapped from Facebook's `l.facebook.com` redirector. |
| Menu | The round button on the screen edge. Drag it to either edge, any height. |

What it deliberately does not do: download videos or collect anything. There
is no analytics of Spool's own, no server, and no account system. The Google Cast library
stays idle until you tap "Cast to TV"; once in use it talks to Google Play services and
may report its own usage to Google, as it does in any app that casts.

## How it works

There is no public API for watching Reels. Meta's Graph API can publish reels to Pages
(`POST /{page-id}/video_reels`) but its reference says reading that edge is not supported,
and nothing exposes a person's Reels feed. So, like the open-source Facebook clients on
F-Droid, Spool is a frame around Facebook's own mobile website.

Findings this design rests on, all checked against the live site on 25 December 2026 in
Chrome with phone emulation (the same Blink engine Android WebView uses), logged out:

- `https://m.facebook.com/reel/` serves a full-screen vertical pager, one `<video>` per
  reel, inside a single `scroll-snap-type: y mandatory` container. Direct links
  (`/reel/<id>/`, `/watch/?v=<id>`, `fb.watch/...`) open the same pager.
- Reels start muted. Setting `video.muted = false` sticks; the site does not fight it.
- `ended` fires when a reel finishes (the site then restarts it), and scrolling the pager
  by one page height moves to the next reel and starts it.
- Logged out, an "Open app / Log in" sheet appears after a few seconds (tap outside it to
  dismiss) and a log-in wall appears after about four reels.
- "Open app" navigates to `/mobile/android/fblox_open_app/...`, which redirects to an
  `intent://` URL.
- Share > Copy link calls `navigator.clipboard.writeText("https://www.facebook.com/reel/<id>/...")`,
  Share > More calls `navigator.share({text})`, and Share > Messages navigates to `sms:?body=...`.
- An open sheet (comments, share) is its own history entry, `/reel/#` on top of `/reel/`;
  one step back closes it. That is why the Back button is a plain history step.
- Signed in, tapping Comment changes the page's address from `/reel/...` to
  `https://m.facebook.com/` without loading a page (a phone's log, 30 December 2026: a
  `visit` with no `start` and no `finish`, which in WebView means the page changed its
  own address to a different path). Up to 1.6.0 Spool took that for the home feed and
  loaded Reels afresh, so Comment appeared to jump to another video. Now the home feed
  is swapped for Reels only when it arrives as a loaded page, and the log gets a `stay`
  line followed by `after stay`, a description of what the page then shows.
- Facebook serves more than one layout of this page and builds it with generated class
  names. Text is localised. There are two players. In the common one a reel's `<video>`
  plays from a plain `https://video-*.fbcdn.net/...mp4` address. In the other, seen in a
  minority of signed-out loads, the `<video>` has a `blob:` address and sits inside a
  `[data-mcomponent="MVideo"]` element that carries `data-video-id` and `data-video-url`
  (the same kind of mp4 file). Casting uses whichever of the two is there.
- The site answers a `pause` event on the active reel by calling `play()` again within
  a few milliseconds, so the app hides its own pause from the site's listeners.
- Both players choose the reel to play by which one is on screen (the second with
  IntersectionObservers on each reel's box, play at half visible), not by counting
  pages. So a reel taken out of the list with `display: none` is simply never arrived
  at, and the reels either side play correctly in both directions. Checked live on both
  players, 26 December 2026. Once, in an early probe on the second player, the reel
  after a removed one kept playing after swiping back past it; it did not recur in 25
  later swipes back and the cause was not found.
- The second player rebuilds its list as it goes: at load it was seen taking out 8 boxes
  and putting in 5, then 11 and 4. Signed out the list stops after seven reels, so what
  it does further on (new batches, dropping reels far behind) could not be watched.
- Chrome keeps a snapped reel in place by itself when boxes above it change height. It
  cannot when the page scrolls by its own arithmetic, or when the reel's box is replaced.
- The second player can start a reel while its top edge is still below the middle of the
  screen (seen 15 px short). The script counts a reel as "on screen" only once it covers
  the middle, so sound is also given when scrolling settles, not only on `play`.
- Signed out, the list also holds cards that are not single reels: "Videos you may
  like" with six videos (common player), and a small preview of another video beside
  the first reel (second player). A box is taken for one reel when it holds at most one
  full-width player.

Reported from the same phone on 1.4.0, not reproduced and not explained: signed in, with
ads taken out, the view sometimes jumps back three or four reels while scrolling. The
likeliest cause is Facebook changing its list while reckoning one page per box, which a
removed ad no longer is. Since 1.4.1, whenever the list itself changes, `spool.js` puts
the reel that was on screen back where it was (finding it again by its video id if its
box was replaced), and removes ads in new boxes before anything is drawn. Whether that
is the cause is unconfirmed, so the Diagnostics log now also records, as `page:` lines,
every change to the list ("list +10 -0 at page 12, nothing moved") and every sudden move
of more than a page and a half ("jump from page 14 to 10, touch 230 ms ago").

Found on a phone (Galaxy A17 5G, `SM-A176U1`), 26 December 2026: signed in, every
address, the home feed included, came back as an empty document. The cause is the device
name. With `SM-A176U1` in the user agent or in the `Sec-CH-UA-Model` client hint (which
Facebook asks for), `m.facebook.com/` answers with a redirect to `www.facebook.com` and
`/reel/` with a redirect to log-in, signed out; other names tried (`SM-A176U`, `SM-A176B`,
`SM-S938U1`, `Pixel 9`, `K`) get the mobile site. Reproduced with curl. So since 1.1.1
Spool sends exactly what Chrome sends, `Android 10; K` and a major-only version, and
leaves the model hint empty. Whether signed-in pages then render has to be confirmed on
that phone; Menu > Diagnostics shows the hints the page sees and what each load held.

Facebook documents no address for the signed-in mobile Reels feed, so Spool also tries,
in order, `/reel/`, `/reel/?s=tab`, `/watch/`, and finally opens the viewer at
`/reel/<id>/` using the id of any reel or video those pages or the home feed mention.

Clear view hides elements by structure alone. For each reel player inside the pager it
walks up the page tree and hides the siblings it passes: inside the pager, those laid
over the video (out of the page flow, a zero-size holder, or overlapping) that have
something to see in them; outside the pager, all of them. Other reels and full pages sit
in normal flow and are left alone, as are empty transparent layers, which is where the
page catches taps. Nothing is removed from the page, only marked for a style rule.
Checked live on both of Facebook's players signed out. A diagnostics report from a
signed-in phone (26 December 2026) shows the signed-in page is the second player
(`data-mcomponent` markup, reels playing from plain fbcdn files) with clear view working.

A prompt has to be closed, not just hidden: in the common player an open sheet is a `#`
history entry and holds swiping until it is closed, so Spool steps back once to close
it. Where a prompt has a "Not now" button Spool presses that.

Because of the layout differences, the injected script (`app/src/main/assets/spool.js`) uses only
web standards: media element events, computed `scroll-snap-type`, `[role=dialog][aria-modal]`.
It never matches class names or text in any language.

### Pieces

- `Links.kt` decides what every URL does: load in the app, hand to another app, or drop.
  Hosts are parsed strictly so look-alikes (`facebook.com@evil.example`,
  `facebook.com.evil.example`) never count as Facebook.
- `MainActivity.kt` owns the WebView: settings, navigation, full-screen video, file
  uploads, back handling, the bridge from the page, log out.
- `spool.js` runs inside Facebook pages: sound, auto-advance, clipboard and share bridges,
  the page report, and the video address for casting. It reaches the app through
  `WebViewCompat.addWebMessageListener`, which is only exposed to `facebook.com` origins.
  The app accepts six messages: copy this text, share this text, here is what this page
  holds, here is the reel's video file, here is a line for the diagnostics log, here is
  where playback is. The save
  button asks the other way round: the app asks the page which file the reel plays.
- `EntryFinder.kt` is the search for an address that shows reels (pure logic, unit-tested).
- `CastController.kt` and `CastOptionsProvider.kt` are the Google Cast sender. Reels go to
  Google's stock Default Media Receiver by URL, on repeat, so no receiver app is registered.
- `SeekStrip.kt` draws the seek line from the position the page reports a few times a
  second, running on by the clock in between. `SeekLayout.kt`, the screen's outer frame,
  picks out the one gesture that scrubs: a touch that starts in the bottom 44 dp and
  moves clearly more sideways than up or down. Until then the touch goes to the page as
  usual; once it is a scrub the page is sent a cancel and `spool.js` is asked to set the
  video's `currentTime`. Checked live, 29 December 2026: on the second player (the one
  the signed-in site uses) that sticks for every reel tried, 13 to 81 seconds long, and
  near the end the reel starts over. On the common player it sticks for short reels, but
  for long ones (81 s and 168 s) Facebook's own code sets the time straight back to 0.
- The Messenger button asks the page for the id of the reel on screen, builds
  `https://www.facebook.com/reel/<id>/` (checked 29 December 2026: that address opens
  the reel and is what the reel's own page names as its address), and starts Messenger
  (`com.facebook.orca`) with it as shared text. Only the second player names its reels,
  which is the one the signed-in site uses.
- `ReelFetch.kt` and `ReelSaver.kt` are the save button's work. The page is asked which
  video file the reel on screen plays (the same address casting uses, and it must be an
  https file on `fbcdn.net`); `ReelFetch` downloads it with the app's user agent and no
  cookies, refusing redirects and anything that is not a video; `ReelSaver` adds it to
  the media store as a pending file in `Movies/Spool`, releases it when it is complete,
  and removes it if the download fails. A reel Spool has already saved is not fetched
  again. Checked 28 December 2026 on both Facebook players: the file is one MP4 with
  H.264 picture (720x1280) and AAC sound, 6.6 MB for 25 seconds.
- `Diagnostics.kt` is the in-memory log behind Menu > Diagnostics.
- `MenuSheet.kt`, `MenuHandle.kt`, `BreakTimer.kt`, `Prefs.kt` are the menu, its button,
  the reminder, and the settings.

### Signing in

You type your password into Facebook's page, not into Spool. Spool has no code that reads
form fields. The session cookie stays in the app's private WebView storage, is excluded
from Android backup and device transfer, and is erased by **Log out and clear data**.

The WebView presents itself as Chrome on Android (Chrome's reduced user agent, matching
client-hint brand, no device name), as other Facebook wrapper apps do, because Facebook
chooses what to serve from those. Facebook may still ask for extra confirmation the first time you sign
in from a new app.

## Build

Requirements: JDK 17 or later and the Android SDK (platform 37, build-tools 36.0.0).
Android Gradle plugin 9.5.3, Gradle 9.6.1 (via the wrapper). Kotlin is compiled by the
Android plugin itself.

```
./gradlew :app:assembleDebug          # debug APK
./gradlew :app:testDebugUnitTest      # 41 JVM tests (URL routing, reel finder, activity, timer)
./gradlew :app:lintDebug
./gradlew :app:assembleRelease        # signed if keystore.properties exists
```

Release signing reads `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`,
`keyPassword`). The key that signed the shipped APK is `spool-release.jks`, included with
this source so updates you build install over it. Both files are in `.gitignore`: keep
them out of any public repository.

To change the package name, edit `namespace` and `applicationId` in `app/build.gradle.kts`
and move the source folder to match.

`compileSdk` is 37 because current AndroidX requires it. `targetSdk` is 36 (Android 16),
the runtime behaviour the app was written against.

## Releases

GitHub publishes a release when a version tag is pushed (`.github/workflows/release.yml`).
The workflow does not build the APK: a release must be signed with Spool's own key to
install over earlier versions, and that key is kept off GitHub. So the signed APK is
committed to `dist/` with its notes, and the workflow attaches that file to the release.
To release version X.Y.Z: commit `dist/Spool-X.Y.Z.apk` and `dist/RELEASE_NOTES.md`, then
either run it by hand on GitHub (Actions > Release > Run workflow, and type `X.Y.Z`),
which also makes the tag, or push the tag `vX.Y.Z`.

## When Facebook changes its page

`tools/live_check.py` loads the real page in Chrome with phone emulation, injects the
shipped `spool.js` with a stand-in for the native bridge, and checks sound, auto-advance,
pause/resume, the mute hand-over, Copy link, clear view, the app prompts, sponsored
reels (an ad ahead of, behind and on the screen, and a list that will not close up) and
keeping the place when the list is pruned, shifted or rebuilt behind the viewer:

```
pip install playwright
python3 tools/live_check.py /path/to/chrome
python3 tools/live_check.py --ads-second-player
```

On the evening of 26 December 2026, after several hundred signed-out loads from one
address, the common player began answering most loads with a log-in wall ("There's more
to see") and a script error of Facebook's own, with or without `spool.js`. Checks that
need that player fail while that lasts; the second player kept working.

Facebook picks one of its two players at random on each load; the second line reloads
until it gets the rarer one (the one the signed-in site uses) and runs the sponsored-reel
and place-keeping checks on it. The Copy link check fails intermittently for a reason not yet found.

If a check fails, the fix belongs in `spool.js`.

## Limits

- It is Facebook's website, so it has Facebook's layout experiments.
- Sponsored reels are recognised by a small label whose whole text is "Ad" (what the
  signed-in reel viewer shows, beside a megaphone; seen in a screenshot, 26 December 2026)
  or "Sponsored". That is tested by putting such a label on an ordinary reel, because
  signed-out Facebook shows no ads. An ad without the label will play like any reel.
  Removal was checked on both of Facebook's players signed out; on the signed-in page it
  is unconfirmed. Menu > Diagnostics shows how many were found and how many of those
  were taken out of the list ("ads found=2 removed=2"); found but not removed means the
  "keep scrolling" fallback was used.
- Comments: what Facebook's page shows after Comment is tapped, now that Spool leaves it
  alone, has not been seen; signed out, Facebook covers the reel with a log-in prompt
  instead. Back steps out of it.
- Reel audio stops when Spool leaves the screen (no background or picture-in-picture play).
- The seek bar and the Messenger button have not been run on a phone. The drag
  detection and the hand-off to Messenger are unit-tested, and the page side of seeking
  is checked live; how the drag feels against Facebook's own swiping, and what Messenger
  shows when handed the link, are untested. On Facebook's common player (seen signed
  out) reels carry no id, so there the Messenger button can only say so, and long reels
  jump back to their start when scrubbed.
- Saving has not been run on a phone. The download and the requests made to the media
  store are unit-tested (the latter against Robolectric's stand-in store), and the file
  address is checked live; that the gallery then shows the file is untested. A save runs
  inside the app, so leaving Spool while the ring is still turning can cut it short. The
  quality is whatever file Facebook hands the page (720p in the checks). Saved reels are
  other people's videos: keep them for your own viewing.
- Casting has not been run against a real Chromecast. A reel whose page offers no plain
  video file cannot be cast; Spool says so, and Android's own screen mirroring still
  works. The TV restarts
  each reel a moment behind the phone, so with auto-advance on a reel can be cut slightly
  short on the TV.
- Camera and microphone requests from the page are refused, so recording a reel inside
  Spool is not possible. Uploading existing files works through the system file picker.
- Using an unofficial client is outside what Facebook's terms anticipate. Wrapper apps
  like this have been distributed for years, but that is a decision for the account owner.
