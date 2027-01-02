# RadioWave

[Deutsch](README.de.md) | [English](README.md)

<div align="center">

  <img src="docs/assets/banner.jpg" alt="RadioWave" width="720" />

  <a href="https://github.com/darksoon/RadioWave/actions/workflows/pr-ci.yml">
    <img src="https://github.com/darksoon/RadioWave/actions/workflows/pr-ci.yml/badge.svg?branch=main" alt="CI" />
  </a>
  <a href="https://github.com/darksoon/RadioWave/releases/latest">
    <img src="https://img.shields.io/github/v/release/darksoon/RadioWave?include_prereleases&label=release&color=4CAF50" alt="Neueste Version" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.3-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.3" />
  <a href="./LICENSE.txt">
    <img src="https://img.shields.io/badge/License-GPL--3.0--or--later-blue" alt="License GPL-3.0-or-later" />
  </a>
  <a href="https://ko-fi.com/darksoon">
    <img src="https://img.shields.io/badge/Ko--fi-Support%20the%20project-29ABE0?logo=kofi&logoColor=white" alt="Ko-fi" />
  </a>

  <h3>Die moderne, werbefreie Internet-Radio-App fuer Android.</h3>
  <p>Schnell | Privacy-first | Keine Werbe-Tracker | 45.000+ Sender</p>
  <p>Projekt-Website: <a href="https://radiowave.sven-neurath.de">radiowave.sven-neurath.de</a></p>
</div>

---

## Roadmap

Die oeffentliche Roadmap liegt in [ROADMAP.de.md](./ROADMAP.de.md).

- Fokus: Stabilitaet und Nutzerwert
- Wird laufend mit Releases und Polishing aktualisiert
- Feedback gerne ueber GitHub Issues
- RadioWave ist live auf Google Play; Beta-/Sideload-Hinweise gelten nur noch fuer GitHub-APKs und Testinstallationen

## Verfuegbarkeit

- Website: https://radiowave.sven-neurath.de
- Google Play: https://play.google.com/store/apps/details?id=de.darksoon.radiowave
- GitHub Releases: https://github.com/darksoon/RadioWave/releases/latest
- Android-Paketname / `applicationId`: `de.darksoon.radiowave`

## Highlights

**Neu in 1.0.20:** Auto-Modus mit großen Tasten fürs Armaturenbrett, Audio-Spektrum im Player, anpassbare Startseite (Genres, sortierte Favoriten, „Weiterhören“), gemerkte Titel, neu gegliederte Einstellungen mit Suche, Hell/Dunkel/System, getrennte Qualität für WLAN und Mobil, Wiedergabe nur im WLAN, Ausweich-Streams und ein neues Design.

- Kein Account noetig; Favoriten, Verlauf und Einstellungen bleiben auf dem Geraet. Der freiwillige Geraeteabgleich (standardmaessig aus) ist Ende-zu-Ende-verschluesselt
- Komplett werbefrei, keine Werbe-Tracker, keine eigenen Analysen
- 45.000+ Sender ueber Radio Browser
- Album-Cover ueber die iTunes Search API
- Launcher Quick Actions fuer `Suche`, `Favoriten`, `Player` und `Settings`
- Startbildschirm-Widget mit allen Favoriten (Liste oder Logo-Raster), Antippen startet, Play/Pause
- Android Auto mit Favoriten, Quick Access, Podcasts, Suche und Vor/Zurueck im Car-Player
- Chromecast / Google Cast mit direkter Geräteauswahl aus dem Player
- Sleep Timer und direkte Teilen-Aktion im Fullscreen-Player
- Erinnerungen an Sendungen: Benachrichtigung mit „Jetzt hören“ zur gewählten Zeit, einmalig oder wöchentlich
- Kostenlose EQ-Presets (Bass-Boost, Höhen-Boost, Stimme) — keine Paywall
- Backup/Wiederherstellung von Favoriten und gemerkten Titeln (JSON) und Sender-Bulk-Import aus M3U/PLS-Playlists
- Gesamtsicherung in einer Datei: Einstellungen, Favoriten, eigene Sender, gemerkte Titel, Podcasts mit Hoerfortschritt, Wecker und Erinnerungen; beim Wiederherstellen zusammenfuehren oder ersetzen
- Freiwillige Absturzberichte: Nachfrage nach einem Absturz, gesendet nur mit deinem Tippen; auch zum Teilen oder fuer ein GitHub-Issue

