# FletchTunes: what this fork changes

FletchTunes is Fletch's personal fork of [Metrolist](https://github.com/MetrolistGroup/Metrolist), the YouTube Music client for Android. It is built for one person's daily listening and is not published as an app. Everything below is on `main`; upstream Metrolist is merged in from time to time. Last updated 22 December 2026.

## Where it stands

A debug build is in daily use on Fletch's phone. Queues, the scaled-down app, offline mode and the first battery fixes are in use and confirmed. The newest build (7 November) adds Android Auto improvements, a fix for podcast episodes that would not play, and listening-progress sync to YouTube; these are installed but not yet tested in the car or over a full listen. Battery use during screen-off music playback is still being measured: the first fixes cut CPU per playback hour by about a quarter in real use, and the rest of the gap is under investigation.

## What's different from Metrolist

**Parallel queues.** Like OuterTune, the app keeps several named queues and remembers them across restarts. A Queues tab lists them with "Song N of M", and you can open, rename, switch, delete, or merge one queue into another. Starting something new makes a new queue instead of overwriting the one you were on, and a queue resumes mid-song, or "Play from beginning" in its menu starts its first song at 0:00.

**The queue holds only what you started.** Tapping a song, album or playlist puts just that in the queue. Radio suggestions sit in a separate Autoplay section below it and only play once the queue runs out. A shuffle order is picked once and kept across switches and restarts. Each queue also remembers the order it was made in, and "Restore original order" on its page turns shuffle off and puts it back, with songs added later at the end, on every device.

**A smaller app.** One build flag (`DISCOVERY_FEATURES`, off by default) removes the Home and Listen Together tabs, so the app is Search, Queues and Library, opening on Queues. It also stops the background work those screens caused. A single "Discover Mix" entry stays at the top of Library > Playlists, which shows your own playlists in list view. Build with `-PdiscoveryFeatures=true` to get everything back.

**Offline mode.** With no network the app shows and plays only downloaded music, skips songs that aren't downloaded, searches the on-phone library, and switches back by itself when the connection returns.

**Android Auto.** Voice requests from the phone ("play my driving playlist", "shuffle artist X") now reach the app, connecting to the car resumes the last queue, and the car's browse screen has Queues and Discover Mix. The car's buttons lead with shuffle, like and radio.

**Podcasts.** Episodes from RSS-imported podcasts, which always failed to play, now play from the publisher's own audio file. Listening progress is reported back to YouTube, so an episode shows how far you got. Library's pills lead with Playlists, Albums and Podcasts, and the Podcasts pill opens with "Continue listening", the last three episodes started but not finished, which resume where you left off. The player shows back-15 s and forward-30 s buttons on an episode, and Previous and Next on a headset, the car or the notification seek within an episode the same way (three quick presses change episode; a "Podcast seek on skip" switch turns this off). SponsorBlock, as in upstream Metrolist 14, skips crowd-flagged intros, sponsor, self-promotion and subscribe-reminder segments in episodes (each a switch under "SponsorBlock: what to skip", where outros and previews can also be turned on; the toast says what it skipped), including when you land in the middle of one by seeking forward or resuming; rewinding into a segment (back-15 s, Previous, or dragging back) plays it instead of skipping again. It has its own switch. Both are under Settings > Player and audio > Podcasts. The full player shows an episode's release date under its title ("Released 14 Dec 2026 · 8 days ago"), looked up from YouTube once and kept with the episode, so it also shows offline. For shows whose own YouTube channel posts the episodes without the inserted ads (Lex Fridman, Intentionally Blank and 99% Invisible so far; more are one config entry each), an episode from the podcast feed plays the channel upload instead when a matching one is found, and falls back to the feed audio when not. Lex positions are translated between the two timelines, so resume, the listened marker and the queue stay on the feed episode's clock; SponsorBlock and YouTube watch history use the upload. Each such show has a "Play ad-free YouTube version" chip on its page, on by default, and the full player says where the audio is coming from: "YouTube upload (ad-free)", "Podcast feed (RSS)" or "YouTube". Publisher audio now sends a User-Agent, without which Buzzsprout-hosted feeds such as Intentionally Blank refused to play.

**Battery.** Screen-off playback does less work: the player wakes less often, volume normalisation is cheaper, the lock screen isn't sent a position update every 3 seconds, and screens stop polling while they're hidden. A crash on every reboot before the phone was first unlocked is fixed.

**Look.** Renamed FletchTunes with its own icon, and Speed Dial first on the home screen with a shuffle button on each tile.

## Notes for anyone reading the code

The application id is unchanged (`com.metrolist.music`; debug builds install as `com.metrolist.music.debug`) so upstream merges stay easy. Build and device notes are in [CLAUDE.md](CLAUDE.md); the queue design and its research are in [FLETCHTUNES-QUEUES.md](FLETCHTUNES-QUEUES.md). Commit messages on `main` carry the detail and the measurements behind each change.
