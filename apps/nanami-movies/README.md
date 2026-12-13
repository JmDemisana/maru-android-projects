# Nanami Movies

Nanami Movies is an Android movie, series, and cartoon player with SIMKL synchronization.

[Download the latest stable APK (v1.1.0)](https://github.com/JmDemisana/maru-android-projects/releases/download/nanami-movies-latest/nanami-movies-latest.apk) · [Download the Rotator APK](https://github.com/JmDemisana/maru-android-projects/releases/download/nanami-movies-rotator/nanami-movies-rotator.apk)

## What's new in 1.1.0

* **Bluetooth earbuds & headset media controls.** Full Media3 `MediaSessionService` and activity media key bridge so Play/Pause, Next, and Previous buttons on Bluetooth earbuds, wired headsets, lockscreen, and Quick Settings work reliably across fullscreen, portrait, miniplayer, and PiP.
* **`+85s` quick-skip & modern player gestures.** Pinned `+85s` button in the portrait deck and inside fullscreen media controls (fading cleanly when controls hide), plus long-press `2x` speed hold, fullscreen horizontal drag-to-scrub, pinch-to-zoom (`Fit` / `Crop`), accumulating double-tap seeks, silky `VelocityTracker` miniplayer flings, real video PiP aspect ratio, and fixed `Skip Credits` at end of file.
* **Docked Clip Studio over live video.** Upgraded Clip Studio to a docked bottom overlay directly over the live ExoPlayer in both Portrait and Fullscreen with dual-handle range trimming, looping preview, `-1s`/`+1s` nudges, subtitle burn-in, and clean MP4 exports to `Movies/Nanami Movies`.
* **Resilient offline downloads & queue manager.** Downloads pause cleanly into `Waiting for Internet` or `Waiting for Wi-Fi` on disconnects, preserve partial files, and auto-resume via HTTP `Range` or torrent resume when connectivity returns. Added an **Active & Queued** section in **My List → Downloads** with Pause, Resume, Retry, Cancel, and **Resume All**.
* **Slow buffering detection & Download Instead.** Recommends downloading the movie or episode with one tap when streams stall or buffer slowly, and switches directly to **Play Offline Copy** once ready.
* **Status bar fix, What's New & remote notices.** Fixed black status bar icons and edge-to-edge cutout styling across Light and Dark themes and Android 15/16; added a first-launch **What's New in This Update** dialog, offline-safe remote update/announcement notices, and a muted **Install Latest Rotator (Testing)** option in **Account → About**.
* **Major performance, 2-in-1 sets & UI polish.** Eliminated permanent 120Hz poster shimmer drain on loaded cards, fixed offline Search Hub freezes, enabled offline Details tabs, recovered gracefully from external subtitle errors, unified 2-in-1 / 3-in-1 season sets and slot resume, and safely removed App Disguise (automatically restoring the default Nanami Movies launcher icon on upgrade).

## What's new in 1.0.2

* **Expanded Home catalog & genre filters.** Added 13 Home category and genre filter pills (`All`, `Movies`, `TV Shows`, `Cartoons`, `Action`, `Comedy`, `Sci-Fi`, `Thriller`, `Horror`, `Drama`, `Crime`, `Romance`, `Family`, plus `Surprise Me`), up to 14 curated shelves per tab with 30-item horizontal rows and `Explore All` pagination, and a personalized `Recommended For You` lane.
* **Swipeable My List & offline Title Pages from Downloads.** Swipe left or right across all My List tabs with an auto-scrolling tab bar, browse Downloads in the same adaptive vertical poster grid as your other lists, and open the full Title Page directly from Downloads even offline via rich saved metadata.
* **Instant direct-first casting & TV Audio language picker.** Casting now streams downloaded files directly first (starting in seconds without slow pre-remuxing), only falling back to cached stream-copy MP4 remux if needed, adds a live **TV Audio** track picker alongside **TV Subtitles** on the phone remote, and shows Cast buttons strictly on completed downloaded movies and episodes.
* **Cleaner single status indicators & batch download status.** Removed redundant secondary indicators across cards, hero metadata, and episode rows, and updated `Download Unwatched` to reflect active queued downloads accurately.

## What's new in 1.0.1

* **Universal Phone, Tablet & Android TV support.** Responsive left `NavigationRail` on tablets and Android TV, Leanback launcher banner, full D-pad focus highlights across browsing, My List, Settings, and the video player, TV remote shortcuts, and capped streaming cache management on TV.
* **Downloads-only Chromecast with WebVTT subtitles.** Cast completed movies and episodes directly from **My List → Downloads** with full Remote Controls, Now-Casting mini-bar, automatic MKV subtitle extraction (including zlib-compressed tracks), optional MP4 remuxing, keepalive stability, and live Continue Watching + SIMKL sync.
* **QR Sign-In & refreshable SIMKL tokens.** Sign in on Android TV or phones via QR code / 8-character code (`maruchan.pages.dev/tv-auth`) with full refreshable OAuth token storage, automatic 401 session recovery, and mobile PKCE persistence.
* **Offline subtitles, Clip Studio burn-in & App Disguise.** Offline downloads now play with saved WebVTT subtitle sidecars on-device and offer a `"Try Streaming Instead"` fallback on error; Clip Studio burns both external and live-recorded embedded subtitles with your chosen styling; optional **App Name & Icon Tricking** (off by default, disguising as Netflix); live-synced playback settings, Guest Mode banner in My List, `10% to 100%` watched threshold parity, and battery-friendly screen keep-awake scoped strictly to playback.

## Highlights in 1.0.0

* **Netflix OLED interface.** Browse full bleed featured billboards with transparent title logos, Top 10 numbered rows, Continue Watching resume cards, category chips, unified Search, and clean title details with a 3 column More Like This grid.
* **Consumer first playback engine.** Clean dark loading screen with live buffering progress, translucent half screen in video Playback Settings with Video Sources (`Source 1` through `Source N`), 60fps canvas timeline with IntroDB chapter markers, vertical brightness and volume gestures, and Clip Studio export.
* **SIMKL account linking and Guest Mode.** Connect one or more SIMKL accounts via browser Custom Tab PKCE sign in, QR sign in, or 8 character PIN code, switch accounts anytime, sync Watching, Plan to Watch, Completed, On Hold, Dropped, and ratings automatically, or track everything locally in Guest Mode.
* **Private offline vault.** Download individual movies or batch unwatched seasons into app private storage with cellular protection, optional Wi-Fi seeding, and Downloads-only TV casting.

## Installation and updates

Open the APK on your Android device to install it. Inside the app, go to **Account** and tap **Check for Updates** to verify and install newer stable builds, or **Generate Log Dump** to inspect service connectivity.

## Release channels

* **Stable.** Official tagged builds (`nanami-movies-vX.Y.Z`) publish through **Nanami Movies Completer** and update `nanami-movies-latest`.
* **Rotator.** Development builds from `main` publish to the rolling `nanami-movies-rotator` prerelease with `SHA256SUMS.txt` and `update.json`.
