# Changelog

All notable changes to this project will be documented in this file.

## [1.1.0] – planned

### Added
- Sync devices (Settings → Privacy & data, off by default): favorites, folders, your own stations, saved songs, podcasts with listening progress, “Up next” and some settings stay the same on all your devices. End-to-end encrypted, without an account; a new device is connected by QR code or by typing a code.
- New home screen: what you play often, started and new podcast episodes, favorites, your next alarm or reminder, and what you heard last. “Customize Home” lets you hide the parts you do not need.
- Rewind (Settings → Playback, off by default): go back up to 15, 30 or 60 minutes in the running station. The player gets a timeline with song marks, 10 seconds back and forward and “Back to LIVE”; “Recently played” starts a song that is still in the window. Title, cover and the bookmark belong to the moment you hear. The last minutes are kept only in the app's cache (at most about 40, 80 or 160 MB, always leaving 300 MB free) and are deleted when you switch or stop the station, after a pause longer than the window and when the app ends; they cannot be saved or shared. Nothing is downloaded twice. Pausing disconnects as before unless you allow buffering during a pause, which never uses mobile data. Works with MP3 and AAC stations; for others (HLS, Ogg) the player says so. The radio alarm and casting are not included.
- Podcasts: “Up next”. Line up episodes with ⋮ → “Play next”, change their order, remove them; when an episode ends, the next one starts (can be turned off). The list survives a restart. “Next episode” is also in the notification, on the lock screen and in Android Auto, where the list is under Podcasts. The sleep timer “until the end of the episode” still stops after the current one.
- Podcast downloads can tidy up themselves (Settings → Privacy & data, all off by default): delete after listening, keep only the latest episodes of each podcast, storage limit. The episode in the player, started episodes and those in “Up next” always stay; episodes you downloaded yourself only go if you say so. Before a new rule deletes something right away RadioWave asks, and the podcast page tells you what was deleted and why.
- Full backup (Settings → Privacy & data): settings, favorites with folders, your own stations, saved songs, podcasts with listening progress and “Up next”, alarm and reminders in one file; recently played and the listening statistics only if you tick them, downloads and crash reports never. Before restoring RadioWave shows what is in the file, lets you choose the parts, and whether they are merged with what you have or replace it. If something goes wrong everything stays as it was. Favorites backups of older versions can be restored here, too.

### Fixed
- Favorites: the pause symbol on the card of the running station pauses it; before, it started the station again.
- Without a connection the player no longer shows “Paused” between two attempts to reconnect.

## [Unreleased]

## [1.0.26] - 2026-12-31

### Fixed
- Radio alarm: headphones or a Bluetooth speaker that switch off while it rings no longer silence it; it goes on over the phone's speaker, loud enough.
- Radio alarm: “Wake over the speaker” stays on the speaker when the station has to reconnect.
- Radio alarm: it no longer falls silent when you leave the full-screen alarm and open another app.
- Radio alarm: after “Wake over the speaker”, another station you start plays over your headphones again.
- Radio alarm: speaker and headphones both get their own volume back after the alarm, also when the headphones were switched off meanwhile.
- Radio alarm: a phone call no longer ends it, and what you listen to after “Off” or “Snooze” is no longer treated as the alarm.
- Radio alarm: “Wake over the speaker” is loud enough with headphones connected, even if the speaker's media volume is at zero.
- Android Auto, steering wheel and next/previous keys of headphones: they also work with a station started on the phone and after a dead spot.
- Android Auto and headphones: the lower stream quality for the car now only applies in the car.
- Cast: play in the app works again after the TV was stopped with its own remote; a paused TV stays paused when the connection comes back; a station still on the TV starts again after RadioWave was swiped away.
- Bluetooth autoplay: plays the last station when the chosen favorite was deleted, and plays on the connected device even while casting.
- Podcasts: unfollowing a podcast while it is being refreshed could close the app.
- Podcasts: new episodes no longer go missing when a refresh is interrupted; seeking only moves the episode that is shown; very long feeds and unclean audio addresses work.
- Podcasts: “Delete all” also removes the files when the list can't be updated, and says so if something is left.
- Stations blocked for content reasons are now also removed from your own stations, favorites and history.
- Favorites backup: finished even when you turn the phone or leave the screen, so no empty file is left behind.
- Favorites: moving several stations quickly keeps every move.
- Links: a hint instead of a crash when no browser is installed.
- Stream quality: asked again after a failed lookup instead of keeping the wrong stream.
- Podcasts: “Download the newest episode automatically” no longer jumps back when you change it during a refresh.
- Cast: starting the station that already plays on the TV from the widget, the quick-settings tile or a shortcut no longer starts it on the phone as well. Widget and tile show and control what plays on the TV.
- “Previous station” on Home goes back to the station you really heard before, also when it was started from search, favorites or the car.
- Player: the cover of the previous song no longer stays next to the new title while the new one is looked up.
- Recently played songs: “today” is right again after midnight.
- Bluetooth autoplay: a device paired in the system settings appears in the list as soon as you come back.

## [1.0.25] - 2026-12-29

### Added
- Search: recent searches (up to 8, never sent anywhere as a list and left out of cloud backups, removable one by one or all at once), genre tiles and country chips before you type.
- Search: country, genre and sort order are chips below the search field; they combine freely with the search text and can be removed one by one.
- Search: a station listed in several qualities is one line; the arrow (or a long press) lets you choose the quality. The chosen stream plays exactly as picked, whatever the quality setting, and stays the choice for that station until the app is closed; another stream is only used if it fails. A choice made on Wi-Fi does not raise your mobile data use later.
- Search: when a search finds only a few stations, similar ones are suggested below the results.
- Program reminders: “Remind me” in the player and in the ⋮ menu of a favourite sets a reminder for a station with a name, a time and weekdays (or once), e.g. Friday 8 pm. At that time an ordinary notification appears; “Listen now” starts the station, also when the app is closed, and follows the usual rules (Wi-Fi only, stream quality). Nothing rings or plays by itself. Settings → “Program reminders” lists all of them to switch on or off, edit and delete. They survive restarts, updates and clock, time zone and daylight saving changes, and RadioWave sends none of them over the internet. A one-time reminder that could not be shown is marked as missed. If you allowed “Alarms & reminders” for the radio alarm they come on time; otherwise Android may deliver them a little late, and the app says so.
- Listening statistics (Settings → Privacy & data, or “Statistics” next to “Recently played” on Home; off by default): how long you listened this week, month, year and in total, your top stations, the songs and artists you heard most, and your listening time per weekday. Only time with sound counts, also in the background, in Android Auto and with the radio alarm; podcasts and casting are not included. RadioWave never sends it anywhere, and it is not part of the favourites backup. “Share summary” creates a text only when you tap it, turning it off stops counting at once, and “Delete all” removes everything. After about 13 months songs are deleted and listening times are merged per month and weekday.
- Bookmark button to save the current song without opening the app: in the media notification, on the lock screen and in Android Auto. Filled when the song is already saved; another tap removes it. Only shown for a real song, not for podcasts or a bare station name; previous, play and next keep their places. You can turn it off for the notification (Settings → Appearance & controls, “Save song” button); Android Auto always shows it together with previous and next, and while a car is connected so does the notification.
- Choose your music app for the song search (Settings → Appearance & controls): Spotify (default, as before), YouTube Music, Deezer, Apple Music or Amazon Music. The button in the player and next to saved and recently played songs opens the search there; nothing is sent before you tap.
- Saved songs: save the list as a CSV file for transfer services like TuneMyMusic or Soundiiz, or share it as text. The file is written on the device to the place you pick.
- The favorites backup now includes your saved songs. Importing adds them to the ones you have; older backups and older app versions keep working with each other's files.
- Voluntary crash reports: if RadioWave closed unexpectedly, it asks at the next start whether you want to send a report (at most once a day, never in Android Auto or during an alarm). “View report” shows exactly what would be sent: phone model, versions, technical trace and the last steps as fixed words, but no stations, searches or addresses. Nothing is sent without your tap, “Don’t send” deletes it. Settings → Privacy & data → “Ask after a crash” turns it off, and then nothing is stored.
- “Report a problem” (Settings → Advanced & troubleshooting): for something that went wrong without a crash, e.g. in the car. Sends the last steps of the app (fixed words from the past two days, at most 150) together with your phone model, versions and what you write; you can read everything first, and nothing is sent without your tap.
- Privacy policy: linked in the settings under “Privacy & data” and “About”.
- Favorites: after removing one, “Undo” brings it back to its place and folder.
- New versions: a bar on Home tells you when there is one, with “Update” and ✕ (not shown again for that version). Installed from Google Play, the update downloads in the background while the radio keeps playing and is installed when you tap “Restart now”; the APK from GitHub opens the release page in your browser and looks for a new release at most once a day. No notification, no pop-up. Turn it off under Settings → About & support, “Tell me about new versions”.
- “New in this version”: a short overview once after an update, and anytime under Settings → About & support, “What's new?”.