## Screenshots

Eine Tour durch das neue Design gibt es auf der [Website](https://radiowave.sven-neurath.de).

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

## Lokale Builds

```bash
# Voller Build
./gradlew build

# Lint + Tests
./gradlew lint
./gradlew test

# Debug APK installieren
./gradlew installDebug

# GitHub-Flavor-Debug-Build
./gradlew :app:assembleGithubDebug

# Play-Store-Debug-Build
./gradlew :app:assemblePlayDebug
```

### Restriktive Netzwerke / Proxy

Wenn Gradle-Downloads blockiert sind, nutze Mirror oder Proxy:

```properties
# ~/.gradle/gradle.properties
systemProp.http.proxyHost=<proxy-host>
systemProp.http.proxyPort=<proxy-port>
systemProp.https.proxyHost=<proxy-host>
systemProp.https.proxyPort=<proxy-port>
```

## Release Signing

Signierte Release-Builds laufen ueber GitHub Actions.

- Fuer GitHub / Direktdownload ist die signierte `github`-APK gedacht
- Fuer die Google-Play-Auslieferung ist das signierte `play`-App-Bundle (`.aab`) gedacht

Nur fuer lokale Experimente:

```bash
cp keystore.properties.example keystore.properties
# keystore.properties bearbeiten
```

## Installation

### Google Play

Installiere RadioWave ueber Google Play:

https://play.google.com/store/apps/details?id=de.darksoon.radiowave

### GitHub-APK

1. Oeffne die aktuelle Release-Seite:
   `https://github.com/darksoon/RadioWave/releases/latest`
2. Lade das aktuelle APK-Asset herunter.
3. Erlaube Installationen aus unbekannten Quellen, falls dein Geraet danach fragt.
4. Oeffne die APK und installiere sie.

## Player-Verbesserungen

- Funkloch und Netzwechsel: Wiederverbindung mit wachsenden Pausen (bis zu 10 Versuche); fällt eine Stream-Adresse aus, wechselt die App auf eine andere desselben Senders, nie unsicherer und nie mit höherer Bitrate
- Navigationsansagen machen den Sender leiser (oder auf Wunsch stumm) statt ihn zu pausieren, er bleibt live
- Getrennte Qualität für WLAN und Mobilfunk, optional Wiedergabe nur im WLAN
- Der Wiedergabe-Timer zeigt jetzt echte Hoerzeit und pausiert bei Buffering
- Im Fullscreen-Player gibt es jetzt Teilen und Sleep Timer
- Favoriten lassen sich im Favoriten-Screen einfacher umsortieren
- Aktive Chromecast-Sessions lassen sich direkt aus dem Fullscreen-Player starten, Senderwechsel werden an den TV uebergeben und Play/Pause in der App steuert das Cast-Ziel

## Android Auto

- Browse ist fuer In-Car-Nutzung optimiert: `Favoriten`, `Quick Access`, `Top Sender`, `Genres`
- Quick Access kombiniert Favoriten und Recents
- Suche fuehrt lokale und entfernte Treffer robuster zusammen
- Vor/Zurueck im Car-Player funktioniert als echte Sendernavigation
- Browse/Search-Callbacks laufen asynchron, damit Android Auto nicht durch Repository- oder Netzwerkzugriffe blockiert
- Der Player haelt den WiFiLock nur noch bei aktiver WLAN-Verbindung; WakeLock bleibt fuer stabile Wiedergabe aktiv

Siehe auch: [docs/ANDROID_AUTO_DEV_MODE.de.md](docs/ANDROID_AUTO_DEV_MODE.de.md)

## Chromecast / Google Cast

- Cast-Geraete koennen direkt aus dem Fullscreen-Player ausgewaehlt werden
- Beim Start einer Cast-Session wechselt der aktuelle Sender auf den TV und die parallele Handy-Wiedergabe wird gestoppt
- Senderwechsel waehrend des Castens aktualisieren den TV-Stream statt lokal einen zweiten Stream zu starten
- Play/Pause in der App steuert die aktive Cast-Session
- Der Player zeigt sichtbar an, wenn die Wiedergabe gerade auf dem TV laeuft
- Alexa / Echo ist **nicht** Teil dieser Cast-Integration und wuerde eine separate Amazon-spezifische Loesung brauchen

## GitHub Actions

### Manual Android Build

Unter `Actions -> Manual Android Build -> Run workflow`.

### PR CI

- Laeuft automatisch bei Pushes und Pull Requests auf `main`
- Kann auch manuell gestartet werden
- Nutzt Gradle Build Cache plus Configuration Cache
- Die Test-Task-Steuerung ist configuration-cache-sicher, damit CI bei Modulen ohne Unit-Tests nicht mehr kippt

### Release Build

- Signierte Releases entstehen ueber `Actions -> Release Build`
- Der Workflow:
  - aktualisiert `app.versionName` und `app.versionCode`
  - baut eine signierte APK der GitHub-Ausgabe plus ein Play-Store-App-Bundle (`.aab`)
  - erstellt Tag und GitHub Release
  - haengt Release-Artefakte inklusive nativer Debug-Symbole fuer die Play Console an
- Die Workflows sind fuer die GitHub-Actions-Node-24-Umstellung vorbereitet (`actions/checkout@v5`)

## Datenschutz

- Keine Werbung, kein Account, keine Werbe-Tracker, keine eigenen Analysen
- Chromecast nutzt das Google-Cast-SDK. Es sendet anonymisierte Nutzungsdaten an Google; Google bietet dafuer keinen Schalter
- Favoriten, Verlauf, letzte Suchbegriffe, gemerkte Titel, Sendungs-Erinnerungen, eigene Sender, Podcast-Abos, Hoerfortschritt und Einstellungen werden nur auf dem Gerät gespeichert
- Auch der Titelverlauf („Zuletzt gespielt“ im Player: bis zu 200 Titel je Sender, 30 Tage lang) liegt nur auf dem Geraet; er ist nicht Teil der Favoriten-Sicherung und wird nirgendwohin gesendet. Abschalten oder loeschen unter Einstellungen -> Datenschutz & Daten
- Zurueckspulen (Opt-in, standardmaessig aus) haelt die letzten 15, 30 oder 60 Minuten des laufenden Senders im Cache-Ordner der App (hoechstens etwa 40, 80 oder 160 MB). Der Puffer wird bei Senderwechsel, Stopp, nach einer Pause laenger als das Zeitfenster und mit dem Ende der App (auch nach einem Absturz) geloescht und laesst sich weder speichern noch teilen; es ist keine Aufnahmefunktion
- Die Hoerstatistik (Opt-in, standardmaessig aus) wird nur auf dem Geraet gezaehlt und gespeichert: Zeit je Sender und Tag, Lieder und Interpreten. Sie ist nicht Teil der Favoriten-Sicherung und verlaesst das Geraet nur als Text, den du selbst teilst. Nach etwa 13 Monaten werden Lieder geloescht und Zeiten je Monat und Wochentag zusammengefasst; „Alles löschen“ auf der Statistikseite entfernt alles
- Die Gesamtsicherung ist eine Datei, die du selbst erstellst und ablegst, wo du willst; sie ist nicht verschluesselt. Zuletzt gehoerte Sender und Titel und die Hoerstatistik stehen nur darin, wenn du sie ankreuzt, Podcast-Downloads und Absturzberichte nie.
- Der Geraeteabgleich (freiwillig, standardmaessig aus) verschluesselt alles auf dem Geraet (AES-256-GCM), bevor es hochgeladen wird. Der Schluessel steckt im Verbindungscode und verlaesst deine Geraete nicht; auf dem Server liegen nur der verschluesselte Block, eine zufaellige Kennung, ein Pruefwert des Zugangsschluessels, Groesse, Versionsnummer und der Tag der Nutzung, keine IP-Adresse und kein Geraet. Der Code liegt im privaten Ordner der App, den Android nie sichert. Die Kamera wird nur zum Scannen des Codes genutzt, eintippen geht auch.
- Songtitel von Pixel „Now Playing“ (Opt-in, nur Pixel): Mit erteiltem Benachrichtigungszugriff liest RadioWave nur den Titel der „Now Playing“-Benachrichtigung (Titel und Interpret) und verwirft alle anderen Benachrichtigungen ungelesen; Benachrichtigungen werden nie gespeichert, RadioWave nutzt kein Mikrofon. Ein erkannter Song wird danach wie ein Sendertitel behandelt: im Titelverlauf gespeichert, falls der an ist, und fuer das Cover an die iTunes Search API gesendet, falls „Cover online suchen“ an ist
- Absturzberichte: Wurde die App unerwartet beendet, fragt sie beim naechsten Start, ob ein Bericht gesendet werden soll. Ohne dein Tippen geht nichts raus, „Bericht ansehen“ zeigt vorher genau den Text, „Nicht senden“ loescht ihn. Ein Bericht enthaelt eine zufaellige ID nur fuer diesen Bericht, App-Version, Android-Version, Handymodell, Art des Fehlers mit technischer Spur, die letzten Schritte als feste Woerter (etwa `PLAY` oder `NETWORK_LOST`), ob gerade etwas lief oder die App offen war, die Stunde und das, was du selbst dazuschreibst. Den Text einer Fehlermeldung enthaelt er nur, wenn es eine bekannte von Android oder den Bibliotheken ist, sonst nur die Art des Fehlers; Adressen, Dateinamen und Texte in Anfuehrungszeichen werden entfernt. Auf dem Geraet bleiben hoechstens drei Berichte, hoechstens 30 Tage. Einstellungen -> Datenschutz & Daten -> „Nach Abstürzen fragen“ schaltet das ab; dann wird keiner gespeichert
- „Problem melden“ (Einstellungen -> Erweitert & Fehlerhilfe) sendet so einen Bericht auch ohne Absturz, nur wenn du dort auf „Senden“ tippst: die letzten Schritte der App aus den vergangenen zwei Tagen (hoechstens 150, feste Woerter) statt einer Fehlerspur. Auf dem Geraet wird er nicht gespeichert
- „Nur auf dem Geraet“ hat eine Ausnahme, die du selbst ausloest: Beim direkten Umzug auf ein neues Handy kann Android die App-Daten mitnehmen (ohne die letzten Suchbegriffe). Das Cloud-Backup ist abgeschaltet

Eine Internetradio-App muss mit dem Internet sprechen. Das sind alle Verbindungen, die RadioWave aufbaut:

| Ziel | Wann | Was wird übertragen | Abschalten |
|---|---|---|---|
| Radio-Browser-API (`all.api.radio-browser.info`) | Stoebern, Suche, Topliste, Genres/Laender, Abfrage der Stream-Qualitaeten, Sync des Offline-Verzeichnisses | Suchbegriffe, Filter und Sender-IDs, dazu die IP-Adresse | Fuer das Verzeichnis noetig; das Offline-Verzeichnis (Einstellungen -> Netzwerk & Speicher) reduziert Live-Anfragen |
| Radio-Browser-Klickzaehler (`json/url/<sender-id>`) | Einmal pro Sendersitzung, nachdem der Stream laeuft | Die Sender-ID (und die IP-Adresse) — fliesst in die Beliebtheitsliste der Community | Einstellungen -> Datenschutz & Daten -> „Senderaufrufe an Radio Browser melden“ |
| iTunes Search API (`itunes.apple.com`) | Wenn ein Sender Interpret/Titel, aber kein eigenes Cover liefert | Interpret und Titel des laufenden Songs (und die IP-Adresse) | Einstellungen -> Datenschutz & Daten -> „Cover online suchen“ (dann erscheint das Senderlogo) |
| iTunes Search API (`itunes.apple.com`), Podcast-Suche | Nur wenn du im Tab „Podcasts“ suchst | Der Suchbegriff und dein Store-Land (nur die Region aus deinen Android-Spracheinstellungen; ohne Region der US-Store) (und die IP-Adresse) | Podcast-Suche nicht nutzen; Sendungen stattdessen per RSS-Link hinzufuegen |
| Apple-Podcast-Charts (`rss.marketingtools.apple.com`, `itunes.apple.com`) | Solange der Tab „Podcasts“ „Entdecken“ zeigt (hoechstens alle 12 Stunden je Land und Kategorie; die letzte Liste bleibt gespeichert und erscheint, wenn das Laden scheitert). Mit „Podcast-Vorschlaege“ ausserdem die Charts der 1–3 haeufigsten Kategorien deiner Podcasts, sobald dieser Bereich sichtbar wird | Dein Store-Land (nur die Region aus deinen Android-Spracheinstellungen; ohne Region die US-Charts) und bei einer Kategorie deren Genre-ID (und die IP-Adresse). Apple kann dadurch erfahren, welche Kategorien dir vorgeschlagen werden, nie aber deine Podcast-Liste selbst | Charts: nicht einstellbar, nur bei geoeffnetem Podcasts-Tab. Vorschlaege: Einstellungen -> Datenschutz & Daten -> „Podcast-Vorschlaege“ |
| iTunes-Lookup (`itunes.apple.com/lookup`) | Nur wenn du eine Sendung aus den Charts oeffnest (fuer ihre Vorschau) | Apples ID dieser Sendung und dein Store-Land (und die IP-Adresse), um die Feed-Adresse zu erfahren | Keine Sendungen aus den Charts oeffnen |
| Server der Podcast-Feeds und -Folgen | Beim Folgen oder Aktualisieren eines Podcasts, beim Abspielen oder Herunterladen einer Folge, beim Oeffnen einer Folge mit Kapiteldatei (nur https), beim OPML-Import und beim Oeffnen einer Vorschau (der Feed liegt nur im Speicher und wird erst beim Folgen gespeichert). Mit „Podcast-Vorschlaege“ und nur im WLAN/Ethernet: Feeds, die ein gefolgter Podcast empfiehlt (`podcast:podroll`; nur https zu oeffentlichen Adressen, die ersten 256 KB, hoechstens 4 gleichzeitig und einmal pro Woche, fuer Titel und Cover) | Eine normale HTTP(S)-Anfrage fuer Feed, Audio- oder Kapiteldatei (IP-Adresse, User-Agent `RadioWave/1.0`); es gibt keinen RadioWave-Proxy | Keinen Podcasts folgen; Podroll: Einstellungen -> Datenschutz & Daten -> „Podcast-Vorschlaege“ |
| Stream-Server der Sender | Waehrend der Wiedergabe | Eine normale HTTP(S)-Anfrage fuer den Stream (IP-Adresse, User-Agent `RadioWave/1.0`) | Gehoert zur Wiedergabe; reine HTTP-Sender lassen sich unter Einstellungen -> Netzwerk & Speicher ausblenden |
| Stream-Server des naechsten/vorherigen Senders | Nur mit "Nachbarsender vorladen", waehrend der Wiedergabe im WLAN: einmal pro Nachbarsender, danach alle paar Minuten eine Pruefung der Weiterleitung | Dieselbe Anfrage wie beim Abspielen (IP-Adresse, User-Agent `RadioWave/1.0`), direkt nach den Antwort-Headern beendet; DNS-Abfragen des Stream-Servers | Standardmaessig aus; Einstellungen -> Netzwerk & Speicher -> "Nachbarsender vorladen" |
| Server fuer Senderlogos/Cover und Podcast-Cover | Wenn eine Liste, der Player, die Benachrichtigung oder Android Auto ein Logo oder Cover zeigt – auch Podcast-Cover in Charts, Vorschlaegen und Vorschauen | Eine Bildanfrage an den im Verzeichniseintrag, in den Charts oder im Feed genannten Server (IP-Adresse) | Nicht einstellbar |
| Homepage des Senders (Ersatz fuer fehlende Logos) | Nur wenn ein angezeigter Sender im Verzeichnis kein Logo hat oder es nicht laedt; hoechstens einmal pro Sender in 30 Tagen (3 Tage, wenn nichts gefunden wurde), nicht ueber mobile Daten, wenn die Wiedergabe nur ueber WLAN erlaubt ist | Eine Anfrage an die im Verzeichniseintrag genannte Homepage (bis 512 KB HTML) und danach an das dort gefundene Symbol (IP-Adresse, User-Agent `RadioWave/1.0`); nur oeffentliche Internetadressen werden kontaktiert | Einstellungen -> Datenschutz & Daten -> „Fehlende Senderlogos auf der Sender-Website suchen“ |
| Google Cast (Google-Play-Dienste, Default Media Receiver) | Das Cast-SDK startet zusammen mit der App; Geraete werden beim Oeffnen des Cast-Dialogs oder beim Casten gesucht | Anonymisierte Nutzungsdaten des SDK an Google (wann genau, bestimmt Google); Geraetesuche im lokalen Netz; beim Casten gehen Stream-URL, Sendername und Logo-URL an das Cast-Geraet, das sich dann selbst mit dem Stream-Server verbindet | Casten: nicht nutzen. Nutzungsdaten: kein Schalter vorhanden |
| Deine Musik-App (standardmaessig Spotify `open.spotify.com`; oder `music.youtube.com`, `www.deezer.com`, `music.apple.com`, `music.amazon.com`) | Nur beim Antippen der Titelsuche im Player oder neben einem gemerkten oder zuletzt gespielten Titel | Oeffnet einen Suchlink mit Interpret und Titel in der App des Dienstes oder im Browser; vor dem Antippen wird nichts gesendet | Nicht antippen; Dienst in den Einstellungen waehlbar |
| Absturzbericht (`radiowave.sven-neurath.de`, bei Cloudflare) | Nur wenn du nach einem Absturz oder unter „Problem melden“ auf „Senden“ tippst | Der Bericht, wie ihn „Bericht ansehen“ zeigt (und deine IP-Adresse, die nicht gespeichert wird); dort nach 90 Tagen geloescht | „Nicht senden“ tippen oder Einstellungen -> Datenschutz & Daten -> „Nach Abstürzen fragen“ |
| Geraeteabgleich (`radiowave.sven-neurath.de`, gehostet bei Cloudflare) | Nur wenn du ihn eingeschaltet hast: beim Oeffnen und Verlassen der App, nach dem Podcasthoeren und etwa zweimal am Tag | Verschluesselte Daten, die nur deine Geraete lesen koennen, eine zufaellige Kennung und der Zugangsschluessel (und deine IP-Adresse, die nicht gespeichert wird); geloescht, wenn du den Abgleich beendest oder ihn 365 Tage nicht nutzt | Standardmaessig aus; Einstellungen -> Datenschutz & Daten -> „Geraete abgleichen“ |
| Google Play (Hinweis auf neue Versionen, nur die Ausgabe aus Google Play) | Beim Oeffnen der App, ausser der Hinweis ist aus; das Update selbst erst nach Tippen auf „Aktualisieren“ | RadioWave fragt den Play Store auf deinem Geraet. Laut Google erfasst die Play-Bibliothek Geraete-Metadaten, die App-Version und die installierten Module, um festzustellen, ob es ein Update gibt und wie gross es ist | Einstellungen -> Über RadioWave & Support -> „Auf neue Versionen hinweisen“ |
| GitHub-API (`api.github.com`, Hinweis auf neue Versionen, nur die APK von GitHub) | Beim Oeffnen der App, hoechstens einmal am Tag | Eine normale Anfrage nach dem neuesten Release (IP-Adresse, User-Agent `RadioWave/1.0`); weder deine Version noch eine Kennung | Einstellungen -> Über RadioWave & Support -> „Auf neue Versionen hinweisen“ |
| GitHub | Nur beim Antippen eines GitHub-Links oder von „GitHub-Issue oeffnen“ | Was du dort selbst absendest | Nicht antippen |
| dontkillmyapp.com | Nur beim Antippen von „Schritt-für-Schritt-Anleitung“ auf der Seite „Hintergrund & Wecker“ | Oeffnet die Anleitung fuer deinen Handyhersteller im Browser; ausser dem Seitenabruf wird nichts gesendet | Nicht antippen |

Das Bluetooth-Autoplay (standardmaessig aus) baut ebenfalls keine Verbindungen auf: Namen und Adressen der freigegebenen gekoppelten Geraete werden nur auf dem Geraet gespeichert, nicht auf ein neues Handy uebertragen und nirgendwohin gesendet. Startbildschirm-Verknuepfungen, die Schnelleinstellungs-Kachel und die App-Shortcuts der zuletzt gehoerten Sender verwaltet Android lokal auf dem Geraet.

Das Startbildschirm-Widget baut keine eigenen Verbindungen auf: Senderlogos kommen nur aus dem lokalen Bildcache der App, sonst zeigt es die Initialen des Senders.

RadioWave sendet Wiedergabeverlauf, Titelverlauf und Favoriten nie als Liste und erzeugt keine Geraetekennung. Was einzeln hinausgeht (zum Beispiel die ID des laufenden Senders), steht oben in der Tabelle.

## Lizenz

RadioWave steht unter der GNU General Public License v3.0 oder spaeter.
Siehe [LICENSE.txt](./LICENSE.txt).

Fuer Kotlin-Quelldateien wird `SPDX-License-Identifier: GPL-3.0-or-later` verwendet.

## Links

- Website: https://radiowave.sven-neurath.de
- Google Play: https://play.google.com/store/apps/details?id=de.darksoon.radiowave
- GitHub Releases: https://github.com/darksoon/RadioWave/releases/latest
- Ko-fi: https://ko-fi.com/darksoon

## Credits

- Senderdaten: [Radio Browser API](https://www.radio-browser.info/)
- Album-Cover: [iTunes Search API](https://developer.apple.com/library/archive/documentation/AudioVideo/Conceptual/iTuneSearchAPI/)
- Icons: Material Design Icons
