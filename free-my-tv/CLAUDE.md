# Free My TV: notes for Claude

A home screen for Google TV and Android TV that replaces the stock one, plus a settings app that switches between
Free My TV and the TV's original home screen. A plain Android app in Java, built without Gradle by `build.sh`.
LG TVs (webOS) and Samsung TVs (Tizen) get the same home screen as a web app: `web/`, packed by `webos/` and `tizen/`
(see below).
The website (freemytv.io) is in `docs/`: static HTML, CSS and JS, no build step. A push to `main` that changes it
publishes it to GitHub Pages (`.github/workflows/pages.yml`). `docs/index.html` (English) and `docs/pt/index.html`
(Brazilian Portuguese) are the same page in two languages, so change both; visitors from Brazil land on the
Portuguese one by themselves, and the PT/EN switch in the menu is remembered.
Before you push, run `tools/check.sh`: the Google TV build, `translate.py --check`, the LG and Samsung packages and
ES5 in `web/` (syntax and the newer calls old TVs lack). Every pull request runs it too (`.github/workflows/check.yml`).

The person you're helping may not be technical. Keep it short and friendly, say what you're about to do on their TV
before you do it, and let them do the taps on the TV.

## Where the rest is

Two files hold what only some tasks need. Read the one the task calls for, before you start:

- [INSTALL.md](INSTALL.md): installing it for someone (Google TV and Android TV, LG, Samsung), releases, adapting it
  to another TV, and bringing a TV back after an uninstall. **Asked to install or set it up? Read it first and follow it.**
- [DEVICES.md](DEVICES.md): what each brand's remote sends (`RemoteKeys`), HY300 projectors, and how the LG and
  Samsung web app (`web/`) talks to those TVs. Read it before changing `RemoteKeys`, `RemoteKeyService` or `web/`.

## The code