### Changed
- Song covers: found more often. The search looks in the catalogue of your country first (taken from the language settings) and then in the US one, and several artists (“A x B”) or mix names no longer hide a song.
- The APK on GitHub is the GitHub edition of the app again (since 1.0.2 it was the Play edition). It has the same signature and installs over the existing one.
- Search with the locally stored directory: genre and country now cover the whole directory instead of a random part of it, popular stations and those of your country come first, and a cut off list says so (“Over 200 stations”).
- Search: sorting by country uses the country names in the app language.
- Popular stations, genre and country lists, similar stations and Android Auto leave out stations that call themselves erotic or 18+. Searching for them by name still finds them.
- Home, favourites and car mode show country names in the app language as well, and no “UNKNOWN” where the directory does not know the format.
- Search: rebuilt so that nothing jumps while you type. The search field stays at the top with the keyboard open, the previous results stay until new ones arrive, and compact lines show more stations above the keyboard with the matching part of the name marked.
- Search: better order and more hits. The name decides first (same name, beginning of the name, beginning of a word, part of it, similar spelling), popularity and country only after that. “hard base”, “hardbase fm”, the typo “harbase” and “eins live” find their stations, and a genre or country (“Hardstyle”, “Austria”) also finds stations that don't have it in their name.
- Search: stations hidden because they have no secure connection are now mentioned with their number, and the number of results matches the list.
- The “Search” app shortcut and the search card on the home screen open the keyboard right away.
- “Similar stations” in the player is now a button that opens a list; the player looks nothing up before you tap it. Suggestions are ranked by shared genres (meaningless tags such as “radio” or “music” are ignored), then language, country and popularity; other entries of the same station are left out, and your setting for insecure streams applies. With the offline directory enabled the list comes from the device. You can add suggestions to your favourites right in the list; own stations without a genre get an explanation instead of an empty space. Country names appear in the app language.
- “Because you're listening to …” on Home keeps its suggestions for half an hour instead of asking the station directory at every station change.
- Saved songs: up to 2,000 instead of 100. When the list is full, RadioWave tells you and does not save the new song; before, the oldest one was dropped silently.
- Player: the playback buttons stay completely visible in landscape and with large text; the rest scrolls. “Share” and “Add to home screen” moved to the ⋮ menu.
- Podcast charts and search: the country comes only from the region in your system language settings, no longer from the mobile network or SIM.
- Clearer messages instead of technical ones when a station or the home screen can't be loaded, and consistent words throughout the app.

### Fixed
- Android Auto: while the connection is lost, the car shows “connecting” instead of an error or nothing between two attempts.
- Dead zones: when the internet is back but the first attempt hangs, the radio tries again after 10 instead of 20 seconds.
- App closed by Android (“did not then call Service.startForeground()”): starting a station and pausing, stopping or switching right away, an unusable stream address or a phone call at that moment could make Android close the app seconds later. The same applied to “Play” in the notification up to Android 12 when playback was refused.
- Dead zones: after a longer one the radio now really goes on by itself. It stopped for good after about two minutes when every connection attempt failed at once (tunnel, router restart, airplane mode); now it keeps trying every 15 seconds for about 10 minutes and at once when the network is back, and the player says so. Not if you paused or stopped it, another app plays, or “Wi-Fi only” forbids it; after that time only you start it again.
- Dead zones: the network was no longer watched after a pause or stop followed by another station, so reconnecting was slower and “Wi-Fi only” could react late.
- Android Auto, steering wheel and headset keys: “next”, “previous” or a station ending its stream could play one station under the name of another. What you hear and what is shown now always match.
- Radio alarm: it now also rings when the radio is on but silent (muted, volume at zero) or just reconnecting, and on the phone instead of a television or speaker still connected by Cast (that Cast session is ended).
- Radio alarm on Android 17: with the app closed and the screen locked, Android refused the station and only the alarm tone rang. The station now plays as an alarm sound there, at the phone's alarm volume instead of the media volume, until you pause it or open the app. Older Android versions work as before.
- Radio alarm: the message above the alarm tone gives the real reason; “could not be reached” only appears when that is true. A volume the alarm had set comes back even if Android ended the app during the alarm.
- Widget, tile, shortcuts and “Listen now” of a reminder say so when a station can't be started, instead of doing nothing.
- Opening the app in different ways (icon, shortcut, voice search, notification) could stack several copies of it and use more and more memory; there is only one now. Turning the phone or opening the app from the recent apps no longer repeats a shortcut or voice request.
- Phone calls: a station chosen during a call now really plays after you hang up. Before, the previous one went on under the name of the new one.
- After a phone call or a pause of 10 seconds or more the radio goes on live. Before, it first played the seconds from before and jumped to live later.
- Player: the Cast button was black on the dark player when the phone uses light mode.
- Station logos and podcast covers are loaded at the size they are shown, which saves a lot of memory in lists.
- A damaged settings file no longer keeps the app from starting: settings start over with their defaults. Damaged saved songs or reminders are reported in the app instead of vanishing silently.
- Quality setting and fallback streams: of two different stations with the same name in one country (“KISS FM”), the app could play the other one. It now only switches between streams that provably belong to the same station, and otherwise keeps the stored one.
- Search: typing no longer flashes “Station directory is currently unreachable” although the directory works; an interrupted search counted as a failure.
- Backups: exporting favorites or the podcast list over an existing, longer file could leave its old end in the file and make the backup unreadable.
- Saved songs: a list that can no longer be read can be deleted, after which saving works again.
- Podcast downloads: a download queued right after the app started could lose its partial file to the cleanup of the download folder that runs at start.
- Light theme: unreadable white text in the sleep timer, the empty Favorites tab and other places.
- Introduction: usable in landscape and with large text, and the back key works.
- Accessibility: the heart on favorite cards has a description, and the Cast button is large enough to hit.
- Own stations: deleting one that was no longer a favorite put it back into the favorites.
- Tapping two stations quickly after each other could end up playing the first one. The last tap wins now, and stopping also calls off a start that is still being prepared.
- Backup: own stations are included even when they are not favorites, and come back as own stations. Older backups restore those that were favorites.
- Playlist import: a stream that is already a favorite is no longer added a second time.
- The warning about a missed radio alarm and the “tap to play” notice of Bluetooth autoplay no longer replace each other.
- Cast: if the receiver can't play the station, a radio you had paused stays paused on the phone.
- Podcasts: episodes shorter than 30 seconds no longer count as played right away.

## [1.0.24] - 2026-12-21

1.0.23 was rejected for Android Auto and never reached users; its changes ship in 1.0.24.

