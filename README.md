# RadioWave

[Deutsch](README.de.md) | [English](README.md)

<div align="center">

  <img src="docs/assets/banner.jpg" alt="RadioWave" width="720" />

  <a href="https://github.com/darksoon/RadioWave/actions/workflows/pr-ci.yml">
    <img src="https://github.com/darksoon/RadioWave/actions/workflows/pr-ci.yml/badge.svg?branch=main" alt="CI" />
  </a>
  <a href="https://github.com/darksoon/RadioWave/releases/latest">
    <img src="https://img.shields.io/github/v/release/darksoon/RadioWave?include_prereleases&label=release&color=4CAF50" alt="Latest Release" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.3-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.3" />
  <a href="./LICENSE.txt">
    <img src="https://img.shields.io/badge/License-GPL--3.0--or--later-blue" alt="License GPL-3.0-or-later" />
  </a>
  <a href="https://ko-fi.com/darksoon">
    <img src="https://img.shields.io/badge/Ko--fi-Support%20the%20project-29ABE0?logo=kofi&logoColor=white" alt="Ko-fi" />
  </a>

  <h3>The modern, ad-free internet radio app for Android.</h3>
  <p>Fast | Privacy-first | No ad trackers | 45,000+ stations</p>
  <p>Project website: <a href="https://radiowave.sven-neurath.de">radiowave.sven-neurath.de</a></p>
</div>

---

## Roadmap

The public roadmap is available in [ROADMAP.md](./ROADMAP.md).

- Focus: stability and user value
- Updated continuously with releases and polish passes
- Feedback is welcome through GitHub Issues
- RadioWave is live on Google Play; beta/sideload notes now only apply to GitHub APKs and test installs

## Availability

- Website: https://radiowave.sven-neurath.de
- Google Play: https://play.google.com/store/apps/details?id=de.darksoon.radiowave
- GitHub Releases: https://github.com/darksoon/RadioWave/releases/latest
- Android package / `applicationId`: `de.darksoon.radiowave`

## Highlights

**New in 1.0.20:** car mode with big buttons for the dashboard, an audio spectrum in the player, a home screen you can customise (genres, sorted favourites, “Continue listening”), saved songs, reorganised settings with search, light/dark/system theme, separate quality for Wi-Fi and mobile, Wi-Fi-only playback, fallback streams and a new design.

- No account required; favorites, history and settings stay on the device. Optional device sync (off by default) is end-to-end encrypted
- Completely ad-free, no ad trackers, no analytics of our own
- 45,000+ stations via Radio Browser
- Album art lookup via the iTunes Search API
- Launcher quick actions for `Search`, `Favorites`, `Player`, and `Settings`
- Home-screen widget with all favorites (list or logo grid), tap to play, play/pause
- Android Auto support with favorites, quick access, podcasts, search, and previous/next in the car player
- Chromecast / Google Cast support with direct route selection from the player
- Sleep timer and direct share action in the fullscreen player
- Program reminders: a notification with "Listen now" at the time you choose, once or weekly
- Free EQ presets (Bass Boost, Treble Boost, Vocal) — no paywall
- Backup/restore of favorites and saved songs (JSON) and bulk station import from M3U/PLS playlists
- Full backup in one file: settings, favorites, your own stations, saved songs, podcasts with listening progress, alarm and reminders; merge or replace when restoring
- Voluntary crash reports: asked after a crash, sent only with your tap; also shareable or usable for a GitHub issue

## Screenshots