- Java 8 language level, minSdk 26 (Android 8), targetSdk 33. No Gradle, no libraries: only the Android SDK.
  Android 9 and older have no RenderNode (`Recording` wraps it, with a Picture there) and no `cmd role`. On Android 8 to 11
  (`Ui.LEGACY`) the home screen skips the GPU layers, draws blurred shadows from cached bitmaps (`Shadows`) and
  rounds images with a shader instead of clipPath: their GPUs (a Mi Box 3's Mali-450) choked on those.
  Android 11 runs the screensaver as `ScreensaverAlone`, in the main process (its DreamActivity needs the dream in the
  app's default process, without a home activity); `res/values-v30/bools.xml` picks it, every other version keeps
  `Screensaver` in `:home`. Keep both in step. `ScreensaverAlone` reads `Prefs` from another process than the
  settings screen's, so it calls `Prefs.reload()` when it starts (which also re-applies a new language; `HomeData`
  fetches the forecast again when the city changed).
  To check for newer APIs, compile against `platforms/android-26/android.jar`: only AGSL (`RuntimeShader`, guarded
  by a try/catch), `BitmapShader.setFilterMode` (guarded), `Recording.Node`, `Ui.Weighted` (the Android 9 font weight)
  and `Activity.setTranslucent` (guarded: TCL's Android 11 marks the home activity translucent, and the app just left
  stayed on screen over it) should come up.
- The home screen is drawn by hand on one Canvas (`HomeView`); the glass and the sky are AGSL shaders (`Shaders`,
  Android 13+, with a fallback for 8 to 12). Keep it at 60 fps: no allocations in `onDraw`, no work on the UI thread.
- Some TVs draw their UI at 1280×720 on a 1080p panel (TCL's 1 GB models: `ro.surface_flinger.max_graphics_width`
  and `_height`, `ro.config.low_ram`). There every pixel and every MB counts: `Backdrop` builds its images at the UI's
  size (and the picks use TMDB's w1280), and the shelf logos have a copy at the resting size and one at the focused
  size, so both draw pixel for pixel.
- `HomeMode` runs every switch as a background job (`ModeJob`) in the main process; the UI is in the `:home`
  process. `Watchdog` goes back to the stock home screen after 3 crashes in 5 minutes.
- On-screen text: `Ui.tr("English")`, translated from `app/assets/i18n/<lang>.json` (keyed by the English; one
  HashMap lookup, English when a language lacks it). Text built at runtime is a pattern: `Ui.trf("{n} min ago", "n", 12)`,
  never concatenated words. A key `"context|Text"` is the same English where a language may need another word
  (`"unit|Automatic"`, `"format|h:mm"` holds a SimpleDateFormat pattern). A count with a word is
  `Ui.plural("plural|one:{n} season|other:{n} seasons", n)`: each catalogue gives one form per CLDR plural category of
  its language (`one`/`few`/`many`/`other` in Russian, Ukrainian, Polish; only `other` in Japanese, Chinese…), and
  ICU's rules pick one. Portuguese, Spanish, German and Russian are hand translations: the reference, edited by hand,
  never replaced with machine ones
  (this fork's newer strings are machine ones in every language, not checked by a native speaker yet). Dates and numbers use `Ui.locale()`. Text
  drawn every frame is cached and made again when `Ui.generation` changes. After changing text, run
  `python3 tools/translate.py`: it rebuilds `en.json` from the code and lists what each language lacks; translate those
  in every catalogue (or `--fill` with `ANTHROPIC_API_KEY`, which sends only the strings), and keep placeholders as they
  are. Run `python3 tools/translate.py --check` to validate all catalogues without writing files.
  No right-to-left languages yet (the layout isn't mirrored); CJK, Devanagari and Tamil use the system font.
  Tamil needs up to half as much room again as English: in the settings, `drawHint` shrinks a line that doesn't fit.
  Comments in English, short, only where the why isn't obvious.
- Settings come from `config.properties` through the generated `out/gen/io/freemytv/Config.java` (never edit that).
  What the person changes on the TV (`Prefs`: Home Settings, Shelf, Remote Buttons) wins over those first values.
- The tabs: `Tabs.all()`, never a fixed list. Until someone chooses "Languages you watch" (`Prefs.contentLanguages()` is null)
  they are Tamil and English with the ids they always had; then one per language (`Languages.tab`). The other languages
  are Trending's region row (`Languages.INTL`, `INDIA`, `SOUTH`) and the Languages list under it (`Languages.of`; Pan-India was a tab until 2027-01). Lists,
  rows and filters are saved by tab id, so an id never changes meaning. The region is `Prefs.region()`, asked each time.
- The first setup shows once, on a TV with no settings, no use and no TMDB key (`FirstRun`, `Prefs.setupPending`: asked
  before anything else writes a setting).
- Keys and addresses come from `Keys` (config.properties, then Connected Services on the TV). The manifest allows plain http
  for the computers at home, so a request to any address that isn't a fixed https one goes through `HomeNet.check` or
  `Keys.open`.
- Jellyfin: the TV signs in as a person (Quick Connect: `Jellyfin.begin`/`finish`, `Services.signInJellyfin`), one sign-in per
  profile. Never go back to an API key: it reads every user's library, and each request must stay that user's (`Keys.jellyfinUser`).
- Profiles: `Household` (plain, tested) has the rules and every path: the first profile's are the ones the app always had, another's
  are in `files/people/<id>` and `<prefs>-p<id>`. A process keeps the profile it started with (`People.me`); `People.switchTo`
  writes the next one and restarts :home, then the main process (`ModeJob.PEOPLE`). So: somebody's own file goes through
  `ProfileStore.dir`, `Watching.dir`, `People.dir` or `Prefs.own()`, never `getFilesDir()`, and into `Backup.FILES` as the first
  profile's path. Kids mode: titles from TMDB only through `Recs.get` (`Kids.get` takes out what doesn't suit; `Ages` has the
  ratings, unknown = hidden), apps only through `HomeApps.launchIntent`.
- Simkl (watched history): `Simkl` is the wire and the sign-in, `SimklState` the merge rules (plain, tested), `SimklSync`
  a run, `SimklTv` the TV's side and its threads. Never send `/sync/history/remove` a film, or a series without
  episodes: it deletes the title from the person's library, with their rating.
- The remote's app buttons (`RemoteKeys`, `RemoteKeyService`) use each brand's key codes, the service is on only in Free
  My TV mode and lives alone in the `:keys` process: what it reads is in `remote-keys.txt` (`Prefs.keyApp`), never in
  SharedPreferences, and `onKeyEvent` does no heavy work. The brands' codes: DEVICES.md.
- After any change, `./build.sh` must end with `Built FreeMyTV.apk`.
- LG and Samsung (`web/`): plain ES5 JavaScript and CSS without variables, grid or backdrop-filter; only transform and
  opacity animate. `web/home.js` follows `HomeView`'s layout and behavior, so a design change on Android belongs there
  too. The rest: DEVICES.md.

## Always

- Google TV's setup app (`setupwraith`) goes off before the stock home screen and comes back after it, everywhere
  (`targets` order, `applyOriginal`, `revertHomeNow`, `verifyNow`): with the home screen off and it on, its
  RecoveryActivity takes Home, and a restart there factory-reset a Xiaomi. If it can't go off, the home screen stays on.
  The Kalley 43G200 (`R3_GTV`) turns it back on at every start and boot-looped without its home screen: the switch
  refuses there. On Amazon Fire TV (Fire OS: `HomeMode.AMAZON`), Amazon's launcher keeps the Home button (`priority=950`
  on `CATEGORY_HOME`), so the switch refuses Free My TV mode while *Original* and the watchdog still run, and no
  `com.amazon.*` package is ever turned off (`mayTurnOff`).
- Never turn off an app that saved a Wi-Fi network: Android deletes its networks and Original can't bring them
  back (`wifiOwners` in `HomeMode`). When the Wi-Fi service doesn't answer, the switch stops on Wi-Fi, and the boot
  check leaves the setup app and the stock home screen for later.
- Never commit `config.properties`, `*.keystore` or any key.
- Never uninstall or clear the data of system apps; only `pm disable-user --user 0`, through `HomeMode`, so
  *Original* can bring it back.
- Don't change the TV's picture, sound, network or account settings.
- Keep the way back working: the *Original* mode and the watchdog.
