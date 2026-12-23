# FletchTunes queues: persistence bug and OuterTune-style queues

This is the research from before any queue code was changed. Read `CLAUDE.md` (build environment) and `AGENTS.md` (repo rules) first.

## Goal

The queue was sometimes lost when the app closed. There are two parts: fix the lost queue (a bug), and add several remembered queues that can be switched between, as OuterTune has (a feature).

## How queue persistence works today

All in `app/src/main/kotlin/com/metrolist/music/playback/MusicService.kt`. Line numbers were checked against commit `838473b45`; they drift after any upstream sync, so search for the names.

- The queue is serialised to `files/persistent_queue.data` with Java `ObjectOutputStream` in `saveQueueToDisk()` (l.4078). The automix list goes to `persistent_automix.data` alongside it. The write runs on the service scope, not a background dispatcher, and is a plain truncate-and-rewrite.
- `saveQueueToDisk()` is called on:
  - song change, `onMediaItemTransition` (l.2596)
  - playback-state change, `onPlaybackStateChanged` (l.2643)
  - shuffle toggle (l.2822) and repeat toggle (l.2835)
  - a 60 s timer loop (l.1261–1266)
  - `onDestroy` (l.4270–4271)
- Playback position is saved every 15 s to `persistent_player_state.data` by a second timer loop right after the first (l.1268 onwards, `savePlayerStateToDisk()`).
- Restore happens in the service `onCreate` (l.1180): it reads the file and calls `playQueue(queue = restoredQueue, playWhenReady = false, restoringQueue = true)` (l.1195–1199).
- On any read or restore failure, `clearPersistedQueueFiles()` (defined l.1467) silently deletes all three files (calls at l.1204, 1208, 1225, 1229, 1255). The only trace is a Timber warning.
- Setting: `PersistentQueueKey`, shown as "Persistent queue" in Settings › Player, default true.
- Upstream `MetrolistGroup/Metrolist` has not changed this code since the fork base (`eebff5b54`, 18 Sep). There is no matching upstream issue; the closest is #4387 (radio cache).

## Hypotheses, most likely first

