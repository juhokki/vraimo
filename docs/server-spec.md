# Vraimo server feature spec

What a Vraimo server must do: its configuration, its HTTP API and the work it does in the background (live
streams, recordings, guide data). Use it to build another server and to check that an existing one is complete.
The Node server (`server/`) is the reference implementation: when this spec and that server disagree, raise it and
fix one of them. [client-spec.md](client-spec.md) describes the clients; its
[Server rules for clients](client-spec.md#server-rules-for-clients) section is the part of this spec that clients
depend on, written from their side.

## How to use this spec

- Each feature has an ID (for example `LIVE-04`). To verify a server, copy the checklists and mark each item pass,
  fail or not applicable, with a note for anything that differs.
- Texts in quotes are exact: error messages and stop reasons are shown to users, and clients match some stop
  reasons ([STR-06](#9-stream-files)). Keep them word for word.
- Times and limits (timeouts, retry delays, sizes) are part of the behaviour. A server may differ only where the
  item says so.
- "The provider" is the Xtream Codes IPTV service in the configuration. It allows **one connection** at a time:
  that rule shapes live TV and recording.

## Contents

1. [Configuration and startup](#1-configuration-and-startup)
2. [API conventions](#2-api-conventions)
3. [Provider and channel list](#3-provider-and-channel-list)
4. [Favorite categories](#4-favorite-categories)
5. [Guide data](#5-guide-data)
6. [Audio and subtitle tracks](#6-audio-and-subtitle-tracks)
7. [Live TV](#7-live-tv)
8. [Live stream production](#8-live-stream-production)
9. [Stream files](#9-stream-files)
10. [Schedules](#10-schedules)
11. [Recorder](#11-recorder)
12. [Recordings](#12-recordings)
13. [Recording playback](#13-recording-playback)
14. [Storage, logs and shutdown](#14-storage-logs-and-shutdown)

---

## 1. Configuration and startup

- [ ] **CFG-01 Config file.** Read `config.json` from the repository root, or from the path in the `CONFIG_PATH`
  environment variable. A missing file stops the server with "Config file not found: ‹path› (copy
  config.template.json to config.json)"; an invalid one stops it with "Invalid config in ‹path›:" followed by
  what is wrong. Fields:

  | Field | Default | Meaning |
  | --- | --- | --- |
  | `xtream.baseUrl` | required | Provider URL; trailing slashes are removed |
  | `xtream.username`, `xtream.password` | required | Provider account |
  | `saveFolder` | required | Where recordings are written |
  | `port` | 8080 | HTTP port (1–65535) |
  | `ffmpegPath` | `ffmpeg` | ffmpeg executable |
  | `ffprobePath` | next to ffmpeg | ffprobe executable; by default ffmpeg's path with "ffmpeg" replaced by "ffprobe", or `ffprobe` when `ffmpegPath` has no folder |
  | `dataDir` | `./data` | Database, logs and working files |
  | `channelCacheTtlMinutes` | 360 | How long the channel list is fresh ([PRV-02](#3-provider-and-channel-list)) |
  | `imdbRatings` | `true` | Add IMDb ratings to guide programmes ([EPG-05](#5-guide-data)) |

  Relative paths are resolved against the config file's folder. `saveFolder` and `dataDir` are created if they
  don't exist.
- [ ] **CFG-02 Startup.** In this order:
  1. Check that ffmpeg runs. If it doesn't, warn "WARNING: ffmpeg not found at "‹path›". Recordings will fail." and
     carry on.
  2. Delete the live and playback working folders (`dataDir/live`, `dataDir/playback`), and unfinished prepared
     playback folders (`dataDir/vod/*.tmp`).
  3. Start loading the channel list ([PRV-02](#3-provider-and-channel-list)), the XMLTV guide
     ([EPG-03](#5-guide-data)) and the IMDb ratings ([EPG-05](#5-guide-data)) in the background.
  4. Recover recordings interrupted by a stop or crash ([REC-08](#11-recorder)), then start the scheduler
     ([SCH-05](#10-schedules)).
  5. Listen on `port`, and log the address and the save folder.
- [ ] **CFG-03 Web client.** When the web client has been built (`web/dist`), serve its files, and serve its
  `index.html` for any other path outside `/api`, so the web app's own routes work. Without a build, warn
  'Frontend build not found at ‹path› (run "npm run build" or use the Vite dev server)' and serve only the API.

## 2. API conventions

- [ ] **API-01 JSON.** Every API route is under `/api` and answers JSON, except the stream and file routes
  ([STR-01](#9-stream-files), [PLY-08](#13-recording-playback)) and `204 No Content` answers. Request bodies are
  JSON, at most 16 KB. Don't send an `X-Powered-By` header.
- [ ] **API-02 Errors.** An error is `{ "error": "message", "details"?: {...} }` with a fitting status:
  - A request that fails validation: 400 "Invalid request", with the validation problems in `details`.
  - A body that isn't JSON: 400 "Invalid JSON body".
  - An unknown `/api` path: 404 "Not found".
  - Anything unexpected: 500 "Internal server error", with the error logged.
- [ ] **API-03 Ids.** Numeric ids in paths (channels, schedules, recordings) are positive integers; anything else is
  a 400. Live viewer ids and client ids are UUIDs.
- [ ] **API-04 Client id.** Clients send `X-Client-Id: ‹uuid›` on every request (client spec APP-02). The server
  uses it only to tell this device from other devices on live TV ([LIVE-02](#7-live-tv)). A missing or invalid
  header is not an error: that request counts as a device of its own.
- [ ] **API-05 Secrets.** The provider's password and every URL that contains it (stream, XMLTV and API URLs) stay
  on the server: never in an API answer, a playlist or a log line.

## 3. Provider and channel list

- [ ] **PRV-01 Provider calls.** Provider API calls are `GET ‹baseUrl›/player_api.php?username=…&password=…&action=…`
  and time out after 30 seconds. An HTTP error keeps the provider's `Retry-After` (seconds or a date) for the
  guide's rate limiting ([EPG-04](#5-guide-data)). A channel's stream is `‹baseUrl›/live/‹username›/‹password›/‹id›.ts`
  (username and password URL-encoded), and the XMLTV guide is `‹baseUrl›/xmltv.php?username=…&password=…`.
- [ ] **PRV-02 Channel list cache.** Categories (`get_live_categories`) and channels (`get_live_streams`) are
  fetched together and cached as one list. If either answer isn't a list, the fetch fails with "Unexpected
  response from Xtream source (check credentials)". Loading:
  - The list is first loaded at startup, so the first client doesn't wait for it.
  - Only a request that arrives before anything is cached waits for the provider.
  - Once the list is older than `channelCacheTtlMinutes`, it is still served while a fetch in the background
    replaces it.
  - A failed background fetch keeps the old list, and the next attempt waits at least 60 seconds.
  - Only one fetch runs at a time; requests during it share it.
- [ ] **PRV-03 List items.** A category is `{ id: string, name }`. A channel is
  `{ id: number, name, logo: string | null, categoryId: string | null }`; an empty logo is null. The provider's
  order is kept. Each channel's XMLTV id (`epg_channel_id`) is kept on the server only, compared without regard
  to case; "", "NULL" or a missing value means it has none.
- [ ] **PRV-04 Provider key.** The configured account is identified by the first 16 hex digits of the SHA-256 of
  `lowercase(baseUrl) + "\n" + username`. Data kept per provider (favorites, [FAV-02](#4-favorite-categories))
  uses it, so it survives switching accounts back and forth.
- [ ] **PRV-05 Category and channel routes.**
  - `GET /api/categories` returns every category.
  - `GET /api/channels` returns every channel. Query options:
    - `categoryId` (at most 50 characters) keeps that category's channels;
    - `search` (at most 200 characters) is trimmed and keeps the channels whose name contains it, ignoring case.
  - `GET /api/channels/:id` returns one channel, or 404 "Channel not found".

  When the provider can't be reached and nothing is cached, these answer 502 "Failed to fetch data from IPTV
  source".

## 4. Favorite categories

- [ ] **FAV-01 Routes.**
  - `GET /api/favorites/categories` returns the favorite category ids, in the order they were added.
  - `PUT /api/favorites/categories/:id` adds a favorite, with the category's current name if it is known.
  - `DELETE /api/favorites/categories/:id` removes one.

  Ids are 1–50 characters. `PUT` and `DELETE` answer 204, also when nothing changed.
- [ ] **FAV-02 Per provider, matched by name.** Favorites are stored per provider ([PRV-04](#3-provider-and-channel-list))
  with the category's id and name. When the list is read, each favorite is matched to the current categories:
  1. a category of the same name (ignoring case and surrounding spaces), the same id preferred if several share
     the name;
  2. otherwise a category with the same id.

  This survives both the provider renumbering its categories and renaming one. A matched favorite is updated to
  the category's current id and name; if that id is already a favorite, the duplicate is dropped. A favorite with
  no match is kept, not returned, in case the category comes back. Without the category list (the provider
  can't be reached), the stored ids are returned as they are.
- [ ] **FAV-03 New provider.** The first time a provider's favorites are read, it starts with the other providers'
  favorites that have a category of the same name there. This happens once per provider.

## 5. Guide data

- [ ] **EPG-01 Programmes.** A programme is `{ title, description, start, end, imdb? }`, with `start` and `end` as
  ISO 8601 UTC times, and `imdb` as in [EPG-06](#5-guide-data). A missing title is "Untitled"; a missing description is "". Lists are sorted by start and hold only
  programmes that haven't ended.
- [ ] **EPG-02 Routes.**
  - `GET /api/epg?ids=1,2,3` returns `{ "‹channelId›": [programmes] }`. Up to 50 distinct ids; repeats are
    ignored. A channel whose guide can't be loaded gets `[]`, and the failure is logged.
  - `GET /api/epg/now-next?ids=…` returns `{ "‹channelId›": { now, next } }`. `now` is the programme on now and
    `next` the first one starting at or after its end (after the current time when nothing is on); either may be
    null.
  - `GET /api/epg/:channelId` returns that channel's programmes. When the guide is temporarily unavailable
    ([EPG-04](#5-guide-data)), it answers 503 "EPG temporarily unavailable from IPTV source" with a
    `Retry-After` header in seconds; any other failure is 502 "Failed to fetch EPG from IPTV source".

  The batch routes ask the provider for at most 2 channels at a time.
- [ ] **EPG-03 XMLTV guide.** The provider's XMLTV file (every channel in one download, often tens of MB) is the
  main source.
  - It loads in the background at startup and then every 6 hours. A download that takes over 5 minutes fails.
  - A failed load is retried after 15 minutes, or after the provider's `Retry-After` if that is longer. The
    previous guide is kept meanwhile.
  - The file is read as a stream, keeping only:
    - programmes of channels in this account (by XMLTV id, ignoring case);
    - with a valid start and stop, stop after start;
    - that haven't ended.
  - Times look like `20261207180000 +0200`; without an offset they are UTC.
  - Of several `<title>` or `<desc>` elements, the first non-empty one is used.
  - XML errors skip that part of the file and are counted in the log; they don't fail the load.
  - A file with no programmes for this account's channels doesn't replace the guide (the per-channel source
    may still have data).
  - A channel's programmes come from the XMLTV guide when the guide has its XMLTV id. Otherwise, and for every
    channel until the first load succeeds, they come from [EPG-04](#5-guide-data).
- [ ] **EPG-04 Per-channel guide.** The provider's per-channel API is the fallback source:
  - It asks `get_simple_data_table` (several days). If that fails, other than with HTTP 429, it asks
    `get_short_epg` with `limit=20`; if that fails too, the first error counts. Titles and descriptions are
    base64.
  - Answers are cached:

    | Answer | Kept for |
    | --- | --- |
    | Full guide with programmes | 24 h |
    | Short guide | 3 h |
    | Full guide that is empty (the channel has no guide) | 3 h |

  - Past that time, the cached programmes are served at once and fetched again in the background. A request waits
    only when nothing useful is cached: nothing at all, or only programmes that have all ended.
  - A failed fetch isn't repeated for that channel for 5 minutes; cached data is served meanwhile.
  - HTTP 429 pauses all guide requests to the provider, for its `Retry-After` or else 60 seconds.
  - A channel is fetched at most once at a time; requests during it share the answer.
  - When a fetch is paused or backed off and nothing is cached, the channel's guide is unavailable
    ([EPG-02](#5-guide-data)).
- [ ] **EPG-05 IMDb ratings.** With `imdbRatings` on, the server keeps an index of IMDb ratings built from IMDb's
  non-commercial datasets (`https://datasets.imdbws.com/`, for personal, non-commercial use). With it off, nothing
  is downloaded and programmes have no ratings.
  - The build reads, as streams, without saving the downloads:
    1. `title.ratings.tsv.gz`: titles with at least 1000 votes (fewer votes means obscure titles, which cause
       false matches on generic programme names);
    2. `title.basics.tsv.gz`: of those, only films (the types movie, tvMovie, tvSpecial, short and tvShort, with
       their runtime) and series (tvSeries and tvMiniSeries), with their primary and original titles and start
       year;
    3. `title.akas.tsv.gz`: the kept titles' other titles for the regions FI and SE.
  - The index is saved to `dataDir/imdb-index.json` and loaded from there at startup. It is rebuilt in the
    background when it is older than 7 days, checked at startup and every 24 hours. A failed build is retried
    after 1 hour and the old index is kept meanwhile. The log says when a build starts and ends ("IMDb index
    built: ‹n› titles in ‹s› s") or fails.
- [ ] **EPG-06 Matching.** Every guide route ([EPG-02](#5-guide-data)) adds `imdb: { id, rating, votes }` to a
  programme whose title matches a title in the index (`id` is the IMDb id such as `tt0111161`, `rating` the
  average from 1 to 10 with one decimal). Without a match, or before an index has loaded, the field is left out.
  - Before matching, the programme title loses a leading "Elokuva:", "Film:" or "Movie:", and trailing
    parentheses holding an age limit or marker such as "(12)", "(S)" or "(T)". A trailing "(‹year›)" is removed
    and used as the year.
  - Titles are compared ignoring case, accents, punctuation, "&" against "and", and
    spacing.
  - A film only matches a programme whose length (end − start) is from 3/4 of the film's runtime to twice it
    plus 30 minutes, so a talk show or concert that shares a film's name doesn't get its rating. Series and
    films without a runtime aren't checked.
  - Of several matching titles, the one whose start year is within a year of the programme's year wins; the year
    comes from the title, else from the first year between 1920 and next year in the description. Otherwise, and
    among equals, the title with most votes wins.

## 6. Audio and subtitle tracks

- [ ] **TRK-01 Learned tracks.** A channel's tracks are learned each time its live stream starts
  ([LIVE-05](#8-live-stream-production)) and saved per channel. Until then they are null.
  - An audio track is `{ index, language, codec, channels, flags }`. A subtitle track is
    `{ index, language, codec, flags }`.
  - `index` is the track's position among the stream's audio, or subtitle, streams.
  - `language` is a lowercase 2–3 letter code, or null.
  - `channels` is the channel layout as ffmpeg prints it (for example "stereo" or "5.1(side)").
  - `flags` are dispositions such as "default", "visual impaired" or "hearing impaired".
- [ ] **TRK-02 Saved choice.** One audio track and one subtitle track (or subtitles off) can be saved per channel.
  Every device starts with it. Each player switches tracks on its own device, so saving never restarts a stream.
  A saved choice is resolved against the channel's current tracks:
  - by language, preferring the saved position among tracks of that language;
  - by position only when it was saved without a language;
  - a language the channel no longer has resolves to nothing.

  The saved choice itself is kept, so it applies again if the track comes back. Audio that resolves to nothing
  plays track 0; subtitles that resolve to nothing are off.
- [ ] **TRK-03 Playable subtitles.** Only DVB subtitles (`dvb_subtitle`) are offered to players, because players
  draw them themselves. Streams carry every subtitle stream, teletext included, but the others are not offered.
- [ ] **TRK-04 Routes.**
  - `GET /api/channels/:id/audio` returns `{ tracks, selected, chosen }`:
    - `selected` is the resolved track index (0 when unknown);
    - `chosen` is whether a choice is saved that still resolves. With no tracks known yet, a saved choice counts.
  - `GET /api/channels/:id/subtitles` returns `{ tracks, selected, chosen }`:
    - `tracks` holds the playable ones only;
    - `selected` is the resolved index, or null for off;
    - `chosen` is true for a saved "off", or a saved track that still resolves to a playable one.
  - `PUT /api/channels/:id/audio` with `{ index }` saves an audio track. An index the channel doesn't have is 400
    "Unknown audio track for this channel".
  - `PUT /api/channels/:id/subtitles` with `{ index: number | null }` saves a track or off. A track that isn't
    playable is 400 "Unknown subtitle track for this channel".
  - `PUT /api/channels/:id/tracks` with `{ audio?, subtitles? }` saves both at once, with the same checks; nothing
    is saved if either is invalid.

  The `PUT` routes answer 204.

## 7. Live TV

- [ ] **LIVE-01 One stream, many viewers.** There is at most one live stream at a time. Any number of players can
  watch it; each is a *viewer* with its own id, which clients get as `sessionId`. Each viewer belongs to a device:
  the `X-Client-Id` of the request that added it, or a device of its own when there is none.
- [ ] **LIVE-02 Starting.** `POST /api/live/:channelId` with `{ takeover?: boolean, replaces?: uuid, format?: "hls" | "ts" }`
  returns `{ sessionId, playlistUrl, streamUrl }`. Both URLs end in `?viewer=‹sessionId›` ([STR-01](#9-stream-files)).
  In order:
  1. An unknown channel is 404 "Unknown channel".
  2. While a recording is running or starting: 409 "A recording is in progress; live TV is unavailable" with
     `details.code = "recording"`.
  3. `replaces` (this client's previous viewer) is removed from the current stream first, so a client never
     blocks itself.
  4. If the stream is already running this channel, the viewer is added to it.
  5. Otherwise, the current stream is replaced. If devices other than the asking one are still watching it, and
     `takeover` isn't set, the answer is 409 "‹channel name› is being watched on another device" with
     `details = { code: "live_busy", channelId, channelName, viewers, others, watching }`, where `viewers` is the
     number of other devices. With `takeover`, or when only this device was watching, the old stream stops (its
     players see "Taken over by another device" when others were watching, otherwise "Switched to another
     channel") before the new one starts, as the provider allows one connection.
  6. The answer comes once the requested format can be played ([LIVE-06](#8-live-stream-production)):
     - `hls` (the default) once every HLS playlist exists;
     - `ts` once the MPEG-TS stream has its first keyframe.

     A viewer joining a running stream waits for the same. The wait is at most 20 seconds. A failure to start
     is 502 with the reason (for example "Timed out waiting for stream", or ffmpeg's last error line).

  The new viewer is counted as soon as the stream is created, before it is playable.
- [ ] **LIVE-03 Keep-alive and leaving.**
  - Every request for one of the stream's files with `?viewer=‹id›` keeps that viewer alive, and so does an open
    MPEG-TS stream while data is sent to it ([STR-04](#9-stream-files)).
  - Every 10 seconds, viewers not seen for 45 seconds are removed. When none are left, the stream stops with
    "Stopped: no viewers".
  - `DELETE /api/live/:id` (a UUID) removes that viewer and answers 204. When it was the last one, the stream
    stops with "Stopped by viewer". The id of the stream itself stops it outright. Unknown ids are ignored.
- [ ] **LIVE-04 Status.** `GET /api/live/status` returns:
  - `recordingActive`, `recordingChannelId`, `recordingId`;
  - `recording`: `{ recordingId, channelId, channelName, scheduleId, title, startTime, endTime }` of the running
    recording, or null;
  - `liveChannelId`;
  - `live`: `{ channelId, channelName, viewers, others, watching }` or null.
    - `viewers` counts distinct devices.
    - `others` counts the devices other than the asking one (by `X-Client-Id`).
    - `watching` tells whether the asking device has a viewer.
  - `activeSchedules`: the number of schedules ([SCH-01](#10-schedules)) that are `scheduled` or `recording`.

## 8. Live stream production

- [ ] **LIVE-05 Reading the provider.** The server reads the channel's stream from the provider itself and feeds it
  to ffmpeg, so that it can drop repeats ([LIVE-07](#8-live-stream-production)). It sends the User-Agent
  `Lavf/62.12.102`, as ffmpeg does, since some providers only serve known players.
  - When the provider ends the stream, a network error happens, or no data arrives for 15 seconds, it reconnects
    after 1, 2, 4 and 8 seconds. Data arriving resets that count.
  - It gives up after the fourth retry. An HTTP error status from the provider ends it at once ("Server returned
    ‹status›").
  - Giving up ends ffmpeg's input, and with it the stream ("Live stream ended: ‹reason›").
- [ ] **LIVE-06 Outputs.** One ffmpeg writes both outputs from the same input, so they share timestamps:
  - **HLS** ([STR-02](#9-stream-files)). Segments of about 2 seconds; copied video is cut at the next keyframe.
    Each playlist lists the last 12 segments. Segment file numbers wrap after 200.
  - **One MPEG-TS stream** on ffmpeg's output for [STR-04](#9-stream-files), carrying:
    - the copied video;
    - every audio track as AAC stereo, 160 kbit/s;
    - every subtitle stream, copied.

    Packets are flushed as they are written.

  The audio renditions are those of the channel's audio tracks as last learned, or track 0 when none are known.
  The saved audio choice is the default rendition ([TRK-02](#6-audio-and-subtitle-tracks)). The video's codec
  string for the master playlist comes from the stream as it starts:
  - H.264 is `avc1.‹profile›‹level›`; profile High and level 4.0 are used when unknown;
  - HEVC is `hvc1.1.6.L120.90`;
  - `mp4a.40.2` is added when there is audio;
  - for other codecs it is left out.
- [ ] **LIVE-07 Repeats dropped.** Providers sometimes jump back and send the last 10–35 seconds of a channel again.
  The server drops such stretches before ffmpeg, so players neither show them twice nor fall behind live.
  - A video keyframe already sent, further back than the previous keyframe, starts a repeat. Keyframes are
    compared by content, and are at least 4,000 bytes; the last 600 are remembered.
  - From there, the channel's audio, video and subtitle packets are dropped until a keyframe not sent before,
    where the stream continues. Tables (PAT, PMT and the like) always pass.
  - A keyframe equal to the previous one is a still picture, not a repeat.
  - A repeat lasting over 2 minutes is let through: better a repeat than a channel that stays silent.
- [ ] **LIVE-08 Fast start.** A channel watched before has its tracks known, so ffmpeg analyses its input for only
  1 second. If ffmpeg then fails because it couldn't learn a stream's details ("incorrect codec parameters"),
  the stream is started again with full analysis. That channel then always gets full analysis until the server
  restarts.
- [ ] **LIVE-09 Track changes.** As the stream starts, ffmpeg lists its tracks; they are saved
  ([TRK-01](#6-audio-and-subtitle-tracks)). With short analysis, an audio track's codec and channel layout may be
  missing; they are taken from the saved track of the same index and language. If the audio track numbers differ
  from the renditions being written (a first watch, or a channel that changed):
  - Before the stream answered, it is started once more with the right renditions.
  - After that, it restarts with "Audio track changed" and keeps every viewer, so players rejoin.

  If only the languages differ, the renditions are relabelled; the master playlist is built per request.
- [ ] **LIVE-10 Start log.** Each start logs how long its steps took:
  - stopping the stream it replaced;
  - analysing the input, and whether that was short or full;
  - the first keyframe of the MPEG-TS stream;
  - all playlists ready;
  - the first segment's length;
  - the whole wait of the request, in its format.

  Only for diagnosis; the format is free.

## 9. Stream files

- [ ] **STR-01 Route.** `GET /api/hls/:sessionId/:file` serves the files of a live stream or of a recording being
  converted ([PLY-04](#13-recording-playback)). The allowed names are `master.m3u8`, `index.m3u8`, `seg_NNNNN.ts`,
  `audioN.m3u8`, `audioN_NNNNN.ts` and, for live streams, `live.ts`. Anything else is 404 "Not found".
  Headers:
  - Playlists are `application/vnd.apple.mpegurl` with `Cache-Control: no-cache, no-store`.
  - Segments are `video/mp2t` with `Cache-Control: private, max-age=3600`.

  Every request counts as an access to the session.
- [ ] **STR-02 Rendition layout.** Live streams, converted recordings and prepared conversions
  ([PLY-07](#13-recording-playback)) all use the same layout:
  - `index.m3u8` (the main playlist) has the copied video and every subtitle stream, copied, as MPEG-TS segments.
  - Each audio track N has its own audio-only playlist, `audioN.m3u8`, AAC stereo at 160 kbit/s.
  - `master.m3u8` lists them:
    - an `EXT-X-MEDIA` audio entry per track in group `aud`, named "Track ‹n›" or "Track ‹n› (‹language›)", with
      `LANGUAGE` when known and `DEFAULT=YES` on the default track;
    - one `EXT-X-STREAM-INF` (`BANDWIDTH=8000000`, `CODECS` when known, `AUDIO="aud"` when there is audio)
      pointing to `index.m3u8`.

  Each player picks its own audio and subtitles.
- [ ] **STR-03 Live master.** For a live stream, the master is built per request. The request's `viewer` is added
  to every playlist URI in it (`index.m3u8?viewer=…`), because players reload the media playlists, not the
  master, and those reloads keep the viewer alive. Players get a master only once every playlist in it exists.
- [ ] **STR-04 Live MPEG-TS stream.** `live.ts` is the live stream as one continuous MPEG-TS response, shared by
  every player of it.
  - **Joining.** A response starts with the latest PAT and PMT, then the stream from its latest video keyframe
    (from the latest PAT for a stream without video), then live data, so a player starts at once.
  - **Pace.** Data is sent at the pace of the stream's own clock (PCR), 3 seconds ahead of real time, even when
    the provider sends faster (providers do for minutes after connecting). The surplus waits on the server. Past
    256 MB waiting, the waiting stream skips to its newest keyframe and the players reconnect.
  - **Slow players.** A player with over 8 MB unsent is disconnected. Players never slow the stream down.
  - **Headers.** Each response has `X-Stream-Id` (this stream; it changes when the stream restarts) and
    `X-Stream-Time`: where its data starts, in ms on the stream's clock. That clock runs on without jumps;
    clock jumps over 10 seconds count as discontinuities, not time passing.
  - **Resuming.** With `?stream=‹id›&from=‹ms›`, where `id` is the same stream's id, the response starts at the
    last keyframe at or before `ms`, if that is among the last 30 seconds sent (at most 64 MB kept). It continues
    from there at real-time pace, so that player stays behind live by that much. Otherwise it starts at the
    latest keyframe.
  - **Ending.** The response ends when the stream stops.
- [ ] **STR-05 Stopped streams.** When a stream stops, its files are deleted. Requests for it then answer 410 with
  `{ "error": "‹reason›" }`; the reasons of the last 50 stopped streams are kept. An id never seen, or no longer
  remembered, is 404 "Stream not found".
- [ ] **STR-06 Stop reasons.** The reasons are exact, because clients act on them:

  | Reason | Stream | When |
  | --- | --- | --- |
  | `Stopped: a recording started` | live | A recording takes the provider connection |
  | `Audio track changed` | live | The channel's audio tracks changed ([LIVE-09](#8-live-stream-production)) |
  | `Taken over by another device` | live | Another device started another channel with `takeover` |
  | `Switched to another channel` | live | The same device started another channel |
  | `Stopped: no viewers` | live | Keep-alive ran out ([LIVE-03](#7-live-tv)) |
  | `Stopped by viewer` | live | The last viewer left |
  | `Live stream ended: ‹error›` | live | ffmpeg or the provider input ended |
  | `Failed to start live stream` | live | A start failed |
  | `Recording finished` | recording | Only when nothing was playable yet ([PLY-05](#13-recording-playback)) |
  | `Restarting playback` | recording | A recording's conversion is replaced ([PLY-04](#13-recording-playback)) |
  | `Stopped: too many simultaneous playbacks` | recording | [PLY-04](#13-recording-playback) |
  | `Stopped: idle` | recording | [PLY-04](#13-recording-playback) |
  | `Recording deleted` | recording | [REC-05](#12-recordings) |
  | `Playback failed: ‹error›`, `Failed to start playback` | recording | Conversion failed |
  | `Server shutting down` | both | [DATA-04](#14-storage-logs-and-shutdown) |

## 10. Schedules

- [ ] **SCH-01 Schedule.** A schedule is `{ id, channelId, channelName, title, startTime, endTime,
  durationMinutes, status, error, createdAt, updatedAt }`. Times are ISO 8601 UTC. `status` is one of `scheduled`,
  `recording`, `failed` or `cancelled`; a completed schedule is removed ([REC-06](#11-recorder)). `error` explains
  a failure, or is null.
- [ ] **SCH-02 Routes.**
  - `GET /api/schedules` lists every schedule, latest start first.
  - `GET /api/schedules/:id` returns one, or 404 "Schedule not found".
  - `POST /api/schedules` creates a schedule and answers 201 with it.
  - `PUT /api/schedules/:id` changes one. Only a `scheduled` schedule can be changed; otherwise it is 409 "Cannot
    edit a schedule with status "‹status›"".
  - `DELETE /api/schedules/:id` deletes one and answers 204. A recording one is stopped first
    ([REC-04](#11-recorder)). Its recordings are kept.
- [ ] **SCH-03 Input.** `POST` and `PUT` take `{ channelId, title?, startTime, durationMinutes }`:
  - `startTime` is ISO 8601 with an offset.
  - `durationMinutes` is 1–1440.
  - `title` is trimmed and at most 200 characters; empty means the channel's name.

  The server stores the channel's current name and the end time (start + duration). Rejected:
  - a start more than 60 seconds in the past: 400 "Start time is in the past";
  - an unknown channel: 400 "Unknown channel";
  - the provider can't be reached for the channel list: 502 "Failed to fetch data from IPTV source";
  - overlapping a `scheduled` or `recording` schedule (other than itself when editing): 409 "Overlaps with
    "‹title›" (only one recording at a time)", with that schedule in `details.conflict`. A schedule that ends
    exactly when another starts doesn't overlap it.
- [ ] **SCH-04 One at a time.** The provider allows one connection, so at most one recording runs at a time, and a
  recording always has priority over live TV.
- [ ] **SCH-05 Scheduler.** Every 5 seconds, and whenever a recording ends:
  1. Each `scheduled` schedule whose end has passed becomes `failed` with "Missed: server was not running or
     another recording was active".
  2. If no recording is running or starting, the `scheduled` schedule with the earliest start that is due (start
     has come, end hasn't) starts recording:
     - The live stream stops with "Stopped: a recording started".
     - A recording is created ([REC-01](#11-recorder)).
     - The schedule becomes `recording`.

     If that fails, the schedule becomes `failed` with the reason.

  A schedule that is due late (the server started, or another recording ended) still records the time that is
  left.

## 11. Recorder

- [ ] **REC-01 File.** A recording is written to `‹saveFolder›/‹title›/‹title› - ‹YYYY-MM-DD HHMM›.ts`, with the
  scheduled start in the server's local time.
  - The title is cleaned for every file system:
    - characters `<>:"/\|?*` and control characters removed;
    - runs of spaces and of dots collapsed;
    - leading and trailing dots and spaces removed;
    - at most 80 characters;
    - a Windows reserved name (`con`, `prn`, `aux`, `nul`, `com0`–`com9`, `lpt0`–`lpt9`) prefixed with `_`;
    - empty becomes "Recording".
  - An existing name gets " (2)", " (3)" and so on.
  - The path must stay inside the save folder.
  - While recording, data goes to `‹file›.partial`, which is renamed when the recording finishes.
- [ ] **REC-02 Capture.** ffmpeg reads the channel's stream directly from the provider:
  - with its own reconnect options and a 15-second read timeout;
  - copying every video, audio and subtitle stream unchanged into MPEG-TS, so playback can offer every track and
    other players such as Plex and VLC can read the file;
  - with its output appended to the `.partial` file.
- [ ] **REC-03 Never give up before the end.** A recording is tried as hard as possible until its end time:
  - Whenever ffmpeg exits before the end (an error, the provider ending the stream), it starts again, whatever
    the error. There is no attempt limit.
  - The delay before each start is 2, 5, 10, 15, then 30 seconds for every later attempt, but never past the end
    time. A run that lasted over 60 seconds resets the delays.
  - No data for 30 seconds counts as a stall: ffmpeg is stopped and started again.
  - Each restart increases the recording's `retryCount` and saves the last error ("Stalled: no data received", or
    ffmpeg's last lines). Data arriving clears the error.
  - At the end time the recording stops. ffmpeg exiting within 2 seconds of the end also finishes it.
  - A write error on the file stops the recording with "Write error: ‹message›".
- [ ] **REC-04 Stopping early.** Deleting a recording schedule stops it ([SCH-02](#10-schedules)). The recording is
  finished as at the end (kept when it has data), and the schedule is then deleted.
- [ ] **REC-05 Stopping ffmpeg.** Every ffmpeg the server runs is stopped with SIGTERM, again after 1.5 seconds,
  and SIGKILL after 5 seconds if it still runs. A single SIGTERM doesn't interrupt a blocked read.
- [ ] **REC-06 Finishing.** When a recording ends:
  1. Conversions following it are closed ([PLY-05](#13-recording-playback)), so the file can be renamed.
  2. `.partial` is renamed to the final name.
  3. With data, the recording becomes `completed` with its size, and its schedule is deleted: its job is done,
     and the recording is listed. Playback preparation is queued ([PLY-07](#13-recording-playback)).
  4. Without data, the file is deleted and the recording becomes `failed`, with the last error or "No data
     received from stream". Its schedule becomes `failed` (or `cancelled` when it was stopped early) with that
     error, and stays so the outcome can be seen.

  `endedAt` is set either way.
- [ ] **REC-07 Event history.** Each recording keeps a history of what happened, with time and level (`info`,
  `warn`, `error`):
  - session start;
  - each ffmpeg start (with retries so far) and exit (with code and run time);
  - the first data, and data resuming after more than 10 seconds without;
  - stalls;
  - retries with their delay and reason;
  - throughput every 5 minutes (MB and Mbit/s);
  - finishing, and errors.

  The same lines go to the console and the recorder log ([DATA-03](#14-storage-logs-and-shutdown)). ffmpeg's own
  output goes to the log file only.
- [ ] **REC-08 Restart recovery.** At startup, before the scheduler runs:
  - A recording still marked `recording` whose schedule is `recording` and not yet over resumes, appending to the
    same `.partial` file, with "Resuming after server restart" in its history.
  - Any other recording still marked `recording` is finished ([REC-06](#11-recorder)) with "Interrupted by server
    restart" as the error if it has no data. Its schedule is `cancelled` if it was cancelled.
  - A schedule still marked `recording` without a running recording goes back to `scheduled` if its end is still
    ahead; otherwise it becomes `failed` with "Interrupted by server restart".

  On shutdown, a running recording is stopped without finishing it ([DATA-04](#14-storage-logs-and-shutdown)), so
  that recovery can resume it.

## 12. Recordings

- [ ] **REC-09 Recording.** A recording is `{ id, scheduleId, channelName, title, filePath, fileName, startedAt,
  endedAt, status, retryCount, error, sizeBytes }`.
  - `status` is `recording`, `completed` or `failed`.
  - `scheduleId` becomes null when its schedule is deleted.
  - `filePath` is the absolute path and `fileName` its last part.
  - `sizeBytes` of a recording in progress is the current size of its `.partial` file.
- [ ] **REC-10 Routes.**
  - `GET /api/recordings` lists every recording, latest start first.
  - `GET /api/recordings/:id` returns one, or 404 "Recording not found".
  - `GET /api/recordings/:id/tracks` returns `{ audio, subtitles }` of the file, read with ffprobe:
    - numbered as in [TRK-01](#6-audio-and-subtitle-tracks), and as playback numbers its renditions;
    - only playable subtitles ([TRK-03](#6-audio-and-subtitle-tracks));
    - the `.partial` file while recording;
    - 404 "Recording file not found", or 500 "Could not read the recording: ‹error›".
  - `GET /api/recordings/:id/events` returns the event history ([REC-07](#11-recorder)), oldest first, as
    `{ id, recordingId, at, level, message }`.
- [ ] **REC-11 Storage summary.** `GET /api/recordings/storage` returns:
  - `saveFolder`: the absolute path.
  - `disk`: `{ totalBytes, freeBytes }` of the save folder's disk (space available to the server), or null.
  - `recordings`: `{ count, completed, failed, inProgress, totalBytes, totalSeconds }`. `totalSeconds` counts
    recordings with data, from start to end (or now).
  - `playbackCacheBytes`: the size of prepared playback files.
  - `bytesPerHour`: the average data rate of completed recordings with data, or null when they add up to less
    than a minute.
  - `upcoming`: `{ count, minutes, estimatedBytes }` of `scheduled` schedules. `estimatedBytes` is at
    `bytesPerHour`, or null.
- [ ] **REC-12 Deleting.** `DELETE /api/recordings/:id` answers 204, or:
  - 409 "Recording is in progress; stop it from Schedules first";
  - 409 "Recording file is outside the save folder".

  It stops any conversion of it ("Recording deleted") and its preparation, then deletes:
  - its prepared playback files;
  - the file and any `.partial`;
  - the title folder if it is now empty;
  - the recording and its event history.

  A file that can't be deleted is 500 "Could not delete the recording file". On Windows a file can't be deleted
  while ffmpeg has it open, which is why conversions stop first.

## 13. Recording playback

- [ ] **PLY-01 Starting.** `POST /api/recordings/:id/play` returns `{ sessionId, playlistUrl, inProgress }`.
  `inProgress` is true while the recording is running. It is rejected when:
  - the recording failed: 409 "Recording failed and cannot be played";
  - the file is missing or empty: 409 "Recording file not found or empty". A recording in progress is given up
    to 20 seconds to write its first data; one may have only just taken over from live TV.
- [ ] **PLY-02 Prepared playback.** A completed recording that has been prepared ([PLY-07](#13-recording-playback))
  gets `sessionId` `vod-‹id›` and `playlistUrl` `/api/vod/‹id›/master.m3u8` (converted) or `/api/vod/‹id›/index.m3u8`
  (direct). Nothing runs for it, so it never stops.
- [ ] **PLY-03 Conversion on the fly.** Otherwise (a recording in progress, or one not prepared yet, whose
  preparation is then moved to the front of the queue), ffmpeg converts the file into the rendition layout
  ([STR-02](#9-stream-files)):
  - with 6-second segments;
  - listing every segment;
  - served under `/api/hls/‹sessionId›/`.

  The answer comes once every playlist exists (at most 20 seconds). A recording in progress is followed as it
  grows, waiting up to 3 minutes for new data, since the recorder may be reconnecting.
- [ ] **PLY-04 Sharing and limits.**
  - Requests for a recording that already has a conversion of the same kind (in progress or not) share it.
  - A conversion of the other kind is replaced ("Restarting playback").
  - At most 3 conversions run. A fourth recording stops the least recently used one ("Stopped: too many
    simultaneous playbacks").
  - A conversion not requested for 30 minutes stops ("Stopped: idle").
  - A conversion whose ffmpeg fails stops ("Playback failed: ‹error›").
  - One that doesn't get its playlists stops ("Failed to start playback") and the request answers 409 with the
    reason.
  - A conversion that has converted the whole file keeps serving it until idle.
- [ ] **PLY-05 Recording finishing.** When a recording finishes ([REC-06](#11-recorder)), a conversion following it
  is closed instead of stopped: ffmpeg stops, the last unfinished segments are dropped, and every playlist ends
  (`#EXT-X-ENDLIST`). Players play on to the end, and new requests get it as a finished recording until the
  prepared playback takes over. If nothing was playable yet, the conversion stops with "Recording finished".
- [ ] **PLY-06 Original file.** `GET /api/recordings/:id/file` serves a completed recording's file as `video/mp2t`,
  with HTTP range requests. Anything else (in progress, failed, outside the save folder, missing) is 404
  "Recording file not available" or "Recording file not found".
- [ ] **PLY-07 Preparation.** Completed recordings are prepared for playback one at a time, in a queue, in the
  background:
  - **Direct.** H.264 video with no audio or one AAC or MP3 track plays straight from the original file. The
    server writes an HLS VOD playlist of byte ranges of `/api/recordings/:id/file`, cut at video keyframes about
    every 6 seconds. A jump in video timestamps over 10 seconds (a reconnect in the recording) gets
    `#EXT-X-DISCONTINUITY`. If the file isn't aligned to 188-byte packets, or has no keyframes, it is converted
    instead.
  - **Converted.** Anything else is converted once into the rendition layout ([STR-02](#9-stream-files)), every
    segment listed, with a master playlist. Players take only the first audio track of muxed segments, so
    several tracks need renditions.

  Work is done in a temporary folder and moved into place when complete, with a marker of the layout version. A
  preparation without the current marker counts as not prepared and is done again when played. A failed
  preparation is logged and left; the recording then plays by conversion on the fly.
- [ ] **PLY-08 Prepared files.** `GET /api/vod/:id/:file` serves a prepared recording's files with the names of
  [STR-01](#9-stream-files) (without `live.ts`). Headers:
  - Playlists have `Cache-Control: no-cache`.
  - Segments have `Cache-Control: private, max-age=86400`.

  Anything else, or a recording not prepared, is 404 "Not found".

## 14. Storage, logs and shutdown

- [ ] **DATA-01 Database.** Schedules, recordings, recording events, favorite categories and per-channel tracks
  are kept in a SQLite database in `dataDir`. A recording's path is stored relative to the save folder, so the
  folder can be moved or configured differently. Paths stored absolute by older versions are converted; if the
  folder has moved, the same "‹title folder›/‹file›" is looked for under the current save folder. Deleting a
  schedule keeps its recordings; deleting a recording deletes its events.
- [ ] **DATA-02 Working files.** All under `dataDir`:
  - `live/` holds live streams' files and `playback/` conversions' files. Both are deleted at startup and when
    each stream stops.
  - `vod/‹id›/` holds prepared playback.
  - `logs/` holds the recorder log.
- [ ] **DATA-03 Recorder log.** `dataDir/logs/recorder.log` gets every recording's history lines
  ([REC-07](#11-recorder)) and ffmpeg's output, each with a timestamp and the recording id. Past 20 MB it is
  renamed to `recorder.log.1` (replacing the previous one) and a new log starts.
- [ ] **DATA-04 Shutdown.** On SIGINT or SIGTERM, in this order:
  1. Stop accepting requests, and stop refreshing the guide.
  2. Stop every live stream and conversion with "Server shutting down".
  3. Stop the playback preparation.
  4. Stop the running recording, leaving its `.partial` file for [REC-08](#11-recorder).
  5. Close the database and exit.
