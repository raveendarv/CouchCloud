# CouchCloud: notes for Claude

Public repo (github.com/raveendarv/CouchCloud) with two parts:

- The root: a guide for running Jellyfin on a Windows laptop (`README.md`, `scripts/*.ps1`). No torrent,
  qBittorrent, Stremio or search-plugin content in the guide.
- `free-my-tv/`: Raveendar's customized copy of [Free My TV](https://github.com/simbasjungles/free-my-tv), the home screen on
  their TCL Google TV. **All TV code changes happen here** (since 2026-12-10; the old clone at
  `~/code/explore/free-my-tv` is no longer where work happens). Before touching it, read `free-my-tv/CLAUDE.md` (upstream's
  code rules: they all apply) and `free-my-tv/HANDOFF.md` (private, gitignored: the TV, the hard constraints, the traps).
  Both are short on purpose. Each names the longer files to read only when the task needs them (`INSTALL.md`,
  `DEVICES.md`, `handoff/open.md`, `handoff/reference.md`): don't read those up front.

## Working on the TV code

- Build from `free-my-tv/`: `JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./build.sh` must end with `Built FreeMyTV.apk`.
  Chain build and install with `set -o pipefail`.
- Install: `adb install -r FreeMyTV.apk` (adb runs outside Claude Code's sandbox), then
  `adb logcat -d | grep FATAL` before saying it's done: 3 crashes send the TV back to the original home screen.
- `tools/check.sh` must pass in full before a push (GitHub runs it on every push to main: `.github/workflows/check.yml`).
  New text on screen has to be in all 25 catalogues besides English: `python3 tools/translate.py` lists what is missing.
- Private files, never committed (already gitignored): `free-my-tv/config.properties` (TMDB, Stremio keys),
  `free-my-tv/freemytv.keystore` (signs every update: losing it means uninstalling the app on the TV),
  `free-my-tv/tools/recs/.auth.json`, `free-my-tv/tools/recs/data|cache`, `free-my-tv/HANDOFF.md`, `free-my-tv/handoff/`.
  Before each commit, scan the diff for keys and the home IPs (192.168.1.x other than upstream's example .50).

## Keeping the notes small

Every session reads this file, `free-my-tv/CLAUDE.md` and `free-my-tv/HANDOFF.md`, so each line there costs every
session. A new rule or trap goes in one of them only if every task needs it; anything else goes in the file for its
subject. Work that is built and waiting to be seen on the TV is one or two lines in `handoff/open.md` (what to look at,
what is known to be wrong), never how it was built: that is in the code and `git log`. Delete a line when it is done.

## Push

"Push" means: commit here, then `gh auth switch -u raveendarv`, `git push`, `gh auth switch -u ravv_adobe`.
Commits go out as "Raveendar V" (repo-local git config). Never push anything to upstream (simbasjungles/free-my-tv).

## Upstream updates

`free-my-tv/` has upstream's code merged up to upstream commit `aa34335d25fa`. To bring newer upstream work in:
`git fetch https://github.com/simbasjungles/free-my-tv main`, then
`git diff aa34335d25fa FETCH_HEAD | git apply -3 --directory=free-my-tv`, resolve, build, test on the TV, and
update the commit id above. Upstream's `CLAUDE.md` is one file; here its install sections live in `INSTALL.md` and its
brand sections in `DEVICES.md` (same text), so upstream's changes to those parts are applied there by hand.