1. The file becomes unreadable and is silently deleted. Writes are not atomic (truncate then rewrite, so a kill mid-write leaves a corrupt file). `PersistQueue`, `MediaMetadata` and `PersistPlayerState` (in `models/`) declare no `serialVersionUID`, so any build that changes their shape cannot read the old file. That is likely on every reinstall after an upstream sync.
2. A new playback replaces the single restored queue: a Speed Dial tap, tapping a song, or Bluetooth auto-start (upstream #4206).
3. Queue edits (add, remove, move, play next) fire `EVENT_TIMELINE_CHANGED`, whose handler (l.2766) only updates metadata and never saves. A kill within about 60 s of an edit loses those edits (partial loss, not the whole queue).
4. The setting is off, for example after restoring a backup. "Stop music on task clear" only stops playback; `onDestroy` still saves.
5. Minor: when `playQueue` is called before the player is ready it re-calls itself without passing `restoringQueue` (l.1765), which resets shuffle on restore. The position restore uses a blind `delay(1000)` (l.1243).

## Reproduce BEFORE fixing

Do not change code until one of these reproduces. The debug build is debuggable, so `run-as` works. Package: `com.metrolist.music.debug`. `adb` is at `<Android SDK path>/platform-tools/adb`.

- Settings › Player: note whether "Persistent queue" and "Stop music on task clear" are on.
- Logs: `adb logcat -v time MusicService:* AndroidRuntime:E *:S`, and in a second terminal `adb logcat -b events | grep -E "am_kill|am_proc_died"`. Watch for "Queue saved successfully", "Skipping queue save", "Failed to read persisted queue, clearing data".
- Before and after each close: `adb shell run-as com.metrolist.music.debug ls -la files/`.
- Matrix: play a playlist, add 3 songs, then:
  - (a) back button
  - (b) swipe from recents within 60 s of the edit, and again after 70 s
  - (c) `adb shell am force-stop com.metrolist.music.debug`
  - (d) pause, background, then `adb shell am kill com.metrolist.music.debug`
  - (e) reboot
  - (f) install a new build over the old one
- The phone's battery management: `adb shell dumpsys deviceidle whitelist` and `adb shell cmd appops get com.metrolist.music.debug RUN_ANY_IN_BACKGROUND`.

## Plan

### Phase 0: sync with upstream

Do item 5 in `FLETCHTUNES-TODO.md` (sync with upstream) first, so the fix is written against current code.

### Phase 1: persistence fix

Only after hypothesis 1 or 3 reproduces. About 80–120 lines, half a day to a day, in `MusicService.kt`, `models/PersistQueue.kt` and `models/MediaMetadata.kt` (plus `models/PersistPlayerState.kt`).

- Atomic writes: `AtomicFile`, or write to a tmp file and rename.
- Pin `serialVersionUID` to the currently computed values (use `serialver` or read it from a failing deserialisation) so existing files stay readable.
- Save on `EVENT_TIMELINE_CHANGED`, debounced about 2 s, and in `onTaskRemoved` (l.4311).
- On read failure, rename the file to `.bad` instead of deleting it.
- Pass `restoringQueue` through in the re-call at l.1765.

Conflict risk is medium (upstream touched `MusicService.kt` five times in the last month) but the hunks are small. Consider offering it upstream as a PR.

### Phase 2a (recommended): recent queues

Keep the single live queue, and store up to N snapshots whenever `playQueue` replaces a queue.

- New `playback/QueueHistory`, a hook in `playQueue`, and a list in `ui/player/Queue.kt` that restores a snapshot via `playQueue(ListQueue)` with its own position and shuffle state.
- Store in a file or a small separate DB. No change to the main schema (`AGENTS.md` rule 5: do not edit the schema unless absolutely necessary; `MusicDatabase` is at version 38).
- About 400–600 lines, 2–3 days, low to medium conflict risk.

### Phase 2b: full OuterTune QueueBoard port

Merge and dedupe rules, live editing of inactive queues, OuterTune's shuffle model.

- About 2,000–3,000 lines, 1–2 weeks, a Room migration, and a rewrite of most queue code in `MusicService` and `Queue.kt`.
- High conflict risk on every upstream sync: it makes the playback core a permanent fork.
- The code must be adapted, not dropped in: package names, `MediaMetadata` fields and song foreign keys differ.
- Hazard: QueueBoard becomes the source of truth, so every path that edits the player directly has to go through it: add, move and remove; ExoPlayer shuffle; auto-load-more and radio continuation; Android Auto's `MediaLibrarySessionCallback`.
- OuterTune does not persist radio continuation.

## OuterTune reference

- Repo: https://github.com/OuterTune/OuterTune (`DD3Boh/OuterTune` redirects there). GPL-3.0 like Metrolist, so code can be adapted with attribution. Unmaintained; its README recommends Metrolist.
- The default branch `lite` is local-only. Port from `dev` (Feb 2026) or `release/0.10.x`.
- What the user sees:
  - one queue per source, titled after it (renamable)
  - replaying a source reuses its queue and adds only new songs
  - "Add to queue" makes a "<title> +" queue
  - up to 19 queues by default (1–30, in Experimental settings); the oldest is dropped
  - the queue sheet lists queues most recent first; tap previews, play switches, each row can be deleted
  - each queue keeps its shuffle state, current song and position, and all of them persist
- Code, under `app/src/main/java/com/dd3boh/outertune/`:
  - `playback/QueueBoard.kt` (about 940 lines; saves debounced 5 s behind a mutex)
  - `models/MultiQueueObject.kt`
  - Room tables `queue` and `queue_song_map` (`db/daos/QueueDao.kt`, `saveQueue` in `DatabaseDao.kt`)
  - UI: `ui/player/Queue.kt`, `ui/dialog/QueueDialogs.kt`

## Build and install

With a test phone on USB:

```bash
JAVA_HOME=<JDK path> ANDROID_HOME=<Android SDK path> ./gradlew :app:installFossDebug
```

It installs as `com.metrolist.music.debug`. It must be signed with the same debug key as the installed app (`app/persistent-debug.keystore` if present, otherwise `~/.android/debug.keystore`), or the install fails, and uninstalling first wipes the app's data, queue included. See item 1 in `FLETCHTUNES-TODO.md`.

## Open questions

Answer these before Phase 1 or 2.

1. What counts as "closed": back button, swiped from recents, phone restart, reopening hours later? Does it happen right after installing a new build?
2. Is the whole queue gone (empty player), or replaced by something newly started?
3. Is Settings › Player › Persistent queue on? Is Stop music on task clear on?
4. Option 2a (recent queues) or 2b (full OuterTune port)?

## Test on a phone

Tested on the debug build at `d77e3046`.

**Force-stop with no recent edit (case c): the queue came back exactly.** With a paused queue loaded, `adb shell am force-stop com.metrolist.music.debug` left the three persisted files untouched (same md5sums), and after a relaunch `dumpsys media_session` showed the same queue size, item and position.
`logcat` had no corruption or clear-data warnings.
This is evidence against hypothesis 1 as a general cause.
It does not clear it for case (f), a new build installed over an old file, which still needs its own test.

**Edit, then kill within the 60 s save window (cases c and d with an edit): not run.** It needs an unlocked screen to edit the queue.

**The code at `d77e3046`:**

- `MusicService.onEvents()` (about l.2778-2801): `EVENT_TIMELINE_CHANGED` and `EVENT_POSITION_DISCONTINUITY` still only set `currentMediaMetadata.value = player.currentMetadata` and never call `saveQueueToDisk()`. So the mechanism of hypothesis 3 is there: a queue edit that does not also trigger `onMediaItemTransition` or `onPlaybackStateChanged` is not saved until the 60 s timer or `onDestroy`.
- `playQueue()` (about l.1788-1799): the "player not initialized yet" branch still re-calls itself as `playQueue(queue, playWhenReady)`, dropping `restoringQueue`. The player may not be ready on any cold-start restore, so this is more than minor: check whether it resets shuffle on restore, separately from the lost queue.

**Assessment:** hypothesis 3 (an edit not saved in time) is the best-supported explanation, but it is not confirmed until an edit is seen to be lost after a kill within 60 s.

## Status and next step

At the time of this research no code had been changed. Next: run the edit-then-kill case, then start Phase 1 once it confirms the cause.
