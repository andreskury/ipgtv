# ipgtv

Personal IPTV player for **Chromecast with Google TV**: free channels from
[iptv-org](https://github.com/iptv-org/iptv), a TV guide, a "known working" filter,
manual and automatic favorites, and a phone companion page. Runs entirely on free tiers
(GitHub Actions and GitHub Pages).

```
GitHub Actions (daily)                     Chromecast (Android TV app)
├─ iptv-org API → channels.json   ──Pages──▶ catalog + server health
├─ HTTP check of every stream                 + local play/probe results → health
└─ iptv-org/epg grabber → guide.xml.gz ─────▶ guide (Room DB)
                                              Ktor server :8765 ◀── phone browser (same Wi-Fi)
```

## Repo layout

| Path | What |
|---|---|
| `pipeline/build.py` | Merges the iptv-org API, health-checks streams, writes the EPG channel list. Standard-library Python only. |
| `pipeline/test_build.py` | Python unit tests for the pipeline. The daily job runs them before building. |
| `pipeline/config.json` | Health-check concurrency and the EPG scope (countries, channel cap, preferred languages). |
| `.github/workflows/pipeline.yml` | Daily job (03:17 ART). Builds the data and publishes it to GitHub Pages. |
| `.github/workflows/android.yml` | Runs unit tests and lint, then builds a debug APK, on every push under `android/`. |
| `android/` | Kotlin + Jetpack Compose for TV + Media3/ExoPlayer + Room + WorkManager + Ktor. |
| `android/app/src/main/assets/companion/index.html` | The phone companion page, served by the TV. |

## Setup

### 1. Publish the data (once)

1. Push this repo to GitHub as `andreskury/ipgtv`. **It must be public**: GitHub Pages on
   private repos needs a paid plan. Nothing secret is in here.
2. Go to **Settings → Pages → Source** and choose **GitHub Actions**.
3. Go to **Actions → Data pipeline → Run workflow**. The first run takes about 10 minutes
   for channels and health, plus up to about 1–2 hours for the EPG grab.
4. Check `https://andreskury.github.io/ipgtv/`. It shows `meta.json` and links to the files.

Until the data is published, the app falls back to the raw `iptv-org/iptv` playlist.
That gives channels, but no health data and no guide.

If you use a different repo name or host, change `DEFAULT_PIPELINE_URL` in
`android/app/build.gradle.kts`, or set the URL from the companion page.

### 2. Install on the Chromecast

1. On the Chromecast, go to **Settings → System → About** and click **Android TV OS build**
   7 times to enable developer mode.
2. Go to **Settings → System → Developer options** and turn on **USB debugging**.
3. Find the TV's IP under **Settings → Network & Internet → (your Wi-Fi)**.
4. Install from this repo:
   ```sh
   adb connect <tv-ip>:5555        # accept the prompt on the TV
   cd android
   ./gradlew installRelease        # minified build, signed with your local debug key
   ```
   Updates install the same way. Both build types use `~/.android/debug.keystore`,
   so keep that file. If you lose it, uninstall first.

## Using it

**Home**
- Rows: Favorites, "For you right now" (auto favorites), Recently watched, home country,
  "Verified on this TV", then one row per category.
- Each country and category row ends with a **See all** tile that opens its own page.
- **Long-press OK** toggles a favorite.
- **Back** on Home asks before exiting.

**Browse**: a tile for every category and country. A category page lists its channels with a
sidebar grouped by country (home country first). A country page groups by category.

**Player**
- **▲/▼** or **CH+/CH−**: zap through the current list. Zapping skips channels marked Not working
  and ones that failed on every source since the app started (number keys and picks still play them).
- **◀**: channel list with what's on now.
- **▶**: info bar.
- **OK**: actions. Opening the bar never triggers a button by itself.
  - **Sources (N)**: every stream for the channel with its quality, audio language and health.
    Different sources often carry different languages. When a source fails, the player tries
    one with the same quality and language first, and never the same one twice in a row. A
    source that drops after it was playing is reconnected once before moving on.
  - **Audio**: audio tracks inside the current stream, when there is more than one.
    Your choice becomes the preferred language on every channel.
  - **Subtitles**: captions or subtitles carried by the stream (US channels often have CC).
    Off by default; the on/off choice and language are remembered. Under **Settings** in the
    same panel: subtitle **Style** (outline, shadow, yellow, raised, boxes) and **Size**.
  - **Guide**: the grid over the playing video, which keeps playing. OK on a programme
    switches channel; Back closes the guide. A remote with a Guide key opens it directly.
  - **Pause / ⏪ 30 s / Go live**: pause and rewind inside what the stream keeps available
    (its live window: from under a minute on many channels to hours on some). While paused or
    behind live, a bar at the top shows how far back you are, and ◀ ▶ move 10 s. Media keys
    (play/pause, rewind, fast-forward) work too. Pausing longer than the window returns to live.
  - Also: channel list, retry, previous channel, favorite, hide.
- **Number keys**: jump to a channel number.
- **Back**: close.

**Guide**: a time grid with channels down the left and time across the top (2.5 h visible,
up to 36 h ahead).
- ◀ ▶ move through time and scroll the window at its edge. Hold ◀ ▶ to move an hour at a
  time; ⏪ ⏩ (if your remote has them) move 3 hours.
- ▲ ▼ change channel, OK watches. Back from the player returns to the grid on the channel
  you watched.
- **Reminders**: hold OK on a programme that hasn't started to set or cancel a reminder (⏰).
  While the app is open, a dialog offers to watch it from a minute before it starts until it
  ends. Google TV doesn't show app notifications, so a reminder only appears with the app open.
- The chip row on top jumps to Now, Tonight 20:00 or Tomorrow, toggles **Hide empty**, and
  picks Favorites, All, or a category.
- Every channel has a row. Channels without guide data show an empty row unless Hide empty is on.
- The panel above the grid describes the highlighted programme.

**Quality**: cards and the Home banner show the best known quality: what this TV actually
played, else the resolution the stream advertises (read by the daily check), else the
playlist label. The Home banner also lists the audio languages available across sources.

**TV home screen**: an "ipgtv Favorites" row with what's on now, and recently watched channels
in Continue watching. Selecting one opens the player on it (`ipgtv://channel/<id>`).
Google TV may only show the row under the Apps tab, or ask you to add it via "Customize channels".

**Discover**: channels you haven't watched yet, picked from your viewing history: Top picks,
"Because you watched <channel>" for your three most watched channels, more of your two top
categories, and Something different (the best channel from categories you never watch). Each
pick says why it was chosen. Favorites, channels you've already watched for 2+ minutes, hidden
and broken channels are left out.

**Audio**: an FFmpeg audio decoder (Jellyfin's Media3 build) plays MP2, AC-3, E-AC-3, DTS and
other audio the TV can't decode itself.

**Search**: on-screen keyboard or 🎤 Voice. Finds channels and shows: "On the guide" lists
programmes whose title matches (OK watches one that's on, or sets a reminder for a later one).
Toggle searching all channels or only your filtered lineup.
- **Watchlist**: "⏰ Remind me of …" saves the search as a keyword. After each guide update,
  upcoming programmes on your lineup whose title contains it get a reminder (first airing of
  each title, up to 8 per keyword, 36 h ahead). A reminder you cancel stays cancelled. Keywords
  show under the search box; select one to remove it.
- **System search**: ipgtv offers its channels to the system search, and handles
  "play <channel>" requests (`MEDIA_PLAY_FROM_SEARCH`). Google TV mostly searches its own catalog,
  so whether these show up depends on the device; the in-app voice search always works.

**Settings**: companion QR code and PIN, refresh, "check every stream from this TV",
filter mode, adult content toggle.

### Channel numbers

Favorites come first, in the order you set on the phone. Then every other visible channel:
home country (default `US`) first, then by health, then by name.

### Health ("known working")

Each stream gets one of four states, using the strongest evidence available:

1. **Working**: it played, or passed a probe, on *this TV* in the last 3 days.
2. **Not working**: it failed repeatedly on this TV recently, or failed the server check
   3 days in a row.
3. **Likely working**: it passed the daily GitHub Actions check (run from US datacenters).
4. **Unverified**: no data yet, or blocked from the US. Many Argentine streams geo-block
   foreign IPs but work at home.

The TV probes favorites, auto favorites, recent channels and home-country channels every
6 hours. **Settings → Check every stream** probes the whole lineup.

Filter modes: *Working only* / *Hide broken* (default) / *Show everything*.

### Auto favorites

Watch time from the last 60 days. Recent viewing counts more (half-life of 14 days), and
channels you usually watch within ±2 hours of the current time get a boost. Channels need
at least 2 minutes of total viewing to qualify.

### Discover

Builds a taste profile from the last 60 days of watch time (half-life of 14 days, like auto
favorites): shares per category, country and audio language. Favorites count as 20 minutes each,
so a new install with a few favorites already gets picks; with nothing at all it shows "Good
places to start". Candidates are scored by category match first, then country and language, with
health, quality and guide data as tie-breakers. A channel appears in only one row. The TV and the
phone show the same picks: what you play from the phone plays, and is recorded, on the TV.

### Phone companion

Open **Settings** on the TV and scan the QR code. Your phone must be on the same Wi-Fi.
Every API call needs the PIN shown on the TV. The server only runs while the app process
is alive. Tabs:

- **Now**: what the TV is playing: current show with progress and description, up next,
  remote buttons (channel ▲ ▼, last channel, stop), sources with quality/language,
  audio and subtitle tracks, and related channels (tap to play).
- **Remote**: what's on now (channel and programme), CH + / CH −, last channel, stop, next source,
  guide, ⏪ 30 s, pause / resume, back to live, volume and mute (when the device's volume isn't fixed by HDMI), and a number pad that jumps
  to a channel number like the TV's number keys. CH + / CH − with nothing playing starts channel 1.
- **Discover**: the same recommendation rows as the TV, with the reason and what's on now. Tap to play.
- **Guide**: a phone-sized timeline (4 hours, more channels load as you scroll) with the same filters
  as the TV. Tap a show for details and "Watch on TV".
- **Channels**: search (results as you type) with favorite, hide and play buttons.
- **Favorites**: drag ⠿ to reorder favorites (the order sets their channel numbers); auto favorites; health counts.
- **Settings**: filters, home country, data URL, refresh / stream check, extra M3U/XMLTV sources,
  and **Backup**: download a JSON file with settings, favorites, hidden channels, extra sources,
  watch history and per-stream results, or restore one. Restoring merges into the TV and keeps its PIN.

Syncs only download what changed: `channels.json` and M3U sources go through a small HTTP cache,
and each guide source is kept on disk and revalidated (ETag / Last-Modified). When the channel
list and the guide are unchanged, a sync takes about a second instead of re-saving 12k channels
and re-parsing the guide; when they did change, the guide is parsed straight into the database in
batches rather than held in memory.

Refresh from a computer over ADB:
`adb shell am start -n com.andreskury.ipgtv/.ui.MainActivity --es action refresh`

## Customizing the EPG scope

Edit `pipeline/config.json`:

```json
"epg": {
  "countries": ["US", "UK", "CA", "AU", "AR", "ES", "MX", "UY", "CL"],
  "maxChannels": 2500,
  "extraChannels": ["CNNInternational.us"]
}
```

iptv-org uses `UK` (not `GB`) for the United Kingdom. More channels make the grab take longer. The job has a 3-hour EPG budget. You can also add
any XMLTV URL from the companion page; the app matches it by channel id, or by display
name when the ids don't match.

## Local development

```sh
# data
SSL_CERT_FILE=/etc/ssl/cert.pem python3 pipeline/build.py --out public --limit 300
python3 -m http.server -d public 8000      # point the app at http://<mac-ip>:8000/

# app (Android Studio's bundled JDK works)
cd android && ./gradlew assembleDebug

# tests (same as CI)
python3 -m unittest discover pipeline
cd android && ./gradlew testDebugUnitTest lintDebug
```

Lint fails on new issues only; existing ones are listed in `android/app/lint-baseline.xml`.

## Notes

- For personal use. iptv-org only lists publicly available streams. Respect each
  broadcaster's terms.
- Free-tier limits: public repos get unlimited Actions minutes. Pages: 1 GB site, about
  100 GB/month bandwidth. `channels.json` is about 6 MB (about 1 MB gzipped).
