# Vraimo client feature spec

What a Vraimo client must do, page by page. Use it to build a new client and to check that an existing
one is complete. The web client (`web/`) is the reference implementation: when this spec and the web
client disagree, raise it and fix one of them.

## How to use this spec

- Each feature has an ID (for example `CH-04`). To verify a client, copy the checklists and mark each item
  pass, fail or not applicable, with a note for anything that differs.
- Layout is up to the client. A phone, tablet or TV client can arrange things differently, but every
  feature must be reachable and must behave as described. Texts in quotes are the web client's wording.
  Other clients may reword them but should keep the meaning.
- "Small screens" means a layout with one pane at a time (web: under 640 px wide). "Large screens" means
  side-by-side panes.
- [Server rules](#server-rules-for-clients) at the end lists the API behaviour a client depends on: ids,
  keep-alive, stop reasons and polling.

## Contents

1. [App-wide](#1-app-wide)
2. [Channel search](#2-channel-search)
3. [Channels page](#3-channels-page)
4. [Channel page](#4-channel-page)
5. [Record dialog](#5-record-dialog)
6. [Programme dialog](#6-programme-dialog)
7. [Schedules page](#7-schedules-page)
8. [Recordings page](#8-recordings-page)
9. [Recording player page](#9-recording-player-page)
10. [Player controls](#10-player-controls)
11. [Server rules for clients](#server-rules-for-clients)

---

## 1. App-wide

- [ ] **APP-01 Navigation.** Three main sections: Channels, Schedules and Recordings. The app opens on
  Channels, and unknown addresses or deep links go to Channels.
  On TV the navigation is a side drawer. Picking a page there closes the drawer and moves focus into the
  page, to its first item (on Channels, the category list as CH-06 and CH-08 describe); a page with
  nothing to focus yet takes focus once its first item appears. Moving focus into the drawer always puts
  it on the current page's item. Back on TV on a main page (Channels, Schedules, Recordings, Search,
  Settings), once the page has no step of its own to go back to (such as an open category, CH-06), moves
  focus into the drawer on that page's item, which opens it; it doesn't return to the page shown before.
  Back with focus in the drawer goes to Channels (focus stays in the drawer, on Channels), and on
  Channels leaves the app. On TV the app opens on Channels with the category list showing, its first
  category selected and focused (the first favorite, or the first category if there are no favorites),
  and that category's guide beside the list as when returning to it (CH-06).
  On TV the open drawer covers part of the page, which doesn't move or change size, and pages change
  without an animation, so the remote works again at once after a page change (e.g. Back from a player).
- [ ] **APP-11 Schedules badge.** While there are upcoming or running recordings (schedules with status
  scheduled or recording, not failed or cancelled), the navigation shows their number in a small round badge in
  the primary colour next to "Schedules": after the label, or on the icon's top right corner where the label is
  below the icon (phones) or hidden (the closed TV drawer). With none there is no badge, and more than 99 shows
  "99+". The number is `activeSchedules` in the live status (APP-03); fetch the status again right after saving,
  deleting or stopping a schedule, so the badge changes at once. Screen readers hear "‹n› upcoming or
  recording". An older server that doesn't send the number gives no badge.
- [ ] **APP-02 Client id.** On first run, generate a random UUID v4 and store it permanently on the
  device. Send it as the `X-Client-Id` header on every API request. If storage is unavailable, keep one id
  for the lifetime of the app session. The server uses it to tell "this device" from "another device".
- [ ] **APP-03 Live status.** Poll `GET /api/live/status` every 5 seconds while the app is open, and share
  the result between all pages. It tells the client whether a recording is running, who is watching
  live TV and how many schedules are upcoming or running (APP-11).
- [ ] **APP-04 Recording banner.** While a recording is running, every page shows a banner:
  "Recording ‹title› · ‹channel›". The channel name is left out when it equals the title. The banner has a
  "Watch recording" button that opens the [recording player](#9-recording-player-page). Hide the banner on
  that recording's own player page. On clients whose player pages fill the whole screen (Android), the
  banners (APP-04, APP-05) are not shown on the channel and recording player pages.
- [ ] **APP-05 Live banner.** When live TV is being watched on another device (`live.others > 0`) and this
  client is not playing that channel, every page shows "‹channel› is being watched on another device" with
  a "Join" button. Join opens the [channel page](#4-channel-page) and starts playback.
- [ ] **APP-06 Toasts.** After an action succeeds, show a short confirmation for about 2.5 seconds without
  blocking the screen. Only one toast shows at a time, and a new one replaces the current one. Never use a
  toast for errors. The messages are listed with each action below.
- [ ] **APP-07 Errors stay where the action was taken.** If an action in a dialog fails, keep the dialog
  open and show the server's `error` message in it, so the user can retry or cancel.
- [ ] **APP-08 Confirmations.** Ask before deleting a schedule, stopping a recording, deleting a recording,
  taking over live TV from another device, and starting a recording now while someone is watching live TV.
  Each confirmation names the item it affects and explains the consequence. On TV the confirming button
  has focus when it opens, so OK carries out the action; elsewhere Cancel has focus.
- [ ] **APP-09 Version.** The settings screen shows the app's version below its other contents, in small
  muted text: "Version ‹version›" (Android: the app's `versionName`, e.g. "Version 0.4.0"). The web client
  has no settings screen.
- [ ] **APP-10 TV screen edges.** Some TVs crop the edges of the picture. On TV, keep everything that can take
  focus or must be read at least 48 dp from the left and right edges and 27 dp from the top and bottom, on every
  page, in the player controls ([PC-01](#10-player-controls)) and in the [Record dialog](#5-record-dialog).
  Backgrounds, video, the closed side drawer and lists that scroll can reach the edge.

## 2. Channel search

Search must be reachable from every page. The web client has a search field in the top bar on desktop
(1024 px and wider). On phones, tablets and TV, search is a page of its own, opened from a Search tab next
to the main sections: a "Search" title, the search field and the matching channels below it. It is a navigation step,
so Back leaves it.

- [ ] **SRCH-01 Channel list.** Load all channels (`GET /api/channels`) the first time search is opened,
  and keep the list for the rest of the session. If loading fails, show the error and try again the next
  time search is opened.
- [ ] **SRCH-02 Matching.** Match the channel name, ignoring case, anywhere in the name. Show at most 30
  results, and nothing while the query is empty.
- [ ] **SRCH-03 Result rows.** Each result shows the channel logo, the channel name and the programme on
  now. Load the programme on now only for visible rows (`GET /api/epg/now-next?ids=`, at most 50 ids per
  request), and load it again when that programme ends.
- [ ] **SRCH-04 Opening a result.** Choosing a result closes search (or leaves the search page), clears
  the query, opens the [channel page](#4-channel-page) and starts live playback
  ([CHD-03](#4-channel-page)).
- [ ] **SRCH-05 Keyboard and remote.** No result is highlighted until the user moves the highlight: Down
  starts at the first result, Up at the last. Up and Down move the highlight and wrap around the list. Enter or OK
  opens the highlighted result once the user has moved the highlight. Without that, Enter (or the
  keyboard's search key) opens the only result, or with several results, none or an empty query, the
  [search results page](#2-channel-search) (SRCH-07). Clicking or tapping a result always opens it.
  Escape or Back works in two steps in an inline search field: the first press clears the query, the next
  closes the results. On the search page, Escape clears the query and Back leaves the page.
- [ ] **SRCH-06 States.** Show "Loading channels…" while the list loads, "No channels found" when nothing
  matches, and the error message when loading failed.
- [ ] **SRCH-07 Search results page.** Besides Enter (SRCH-05), a purple arrow button at the right end of
  the search field ("Show all results") opens it. The button is always shown, also with an empty query or
  no matches. Opening it closes search and clears the query. The page has a back button and the heading
  "Results for "‹query›"" ("Search results" for an empty query), and shows every matching channel (at
  most 50) in the same programme guide as a category ([CH-11](#3-channels-page)–[CH-21](#3-channels-page), including
  loading the whole list's guide data at once, the preview and the choosing rules). Back returns to the page
  search was used on. Show "Loading channels…", "No channels found" and the error message as in SRCH-06. On
  TV, focus starts on the first channel's cell at the current time, and Left past the guide's left edge goes
  back, as in [CH-06](#3-channels-page).

## 3. Channels page

Categories and a programme guide for the channels in the selected category.

### Categories

- [ ] **CH-01 Sections.** The category list has two sections that can be collapsed: "Favorites" (open by
  default) and "All categories" (collapsed by default). Remember on the device which sections are open.
- [ ] **CH-02 Favorites section.** List the favorite categories in the provider's order
  (`GET /api/favorites/categories` returns their ids). When there are none, show the hint "Tap ☆ on a
  category to add it here".
- [ ] **CH-03 All categories.** List every category (`GET /api/categories`) in the provider's order. Mark
  favorites with a star.
- [ ] **CH-04 Toggling a favorite.** A star button next to the open category's name adds it to or removes
  it from favorites (`PUT` / `DELETE /api/favorites/categories/:id`). Update the list at once. If saving
  fails, undo the change and show "Could not update favorites: ‹error›". Favorites are stored on the
  server and shared by all devices.
- [ ] **CH-05 Selecting a category.** Selecting a category shows its channels
  (`GET /api/channels?categoryId=`) in the guide, and highlights the selected category. Selecting another
  category while one is still loading shows the last one selected, without waiting for the earlier one.
- [ ] **CH-06 Small screens and TV.** The category list and the guide are separate steps. Opening a
  category is a navigation step, so the system Back button and the back button in the guide header both
  return to the list. On TV, Right on a category opens it like OK, opening a category moves focus to the
  selected cell ([CH-17](#3-channels-page)) when the category's guide has it, so going to the list and back
  keeps focus on the selection, and otherwise to the first channel's cell at the current time (until that
  cell exists, focus stays in the guide with nothing shown as focused; it never goes to the navigation), pressing Left past the guide's left edge (its first cells or the
  header's back button) also returns to the list, and returning puts focus back on the category that was
  open. Picking Channels in the TV navigation always shows the category list, even when a guide was open
  (also when Channels is already the current page).
  - The guide is never hidden completely. Returning to the list slides the list in from the left (about
    a quarter of a second) and moves the guide right by the list's width, so the guide's left part stays
    visible next to the list. The visible part is dimmed and can't be used or focused; tapping it slides
    the list out and shows the guide again. The guide keeps showing the category that was open, and the
    preview ([CH-20](#3-channels-page)) keeps playing. Before any category has been opened, the area
    beside the list is empty (except at TV app start, APP-01).
  - Choosing a category slides the list out to the left and the guide back into place.
- [ ] **CH-07 Large screens** (not TV). The list and the guide are side by side. With no category chosen, open the
  first favorite, or the first category if there are no favorites.
- [ ] **CH-08 Returning to the page.** Coming back (Back) from a channel opened from the guide restores the
  selected category, and the guide's scroll position (vertical and horizontal) where it was left, and the
  selection and preview ([CH-21](#3-channels-page)). On TV, focus returns to the guide cell that had it; if
  that programme has left the guide meanwhile, to its row's cell at the current time. The same applies to the search results page. On large screens it also scrolls the category list to that category
  in the section it was picked from: Favorites or All categories.
- [ ] **CH-10 States.** Show "Loading categories…", "Loading channels…", the error message on failure, and
  "No channels in this category" when a category is empty.

### Programme guide

- [ ] **CH-11 Grid.** One row per channel, with the logo and name in a fixed first column. The first
  column only labels the row: it can't be chosen or focused. A horizontal
  timeline starts at the current half hour and has 30-minute time labels. The first label of each day also
  shows the day ("Tue 3 Dec"). The timeline covers at least 6 hours, extends to the end of the latest guide
  data, and is at most 48 hours long. On TV the rows, and the preview above them
  ([CH-20](#3-channels-page)), are low enough that at least five whole channels fit on the screen.
- [ ] **CH-12 Programmes.** Each programme shows its title and time range ("20:00 – 21:00") and is sized to
  its length. The programme on now is highlighted, with a progress bar. A "now" line marks the current
  time. Everything updates every minute.
- [ ] **CH-14 Loading guide data.** As soon as a category's channel list arrives, load guide data for all
  its channels, in batches of at most 50 (`GET /api/epg?ids=`) requested one after another in list order,
  so the top rows come first. Skip channels loaded less than 15 minutes ago, and load each channel's data
  again after 15 minutes. When the category changes, drop batches not yet sent for the old one. Show a
  placeholder until a row's data arrives, "No guide data" when a channel has none, and a "Loading guide…"
  indicator until the first batch has arrived. Guide data may be dropped for lists other than the last few
  shown.
  - **Failures.** When a batch fails, its channels without data get a "No programme" cell
    ([CH-13](#3-channels-page)) with "Guide data not loaded", so they can still be focused and watched, and a
    small notice at the bottom of the guide shows "Could not load the guide: ‹error›" without blocking it.
    Failed batches are asked for again after 5, 10, 20 and 40 seconds, then every minute. The notice goes
    once every channel's data has loaded.
- [ ] **CH-15 Long lists.** Render channels in pages of about 100 and add more as the user scrolls.
- [ ] **CH-16 Category change.** Changing category scrolls the guide back to the top and to the current
  time.
- [ ] **CH-13 No programme.** A channel with nothing on now (a gap, or no guide data) gets a "No
  programme" cell at the current time instead: from the start of the timeline to its next programme, or
  across the whole timeline when it has none ("No programme · No guide data" when the channel has no guide
  data). It is chosen like a programme on now.
- [ ] **CH-17 Selecting and opening a channel.** Choosing a programme on now, or a "No programme" cell,
  that isn't selected selects it: it is marked in the grid (a strong primary-colour background; its border
  is no wider than other cells') and the preview plays it
  ([CH-20](#3-channels-page)). Only one cell is selected. Choosing the selected cell opens the
  [channel page](#4-channel-page) and starts live playback. A long press (Android: touch, or holding OK on
  TV) or a double click (web) opens the channel page at once, selected or not.
- [ ] **CH-18 Later programmes.** Choosing a programme that hasn't started (or one that has ended) always
  opens the [programme dialog](#6-programme-dialog), with its Record button. It doesn't change the
  selection.
- [ ] **CH-19 Up and down on TV.** From a cell, Up/Down moves to the next channel's cell at the same time:
  from a cell on now (a programme on now or "No programme"), to that row's cell on now; otherwise to the
  cell overlapping it that starts closest to it, or when none overlaps, the row's cell nearest in time.
  Every row has a cell at the current time, so focus never goes to the channel names. Every press counts,
  however quick: a press that comes before the focus has moved continues from the row it is moving to. If
  the focused cell leaves the guide (its programme ended, or data arrived), focus goes to its row's cell at
  the current time.
- [ ] **CH-20 Preview.** Above the grid (on large screens and TV under the category name) is a preview
  area. It has the same height whatever is shown, so the grid never moves:
  - On the left, a small 16:9 live player. On the right, the selection's channel logo and name, the
    programme title, its time range, a progress bar and its description, cut to a few lines ("No programme"
    and the channel for a "No programme" cell). On TV, where the area is low, the time range is on the
    channel's line, the title takes one line and the description at most two.
  - **IMDb rating.** When the programme shown has `imdb` ([guide data](#guide-data)), its rating follows the
    title on the same line: an amber star and the rating with one decimal, then "IMDb" in muted text
    ("★ 7.8 IMDb"). It isn't a link and isn't focusable, and nothing is shown for a programme without one.
    The title is shortened first, so the rating always fits. This applies to the selection and to
    browsing alike.
  - With nothing selected, the player area is dark and shows "Select a programme to preview it".
  - Selecting starts live TV for that channel as the channel page does ([CHD-04](#4-channel-page),
    including `format: "ts"` on Android), with sound and the channel's saved audio and subtitles
    ([CHD-15](#4-channel-page)). Selecting another channel replaces this client's viewer. The preview has no
    controls; while starting and until the picture shows, it shows the loading indicator ([PC-08](#10-player-controls)).
  - Failures show in the preview area, not over the page: 409 `live_busy` asks as in
    [CHD-05](#4-channel-page); other start failures show the server's message; while a recording runs,
    "Live TV is unavailable while a recording is in progress"; when the stream stops
    ([CHD-13](#4-channel-page), after its reconnect attempts), "Live TV stopped · ‹reason›". Choosing the
    selected cell again opens the channel page as usual; choosing it after a failure retries the preview
    instead.
  - While something is selected, clicking or tapping the player or the programme title (or "No programme")
    opens the [channel page](#4-channel-page) and starts live playback, as choosing the selected cell does
    ([CH-17](#3-channels-page)). The player doesn't react while it shows a failure. On the web both show a
    pointer cursor and the title is a keyboard-focusable button. On TV they aren't focusable, so D-pad
    navigation is unchanged; OK on the selected cell opens the channel.
  - **Holding Back (TV).** While the preview plays (also beside the category list, CH-06), holding the
    remote's Back button (a long press) opens the preview's channel, as choosing the selected cell does, so
    playback carries on full screen ([CH-21](#3-channels-page)). This works wherever focus is (a guide cell,
    the category list, the menu), and however the system delivers Back (as a key press or as a back
    gesture). A short press of Back works as before. With nothing playing in the preview, holding Back works
    as a short press.
  - **Browsing.** When guide cells are reached by focus (the D-pad on TV, the keyboard on the web; not
    touch or mouse), the preview's text follows the focused cell: its channel, programme, time range,
    progress bar (only for a programme on now), IMDb rating and description, or "No programme". This applies to any cell,
    including later programmes. The player doesn't follow: it keeps playing the selection until a cell is
    chosen with OK or Enter ([CH-17](#3-channels-page)). With nothing selected, the player keeps showing
    "Select a programme to preview it". When focus leaves the guide's cells, the text shows the selection
    again.
  - Opening another category keeps the selection and the preview playing; the selected cell is marked in
    the new category's guide when that channel is in it.
- [ ] **CH-21 Keeping the preview.** Opening the channel the preview is playing (by any of the ways in
  [CH-17](#3-channels-page) and [CH-20](#3-channels-page)) hands the playing player and its viewer to the
  [channel page](#4-channel-page): the video carries on where it is, without pausing, a loading indicator or
  a new `POST /api/live/:channelId`. The channel page then counts as playing that channel (no autoplay start,
  [CHD-03](#4-channel-page)) and applies its saved audio and subtitles to the player it took over. A handed-over
  player the channel page doesn't take within a few seconds is stopped and its viewer removed.
  Going back works the same way: when Back on the channel page returns to the guide whose preview opened
  that channel, the playing player and viewer go back to the preview, which plays on without pausing or a
  new start. If the channel page isn't playing (paused, failed), or the guide's selection is another channel,
  the channel page parks its viewer as usual (CHD-07) and the preview starts again.
  Otherwise, leaving the guide (opening another channel, another page, or the app going to the background)
  stops the preview player and parks its viewer ([server rules](#live-tv)), so the next start takes the
  stream over instead of restarting it. Coming back keeps the selection and starts the preview again, taking
  over the parked viewer.

## 4. Channel page

Live TV for one channel and its audio and subtitle choices. The page is only the video player with the
[player controls](#10-player-controls); it has no programme list (the channel's programmes are in the
Channels guide). On the web, the app's top bar stays and the page is a header row (back button, channel
logo and name) with the video filling the rest of the window. Clients without a top bar (Android) fill the
whole screen with the video, immersive and in landscape on phones.

### Controls

- [ ] **CHD-01 Controls.** Besides the common [player controls](#10-player-controls):
  - The title is the channel logo and name, and the subtitle the programme on now ("20:00 – 21:00 ·
    Title"), when there is guide data.
  - Back returns to the Channels page. If the channel was opened from the guide, the same category and
    section are selected again ([CH-08](#3-channels-page)). If it was opened from the
    [search results page](#2-channel-search) (SRCH-07), Back returns there instead. From search or the live
    banner, the Channels page opens with its default selection.
  - Actions: "Audio & subtitles" ([CHD-14](#4-channel-page)) and "Record". Record opens the
    [Record dialog](#5-record-dialog) filled in for the programme on now ([SF-02](#5-record-dialog)), or for
    a manual recording when there is no guide data: title = channel name, start = now, 60 minutes. It is
    disabled while any recording is running, with "A recording is in progress" as the explanation.
  - No seek bar. While playing, a "Live" badge leads the top bar, before the programme on now. Pausing
    releases the stream ([CHD-19](#4-channel-page)).

### Player area

- [ ] **CHD-02 Preview.** When not playing, the player area shows the channel logo, a play button, a "LIVE"
  badge and the title of the programme on now. Play starts live TV. The controls' actions stay available.
- [ ] **CHD-03 Autoplay.** When the page is opened from the guide, from search or from the live banner,
  start live TV automatically once the live status is known, unless a recording is running.
  - Don't restart if this client is already playing this channel, including a player handed over by the
    guide's preview ([CH-21](#3-channels-page)), which keeps playing.
  - Don't autoplay again when the page is reloaded or reached with back or forward navigation.
- [ ] **CHD-04 Starting live TV.** Send `POST /api/live/:channelId`. If this client already has a viewer id
  (playing before, switching channel, or a parked viewer from the guide's preview), pass it as `replaces`, so the client never counts as "another
  device" to itself. A client that plays `streamUrl` (below) passes `format: "ts"`.
  - Show the loading indicator ([PC-08](#10-player-controls)) while waiting.
  - Play the returned `streamUrl` (a live MPEG-TS stream) as-is when the client's player can play a
    progressive TS stream (Android): it starts at the stream's next keyframe instead of waiting for a whole HLS
    segment. Otherwise (web) play `playlistUrl` as-is with an HLS player. See [keep-alive](#live-tv).
  - After it starts, load the channel's audio and subtitle tracks again, because the server learns them
    from the stream.
- [ ] **CHD-05 Taking over from another device.** If starting fails with 409 and `details.code` is
  `live_busy`, ask "Take over live TV?". Show the channel being watched and on how many other devices, and
  explain that watching this channel stops it for them. "Take over" starts again with `takeover: true`.
- [ ] **CHD-06 Live TV unavailable.** Show other start failures, including 409 with code `recording`, in a
  "Live TV unavailable" dialog with the server's message. Offer "Try again" unless a recording is running
  on any channel.
- [ ] **CHD-07 Leaving.** Going back to the guide's preview of this channel hands the playing player and
  viewer back to it ([CH-21](#3-channels-page)), so the video carries on without pausing. Otherwise, leaving
  the page parks this client's viewer ([server rules](#live-tv)): it is removed
  (`DELETE /api/live/:sessionId`) a few seconds later unless the next page takes it over, so the next start
  doesn't restart the stream. Switching channel
  replaces the viewer. Only this client's viewer leaves; other devices keep watching.
- [ ] **CHD-08 Other viewers.** While playing, if other devices watch the same channel, show "Also watched
  on N other device(s)" in the top bar of the controls.
- [ ] **CHD-09 Recording on another channel.** While a recording runs on a different channel, the play
  button is disabled and the caption reads "Live TV is unavailable while a recording is in progress".
- [ ] **CHD-10 Recording on this channel.** While a recording runs on this channel and live TV isn't
  playing, show a "Recording now" card in the player area. It shows the title, a progress bar from the
  schedule's start to end, the size recorded so far and the reconnect count ("stream reconnected N×").
  - "Watch" opens the [recording player](#9-recording-player-page).
  - "Stop" asks "Stop recording?" ("The recording stops now. The part recorded so far is kept in
    Recordings."). On success, show the toast "Recording stopped".
- [ ] **CHD-11 A recording takes over while watching.** The player gets 410 with the reason
  `Stopped: a recording started`. Fetch the live status right away, then:
  - **Same channel:** open that recording's player and show the toast "Recording "‹title›" started —
    switched to the recording".
  - **Another channel:** don't show an error. Show a notice in the player area: "Recording started — Live
    TV stopped so ‹title› on ‹channel› can be recorded. Only one channel can be streamed at a time. Live TV
    is available again when the recording ends." It has a "Watch recording" button. The notice disappears
    when the recording ends, when live TV starts again, or when the user switches channel. It must not come
    back for a later recording.
  - Either way the recording's player opens full screen, like from Recordings: the app's navigation stays
    hidden.
- [ ] **CHD-12 Stream restarted for new tracks.** If the player gets 410 with the reason
  `Audio track changed` (the channel's audio tracks changed while the stream ran, so the server restarted it
  with the new ones), load the track lists again and rejoin silently with CHD-04. Don't show an error.
  Choosing audio or subtitles never restarts the stream (CHD-15).
- [ ] **CHD-13 Other stream failures.** When the player hits an error it can't recover from itself, fetch
  the playlist URL to ask the server why (this also keeps the viewer alive). A client playing `streamUrl`
  asks `playlistUrl` too, and treats the end of the TS stream as such an error: a live stream only ends when
  the server stops it or the connection breaks.
  - **The server gives a reason** (a 4xx answer, e.g. `Taken over by another device`,
    `Stopped: no viewers`): playback has ended; continue below.
  - **No reason** (the playlist still answers, a 5xx or 429, or a network error): it's a hiccup. Keep the
    last frame on screen with the loading indicator ([PC-08](#10-player-controls)) over it, and retry loading after 1, 2, 4, 8 and
    15 seconds (about 30 seconds in all), asking the server again before each try. When playback runs
    again, hide the indicator and allow the full set of retries for the next hiccup. When the retries run
    out, playback has ended with "Connection to the stream was lost".
  - **A decoding error** (the player can't decode the data it got, e.g. after a glitch in the provider's
    stream): the player first recovers by itself, reloading the stream in place. If decoding fails again
    before playback runs again, it's a hiccup as above, retried after 1, 2, 4, 8 and 15 seconds; when those
    retries run out, playback has ended with "This device could not decode the video". Once playback runs
    again, the next decoding error gets the same chances again: it never ends playback at once.
  - **Continue where it stopped** (clients playing `streamUrl`). Reconnecting, a new `streamUrl` response
    starts at the latest keyframe, usually before the last frame shown. Before reconnecting, note that frame
    on the stream's clock (the response's `X-Stream-Time` plus the player's position, with its
    `X-Stream-Id`), and reconnect with `?stream=‹X-Stream-Id›&from=‹ms›` added to `streamUrl`. Keep the last
    frame with the loading indicator until the new response has buffered past that frame, then continue from
    there, so nothing is shown twice and nothing is missed. If the new response is of
    another stream (a different `X-Stream-Id`), starts after that frame, or doesn't get there within 10
    seconds, play it from its start. Retries that fail before showing anything keep the frame noted first.
    The player itself doesn't retry this stream: every interruption comes here, so it also gets its message.
  - **A quick message for each error.** The full players (the channel page and the recording player, not
    the guide's preview) show a short message in a small dark pill centred just below the loading indicator
    for 3 seconds whenever the stream errors and the player carries on: "Stream error · ‹cause› ·
    Reconnecting…" before each retry above (‹cause› is the server's message for a 5xx or 429 answer,
    "Video decoding error" for a decoding error, otherwise "Network error"), and "Stream error · Video decoding error" when the player recovers from a
    decoding error by itself. A newer message replaces the shown one and starts its 3 seconds again. It
    doesn't block the controls and isn't shown once playback has ended (the notice below takes over).
  - **When playback has ended,** leave this viewer (`DELETE /api/live/:sessionId`) and show a notice over the
    last frame, not a dialog: "Live TV stopped", the reason, and "Try again" (starts live TV again with
    CHD-04; not offered while a recording is running). Failures to start live TV are CHD-05 and CHD-06.

### Audio and subtitles

Audio and subtitles are chosen in a settings dialog, opened from a button in the player controls. The live
stream carries every audio track of the channel as its own HLS audio rendition (listed in the master playlist)
and every subtitle track as DVB subtitles, so each player plays the chosen ones itself. The MPEG-TS stream
(`streamUrl`) carries the same tracks: every audio track as its own AAC stream, and every DVB subtitle stream. DVB subtitles are
bitmaps inside the video segments: Android's player draws them, and the web client decodes them itself
(browsers and hls.js can't) and draws them over the video. When the web falls back to the browser's native
HLS player (hls.js can't run), it shows no subtitles: there the button and dialog are about audio only and
are called "Audio".

- [ ] **CHD-14 Settings button.** An "Audio & subtitles" button in the controls' actions opens the settings
  dialog. Show it only when the channel has a choice: more than one audio track
  (`GET /api/channels/:id/audio`) or any subtitle tracks (`GET /api/channels/:id/subtitles`).
  Tracks are known only after the channel has been played once.
- [ ] **CHD-15 Settings dialog.** The "Audio & subtitles" dialog starts with the current choices. It has:
  - **Audio** (when there is more than one track): one choice per track.
  - **Subtitles** (when there are any): "Off" plus one choice per track.
  - "Save" stores the choices in one request (`PUT /api/channels/:id/tracks`), closes the dialog and shows
    the toast "Audio and subtitle preferences saved" ("Audio preference saved" where the web can't show subtitles).
  - **Audio and subtitles** apply at once in this client's player, without restarting the stream: play the
    saved audio (`selected` from `GET /api/channels/:id/audio`) and show the saved subtitles (`selected`
    from `GET /api/channels/:id/subtitles`, or none when null) whenever the stream's tracks are known. Find
    each in the stream by language and by its position among the channel's tracks of that language
    (ignoring closed-caption tracks). The choice is saved per channel, so other devices start with it the
    next time they play the channel; devices already watching keep theirs. On the web, newly chosen
    subtitles may appear only from the next video segment (a few seconds later).
  - Some providers' DVB subtitle packets start with the header `20 00` more than once (every ffmpeg copy of
    such a packet adds one more). Skip every repeat of it: these packets show the current line again right after
    clearing it, so otherwise lines disappear early.
  - In HLS, each segment starts its MPEG-TS packet counters again. Don't take a segment's first packet for a
    duplicate because its counter repeats the one before: a subtitle, or the start of a keyframe, would be lost.
  - "Cancel", Escape, Back and tapping outside close the dialog without saving. A failed save shows the
    error in the dialog and keeps it open.
- [ ] **CHD-16 Track names.** Derive names from the track's language code and flags:
  - Language name in the user's language ("Finnish"). Unknown or non-language codes (`und`, `mul`, `qaa`,
    …) become "Track N".
  - Add flags: audio description (also code `qad`), hearing impaired, commentary, dubbed, original, clean
    audio.
  - Add the layout for 5.1, 7.1 or mono; leave stereo out.
  - Join the parts with " · ". Number duplicate names: "Finnish (1)", "Finnish (2)".
- [ ] **CHD-17 First-time question.** The first time a channel has a real choice (more than one audio
  track, or subtitles) and no saved preference (`chosen: false`), open the same dialog by itself, once per
  visit. The server also reports `chosen: false` when the saved audio or
  subtitle track is no longer on the channel, so the question comes back then. It asks only about the kinds without a saved preference, says that the choice is saved for this
  channel on all devices and can be changed later with the settings button, and has "Not now" instead of
  "Cancel". Saving works as in CHD-15.
- [ ] **CHD-18 Busy state.** While saving, the save button shows "Saving…" and the dialog's buttons and
  choices can't be used.
- [ ] **CHD-19 Pausing.** Pausing live TV releases the stream: this client's viewer leaves the server as on
  leaving (CHD-07), the player stops loading, and the last frame stays on screen with the controls showing
  Play. The server stops the stream if nobody else is watching. Play restarts it like the play button does:
  fetch the live status first; if a recording is now running, drop the paused picture and show the page as
  CHD-09/CHD-10 describe; otherwise start live TV with CHD-04, so another device on another channel is asked
  about first (CHD-05) and errors show as in CHD-06. Playback resumes at the live edge, not where it was
  paused. Show the loading indicator ([PC-08](#10-player-controls)) over the picture while restarting.

## 5. Record dialog

Creates or edits a schedule. It is opened from the channel page's Record button ([CHD-01](#4-channel-page)), the
[programme dialog](#6-programme-dialog) ([PD-03](#6-programme-dialog)) and Schedules → Edit
([SCH-03](#7-schedules-page)).

- [ ] **SF-01 Fields.**
  - Title and channel name: shown, not editable. The title is the programme title, the schedule's title
    in edit mode, or the channel name for a manual recording ([CHD-01](#4-channel-page)).
  - Start: a date and time in local time. Start and End are independent: changing
    one never changes the other.
  - End: a date and time in local time. It starts at the start plus the default length: 60 minutes for a
    manual recording, the programme's end (SF-02) or the schedule's duration (SF-03).
  - The save button has focus when the dialog opens, so Enter or OK saves the suggested times at once.
  - On TV, each date and time is set with − and + buttons: the day on one row, the hour and minute on the
    next. Both rows are the same width (their first − and last + line up), centred in the dialog.
    The "Start" and "End" labels are centred above them. A clear gap separates the hour from the minute, so
    the hour's + and the minute's − don't read as one group.
  - Send `durationMinutes` = end − start in whole minutes.
- [ ] **SF-02 Filled in from a programme.** Title = programme title. Start = the programme's start, or now
  if it has already started. End = the programme's end, rounded up to a whole minute after the start (at
  least 1 minute).
- [ ] **SF-03 Edit mode.** Opened from Schedules, the dialog is titled "Edit schedule" and starts with the
  schedule's values. Saving sends `PUT /api/schedules/:id`; a new schedule sends `POST /api/schedules`.
  Send the start as an ISO 8601 time with a time-zone offset.
- [ ] **SF-04 Checks before saving.** Reject an invalid start ("Enter a valid start time") or end ("Enter a
  valid end time"). A start in the past is saved as the current time. Then reject an end that isn't at
  least a minute after that start ("End must be after start") and a recording longer than 1440 minutes
  ("Recording can be at most 24 hours").
- [ ] **SF-05 Server rejections.** Show them in the dialog and keep it open. Examples: start more than a
  minute in the past ("Start time is in the past"), overlapping another schedule ("Overlaps with "‹title›"
  (only one recording at a time)"), unknown channel, editing a schedule that is no longer scheduled.
- [ ] **SF-06 Recording now while someone watches.** If the start is within 60 seconds and live TV is being
  watched (`live.viewers > 0` from a fresh live status), ask "Start recording?" before saving. Show the
  channel being watched and on how many devices, and explain that recording now stops live TV for those
  viewers. "Record" saves; Cancel returns to the dialog.
- [ ] **SF-07 Saved.** Close the dialog and show the toast "Scheduled "‹title›"" for a new schedule or
  "Schedule saved" after an edit. The save button shows "Saving…" while busy.
- [ ] **SF-08 Cancel.** Cancel, Escape, Back and tapping outside close the dialog without saving.

## 6. Programme dialog

Details of one programme, and the way to record it. Opened from the guide on the Channels page
([CH-18](#3-channels-page)) and the search results page ([SRCH-07](#2-channel-search)).

- [ ] **PD-01 Content.** The channel logo and name, the programme title, the full date and time ("Tuesday
  3 Dec · 20:00 – 21:00") and the description, if there is one, in full. A long description scrolls; on TV it
  can then take focus (Up from Record), and Up and Down scroll it before moving on.
- [ ] **PD-02 Programme on now.** For a programme that has started, also show a "Now" marker and a progress
  bar.
- [ ] **PD-03 Record.** "Record" closes this dialog and opens the [Record dialog](#5-record-dialog) filled
  in for the programme ([SF-02](#5-record-dialog)). It is disabled for a programme on now while a recording
  is running, with "A recording is in progress" as the explanation.
- [ ] **PD-04 Actions.** "Record" is the dialog's only action; there is no "Open channel" button.
- [ ] **PD-05 Closing.** A close button, Escape, Back and tapping outside close the dialog.

## 7. Schedules page

- [ ] **SCH-01 List.** Show every schedule from `GET /api/schedules` (newest start first), refreshed every
  10 seconds.
- [ ] **SCH-02 Item details.** Each schedule shows:
  - title and channel
  - start date and time ("Tue 3 Dec, 20:00"), and the end time where space allows ("– 21:00")
  - duration ("1 h 30 min")
  - a status badge: scheduled, recording, failed or cancelled (the server removes a schedule once its
    recording has completed; older servers may still list "completed")
  - the error message, if any
- [ ] **SCH-03 Edit.** "Edit" is offered only for schedules with status scheduled, and opens the
  [Record dialog](#5-record-dialog) in edit mode.
- [ ] **SCH-04 Delete.** For any status except recording, "Delete" asks "Delete schedule?", showing the
  title, channel and time ("The schedule is removed. Any existing recordings are kept."). It sends
  `DELETE /api/schedules/:id` and shows the toast "Schedule deleted". Once the server confirms, the
  schedule leaves the list at once, without waiting for the list to reload, and a reload that started
  earlier doesn't bring it back. Until then the dialog stays open, showing it is working. On TV, focus then
  goes to the same button of the next schedule (or the one before, when it was the last); only with none left
  does it go to the navigation.
- [ ] **SCH-05 Stop.** For a recording in progress, the button is "Stop". It asks "Stop recording?" ("The
  recording stops now. The part recorded so far is kept in Recordings."). It sends the same DELETE and
  shows the toast "Recording stopped". The schedule leaves the list as in SCH-04.
- [ ] **SCH-06 States.** Show "Loading schedules…", the error message on failure, and "No upcoming
  schedules. Pick a channel to record." when the list is empty.

## 8. Recordings page

- [ ] **REC-01 List.** Show every recording from `GET /api/recordings` (newest first), refreshed every
  10 seconds.
- [ ] **REC-02 Item details.** Each recording shows:
  - title and channel
  - start date and time
  - duration ("in progress" while recording)
  - size ("–" when empty)
  - a status badge: recording, completed or failed
  - "Stream reconnected N×" when the stream reconnected
  - the error message, if any
  - the file name
- [ ] **REC-03 Play.** "Play" is offered when the status isn't failed and the size is above zero, and
  opens the [recording player](#9-recording-player-page). This includes recordings still in progress. On TV,
  Back from the player returns focus to that recording's Play button.
- [ ] **REC-04 Delete.** For any status except recording, "Delete" asks "Delete recording?", showing the
  title, channel, start and size ("The video file is permanently deleted from disk. This cannot be
  undone."). It sends `DELETE /api/recordings/:id` and shows the toast "Recording deleted". The recording
  leaves the list, and focus moves on TV, as with schedules (SCH-04); with no recordings left, focus goes to
  the storage info button (REC-06). A recording in
  progress can't be deleted: stop it from Schedules first.
- [ ] **REC-05 States.** Show "Loading recordings…", the error message on failure, and "No recordings yet."
  when the list is empty.
- [ ] **REC-06 Storage info.** An info button in the primary colour, at the right end of the "Recordings"
  title row, opens a "Storage" dialog from `GET /api/recordings/storage`, refreshed every 10 seconds while
  open. It shows:
  - a disk bar split into recordings, other used space and free space, and "‹free› free of ‹total›"
    ("Disk space is not available." when `disk` is null)
  - the recording count, with how many are completed, failed and in progress
  - the total size and total length of all recordings
  - the average size per hour and "about ‹time› of recording" the free space holds (only when
    `bytesPerHour` isn't null)
  - upcoming schedules: count, total length and estimated size, flagged "more than the free space" when
    it doesn't fit ("No scheduled recordings" when there are none)
  - the playback cache size and the save folder path

## 9. Recording player page

Like the channel page, the page is only the video player with the [player controls](#10-player-controls):
on the web a header row (back button and title) above the video, elsewhere the whole screen.

- [ ] **PLY-01 Controls.** Besides the common [player controls](#10-player-controls): the title is the
  recording's title, and the subtitle its channel and start ("YLE TV1 · Tue 3 Dec, 20:00"), plus "Still
  recording" while playback follows a recording in progress. Back returns to Recordings. A seek bar, ±10 s
  buttons and the position and duration ("12:34 / 1:02:10"); the duration grows while the recording is in
  progress. The only action is "Details" (PLY-08).
- [ ] **PLY-02 Start playback.** Send `POST /api/recordings/:id/play` and play the returned `playlistUrl`
  with an HLS player. Show the loading indicator ([PC-08](#10-player-controls)) while waiting. Starting can take up to about 20 seconds
  for a recording that has only just begun.
- [ ] **PLY-03 Resume.** Save the playback position on the device about every 3 seconds, per recording.
  - When a recording with a saved position of at least 5 seconds is opened, ask "You were watching this
    recording." with "Play from the beginning" and "Resume from ‹m:ss›" (the default).
  - Forget the position when playback reaches the end.
- [ ] **PLY-04 Start position.** Playback starts exactly at the requested position: the beginning, or the
  resume point. A recording in progress has a growing playlist that many players treat as live; it must
  not jump to the newest part.
- [ ] **PLY-05 Watching while recording.** While the recording's status is recording, say so in the
  subtitle and in the details ("Still recording — playback follows the live file."). Playback keeps
  following new material as it is recorded.
- [ ] **PLY-06 Recording finishes while watching.** Playback continues without interruption to the end of
  what was recorded, because the server closes the playlist. The "Still recording" note disappears when
  the details refresh (PLY-08).
- [ ] **PLY-07 Interrupted stream.** If the stream answers 410, the server replaced the playback session.
  Request playback again from the current position, up to 3 times in a row. The count starts again once a
  session has played 10 seconds past where it started. Errors without a server reason first reconnect
  with the same retries as live TV ([CHD-13](#4-channel-page)). After 3 failed restarts, when reconnecting
  gives up, or for other errors, show a "Playback error" dialog with the reason and "Try again", and a
  play button to retry from the same position.
- [ ] **PLY-08 Details.** The "Details" action opens a dialog with the title, a status badge, the
  channel, the start time, the size, reconnects ("Stream reconnected N×"), the error (if any) and the file
  name. Refresh the details every 15 seconds.
- [ ] **PLY-09 Audio and subtitles.** Recordings keep every audio and subtitle track, and playback carries them
  like live TV (one audio rendition per track, DVB subtitles). The recording's tracks come from
  `GET /api/recordings/:id/tracks` (`{ audio, subtitles }`, with subtitles only in formats players draw).
  When there is more than one audio track, or any subtitles, an "Audio & subtitles" action opens the CHD-15 dialog with the recording's title, starting with the current choices: the
  first audio track and subtitles off. "Save" applies the choice in the player at once, for this playback
  only; nothing is saved on the server. On TV the Menu key also opens it.

## 10. Player controls

Custom controls drawn over the video, shared by the [channel page](#4-channel-page) and the
[recording player](#9-recording-player-page). The platform's built-in video controls are not used.

- [ ] **PC-01 Layout.** A top bar with Back, the title and a subtitle (on the web, Back and the title are
  in the page header, and the top bar shows only the subtitle and extras until browser fullscreen). A
  bottom bar with play/pause, mute (plus a volume slider where there is a pointer; phones and TVs use their
  hardware volume), the page's own items (CHD-01, PLY-01), the page's actions on the right, and on the web
  a fullscreen toggle. Both bars sit on dark gradients over the video. On TV the gradients reach the screen's
  edges, and the bars' contents keep the margins of [APP-10](#1-app-wide).
- [ ] **PC-02 Nothing playing.** While no video plays (preview, notices, prompts), the bars stay visible with
  Back and the actions, but without the playback buttons.
- [ ] **PC-03 Hiding.** While playing, the controls fade out after 3 seconds without interaction, and the
  mouse cursor hides with them. They stay visible while paused, while the pointer is over them or a slider
  is being dragged.
- [ ] **PC-04 Showing.** Pointer movement, any key, or a tap shows them. A tap while they are visible hides
  them (touch). A mouse click on the video plays or pauses, and a double click toggles fullscreen (web).
- [ ] **PC-05 Keyboard (web).** Space or K play/pause, M mute, F fullscreen, and ←/→ skip 10 seconds where
  there is a seek bar. Not while typing in a field or while a dialog is open.
- [ ] **PC-06 Remote (TV).** Focus starts on play/pause. While the controls are hidden, OK on a
  recording pauses playback and shows the controls with focus on play/pause. On live TV it only shows the
  controls with focus on play/pause, because pausing gives up the stream (CHD-19): a second OK pauses. Where there is a seek bar, Left and Right while the
  controls are hidden skip 30 seconds back or forward and show the controls with focus on the seek bar; any
  other key only shows them, with focus on play/pause. On the seek bar, Left and Right skip 30 seconds (the
  ±10 s buttons stay 10 seconds). Back first hides visible controls, then leaves the page.
  - One press of OK does one thing, however long it is held: it doesn't also press the button that gets focus.
  - Each Left or Right press moves the seek bar and the time shown at once, and presses add up. The player
    itself seeks once, a moment (about 0.4 seconds) after the last press, so holding the button doesn't load
    video on the way.
- [ ] **PC-07 Dialogs.** Opening a dialog from the controls (Audio & subtitles, Record, Details) leaves
  browser fullscreen first, so the dialog is visible.
- [ ] **PC-08 Loading indicator.** Whenever video is on its way, every player (the channel page, the
  recording player and the guide's preview, CH-20) shows the same indicator: a spinning ring in the primary
  colour, centred over the player area, with no text. That covers starting (CHD-04, PLY-02), the video
  loading until the first picture, buffering after a stall, reconnecting (CHD-13) and restarting after a
  pause (CHD-19). Starting and the video loading use the same indicator in the same place, so it reads as
  one. The platform's own buffering indicator is not used.
- [ ] **PC-09 Screen saver.** While video plays or is on its way (PC-08), the screen stays on. While paused,
  after the end or when nothing plays, the device's screen saver and sleep work as usual. Browsers do this
  by themselves.

---

## Server rules for clients

The server behaviour a client depends on. The routes are in `server/src/routes/`; [server-spec.md](server-spec.md)
describes everything the server does.

### General

- Every API response is JSON. Errors are `{ "error": "message", "details"?: {...} }` with a suitable HTTP
  status. Show `error` to the user when an action fails.
- Send `X-Client-Id: <uuid>` on every request ([APP-02](#1-app-wide)).
- The provider allows **one connection**. A recording always has priority over live TV, there is at most
  one live channel at a time, and any number of devices can watch that one channel.

### Guide data

- Guide programmes (`GET /api/epg?ids=…`, `/api/epg/now-next`, `/api/epg/:channelId`) are
  `{ title, description, start, end, imdb? }`. `imdb` is `{ id, rating, votes }` when the server matched the
  title to an IMDb title ([server EPG-06](server-spec.md#5-guide-data)); it is left out otherwise, and always
  when the server has ratings turned off. Treat it as optional.

### Live TV

- `POST /api/live/:channelId` with body `{ takeover?: boolean, replaces?: uuid, format?: "hls" | "ts" }` returns
  `{ sessionId, playlistUrl, streamUrl }`. `sessionId` is this client's viewer id. `playlistUrl` is the HLS
  master playlist; `streamUrl` is the same stream as one live MPEG-TS stream (video, every audio track as AAC,
  every DVB subtitle stream). A client joining a running stream gets it from its latest keyframe. The server
  sends it at real-time pace, a few seconds ahead of playback, even when the provider sends faster; a client
  that stops reading is disconnected. Providers sometimes send a stretch of a channel a second time; the server
  drops such repeats from both `playlistUrl` and `streamUrl`, so where it did, the stream simply continues
  with later content (its timestamps may jump forward). Players carry on without treating that as an error. The answer
  comes once the requested `format` can be played: with `hls` (the default) once every HLS playlist exists,
  with `ts` once the MPEG-TS stream has its first keyframe, which is usually seconds sooner.
- **Keep-alive:** both URLs carry `?viewer=<sessionId>`. Every playlist reload keeps the viewer alive, which
  normal HLS playback does on its own, and so does an open `streamUrl` connection while data flows. A viewer that sends nothing for **45 seconds** is
  dropped, and the stream stops when no viewers are left. Always request the exact URL returned.
- `DELETE /api/live/:sessionId` removes this viewer. The stream stops at once when it was the last one.
- **Parked viewer:** a page that stops showing live TV (the guide's preview, the channel page) doesn't
  remove its viewer at once. It keeps the viewer id in one app-wide slot and sends the `DELETE` 3 seconds
  later, unless a live start took it first: the next start (preview or channel page) passes the parked id as
  `replaces`. On the same channel the server then just swaps the viewers and the stream keeps running; on
  another channel it switches without asking, as the viewer is this client's own. When the whole app goes
  away at once (a web page closed or reloaded), there is no time to wait: send the `DELETE` for the parked
  viewer and any viewer still playing right away.
- 409 errors carry `details.code`:
  - `live_busy`: another device is watching another channel. `details` has `channelName` and `viewers`.
    Ask before retrying with `takeover: true`.
  - `recording`: a recording is running, so live TV is unavailable.
- `GET /api/live/status` returns:
  - `recordingActive`, `recordingChannelId`, `recordingId`
  - `recording`: `{ recordingId, channelId, channelName, scheduleId, title, startTime, endTime }` or null
  - `liveChannelId`
  - `live`: `{ channelId, channelName, viewers, others, watching }` or null.
    `others` and `watching` are worked out from the `X-Client-Id` of the request.
  - `activeSchedules`: how many schedules are `scheduled` or `recording`

### Stream stop reasons

When the server stops an HLS stream, requests for it return **410** with `{ "error": "<reason>" }`. To find
out why playback stopped, fetch the playlist URL again and read the reason. A live `streamUrl` just ends when
the stream stops; fetch `playlistUrl` for the reason.

Every `streamUrl` response has the headers `X-Stream-Id` (the shared stream; it changes when the stream
restarts) and `X-Stream-Time` (where the response's data starts, in ms on the stream's own clock, which
runs on without jumps). A response starts at the stream's latest keyframe. With `?stream=‹id›&from=‹ms›`
(the same stream's id) it starts instead at the last keyframe at or before `ms`, if that is among the last 30
seconds the server keeps, and continues from there at real-time pace, so that client stays behind the live
stream by that much. [CHD-13](#4-channel-page) uses this to continue where playback stopped.

| Reason | Stream | What the client does |
| --- | --- | --- |
| `Stopped: a recording started` | live | [CHD-11](#4-channel-page) |
| `Audio track changed`, `Subtitles changed` | live | Rejoin silently ([CHD-12](#4-channel-page)) |
| `Taken over by another device`, `Switched to another channel`, `Stopped: no viewers`, `Stopped by viewer` | live | Show the reason ([CHD-13](#4-channel-page)) |
| `Recording finished` (only when nothing was playable yet), `Restarting playback`, `Stopped: too many simultaneous playbacks`, `Stopped: idle`, `Recording deleted` | recording | Restart from the same position ([PLY-07](#9-recording-player-page)) |

### Recordings and playback

- `POST /api/recordings/:id/play` returns `{ sessionId, playlistUrl, inProgress }`.
  - A finished recording usually gets a ready-made playlist.
  - A recording in progress gets a growing playlist that follows the file.
  - If the recording has only just started, the server waits up to 20 seconds for the first data.
  - It answers 409 for failed or empty recordings.
- When a recording finishes, its growing playlist is closed rather than stopped, so players play on to the
  end.
- `DELETE /api/recordings/:id` answers 409 while the recording is in progress.

### Schedules

- `POST /api/schedules` and `PUT /api/schedules/:id` take
  `{ channelId, title?, startTime (ISO 8601 with offset), durationMinutes (1–1440) }`. They are rejected
  when:
  - the start is more than 60 seconds in the past (400)
  - the channel is unknown (400)
  - the schedule overlaps another scheduled or recording schedule (409, `details.conflict`)
  - editing a schedule whose status isn't scheduled (409)
- `DELETE /api/schedules/:id` deletes a schedule, or stops it if it is recording. Existing recordings are
  kept.

### Refresh intervals used by the reference client

| Data | Interval |
| --- | --- |
| Live status | 5 s |
| Schedules, Recordings lists | 10 s |
| Recording details on the player page | 15 s |
| Guide data per channel (Channels page, search results) | when the channel list opens, then every 15 min |
| Programme on now (search) | when it becomes visible, then when that programme ends |
| Guide time and progress bars | 1 min |