A tour of the new design is on the [website](https://radiowave.sven-neurath.de).

| Android Auto 1 | Android Auto 2 |
|---|---|
| ![Android Auto 1](docs/screenshots/Android_Auto1.png) | ![Android Auto 2](docs/screenshots/Android_Auto2.png) |

| Android Auto 3 | Android Auto 4 |
|---|---|
| ![Android Auto 3](docs/screenshots/Android_Auto3.png) | ![Android Auto 4](docs/screenshots/Android_Auto4.png) |

## Tech Stack

- Kotlin 2.3
- Jetpack Compose + Material 3
- DataStore
- Clean Architecture + MVVM
- Hilt
- Media3 / ExoPlayer
- Room
- Retrofit + Kotlinx Serialization

## Quick Start

```bash
git clone https://github.com/darksoon/RadioWave.git
cd RadioWave
chmod +x gradlew
./gradlew :build-logic:build
./gradlew assembleDebug
```

## Local Builds

```bash
# Full build
./gradlew build

# Lint + tests
./gradlew lint
./gradlew test

# Install debug APK
./gradlew installDebug

# GitHub-flavor debug build
./gradlew :app:assembleGithubDebug

# Play Store debug build
./gradlew :app:assemblePlayDebug
```

### Restricted Networks / Proxy

If Gradle downloads are blocked, use a mirror or proxy:

```properties
# ~/.gradle/gradle.properties
systemProp.http.proxyHost=<proxy-host>
systemProp.http.proxyPort=<proxy-port>
systemProp.https.proxyHost=<proxy-host>
systemProp.https.proxyPort=<proxy-port>
```

## Release Signing

Signed release builds are handled through GitHub Actions.

- For GitHub/direct download use the signed `github` APK
- For Google Play distribution use the signed `play` App Bundle (`.aab`)

For local signing experiments only:

```bash
cp keystore.properties.example keystore.properties
# edit keystore.properties
```

## Installation

### Google Play

Install RadioWave from Google Play:

https://play.google.com/store/apps/details?id=de.darksoon.radiowave

### GitHub APK

1. Open the latest release page:
   `https://github.com/darksoon/RadioWave/releases/latest`
2. Download the current APK asset.
3. Allow installs from unknown sources if your device asks for it.
4. Open the APK and install it.

## Player Improvements

- Dead spots and network switches: reconnects with growing pauses (up to 10 attempts), and switches to another stream address of the same station if one fails — never to a less secure or heavier stream
- Navigation prompts duck the station (or mute it, if you prefer) instead of pausing, so it stays live
- Separate quality for Wi-Fi and mobile data, optional Wi-Fi-only playback
- The playback timer now reflects actual listening time and pauses during buffering
- Fullscreen player includes a share action and a sleep timer
- Favorites can be reordered more easily from the favorites screen
- Active Chromecast sessions can be started directly from the fullscreen player, station changes are handed over to TV, and in-app play/pause controls route to the cast device

## Android Auto

- Browse is optimized for in-car usage: `Favorites`, `Quick Access`, `Top Stations`, `Genres`
- Quick Access combines favorites and recents
- Search merges local and remote results more robustly
- Previous/next in the car player now works as real station navigation
- Browse/search callbacks run asynchronously so Android Auto is not blocked by repository or network work
- The player only holds the WiFiLock while the active network is Wi-Fi; WakeLock stays active for stable playback

See also: [docs/ANDROID_AUTO_DEV_MODE.md](docs/ANDROID_AUTO_DEV_MODE.md)

## Chromecast / Google Cast

- Cast devices can be selected directly from the fullscreen player
- Starting a cast session moves the current station to TV and stops parallel phone playback
- Changing stations while casting updates the TV stream instead of starting a separate local stream
- In-app play/pause controls work on the active cast session
- The player UI shows when playback is currently running on TV
- Alexa / Echo streaming is **not** part of this cast integration and would require a separate Amazon-specific solution

## GitHub Actions

### Manual Android Build

Available under `Actions -> Manual Android Build -> Run workflow`.

### PR CI

- Runs automatically on pushes and pull requests to `main`
- Can also be started manually
- Uses Gradle build cache plus configuration cache
- Test-task gating is configuration-cache-safe, so CI no longer breaks on modules without unit tests

### Release Build

- Signed releases are created through `Actions -> Release Build`
- The workflow:
  - updates `app.versionName` and `app.versionCode`
  - builds a signed APK of the GitHub edition plus a Play Store App Bundle (`.aab`)
  - creates a tag and GitHub release
  - uploads release assets, including native debug-symbol artifacts for Play Console troubleshooting
- Workflows are prepared for the GitHub Actions Node 24 migration (`actions/checkout@v5`)

## Privacy

- No ads, no account, no ad trackers, no analytics of our own
- Chromecast support uses the Google Cast SDK, which sends anonymised usage data to Google; Google offers no switch for this
- Favorites, history, recent searches, saved songs, program reminders, custom stations, podcast subscriptions, listening progress and settings are stored only on the device
- The song history ("Recent songs" in the player: up to 200 songs per station, kept for 30 days) is stored only on the device as well; it is not part of the favorites backup and is never sent anywhere. Turn it off or clear it under Settings -> Privacy & data
- Listening statistics (opt-in, off by default) are counted and stored only on the device: time per station and day, songs and artists. They are not part of the favorites backup and leave the device only as the text you share yourself. After about 13 months songs are deleted and times are merged per month and weekday; "Delete all" on the statistics page removes everything
- The full backup is a file you create yourself and save where you want; it is not encrypted. Recently played stations and songs and the listening statistics are only in it if you tick them, podcast downloads and crash reports never.
- Device sync (opt-in, off by default) encrypts everything on the device (AES-256-GCM) before it is uploaded. The key is part of the pairing code and never leaves your devices; the server only keeps the encrypted block, a random ID, a check value of the access key, size, version number and the day of use, no IP address and no device. The pairing code is stored in the app's private folder, which Android never backs up. The camera is only used to scan the code of another device, typing it works as well.
- Rewind (opt-in, off by default) keeps the last 15, 30 or 60 minutes of the running station in the app's cache folder (at most about 40, 80 or 160 MB). The buffer is deleted when you switch or stop the station, after a pause longer than the window and when the app ends (also after a crash), and it cannot be saved or shared; it is not a recording feature
- Song titles from Pixel "Now Playing" (opt-in, Pixel only): with notification access granted, RadioWave reads only the title of the "Now Playing" notification (song and artist) and ignores all other notifications unread; notifications are never stored, RadioWave uses no microphone. A recognized song is treated like a station title afterwards: saved in the song history if that is on, and sent to the iTunes Search API for the cover if "Look up song covers online" is on
- Crash reports: after an unexpected end the app asks at its next start whether to send one. Nothing is sent without your tap, "View report" shows the exact text beforehand, and "Don't send" deletes it. A report contains a random ID made for this one report, app version, Android version, phone model, kind of error with its technical trace, the last steps as fixed words (such as `PLAY` or `NETWORK_LOST`), whether something played or the app was open, the hour, and whatever you add yourself. The text of an error message is only included if it is one of the known ones of Android and the libraries, otherwise just the kind of error; addresses, file names and quoted texts are removed. At most three reports are kept on the device, for at most 30 days. Settings -> Privacy & data -> "Ask after a crash" turns it off; then none are stored
- "Report a problem" (Settings -> Advanced & troubleshooting) sends such a report without a crash, only when you tap "Send" there: the last steps of the app from the past two days (at most 150, fixed words) instead of an error trace. It is not stored on the device
- "Only on the device" includes one exception you start yourself: when you move directly to a new phone, Android can take the app data along (not the recent searches). Cloud backup is switched off

An internet radio app has to talk to the internet. These are all connections RadioWave makes:

| Destination | When | What is sent | How to turn it off |
|---|---|---|---|
| Radio Browser API (`all.api.radio-browser.info`) | Browsing, search, top list, genres/countries, station-quality lookup, offline directory sync | Search terms, filters and station IDs, plus your IP address | Required for the directory; the offline directory (Settings -> Network & storage) reduces live requests |
| Radio Browser click counter (`json/url/<station-id>`) | Once per station session after the stream started playing | The station ID (and your IP address) — feeds the community popularity ranking | Settings -> Privacy & data -> "Report station plays to Radio Browser" |
| iTunes Search API (`itunes.apple.com`) | When a station sends artist/title and no own cover | Artist and title of the current song (and your IP address) | Settings -> Privacy & data -> "Look up song covers online" (the station logo is shown instead) |
| iTunes Search API (`itunes.apple.com`), podcast search | Only when you search in the Podcasts tab | The search term and your store country (only the region of your system language settings; without one the US store) (plus your IP address) | Don't use the podcast search; add shows by RSS link instead |
| Apple podcast charts (`rss.marketingtools.apple.com`, `itunes.apple.com`) | While the Podcasts tab shows "Discover" (at most once per country and category every 12 hours; the last list is kept and shown when loading fails). With "Podcast suggestions" on, also the charts of the 1–3 most common categories of the podcasts you follow, once that section is on screen | Your store country (only the region of your system language settings; without one the US charts) and, for a category, its genre ID (plus your IP address). Apple can thereby learn which categories are suggested to you, never your podcast list itself | Charts: not configurable, loaded only while the Podcasts tab is open. Suggestions: Settings -> Privacy & data -> "Podcast suggestions" |
| iTunes lookup (`itunes.apple.com/lookup`) | Only when you open a show from the charts (for its preview) | Apple's ID of that show and your store country (plus your IP address), to get its feed address | Don't open shows from the charts |
| Podcast feed and episode hosts | When you follow or refresh a podcast, play or download an episode, open an episode with a chapters file (https only), import an OPML list, or open a preview (the feed is loaded into memory and stored only when you follow). With "Podcast suggestions" on and only on Wi-Fi/Ethernet: feeds that a podcast you follow recommends (`podcast:podroll`; https to public addresses only, the first 256 KB, at most 4 at a time, at most once a week, for title and cover) | A normal HTTP(S) request for the feed, audio or chapters file (IP address, `RadioWave/1.0` user agent); there is no RadioWave proxy | Don't follow podcasts; podroll: Settings -> Privacy & data -> "Podcast suggestions" |
| Station stream hosts | While playing | A normal HTTP(S) request for the stream (IP address, `RadioWave/1.0` user agent) | Inherent to playback; plain-HTTP stations can be hidden in Settings -> Network & storage |
| Stream hosts of the next/previous station | Only with "Preload neighbouring stations" on, while playing on Wi-Fi: once per neighbouring station, then a redirect check every few minutes | The same request as for playing (IP address, `RadioWave/1.0` user agent), closed right after the response headers; DNS lookups of the stream host | Off by default; Settings -> Network & storage -> "Preload neighbouring stations" |
| Station logo / cover image hosts, podcast cover hosts | When a list, the player, the notification or Android Auto shows a logo or cover — including podcast covers in the charts, suggestions and previews | An image request to the host named in the directory entry, chart or feed (IP address) | Not configurable |
| Station homepage (logo fallback) | Only when a shown station has no logo in the directory or it does not load; at most once per station every 30 days (3 days if nothing was found), not on mobile data when playback is Wi-Fi only | A request for the homepage named in the directory entry (up to 512 KB of HTML) and then for the icon found there (IP address, `RadioWave/1.0` user agent); only public internet addresses are contacted | Settings -> Privacy & data -> "Find missing station logos on the station website" |
| Google Cast (Google Play services, Default Media Receiver) | The Cast SDK starts together with the app; devices are searched for when you open the Cast dialog or cast | Anonymised usage data of the SDK to Google (when exactly is up to Google); device discovery on the local network; while casting, the stream URL, station name and logo URL go to the Cast device, which then connects to the stream host itself | Casting: don't use it. The usage data: no switch available |
| Your music app (Spotify `open.spotify.com` by default; or `music.youtube.com`, `www.deezer.com`, `music.apple.com`, `music.amazon.com`) | Only when you tap the song search in the player or next to a saved or recently played song | Opens a search link with artist and title in the service's app or your browser; nothing is sent before the tap | Don't tap it; choose the service in Settings |
| Crash report (`radiowave.sven-neurath.de`, hosted by Cloudflare) | Only when you tap "Send" after a crash or under "Report a problem" | The report as shown under "View report" (and your IP address, which is not stored); deleted there after 90 days | Tap "Don't send", or Settings -> Privacy & data -> "Ask after a crash" |
| Device sync (`radiowave.sven-neurath.de`, hosted by Cloudflare) | Only when you turned it on: when the app is opened or left, after listening to a podcast and about twice a day | Encrypted data that only your devices can read, a random ID and the access key (and your IP address, which is not stored); deleted when you end the sync or after 365 days without use | Off by default; Settings -> Privacy & data -> "Sync devices" |
| Google Play (new-version hint, only the edition from Google Play) | When you open the app, unless the hint is off; the update itself only after you tap "Update" | RadioWave asks the Play Store app on your device. According to Google, the Play library collects device metadata, the app version and the installed modules, to determine whether there is an update and how large it is | Settings -> About & support -> "Tell me about new versions" |
| GitHub API (`api.github.com`, new-version hint, only the APK from GitHub) | When you open the app, at most once a day | A normal request for the latest release (IP address, `RadioWave/1.0` user agent); neither your version nor an identifier | Settings -> About & support -> "Tell me about new versions" |
| GitHub | Only when you tap a GitHub link or "Open GitHub issue" | Whatever you choose to submit there | Don't tap it |
| dontkillmyapp.com | Only when you tap "Step-by-step guide" on the "Background & alarm" page | Opens the guide for your phone maker in your browser; nothing is sent beyond the page request | Don't tap it |

Bluetooth autoplay (off by default) makes no connections either: the names and addresses of the paired devices you enable are stored only on the device, are not transferred to a new phone and are never sent anywhere. Home-screen shortcuts, the quick-settings tile and the launcher shortcuts for recent stations are handled by Android on the device.

The home-screen widget makes no connections of its own: station logos come only from the app's local image cache, otherwise it shows the station's initials.

RadioWave never sends your playback history, song history or favorites as a list, and it creates no device identifier. What does leave the device one item at a time (for example the ID of the station you play) is in the table above.

## License

RadioWave is licensed under the GNU General Public License v3.0 or later.
See [LICENSE.txt](./LICENSE.txt).

For source files, Kotlin code uses `SPDX-License-Identifier: GPL-3.0-or-later`.

## Links

- Website: https://radiowave.sven-neurath.de
- Google Play: https://play.google.com/store/apps/details?id=de.darksoon.radiowave
- GitHub Releases: https://github.com/darksoon/RadioWave/releases/latest
- Ko-fi: https://ko-fi.com/darksoon

## Credits

- Station data: [Radio Browser API](https://www.radio-browser.info/)
- Album art: [iTunes Search API](https://developer.apple.com/library/archive/documentation/AudioVideo/Conceptual/iTuneSearchAPI/)
- Icons: Material Design Icons
