# Nanami Anime

Nanami Anime is an Android anime player and AniList companion.

[Download the latest stable APK](https://github.com/JmDemisana/maru-android-projects/releases/download/nanami-anime-latest/nanami-anime-latest.apk) · [Download the Rotator APK](https://github.com/JmDemisana/maru-android-projects/releases/download/nanami-anime-rotator/nanami-anime-rotator.apk)

## What's new in 2.2.3

- **Cleaner portrait loading & buffering UI.** Kept the 16:9 portrait video box uncluttered while loading by placing the single Download Instead / Switch Source banner cleanly below portrait controls, hiding the duplicate Play-button spinner and dead `0:00 / 0:00` timeline while preparing a stream.
- **No duplicate speed or false slow-stream alerts.** Stream buffering now displays speed once cleanly underneath the progress line, formats fast speeds in `MB/s`, and avoids falsely flagging fast (`>= 1 MB/s`) downloads as slow buffering.

## What's new in 2.2.2

- **Fixed black status bar icons and edge-to-edge cutout styling.** Enforced explicit dark-mode transparent system bars with light/white status and navigation icons across Light and Dark device themes, Android 15/16 OEM skins, dialogs, and fullscreen player exits.

## What's new in 2.2.1

- **Fullscreen `+85s OP` auto-hides cleanly.** Removed the ambient fullscreen `+85s OP` hover so `+85s OP` appears strictly alongside fullscreen media controls and fades away cleanly while watching (portrait `+85s OP` remains pinned cleanly below the video, and AniSkip intro skip pills still appear only during detected opening timestamps).
- **In-app Rotator updater option.** Added a low-emphasis **Install Latest Rotator (Testing)** button with a pre-release confirmation prompt under **Account → Private Offline Vault & About** for testing development builds in-app without ADB, and updated **Check for Updates** on Rotator builds to also detect newer official Stable releases.

## What's new in 2.2.0

- **Bluetooth earbuds & headset media controls.** Full Media3 `MediaSessionService` + activity media key bridge so Play/Pause, Next, and Previous buttons on Bluetooth earbuds, wired headsets, lockscreen, and Quick Settings work reliably across fullscreen, portrait, miniplayer, and PiP.
- **Always-visible `+85s OP` skip & smoother gestures.** High-contrast `+85s OP` button pinned directly in the portrait control deck plus an ambient fullscreen `+85s OP` button in the first 3.5 minutes. Added long-press `2x` speed hold, fullscreen horizontal drag-to-scrub, pinch-to-zoom (`Fit` / `Crop`), silky `VelocityTracker` miniplayer flings, smooth slide-out dismiss, real video PiP aspect ratio, and zero-recomposition progress bars.
- **Resilient offline downloads & queue controls.** Downloads no longer fail or wipe partial progress on Wi-Fi/network drops. Interrupted downloads move to `Waiting for Internet` or `Waiting for Wi-Fi`, preserve staging files, and auto-resume via HTTP `Range` or torrent resume as soon as connectivity returns. Added an **Active & Queued** section in **My Lists → Downloads** with per-item Pause, Resume, Retry, Cancel, and **Resume All**.
- **Slow buffering detection & Download Instead.** When a stream stalls repeatedly or loads slowly, a subtle banner recommends downloading the episode instead with one tap, and offers **Play Offline Copy** as soon as the download completes.
- **Dual Sub + English Dub release countdowns & undubbed handling.** Anime detail pages show live Sub and English Dub release countdowns (including dub delays), mark not-yet-dubbed episodes with `SUB ONLY` badges, let batch downloads skip undubbed episodes, and show a friendly in-player prompt before falling back to Japanese Sub (with an **Auto-play Sub when Dub isn't out** setting).
- **Upgraded adult anime fallback.** Faster Asian CDN mirror preference, direct MP4 offline downloads alongside 1080p streams, improved multi-slug matching, and generalized HentaiMama / Sukebei fallback support.
- **What's New popup & remote notices.** First launch after an update highlights what changed (also viewable anytime in **Settings → About → What's New**), paired with an offline-safe remote announcement and update notice system.
- **UI polish & cleanup.** Fixed Home personalized recommendations, pull-to-refresh state, Search scroll preservation, AniList Social NSFW activity filtering and filter race conditions, account removal confirmations, debounced watched-percentage slider, and removed the App Disguise toggle (automatically restoring the default Nanami Anime launcher icon on upgrade).

## What's new in 2.1.5

- **Dubbed audio fix for Clip Studio exports.** Exporting clips from dual-audio episodes now locks onto your active English Dub (or selected) audio track instead of falling back to track 0 Japanese.
- **Dedicated AniList Social feed, AniList Markdown & Facebook-style Create Post UI.** Browse **Following** or **Global** feeds with **All / Posts / Watch Activity** filters, like replies, delete your own posts, and compose posts or replies in a clean full-screen Create Post UI with a live Preview toggle, formatting toolbar, and 1-tap multi-photo/GIF uploads (up to 4 images or animated GIFs per post).
- **Full AniList Markdown, live animated GIFs & zoomable photo viewer.** Posts and replies now render centered blocks (`~~~`), tap-to-reveal spoilers (`~!...!~`), images (`img220(...)`, `![alt](url)`, linked images), YouTube/WebM embeds, quotes, code, clickable links, and clickable `@mentions`, with full animated GIF/WebP playback (`coil-gif`) and an in-app pinch-to-zoom lightbox.
- **Download delete confirmation setting.** Added **Settings → Downloads → Confirm Before Deleting Downloads** (on by default) so you can choose between a safety confirmation dialog or instant 1-tap deletion.
- **Smarter AniList search errors & cellular diagnostics fix.** Search now retries transient `429`/`5xx` blips, uses a gentler typing debounce, and shows clear failure reasons (slow network timeout, live AniList rate-limit countdown auto-retry, offline status, or no matching anime). Diagnostics now checks the rate-limit-free channel `update.json` feed instead of `api.github.com`.

## What's new in 2.1.4

- **Expanded Home catalog & batched AniList loading.** Added a 12-pill Home category and genre filter bar (`All`, `TV Series`, `Movies`, `Simulcasts`, `Top Rated`, `Action`, `Romance`, `Slice of Life`, `Fantasy`, `Comedy`, `Sci-Fi`, `Music & Idols`, plus `Surprise Me`), personalized `Recommended For You`, 11 curated discovery shelves with paginated `Explore All` drilldowns, and batched GraphQL shelf queries to stay gentle on AniList rate limits.
- **Swipeable My Lists & uniform vertical Downloads grid.** Swipe left or right across all My Lists tabs with an auto-scrolling tab bar, browse Downloads in the same adaptive vertical poster grid as your other lists, and open the full Series Page directly from Downloads even offline via persisted metadata (`vault_meta.json`).
- **Reliable multi-episode unwatched batch downloads.** Batch queueing now runs inside `TorrentStreamService`, persisting all selected episodes immediately so navigating away after Episode 1 never cancels Episodes 2..N.
- **Instant direct-first casting & TV Audio language picker.** Casting now streams downloaded files directly first (starting in seconds without slow pre-remuxing), only falling back to cached stream-copy MP4 remux if needed, adds a live **TV Audio** track picker alongside **TV Subtitles** on the phone remote, and shows Cast buttons strictly on completed downloaded episodes.
- **Cleaner single status indicators.** Removed redundant duplicate indicators across Downloads and episode rows so each status shows once cleanly.

## What's new in 2.1.3

- **Universal Phone, Tablet & Android TV support.** Responsive left `NavigationRail` on tablets and Android TV, Leanback launcher banner, D-pad focus highlights across lists, settings, and player controls, TV remote shortcuts, and capped streaming cache management on Android TV (with downloads disabled on TV).
- **Downloads-only Chromecast with WebVTT subtitles.** Cast completed episodes directly from **My Lists → Downloads** with a full Remote Controls sheet, Now-Casting mini-bar, automatic MKV subtitle extraction (including zlib-compressed tracks), optional MP4 remuxing, keepalive stability, and automatic AniList progress sync.
- **Offline subtitle playback & OpenSubtitles fallback.** Saved `.subs.json` subtitle sidecars now load directly inside the offline player as well as Chromecast, and downloads automatically save OpenSubtitles fallback tracks when a source lacks bundled subtitles.
- **QR Sign-In & hardened Custom Tab OAuth.** Sign in on Android TV or secondary devices by scanning a QR code or entering an 8-character code via `maruchan.pages.dev/tv-auth`, alongside persisted OAuth state validation for AniList Custom Tabs.
- **App Disguise mode & player polish.** Optional **App Name & Icon Tricking** (off by default, disguising as Crunchyroll), screen-lock unlock on Back, auto-hiding unlock pill, in-player Auto-Skip Intro toggle, channel-aware in-app updater (`update.json` for both Stable and Rotator), and dark OLED launch theme.

## What's new in 2.1.2

- **Switch sources while loading.** Open Playback Settings to choose from available sources before playback starts. Nanami remembers your choice for replays and prefers a matching source on later episodes.
- **Smarter source lookup.** Nanami tries romanized, English, and Japanese titles, punctuation variants, and shortened search terms. Playback still checks the episode and edition. An unconfirmed match, a failed provider request, and an empty search now have separate explanations.
- **Broader device support.** The torrent engine includes all four Android architectures, with 16 KB page alignment on the 64-bit builds. Android 8 and 9 prompt for Gallery permission when exporting clips.
- **AniList profiles and cast.** Followers and Following load independently with advanced pages and retry. The Cast tab activates when cast data is available.
- **Updates and diagnostics.** Check for stable updates or generate a device and service report in the background. A progress bar shows each check, and you can copy the report when it’s ready.

## What’s new in 2.1.1

- **One download at a time.** Episodes transfer in queue order. You can queue the next five unwatched episodes, all unwatched episodes, or a custom number.
- **More reliable episode matching.** Source lookup uses AniList’s romaji, English, and native titles, preserves source-sensitive punctuation such as the apostrophe in *Rune’s Pharmacy*, and verifies the adult series and episode before offering a stream. The native fallback supports both episodes of the original *Oni Chichi* (*Demon Father*) and episode 1 of *Otome Domain The Animation*. Older adult downloads without verification are skipped during online playback.
- **Account controls for adult content.** Go to **Settings → Account → NSFW Content** to hide titles, skip AniList tracking, or select a separate tracking account. Guest Mode always hides adult titles. The app also respects the signed-in account’s AniList visibility settings.

## Playback and library

- **Native player.** Seek with the progress bar or double taps, use brightness and volume gestures, adjust subtitle size and background, export clips with burned-in subtitles, and cast completed downloads from **My Lists → Downloads**. The player remembers playback speed and offers an optional persistent progress bar.
- **AniList or Guest Mode.** Switch between saved accounts, manage lists, and set the percentage at which episodes count as watched. AniList updates can queue offline and sync when you reconnect. Guest Mode saves watchlist activity on the device.
- **Browse and pick something to watch.** Search the catalog, filter for dubs, sort My Lists, or use **Random** and **Random Dub**.
- **Offline viewing.** Supported downloads are saved in the app’s private storage. Download availability depends on the source and format.

## Installation

Open the APK on your Android device. Android may ask you to allow installation from the browser or file manager you used to open it. The stable APK includes [a SHA-256 checksum](https://github.com/JmDemisana/maru-android-projects/releases/download/nanami-anime-latest/SHA256SUMS.txt).

## Updates and diagnostics

Starting in 2.1.2, go to **Settings → Private Offline Vault & About**. **Check for Updates** finds official Nanami Anime releases and hands a verified APK to Android's installer. If you use 2.1.1 or earlier, download and install this release to get the built-in updater.

**Generate Log Dump** collects device information and checks AniList, episode mapping, subtitles, and other app services. Check its progress in Settings or leave it running while browsing or minimizing the app. Choose **Copy Generated Log Dump to Clipboard** when the report is ready. If you're reporting a playback problem, include the anime, episode, and what happened.

## Release channels

- **Stable.** Each version has a `nanami-anime-vX.Y.Z` tag with a signed APK, checksum, and `update.json`. The in-app updater reads these versioned releases. The `nanami-anime-latest` tag tracks the current stable APK.
- **Rotator.** Successful development builds from `main` replace the APK and checksum on the single `nanami-anime-rotator` prerelease. Its notes list the exact commit and Actions run.

To promote a tested build, open **Actions → Nanami Anime Completer → Run workflow** on `main`. Enter the next stable tag, such as `nanami-anime-v2.1.2`, and the run ID from the tested Rotator. Completer checks out that exact commit, runs the tests, and signs a fresh APK with the stable version. It publishes the versioned release and updates the stable download.