### Added
- Song titles from HLS and Ogg streams: besides Shoutcast/Icecast (ICY) titles, the player now reads ID3 titles of HLS streams (title/artist frames, also packed as `title="…",artist="…"`), the title of HLS playlist lines when a stream sends nothing else, and the TITLE/ARTIST comments of Ogg Vorbis/Opus and FLAC streams. They go through the same steady-title handling, song history, Spotify button, cover lookup and “until the end of the track” sleep timer as ICY titles.
- Adaptive buffer: a station whose buffer runs empty at least twice within 10 minutes while playing starts with the large buffer from its next start on, remembered on the device for three days. Stalls right after a network change or a resume do not count, and Android Auto and the thermal mode keep their small buffer. A larger buffer chosen in the settings always applies.
- Silent streams: if a station plays but delivers only digital silence for about 18 seconds, the player switches to another stream of the station or reconnects, once per playback; if it is silent again, the player shows a hint instead. Not while paused, muted or lowered for navigation. The app also remembers on the device how often each stream started or failed and prefers the more reliable stream when a station has several; a stream that failed gets a new chance after a day. Nothing of this leaves the device.
- Radio alarm on the lock screen: when the alarm rings with the screen off or locked, a full-screen alarm shows the time, the station and big “Snooze” and “Off” buttons (it does not unlock the phone). Tapping the alarm notification opens it as well. On Android 14 and later this needs the “Full-screen notifications” access; without it the alarm rings as before as a notification.
- Missed radio alarm: if a planned alarm did not ring (Android stopped the app in the background, the “Alarms & reminders” access was turned off, the phone was off, or it restarted at night and was not unlocked before the alarm time – Android only lets apps set their alarms again after the first unlock), RadioWave tells you the next time it starts, after a reboot or a clock change: a notification and a hint under Settings → Alarm, with a link to the setup help. The next alarm is planned again as usual. A clock set forward past the alarm time does not count as missed; opening the app right after a silent alarm no longer hides it.
- “Background & alarm” in the settings (also linked from Settings → Alarm): shows whether notifications, “Alarms & reminders”, full-screen notifications, battery optimization and background restrictions are set so the alarm and background playback work, each with a button to the matching system page. On Xiaomi, Huawei/Honor, Samsung and OnePlus phones a short tip and a link to the guide on dontkillmyapp.com (opens in the browser). RadioWave only reads these settings and changes nothing itself. Replaces the battery optimization entry under Advanced.
- “Wake over the speaker” (Settings → Alarm, off by default): the alarm station plays over the phone's speaker even with headphones or Bluetooth connected, and the normal routing returns when you pause or stop the radio, start another station, or turn the alarm off or snooze it. Most devices follow this, some send the sound to the connected device anyway. The fallback alarm tone always rings on the speaker too.
- Song titles from Pixel “Now Playing” (Settings → Privacy & data, off by default, only shown on Pixel phones with “Now Playing”): if a station sends no song title, RadioWave can show the song the Pixel recognized itself. Needs notification access, explained in a dialog before Android asks; RadioWave reads only the title of the “Now Playing” notification (song and artist), ignores every other notification unread, never stores notifications and uses no microphone itself. Titles sent by the station always win (a recognized song is only used after a minute without one, and station names or slogans don't replace it); recognized songs are marked in the player and when shared, work with the Spotify button and the sleep timer “until the end of the track”, and are treated like station titles otherwise: saved in the song history if that is on, and sent to the iTunes Search API for the cover if “Look up song covers online” is on. Works only when the Pixel hears the music through its microphone (loudspeaker or car radio, not headphones).
- Missing station logos: if a station has no logo in the directory or it does not load, RadioWave looks for one on the station's homepage (touch icon, site icon or preview image, otherwise `/favicon.ico`). Only when a station is shown, at most once per station every 30 days (3 days if nothing was found), never on mobile data when playback is Wi-Fi only, and only public internet addresses are contacted. The station's web server sees your IP address; turn it off under Settings → Privacy & data (“Find missing station logos on the station website”).
- Home-screen shortcuts for stations: “Add to home screen” in a favourite's ⋮ menu and in the player puts the station with its logo on the home screen; a tap starts it right away without opening the app. Long-pressing the app icon also offers the last four stations you played. Playback follows the usual rules (Wi-Fi-only setting, stream quality).
- Quick-settings tile “RadioWave”: shows the current or last station, starts it with one tap and pauses it with the next. Add it via the edit button of the quick settings.
- Bluetooth autoplay (Settings → Car & devices, off by default): choose paired headphones, speakers or car radios that start the last station (or a chosen favourite) when they connect. Connections that drop within a few seconds are ignored, nothing starts during a call, while other audio plays or with Android Auto (it has its own setting), and the same device starts the radio at most once every two minutes. Needs the “Nearby devices” permission, which is only requested when you turn it on. Android 12 and later may refuse to start playback in the background; then a notification appears instead and a tap starts the radio.
- Podcasts: “Discover” in the Podcasts tab, also before you search or follow anything: the top podcasts of your country from Apple's public charts, with category chips (News, Comedy, Society & Culture, Science, Sports, True Crime, History, Education, Kids & Family, Business, Technology, Music, Health & Fitness and more). Apple receives only the country (system region, else the mobile network's country) and the category. Charts are kept on the device for 12 hours; if loading fails, the older list is shown.
- Podcast preview: a show from the charts, the suggestions or the search opens as a preview first (cover, description, latest episodes) instead of being followed right away; the feed is held in memory only. “Follow” stores exactly that copy without loading it again. For chart entries the feed address is looked up at Apple only when the preview opens.
- Podcasts: “Suggested for you” once you follow podcasts: shows the makers of your podcasts recommend in their feeds (Podcasting 2.0 podroll, “Because you follow …”) and popular shows from the categories most of your podcasts belong to, without the ones you already follow. Worked out on the device; your podcast list is never sent. Loaded only when the section comes on screen; recommended feeds load only on Wi-Fi, over https to public addresses, at most 4 at a time and once a week. New setting “Podcast suggestions” (Settings → Privacy & data, on by default) turns this off.

### Changed
- Radio alarm: the fallback alarm tone falls silent during a phone call and rings again afterwards (for up to 30 minutes after it started); the alarm screen no longer appears when the alarm fires during a call; an alarm that fires right after it was switched off ends at once. Only real phone calls count, not voice or video calls in messenger apps.
- Radio alarm: if the alarm station stops playing within the first five minutes (lost connection) and is not back after 30 seconds, the fallback alarm tone rings after all. During these minutes the alarm keeps running as a foreground service with “Snooze” and “Off”.
- Podcasts followed before this update: their next refresh on Wi-Fi loads each feed once in full (without ETag/Last-Modified) to read its categories and recommendations; on mobile data refreshes stay conditional.
- Podcast search: tapping a result opens the preview; only the “Follow” button follows. The search now uses the system region as store country, not the app language.
- “Autoplay on Android Auto connect” is now off by default (Android Auto quality guidelines: no playback without an action by the driver). If you turned it on yourself, it stays on.
- A “play” sent automatically by Android Auto or the car right after connecting (within 15 seconds) no longer resumes the last station or episode unless “Autoplay on Android Auto connect” is on. Pressing play yourself still resumes as before.

### Fixed
- Android Auto showed "content could not be loaded" since 1.0.23: after the Media3 update the car (and the Assistant, Bluetooth and the media notification) was connected without permission to browse or control playback. All allowed controllers get full access again.
- Android Auto: browsing and search never fail anymore; if a list can't be loaded in time (no or slow connection on a first start) the car shows "Couldn't load — check connection" after at most 9 seconds instead of an error screen.
- Android Auto root: at most four folders (Favourites, Quick Access, Discover, and Podcasts once you follow one) and no playable entries, as Android Auto expects. “Continue” and “Surprise me” are now at the top of Quick Access; Discover holds the genres and the top stations.
- Voice command "play RadioWave" without a station name and with nothing played yet starts the most popular station instead of reporting that nothing can be resumed.

### Security
- Podcast feeds and OPML files with a DTD internal subset (`<!DOCTYPE … [ … ]>`) or an entity declaration before the root element are rejected, however long the prolog is. A DOCTYPE with only a PUBLIC/SYSTEM identifier (old RSS 0.91 feeds) still works; external DTDs are never loaded.

## [1.0.23] - 2026-12-21

1.0.22 was never published; its changes ship in 1.0.23 together with 1.0.21, which did not reach users before it was replaced.

### Added
- “Recently played” in the player: the songs the current station played while you listened, with time, a Spotify search button and “Save song” per entry. Stored only on the device (up to 200 songs per station, 30 days; older entries are removed automatically), never sent anywhere and not part of the favourites backup. Turn it off or clear it under Settings → Privacy & data (“Save song history”, on by default; turning it off keeps existing entries until you clear them). Only songs you actually heard are recorded, not while paused.
- Voice control: “Hey Google, play SWR3 on RadioWave” on the phone and the voice command in Android Auto now start the best match. An exact name wins wherever it is: first in your favourites, recently played and own stations, then in Radio Browser (“Deutschlandfunk” plays Deutschlandfunk even if only Deutschlandfunk Kultur is a favourite); only then similar names count, favourites first, and Radio Browser results are ranked by name, popularity and your country and language. “Prepare” requests from the Assistant only load the station; it starts on play. Spoken spellings work (“eins live” for 1LIVE, “SWR drei”, “Bayern drei”), as do umlauts, missing “Radio”/“FM” and small typos; different numbers are never mixed up (Bayern 1 is not Bayern 3). “Play radio on RadioWave” resumes the last station, a genre (“play jazz”) picks a favourite with that tag or a popular station of the genre. If nothing fits, Android Auto and the app say so instead of playing something else. Search in Android Auto also finds these spellings among your favourites and recent stations.
- “Preload neighbouring stations” (Settings → Network & storage, off by default): while a station plays on Wi-Fi, the next and previous station (favourites, or the list you are playing from in Android Auto) are prepared so skipping starts faster: their stream choice is looked up and their redirects and server addresses are resolved ahead. No audio is buffered in advance. Never on mobile data or a hotspot, not in battery saver, the app's thermal mode or when the phone is throttling, and nothing runs while paused; switching to mobile data stops it at once. The stations' servers are contacted briefly for this (they see your IP address).
- Sleep timer: the volume now fades out during the last minute instead of stopping abruptly. New options “Custom duration…” (5 to 240 minutes) and, while a timer runs, “+15 minutes”.
- Favourite folders: group your favourites into folders such as “Car”, “Work” or “Sleep”. Chips above the favourites switch between “All” and a folder; tap the selected folder to rename, move or delete it (deleting a folder keeps its stations as favourites). File a station via ⋮ → “Move to folder” or by long-pressing it; each favourite sits in one folder or none. Android Auto shows the folders under Favourites once one of them holds stations, and previous/next stays inside the folder. The favourites backup now includes folders; older backups still import, and older app versions simply ignore the folders.
- Podcasts (first version) in a new “Podcasts” tab: search Apple's public podcast directory or paste an RSS link, follow shows, see new, started and played episodes, and play them with their own player (seek bar, back 15 s / forward 30 s, speed 0.8×–2×, notification and lock-screen controls). Listening progress is saved on the device every few seconds and on pause. Starting an episode pauses the radio and starting the radio pauses the episode. Feeds are refreshed with conditional requests and follow moved feeds. Export and import your podcast list as OPML under Settings → Storage & Data. No account and no RadioWave server: feeds and episodes load directly from the podcast's host, which sees your IP address; the search sends only the search term to Apple. The “Allow mobile data” setting applies to episodes too, including play from the notification and a switch from Wi-Fi to mobile data mid-episode. The sleep timer pauses a playing episode as well.
- Podcast downloads: download an episode with the button next to it (or in the episode player) to listen without a connection; a downloaded episode always plays from the device, also when “Allow mobile data” is off. Progress shows in the list, a tap on the ring cancels, a tap on the tick deletes the file. Downloads run on Wi-Fi only unless “Podcast downloads over mobile data” is on (Settings → Storage & Data, where you also see the space used and can delete all downloads), continue after an interruption from where they stopped and need no extra permission. Optional per podcast (⋮ → “Download newest episode automatically”, off by default): a refresh that finds a new episode downloads the newest one. Files stay private to the app; unfollowing a podcast deletes its downloads.
- Podcasts in Android Auto: a “Podcasts” folder (shown once you follow a podcast) with “Continue listening” and your podcasts with their newest episodes. Episodes play with the podcast player — from the downloaded file if there is one, at the saved position — with back 15 s / forward 30 s buttons; the steering-wheel next/previous buttons skip the same way. An episode playing on the phone shows up in the car (also when the car connects while it plays), starting a station pauses the episode and switches back to the radio, and a finished episode hands back to the radio. If an episode can't play (for example Wi-Fi only), the car says why. “Continue” at the top and autoplay on connect continue the episode if a podcast was the last thing you played.
- Podcast chapters: the episode player lists the chapters of an episode (Podlove Simple Chapters from the feed, or a Podcasting 2.0 chapters file), shows the current one under the title and jumps to a chapter when you tap it. A chapters file is only loaded when you open the episode, only over https and up to 512 KB.
- Resume with media buttons: pressing play on headphones or a Bluetooth device (car radio, speaker), or on the system's media card, continues what played last even after a reboot or when Android has closed the app: the last station, or — if a podcast played last — the last episode at its saved position (unless it was finished or removed). If there is no last station, the first favourite or recent station is used. The station starts through the normal playback path, so the Wi-Fi-only setting applies. Can be turned off under Settings → Car & devices (“Resume with media buttons”); never starts during a phone call. Some car radios send play when they connect; if RadioWave then starts on its own, turn the setting off.
- Radio alarm: wake up with a favourite or the last played station at a set time, once or on chosen weekdays (Settings → Alarm). Starts quietly and gets louder over 30 seconds (can be turned off) at its own media volume (see below); a muted alarm volume is raised to a minimum for the fallback tone. If the station can't be reached (no network, Wi-Fi-only setting on mobile data, stream offline) the system alarm tone rings instead, with a stop button. Uses the Android “Alarms & reminders” access, shows as the next alarm in the status bar and survives reboots and clock changes.
- Radio alarm: “Snooze (N min)” and “Off” in the alarm notification, both while the station plays (for the first 10 minutes) and with the fallback alarm tone. Snooze stops the radio or tone and rings again after 5, 9 (default), 10 or 15 minutes (Settings → Alarm) as a one-time alarm next to the regular one, which stays unchanged. While snoozing, “Snoozing until …” stays in the notifications (it can't be swiped away, so the snooze can always be cancelled) with an “Off” button; a pending snooze survives a reboot. Turning the alarm off in the settings ends a pending snooze. Swiping the notification away while the station plays keeps the radio playing. The alarm only runs as a foreground service while the station starts or the tone rings.
- Radio alarm volume (Settings → Alarm, default 50 %): the alarm sets the media volume to this level, the gentle fade-in still works on top. When the alarm ends (“Off”, swiped away, after 10 minutes, radio stopped, snooze cancelled) your previous media volume comes back, unless you changed it yourself in the meantime.
- Sleep timer “Until the end of the track”: stops the radio at the next title change with a short fade-out, at the latest after 20 minutes. Only offered while the station sends titles; it ends when the radio is stopped and never pauses a podcast.
- Podcast player: sleep timer with 15/30/60/90 minutes or, while an episode plays, “Until the end of the episode”, which pauses when the episode ends (pausing the episode cancels it). It is the same timer as in the radio player; the radio alarm ends any sleep timer when it rings.

### Fixed
- Song titles no longer flicker on stations that re-send the same title with small differences (case, spaces, typos), briefly send an empty title, or interrupt the song with a slogan or ad text: slogans and ads are held for five seconds, an empty title or the bare station name clears the song only after 45 seconds, and both are dropped if the song continues; a real song change (also to another song of the same artist) still shows at once. The notification, lock screen and Android Auto show the same steady title.
- A station title without “Artist - Title” separator no longer appears as both artist and title, and no longer keeps the previous song's artist. “Artist / Title”, “Artist ~ Title” and “Artist — Title” are recognized as well.

## [1.0.21] - 2026-12-19

### Added
- Home-screen widget with your favourites (in app order) as a list or, on wide widgets, as logo tiles: tap a station to play it, play/pause and the current station on top. Resizable, follows light/dark mode and the app's dynamic-colours setting; logos come only from the app's image cache (no extra downloads), otherwise initials. Playback starts through the playback service directly from the tap, so it works under Android 17's background-audio rules, and the Wi-Fi-only setting applies just like in the app.
- “Spotify” button in the player and next to saved songs: opens a Spotify search for the current artist and title (Spotify app if installed, otherwise the browser). Only shown for a real song, and nothing is sent before you tap it.

### Changed
- Automatic quality on mobile data now defaults to medium (about 128 kbps) instead of low (64 kbps), also in Android Auto and the car mode; medium no longer drops to 96 kbps in the car. A quality you picked yourself is kept. The Wi-Fi and mobile quality settings show the estimated MB per hour.
- Radio Browser server failover is much faster: a server that accepts the connection but doesn't answer is left after a few seconds instead of the full timeout.
- Updated libraries (image loading with Coil 3, networking with OkHttp 5 and Retrofit 3, Jetpack Compose, Hilt, Kotlin tooling).

### Fixed
- Play from the notification, media buttons, steering wheel or Android Auto requests audio focus again after another app took it permanently; if Android refuses focus (possible from the background on Android 17), playback pauses with a message instead of appearing to play silently.
- Audio spectrum: treble (hi-hats, cymbals) no longer folds into the displayed bands, and tones between two band centres are shown instead of missing.
- Equalizer: when switching to Bluetooth during playback the effect is removed within about a second; the output check no longer keeps running after the player was rebuilt.
- Car mode decides between wide and narrow layout by its window size (split screen).
- Dead zones (tunnels, rural areas, switching between Wi-Fi and mobile data): the stream reconnects as soon as the network is back, even when Android never reported it as lost, instead of giving up after a few tries. A stream that stalls is noticed after about 12 seconds instead of up to a minute; RadioWave then keeps retrying every 15 seconds for up to 10 minutes.
- A pause from the notification, a Bluetooth button, the steering wheel or Android Auto is respected by the automatic reconnect: the radio no longer starts by itself when the network comes back.
- The CPU stays awake for reconnecting at most about 11 minutes per dead zone (saves battery on long trips with many dead zones).
- Tapping the home-screen widget after the app data was cleared no longer crashes the app.

## [1.0.20] - 2026-11-01

### Added
- New design: new logo, header artwork, genre images, reworked colours and typography; light, dark and system theme.
- Car mode: big station buttons, high contrast, screen stays on — for head units and phone mounts without Android Auto.
- Audio spectrum in the player, computed from the decoded audio (no microphone), only while visible; off in Cast and thermal mode.
- Customisable home screen: pick genres, sort favourites, “Continue listening” card, search across stations and genres.
- Saved songs: keep up to 100 songs locally, copy or delete them.
- Settings in categories with a search and an “Advanced & troubleshooting” section.
- Separate auto quality for Wi-Fi and mobile data, Wi-Fi-only playback, Android Auto autoplay, online cover lookup can be switched off.
- Stream failover: if a stream address fails, another known stream of the same station is tried (never a scheme downgrade, never a higher bitrate).
- Equalizer is bypassed on Bluetooth headphones.

### Fixed
- Recovery after a failover no longer restarts the broken stream and kills the fallback stream.
- Play from the steering wheel, Android Auto, notification or a Bluetooth button after an error re-enables automatic reconnects.
- Without a fallback stream, transient errors reconnect with backoff (up to 10 attempts) again instead of giving up after 2.
- Container/decoder glitches of a stream that already played are no longer treated as permanent.
- Play button in the error state restarts on the first tap.
- Navigation prompts never pause the stream (it used to fall behind live); the option now mutes instead of ducking.

## [1.0.18 – 1.0.19] - 2026-10-17

### Added
- For car head units (suggested by a user): optional auto-play of the last station when the app opens, optional "reopen the last view" (last tab and fullscreen player), and a larger mini-player with a 64 dp play/pause button in landscape.
- Privacy settings to turn off play reports to Radio Browser and online cover lookup; the README now lists every outbound connection.
- Similar stations in the fullscreen player, a LIVE status line ("connected for …", reconnecting, Wi-Fi only) instead of a fixed progress bar, and a compact favorites grid on Home.
- Radio Browser API server failover, a persisted top list for offline use, and pull-to-refresh that really reloads.

### Fixed
- Dead streams were reported through Radio Browser's vote endpoint and so received an upvote; the report is gone.
- Cast only takes over after the receiver confirmed the load; on failure the phone keeps playing.
- Failed cover lookups are no longer cached forever, and a cover is only used when the artist matches.
- Station names no longer break mid-word.
- Stability pass after the 2026-09 audit: sleep timer thread safety (also stops Cast), mobile-data policy enforced on resume/restart/network change, CI runs all core unit tests, faster station start without waiting for the directory, consistent offline-directory lifecycle, fuzzy search off the main thread, one shared validation (http(s) + host, 2 MB / 5,000-entry limits, content-policy blocklist) for manual add, playlist and favorites import, and settings pre-loaded off the main thread at cold start.

## [1.0.17] - 2026-07-21

### Added
- Song cover art in the media notification and on the Android Auto player screen — looked up per song (debounced, cached including negative results), always falling back to the station logo so artwork is never blank.
- Android Auto player shows the station name as a third line while a song title/artist is displayed, so you always know which station is playing.
- Live ICY song metadata (artist/title from the stream) now reaches Android Auto and the notification, not just the in-app player.
- Optional local mirror of the full station directory (~50k stations, opt-in): Settings > Data toggle with sync interval (daily/weekly/manual) and Wi-Fi-only option, plus an onboarding step for new installs. With the mirror, search and browse work across the entire directory — even offline or during a directory outage.
- Typo-tolerant search: "texhnobase" now finds "TechnoBase" — a local fuzzy index (diacritic-insensitive, bounded edit distance) is merged with the regular directory search.
- Browse lists (top stations, by country, by genre) are cached with a 30-minute TTL — tab-hopping no longer refetches over the network every time.
- When the station directory is unreachable, search and browse now fall back to locally cached results and show a "directory currently unreachable" banner instead of appearing empty; the search screen hints at the local-mirror option.

### Fixed
- **Android Auto:** playback no longer keeps running on the phone after leaving the car with wireless Android Auto — the app now uses the OS-level `CarConnection` projection signal as the authoritative disconnect source instead of inferring it from connection churn.
- Swiping the app away from Recents now stops playback and the notification (an active Android Auto session is deliberately unaffected, so clearing Recents while driving doesn't silence the car).
- Failed directory searches are no longer cached as empty results for the cache TTL.
- Explicit sort order in Browse is honoured again instead of being overridden by the default ranking.
- Media session is rebound after internal player recreation (quality change, etc.) — fixes stale notification/Auto controls.
- Sleep-timer countdown in Settings ticks correctly again.
- Station artwork URLs are scheme-validated (`http`/`https`) at every image sink, now including fetched song covers.
- Cover-art memory cache is bounded (LRU) instead of growing for the session's lifetime.
- Station pool for prev/next navigation could be loaded twice concurrently on first use.
- Transient stream failures retry up to 3 times before surfacing an error.

### Removed
- Stations operated by organizations designated as terrorist (e.g. under the US SDGT program) are now excluded from all directory surfaces — search, browse, similar stations, and the local mirror — and purged from local caches. The underlying community directory (Radio Browser) is open and unmoderated; this filter enforces the Google Play Violent Extremism policy and sanctions compliance.

### Changed
- Dependency updates: Hilt 2.60, Compose BOM 2026.06.00.

## [1.0.16] - 2026-07-09

### Added
- Free EQ presets (Flat, Bass Boost, Treble Boost, Vocal) in Settings > Sound — several competing radio apps paywall EQ, offering it free reinforces RadioWave's ad-free identity.
- Android Auto browse root now shows a "Continue: <station>" tile (when there's a last-played station and nothing is currently playing) and a "Surprise me: <station>" tile (a random pick from Favorites + Recents).
- Android Auto's Top Stations/Genres browsing now distinguishes "couldn't load — check connection" from "genuinely empty" instead of showing the same message for both — clearer on flaky cellular in a moving car.
- Favorites export/import (JSON) in Settings > Storage & Data — a self-service backup independent of any future app-side bug, additive/merge on import rather than destructive.
- Import custom stations in bulk from an M3U/M3U8 or PLS playlist file, from Settings > Storage & Data.
- Station cards now show a 🔥 popularity badge from Radio Browser's public click-count on notably popular stations — aggregate public data, not user tracking.
- Live data-usage estimate ("≈ N MB per hour") shown under the default-quality picker in Settings.

### Fixed
- **Data:** Favorites/recents that predated the v1->v2 or v2->v3 database migration had silently lost their name and stream URL (defaulted to `''` instead of being backfilled) — a new migration repairs what it can from the stations cache and removes entries it can't.
- **Security:** Station artwork (`favicon`) is now validated to `http`/`https` before being handed to the media notification, Android Auto, Chromecast, or the image loader — it comes from the same community-editable API field as the stream URL, which already had this guard.
- **Favorites:** Toggling a favorite is now atomic — rapid double-taps (or Android Auto and the phone UI toggling at nearly the same moment) could previously both read the same pre-toggle state and invert the second tap's intent.
- Cover art lookups with no result were being re-fetched from the iTunes API on every play instead of staying cached as a negative result.
- Favorites list items were missing their `addedAt` timestamp in the domain model (silently defaulted to "now" on every load).
- Fullscreen player (portrait) showed the pulsing LIVE indicator at the same time as an active error banner.
- Sleep timer no longer loses track of itself if the app is swiped away from Recents while still streaming — timer state now lives alongside playback itself instead of in Activity UI state.
- Retry button on the player error banner now has a short cooldown instead of firing overlapping playback attempts on repeated taps.
- Touch targets in the fullscreen player header/controls, mini player, and Browse grid's favorite toggle raised to the 48dp accessibility minimum (Favorites list already had this).
- **Android Auto:** fixed a recurring bug (reported multiple times) where playback kept going on the phone speaker after leaving the car — a disconnect-triggered pause could be undone by a reconnect blip during the car's teardown/ignition-off sequence, since the resume-cooldown guard that was supposed to prevent this was already naturally stale by the time of any real disconnect and provided no actual protection. See `docs/audit-2026-07-09.md` for the full root-cause trace and a documented remaining tradeoff.
- Favorites screen's "My Stations" header cramped a title and two pill buttons into one row, breaking on narrower screens/larger font scaling — playlist import moved to Settings instead of living there.

### Security
- GitHub Actions in all three workflows pinned to commit SHAs instead of floating version tags.
- Fixed a shell-injection path in the manual build workflow's `gradle_task` input.

## [1.0.5] - 2026-05-10

### Added
- Player error banner with retry button — playback errors (network, broken stream, etc.) are now visible in the fullscreen player instead of showing an endless spinner.
- Custom station URL validation — `Add station` dialog now validates `http(s)://` schemes live with inline error feedback.
- `Retry` button in Favorites is now functional (was a dead handler before).
- Accessibility labels on all fullscreen player controls (favorite, skip-previous, mute, shuffle).

### Fixed
- **Security:** Android Auto service now rejects connections from non-trusted controller packages. URI schemes other than `http`/`https` are blocked end-to-end to prevent injection of local files via `MediaItem`.
- **Crash:** Stations with invalid stream URIs no longer crash the app — surface a `StreamBroken` error in the player instead.
- **Android Auto:** Auto-resume on car connect no longer triggers if a phone call is active (or ringing).
- **Android Auto:** Station switching no longer reverts after a few seconds — replaced serialising mutex with cancellation-token pattern so the newest user intent always wins.
- **Android Auto:** Slow stream start / endless buffering on car cellular fixed — verification heuristic now tolerates `STATE_BUFFERING`/`STATE_READY` instead of restarting playback after 1.8 s. Removed double `prepare()` race between `playStation` and `applyAutoQueue`.
- **Memory:** WakeLock could leak after `release()` if a Player.Listener callback fired post-cancel — `isReleased` flag now guards re-acquisition.
- **Memory:** `PlaybackForegroundService` now calls `startForeground()` before action handling — prevents `ForegroundServiceDidNotStartInTimeException` on Android 12+ after process kill.
- **Memory:** `CastManager.release()` added for clean teardown of session listeners on app shutdown.
- **Memory:** `Player.Listener` is now stored as a field and removed before `ExoPlayer.release()`.
- **UX:** LIVE indicator no longer shown during a player error.
- **UX:** Touch targets in Favorites cards extended to 48 dp via `minimumInteractiveComponentSize()` (visual size unchanged).
- **UX:** Notification permission is now requested only after onboarding completes — no more overlap with the welcome flow.
- **UX:** Language change no longer recreates the activity — `setApplicationLocales` is sufficient. Preserves scroll position, fullscreen player state, etc.
- **UX:** Favorites cards have consistent height again (was inconsistent due to a landscape fix that allowed cards to grow with content).
- **UX:** Empty start card now navigates to top stations instead of a literal "popular" search.
- Removed unused `CHANGE_WIFI_MULTICAST_STATE` permission.
- `LocalIssueReporter` crash handler no longer re-throws — uses `Process.killProcess` fallback to avoid ANR loops.
- Stream URLs are now scrubbed from crash reports before sharing.

### Improved
- **Performance:** Levenshtein-heavy ranking in `HomeViewModel` now runs on `Dispatchers.Default` — keeps the main thread responsive during search/country filtering.
- **Performance:** Carousel scroll transformation moved into `graphicsLayer` block — eliminates per-frame recompositions of the home favorites carousel.
- **Performance:** N+1 DAO query pattern in recent stations replaced with a single `combine()` against the custom stations flow.
- **Performance:** `FavoriteDao.getMaxSortOrder()` added — `toggleFavorite` no longer loads the full favorites list to compute the next sort index.
- **Performance:** `searchStations` DAO converted from `Flow` to `suspend` (only used via `.first()`) — eliminates Room subscription churn on every keystroke.
- **Performance:** `favoriteStationIds` derived directly from the favorites repository instead of from `uiState` — unrelated UI state changes no longer trigger `HashSet` rebuilds.
- **Performance:** ICY metadata regex compiled once (hoisted to companion object) instead of per metadata frame.
- **Performance:** Player settings (`thermalMode`, `timeshiftGuard`) cached with `OnSharedPreferenceChangeListener` instead of reading SharedPreferences on every metadata frame.
- **Performance:** Tags and countries cached in memory with 6-hour TTL.
- **Performance:** Pull-to-refresh debounced to 5-second minimum interval.
- API failures are now logged via `Log.w` instead of silently swallowed.
- `registerClick` / `reportBrokenStream` are now actually called — radio-browser community rankings reflect actual usage.
- Custom stream titles use the typed `IcyInfo.title` field as primary source; fragile `toString()` fallback only as last resort.

## [1.0.4] - 2026-05-01

### Added
- Fullscreen player now adapts to landscape orientation: artwork on the left, controls and metadata on the right.
- Pull-to-refresh in Home and Browse — pull down to reload content at any time.
- Skeleton loader with shimmer animation replaces the plain spinner while Home, Browse, and Favorites load for the first time.
- Onboarding redesigned as a fullscreen experience with per-step icons, ambient glow background, page-dot indicator, and animated transitions.

### Fixed
- Android Auto buffer profile was incorrectly overridden by the timeshift guard, causing the automotive low-load mode to have no effect. The automotive mode now correctly takes priority, reducing CPU load and battery drain during car sessions.
- Browse and Favorites grid now uses adaptive column counts instead of a fixed three-column layout, preventing overcrowded or cut-off grids in landscape orientation.

### Improved
- Empty states for Home, Browse, and Favorites redesigned with icons, glow effects, and contextual call-to-action elements.
- Accessibility: favorite toggle, filter expand/collapse, and play/pause buttons across Browse and Favorites now include descriptive labels for screen readers.
- Wi-Fi lock type downgraded from `WIFI_MODE_FULL_HIGH_PERF` to `WIFI_MODE_FULL` — sufficient for audio streaming, lower power draw.
- Onboarding no longer mentions the GitHub updater, which was removed in a previous update.
- `contentType` hints added to all lazy list and grid items for better Compose scroll performance.
- Favorites card minimum height is now flexible instead of fixed, preventing content clipping on narrow columns in landscape.
- Onboarding layout constrained to a maximum width of 520 dp and centered on wide tablet screens.

### Removed
- GitHub release checker and What's New dialog removed. RadioWave is now distributed exclusively via Google Play; updates are handled by the Play Store.
- GitHub release notes section removed from Settings.

### Added
- Fullscreen player now includes a direct share action for the current station.
- Fullscreen player now includes a built-in sleep timer with quick presets.
- Favorites can now be moved up or sent directly to the top for faster manual ordering.
- Chromecast / Google Cast support now exists as a first MVP with route discovery, direct casting from the player, station handover to TV, and in-app play/pause routing for active cast sessions.

### Fixed
- Playback timer now pauses correctly during buffering instead of continuing through interruptions.
- Player recovery tests were aligned with the updated reconnect/recovery tuning so CI passes again.
- Local phone playback now pauses correctly when a cast session starts or when the station is changed during active casting, preventing parallel playback on phone and TV.
- Dismissing the player while casting now ends the cast session cleanly instead of only stopping local playback state.

### Improved
- Playback recovery is more tolerant of short network interruptions with more reconnect attempts, milder backoff, faster network-return recovery, and slightly larger buffers.
- Release workflow and manual build artifacts now also preserve native debug-symbol outputs for Play Console debugging.
- Player UI now shows when playback is running on TV during an active cast session, instead of looking like ordinary local playback.
- Android Auto browse/search callbacks now avoid blocking repository and network work on the callback path.
- Android Auto previous/next navigation now prefers the active in-car queue before falling back to quick access.
- Playback only holds the WiFiLock while the active network is Wi-Fi, reducing unnecessary radio lock usage on mobile data.
- Public docs now reflect the live Google Play status instead of current beta/closed-test planning.

## [1.0.1a] - 2026-04-09

### Fixed
- Notification and lockscreen media controls now respond reliably again via MediaSession callbacks.
- Play/pause, previous, and next actions in the playback notification were repaired.
- HLS playback crash fixed by bundling the missing `media3-exoplayer-hls` module for `.m3u8` streams.

### Improved
- Android 15 edge-to-edge handling was modernized to align better with current system bar and inset behavior.

## [1.0.0-rc1] - 2026-04-03

### Added
- Restartable multi-step onboarding flow with a compact in-app product tour.
- In-app "What’s new?" dialog plus release-notes access from settings.
- Release readiness audit for the upcoming 1.0 line.

### Changed
- Public README files now point to the dedicated RadioWave website and Google Play listing instead of pinning the project overview to an older beta/hotfix line.
- Public roadmap refreshed for the current RC preparation phase.
- Branding was polished around the existing purple/white app icon, including slogan integration and a refined splash screen.

### Improved
- Android Auto quality handling is now configurable in settings.
- Android Auto metadata prioritizes bitrate more clearly where car surfaces support it.
- Browse scrolling and station-card sizing were polished further.
- Browse and favorites grids now keep more consistent card heights.
- Settings support/community area now uses cleaner inline links and stronger Ko-fi emphasis.

## [0.1.0-beta.4-HOTFIX] - 2026-03-12

### Fixed
- Release and project docs refreshed to match the current package name, workflow behavior, and distribution targets.

## [0.1.0-beta.4] - 2026-03-12

### Changed
- Android package / `applicationId` renamed from `de.radiowave` to `de.darksoon.radiowave` for Google Play compatibility.
- Documentation updated to reflect the current release workflow, package name, and Google Play distribution split.

### Improved
- GitHub Actions workflows now use `actions/checkout@v5` and opt into Node 24 ahead of the runner default switch.

## [0.1.0-beta.3-HOTFIX] - 2026-03-10

### Fixed
- Play Store distribution now excludes direct APK installation permission and GitHub sideload updater flow.

### Improved
- Release output split finalized for GitHub APK (`github`) and Play Store App Bundle (`play`).
- Session/release docs clarified the two distribution targets and their intended usage.

## [0.1.0-beta.3] - 2026-03-10

### Added
- Stable/Beta update channel toggle in settings for GitHub release checks.
- Local crash-report export flow with share action and prefilled GitHub issue handoff.

### Fixed
- Settings manual update flow now uses the same in-app APK download/install path as the main update dialog.
- In-app APK installer hardened with better package-installer fallback behavior and clearer error states.
- PR CI fixed after Gradle configuration-cache rollout by making test gating configuration-cache safe.

### Improved
- CI/release workflows now use stronger Gradle caching and configuration cache for faster repeat runs.
- Support links now point to Ko-fi in app and GitHub documentation.
- Project relicensed to GPL-3.0-or-later with SPDX headers on Kotlin sources for open-source distribution.

## [0.1.0-beta.2] - 2026-03-09

### Added
- Launcher quick actions via app-icon long press (`Search`, `Favorites`, `Player`, `Settings`).
- Runtime shortcut sync for better launcher compatibility on OEM devices.

### Fixed
- Prevented app startup crash on devices that reject dynamic manipulation of manifest-defined launcher shortcuts.

### Improved
- Playback notification polished with cleaner media controls and direct player open action.
- Notification labels/status texts localized and metadata presentation improved.
- Android Auto browse labels and empty states localized for DE/EN.
- Android Auto `Quick Access` now combines favorites and recents instead of mirroring favorites only.
- Android Auto search ranking improved with combined local/remote results and broader token/country/tag matching.
- Android Auto player controls now expose working previous/next navigation for queue-capable in-car playback.
- Manual signed release workflow now sources app version metadata from `gradle.properties`.

## [0.1.0-beta.1] - 2026-03-05

### Highlights
- First public **beta baseline** after alpha phase hardening.
- Full **GitHub in-app auto-update flow** (check, notes, download with progress, installer handoff).
- Android Auto playback path stabilized further for real in-car scenarios.
- App language stack stabilized with DE/EN resources and in-app language selection.
- Search responsiveness improved with local cache-first behavior and lighter logo rendering.

### Added
- **Auto-Update System (GitHub Releases)**:
  - In-app update check against GitHub releases.
  - Release-notes dialog before update.
  - APK download + installer handoff from app.
  - Live download progress (MB, %, progress bar).
  - Dedicated `Updates` settings area:
    - Popup on/off
    - Automatic check on/off
    - Manual update check
    - Installed vs latest release status
- First-run onboarding/info dialog with setup hints (Android Auto, battery, updates).
- Optional thermal mode (`Hitzemodus`) in settings.
- Optional short-drop timeshift guard (`Netzausfall-Puffer (MVP)`) in settings.
- Active stream quality selection wired to `Standard-Qualitaet` (`Auto/Niedrig/Mittel/Hoch`).
- Android Auto dev-mode guide integrated in-app and in docs (DE/EN).
- In-app language selector (`System`, `Deutsch`, `English`) with immediate apply.

### Fixed
- Android Auto uses one shared session player path (no split fallback path).
- Fixed Android Auto resume edge case: playback appeared active but remained silent until manual switch.
- Removed duplicate media notifications while Android Auto is connected.
- Hardened cloud backup rules by excluding SharedPreferences in `data_extraction_rules.xml`.
- Fixed startup crash after locale migration by aligning `MainActivity` (`AppCompatActivity`) with AppCompat theme base.
- Stabilized language switching behavior and startup handling.
- Fixed CI blocker in player recovery tests (timeshift-dependent watchdog expectation now deterministic).

### Improved
- Android Auto now enables low-load behavior automatically while connected.
- Android Auto playback enforces bitrate cap at `128 kbps` during car sessions.
- Timeshift guard now enforces large buffer profile and longer buffering-stall watchdog.
- Thermal mode now enforces small buffer profile and throttles metadata/artwork updates.
- Android Auto browse flow mirrors favorites in former recents slot for faster in-car access.
- Search flow now uses local DB-first emission + network refresh merge for smoother scrolling/result stability.
- Station logo rendering optimized to reduce scroll jank in browse/search grids.
- UI direction consolidated to dark-focused operation (stable readability baseline for beta).

## [0.1.0-alpha.6] - 2026-03-03

### Highlights
- First Android Auto integration via Media3 `MediaLibraryService` with Favorites/Recents browsing.
- Auto playback handoff stabilized (item mapping, URI fallback, startup retry, reconnect resume).
- Last played station persistence + optional autoplay on Android Auto connect.
- Android Auto browse/search expanded with Top Stations + Genres and improved search reliability.

### Added
- **Android Auto Media Service** (`RadioWaveAutoService`) with:
  - Root library + Favorites/Recents/Top Stations/Genres nodes.
  - Station metadata including favicon artwork for car UI.
  - Media item resolution from `mediaId`, `uri`, and request metadata fallback.
- **Auto Resume Settings**:
  - New setting: `Autoplay bei Android Auto Verbindung` (default: enabled).
  - Last station is persisted (`uuid`, `name`, `streamUrl`, `favicon`, `country`) for resume.
- **Automotive manifest setup**:
  - Car app descriptor + media service registration in app manifest.
- **Android Auto Search Flow**:
  - Media3 `onSearch` + `onGetSearchResult` wiring for car search integration.
  - Query normalization for quoted queries and robust fallback behavior.
- **Android Auto Metadata/Commands**:
  - Extended metadata composition for station rows (country/codec/bitrate when available).
  - Next/Previous media commands mapped to adjacent favorites.

### Fixed
- Auto favorite selection no longer stalls in endless loading path.
- Resolved Android Auto resume edge case where playback only worked after manually opening app on phone.
- Added retry verification for auto-start to reduce silent-start race conditions after reconnect.
- Fixed Android Auto search loading loop on cache miss by adding direct search fallback and explicit no-result item.
- CI required check issue addressed by running `build-lint-test` on `push` to `main`.
- Signed release workflow improved with explicit missing-secret errors and more robust `apksigner` lookup.

## [0.1.0-alpha.5] - 2026-03-01

### Highlights
- Nebula background image integrated as app atmosphere layer (Home, Browse, Favorites).
- Settings reworked to category navigation with dedicated detail pages.
- Home favorites carousel tuned (smaller cards, stronger center focus).
- Carousel snapping now reliably reaches first/last items.

### Added
- **iTunes Cover-Art Integration**: Album-Cover werden automatisch von der iTunes Search API geladen und im Fullscreen-Player angezeigt.
  - Dynamischer Blur-Hintergrund vom Album-Cover (80dp Blur-Effekt)
  - Großes Cover-Bild (600x600px) im Player
  - Station-Logo (16dp) wird vor dem Stationsnamen angezeigt
  - In-Memory Cache verhindert wiederholte API-Aufrufe für denselben Song
  - Fallback-Kette: iTunes Cover → Stream-Metadata Cover → Station-Logo
  - Kostenlos, kein API-Key erforderlich
- **Nebula Background Asset**: Echtes Nebula-Bild als visueller Hintergrund integriert (mit dezenten Overlays/Stars).
- **Settings Kategorien-Navigation**: Settings als Kategorie-Startseite mit separaten Detailseiten fuer bessere Uebersicht.

### Fixed
- Playback no longer keeps running after app removal from recents (`onTaskRemoved` stop path in foreground playback service).
- Removed dead/unused `RadioPlayerService` branch to avoid parallel playback architecture drift.
- Replaced destructive Room fallback with explicit migrations (`1->2`, `2->3`) and enabled schema export/versioning.
- Stabilized audio focus behavior to prevent instant stop/pause loops on play.
- Favorites-Karussell Snap-Verhalten verbessert: Center-Snap funktioniert nun robust bis zum ersten/letzten Item.
- Fixed unit test compilation errors in `PlayerControllerImplRecoveryTest`:
  - Changed `MainDispatcherRule` from `private class` to `public class` to match public property visibility.
  - Removed invalid override of final `getSystemService` method in anonymous `ContextWrapper`.
- Fixed unit test runtime error "Method getSystemService in android.content.Context not mocked":
  - Added Robolectric test framework for Android context simulation in unit tests.
  - Added `@RunWith(RobolectricTestRunner::class)` and `@Config(sdk = [34])` annotations.
  - Replaced manual `ContextWrapper` mock with `ApplicationProvider.getApplicationContext()`.

### Improved
- Network callback lifecycle now pause-aware in player control flow.
- API client timeout tuned down for faster failure feedback.
- HTTP logging interceptor now debug-only wiring.
- Home UI weiter poliert (Header reduziert, Karussell kompakter).
- Hintergrund-Rendering vereinheitlicht fuer Home/Browse/Favoriten.
- Added targeted unit tests for player recovery paths (`scheduleReconnect`, playback-lost recovery, buffering watchdog).
- Added targeted repository flow tests for favorites merge/toggle/reorder and station DTO mapping behavior.

### Dependencies
- Added Robolectric 4.14.1 for Android unit testing support.
- Added androidx.test:core 1.6.1 for `ApplicationProvider` in tests.

## [0.1.0-alpha.3] - 2026-02-25

### Added
- Extended settings architecture with dedicated `SettingsViewModel`.
- New settings options including insecure streams toggle and improved user controls.
- HTTP badge/visibility improvements in browse results.

### Fixed
- Restored HTTP stream compatibility and station visibility issues.
- Stabilized playback start and reduced idle-loop/logging overhead.
- Decoupled startup recovery from initial load for more reliable app start behavior.
- Cleanup in home collectors to reduce duplicate updates.

### Improved
- Settings screen expanded and reorganized for better UX.
- Browse/Search flow refined (quick genres + filter behavior polish).
- Security hardening updates (backup/cleartext/debug log gating).
- Public roadmap/readme updates for release transparency.

## [0.1.0-alpha.2] - 2026-02-25

### Fixed
- Stabilized background playback with dedicated `PlaybackForegroundService`.
- Improved screen-off playback behavior and lifecycle handling.
- Kept browse search state stable when toggling favorites.

### Improved
- Reworked browse UI with quick genre chips and collapsible filter section.
- Updated README/support/install documentation and release-signing workflow reliability.

## [0.1.0-alpha.1] - 2026-02-25

### Added
- Initial public alpha release setup for RadioWave.
- Manual GitHub Actions workflow for Android builds (`workflow_dispatch`).
- PR CI workflow (build/lint/test on pull requests).
- Contribution guide, issue templates, and PR template.
- Screenshot gallery and improved project documentation in README.

### Improved
- Home screen polished with clearer sections and denser card layout.
- Subtle animated/glow background for improved visual quality.
- Floating mini-player overlay with improved readability and runtime display.
- Fullscreen player enhancements (mute/unmute, random station, previous station, live progress bar).
- Better back handling: Android back closes player overlay first.

### Playback & Stability
- Increased buffering and stronger network timeout/retry handling.
- Auto-recovery on short network interruptions via network callback.
- Background playback hardening with wake lock and Wi-Fi lock.
- Playback stall watchdog with automatic recovery.
- Added dedicated playback foreground service lifecycle to keep audio stable with screen off.

### Favorites & UX
- Production-ready favorites with Room persistence.
- Clearer favorites interaction and feedback in player/search.
- Home play flow separated from favorites flow.

### Security/Infra
- Added `ACCESS_NETWORK_STATE` permission declaration in `core-player` to satisfy lint and ensure network callback safety.

[1.0.1a]: https://github.com/darksoon/RadioWave/releases/tag/v1.0.1a
[1.0.0-rc1]: https://github.com/darksoon/RadioWave/releases/tag/v1.0.0-rc1
[0.1.0-beta.1]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-beta.1
[0.1.0-beta.2]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-beta.2
[0.1.0-beta.3]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-beta.3
[0.1.0-beta.3-HOTFIX]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-beta.3-HOTFIX
[0.1.0-beta.4]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-beta.4
[0.1.0-beta.4-HOTFIX]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-beta.4-HOTFIX
[0.1.0-alpha.6]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-alpha.6
[0.1.0-alpha.5]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-alpha.5
[0.1.0-alpha.3]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-alpha.3
[0.1.0-alpha.2]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-alpha.2
[0.1.0-alpha.1]: https://github.com/darksoon/RadioWave/releases/tag/v0.1.0-alpha.1
