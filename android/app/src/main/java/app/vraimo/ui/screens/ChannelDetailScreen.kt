package app.vraimo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.data.ActiveRecording
import app.vraimo.data.ChannelRef
import app.vraimo.data.EpgProgramme
import app.vraimo.data.programmeDefaults
import app.vraimo.player.FullscreenEffect
import app.vraimo.player.PlayerSurface
import app.vraimo.ui.HideChrome
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.ChannelDetailViewModel
import app.vraimo.ui.common.ResState
import app.vraimo.ui.common.vraimoViewModel
import app.vraimo.ui.components.AutoFocus
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.ChannelLogo
import app.vraimo.ui.components.ConfirmDialog
import app.vraimo.ui.components.DialogSummary
import app.vraimo.ui.components.ErrorDialog
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.IconButtonV
import app.vraimo.ui.components.LiveBadge
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.PlayButton
import app.vraimo.ui.components.ProgrammeDialog
import app.vraimo.ui.components.RecDot
import app.vraimo.ui.components.RecordIcon
import app.vraimo.ui.components.SectionTitle
import app.vraimo.ui.components.TrackDialogMode
import app.vraimo.ui.components.TrackPrefsDialog
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VCard
import app.vraimo.ui.components.ViewersPill
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType

/** Port of ChannelDetail.tsx (spec section 4). */
@Composable
fun ChannelDetailScreen(
    channelId: Int,
    autoplay: Boolean,
    onBack: () -> Unit,
    onWatchRecording: (Int) -> Unit,
) {
    val vm = vraimoViewModel { container, api -> ChannelDetailViewModel(channelId, container, api) }
    val channel by vm.channel.state.collectAsStateWithLifecycle()
    val epg by vm.epg.state.collectAsStateWithLifecycle()
    val audio by vm.audio.state.collectAsStateWithLifecycle()
    val subtitles by vm.subtitles.state.collectAsStateWithLifecycle()
    val s by vm.store.status.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val now = rememberNow()

    // Live TV holds the provider's only connection; release it when the app goes to the background.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stopLive() }

    val status = s
    val recordingActive = status?.recordingActive == true
    val recordingHere = recordingActive && status?.recordingChannelId == channelId
    val recordingElsewhere = recordingActive && !recordingHere
    val name = channel.data?.name ?: "Channel"
    val onNow = epg.data?.firstOrNull { it.isOn(now) }
    val playing = vm.live != null
    // Live TV stopped for good: the last frame stays full screen behind a notice (spec CHD-13).
    val failure = vm.streamFailure
    val reconnecting by vm.controller.reconnecting.collectAsStateWithLifecycle()
    val others = status?.live?.takeIf { playing && it.channelId == channelId }?.others ?: 0

    // Tracks are per-channel server settings, known once the channel has been played.
    val audioTracks = audio.data?.tracks.orEmpty()
    val subTracks = subtitles.data?.tracks.orEmpty()
    val hasTrackChoice = audioTracks.size > 1 || subTracks.isNotEmpty()
    val needAudio = audioTracks.size > 1 && audio.data?.chosen == false
    val needSubs = subTracks.isNotEmpty() && subtitles.data?.chosen == false

    // CHD-03: opened from the guide, search or the live banner: start once the live status is known.
    LaunchedEffect(status != null) {
        if (!autoplay || vm.autoplayHandled || status == null) return@LaunchedEffect
        vm.autoplayHandled = true
        if (vm.store.myLive.value?.channelId != channelId && !status.recordingActive) vm.watchLive()
    }
    // CHD-17: ask once per visit when the channel has a choice and nothing is saved yet.
    LaunchedEffect(needAudio, needSubs) {
        if (vm.tracksPrompted || !(needAudio || needSubs)) return@LaunchedEffect
        vm.tracksPrompted = true
        // Never replace the settings dialog the user opened themselves.
        if (vm.trackDialog == null) vm.trackDialog = TrackDialogMode.FirstTime
    }
    // CHD-11: the recording on this channel took over: continue in its player.
    LaunchedEffect(vm.switchToRecording) {
        vm.switchToRecording?.let {
            vm.switchToRecording = null
            onWatchRecording(it)
        }
    }

    // Android goes straight to full-screen video: while the stream starts, while it plays and while it
    // rejoins after a track change. The page shows only when live TV can't play (recording, busy, error).
    val awaitingAutoplay = autoplay && !vm.autoplayHandled
    // Set by Back: stay a black full-screen view while the screen animates away, so stopping the
    // stream doesn't flash the channel page.
    var leaving by remember { mutableStateOf(false) }
    val videoFullscreen = leaving || playing || failure != null || vm.startingLive || awaitingAutoplay
    HideChrome(videoFullscreen)
    // Back leaves the channel, not just full screen: the channel page is skipped.
    val leave = {
        leaving = true
        vm.stopLive()
        onBack()
    }
    if (tv) BackHandler(videoFullscreen, leave) else FullscreenEffect(videoFullscreen, leave)
    var controlsVisible by remember { mutableStateOf(false) }
    var tracksButtonFocused by remember { mutableStateOf(false) }

    val playFocus = remember { FocusRequester() }
    if (tv) AutoFocus(playFocus, enabled = !playing && !recordingHere && !vm.stoppedByRecording)

    val openSettings = { vm.trackDialog = TrackDialogMode.Settings }
    val recordNow = { vm.recordNow(name) }

    if (videoFullscreen) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                // TV remotes: the Menu key also opens Audio & subtitles.
                .onPreviewKeyEvent { e ->
                    val menu = e.type == KeyEventType.KeyUp && e.key == Key.Menu && hasTrackChoice
                    if (menu) openSettings()
                    menu
                },
        ) {
            if (playing || failure != null) {
                PlayerSurface(
                    vm.controller,
                    Modifier.fillMaxSize(),
                    requestFocus = tv && failure == null,
                    onControlsVisibilityChange = { controlsVisible = it },
                )
                if (playing && reconnecting) ReconnectingPill(Modifier.align(Alignment.TopCenter).padding(16.dp))
                if (failure != null && !leaving) {
                    StreamFailureNotice(
                        message = failure,
                        starting = vm.startingLive,
                        onRetry = if (recordingActive) null else ({ vm.watchLive() }),
                    )
                }
            } else if (!leaving) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(color = VColors.Primary)
                    Text("Starting live stream…", color = Color.White)
                }
            }
            if (others > 0) ViewersPill(others, Modifier.align(Alignment.TopStart).padding(16.dp))
            // Shown together with the player's controls (tap on phones, OK / Down on the remote).
            if (playing && hasTrackChoice && (controlsVisible || tracksButtonFocused)) {
                VButton(
                    onClick = openSettings,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .onFocusChanged { tracksButtonFocused = it.isFocused },
                ) {
                    Icon(VIcons.Tune, null)
                    Text("Audio & subtitles")
                }
            }
        }
    } else {
        val playerSlot = @Composable {
            val rec = status?.recording
            when {
                vm.stoppedByRecording && recordingElsewhere && rec != null -> RecordingStartedNotice(
                    rec,
                    onWatch = { onWatchRecording(rec.recordingId) },
                )
                recordingHere && rec != null -> RecordingInfoCard(
                    rec,
                    onWatch = { onWatchRecording(rec.recordingId) },
                    onStopped = { vm.store.refresh() },
                )
                else -> PlayerPreview {
                    ChannelLogo(
                        channel.data?.logo,
                        Modifier.fillMaxHeight(0.7f).aspectRatio(1f).alpha(0.25f),
                        size = 160.dp,
                    )
                    PlayButton(
                        onClick = { vm.watchLive() },
                        enabled = !recordingElsewhere,
                        loading = vm.startingLive,
                        contentDescription = "Watch $name live",
                        focusRequester = playFocus,
                    )
                    Row(
                        Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            recordingElsewhere -> Text("Live TV is unavailable while a recording is in progress", style = VType.Small)
                            vm.startingLive -> Text("Starting live stream…", style = VType.Small)
                            else -> {
                                LiveBadge()
                                onNow?.let { Text(it.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = VType.Small) }
                            }
                        }
                    }
                }
            }
        }
        val onSelect: (EpgProgramme) -> Unit = { vm.selectedProgramme = it }

        val padding = LocalScreenPadding.current
        val dir = LocalLayoutDirection.current
        if (tv) {
            Row(Modifier.fillMaxSize().padding(padding), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(
                    Modifier.weight(0.45f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DetailHeader(name, onBack, leading = { channel.data?.let { ChannelLogo(it.logo) } })
                    channel.error?.let { ErrorText(it) }
                    playerSlot()
                    // Remote-friendly labelled buttons instead of the header icons.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasTrackChoice) {
                            VButton(onClick = openSettings) {
                                Icon(VIcons.Tune, null)
                                Text("Audio & subtitles")
                            }
                        }
                        VButton(onClick = recordNow, enabled = !recordingActive) {
                            RecDot(pulse = false)
                            Text("Record")
                        }
                    }
                    if (recordingActive) Muted("A recording is in progress", style = VType.Small)
                }
                LazyColumn(
                    Modifier.weight(0.55f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "head") { SectionTitle("Programme guide") }
                    guideItems(epg, now, onSelect)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Column(
                    Modifier.padding(
                        start = padding.calculateStartPadding(dir),
                        end = padding.calculateEndPadding(dir),
                        top = padding.calculateTopPadding(),
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DetailHeader(
                        name,
                        onBack,
                        leading = { channel.data?.let { ChannelLogo(it.logo) } },
                        action = {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (hasTrackChoice) {
                                    IconButtonV(VIcons.Tune, "Audio & subtitles", openSettings, style = BtnStyle.Ghost)
                                }
                                VButton(onClick = recordNow, style = BtnStyle.Ghost, enabled = !recordingActive) {
                                    RecordIcon(if (recordingActive) "Record (a recording is in progress)" else "Record")
                                }
                            }
                        },
                    )
                    channel.error?.let { ErrorText(it) }
                    playerSlot()
                    if (others > 0) ViewersPill(others)
                }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = padding.calculateStartPadding(dir),
                        end = padding.calculateEndPadding(dir),
                        bottom = padding.calculateBottomPadding(),
                        top = 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "head") { SectionTitle("Programme guide", Modifier.padding(top = 8.dp)) }
                    guideItems(epg, now, onSelect)
                }
            }
        }
    }

    vm.liveError?.let { message ->
        ErrorDialog(
            title = "Live TV unavailable",
            message = message,
            onClose = { vm.liveError = null },
            onRetry = if (recordingActive) null else ({ vm.watchLive() }),
        )
    }

    vm.busy?.let { info ->
        ConfirmDialog(
            title = "Take over live TV?",
            confirmLabel = "Take over",
            confirmStyle = BtnStyle.Primary,
            onDismiss = { vm.busy = null },
            onConfirm = {
                vm.busy = null
                vm.watchLive(takeover = true)
            },
        ) {
            DialogSummary(info.channelName, small = "Being watched on ${plural(info.viewers, "other device")}")
            Muted(
                "Only one channel can be streamed at a time. Watching $name stops ${info.channelName} for " +
                    if (info.viewers == 1) "the other viewer." else "the other viewers.",
            )
        }
    }

    vm.trackDialog?.let { mode ->
        val firstTime = mode == TrackDialogMode.FirstTime
        val offerAudio = if (firstTime) needAudio else audioTracks.size > 1
        val offerSubs = if (firstTime) needSubs else subTracks.isNotEmpty()
        if (offerAudio || offerSubs) {
            TrackPrefsDialog(
                channelName = name,
                mode = mode,
                audio = if (offerAudio) audioTracks to (audio.data?.selected ?: 0) else null,
                subtitles = if (offerSubs) subTracks to subtitles.data?.selected else null,
                recordingHere = recordingHere,
                onSave = vm::saveTracks,
                onClose = { vm.trackDialog = null },
            )
        }
    }

    vm.selectedProgramme?.let { p ->
        ProgrammeDialog(
            channelName = name,
            channelLogo = channel.data?.logo,
            programme = p,
            recordingActive = recordingActive,
            onRecord = {
                vm.recordDefaults = programmeDefaults(p)
                vm.selectedProgramme = null
            },
            onClose = { vm.selectedProgramme = null },
        )
    }

    vm.recordDefaults?.let { defaults ->
        ScheduleFormSheet(
            channel = ChannelRef(channelId, name),
            defaults = defaults,
            onClose = { vm.recordDefaults = null },
            onSaved = { vm.recordDefaults = null },
        )
    }
}

/** CHD-11: live TV here was stopped because a recording started on another channel. */
@Composable
private fun RecordingStartedNotice(rec: ActiveRecording, onWatch: () -> Unit) {
    val focus = remember { FocusRequester() }
    VCard(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RecDot()
                Text("RECORDING STARTED", color = VColors.Danger, style = VType.Small.merge(VType.Strong))
            }
            val on = if (rec.channelName.isNotEmpty() && rec.channelName != rec.title) " on ${rec.channelName}" else ""
            Text("Live TV stopped so ${rec.title}$on can be recorded.", textAlign = TextAlign.Center)
            Muted(
                "Only one channel can be streamed at a time. Live TV is available again when the recording ends.",
                style = VType.Small,
            )
            VButton("Watch recording", onWatch, style = BtnStyle.Primary, focusRequester = focus)
        }
    }
    if (LocalIsTv.current) AutoFocus(focus)
}

private fun LazyListScope.guideItems(
    epg: ResState<List<EpgProgramme>>,
    now: java.time.Instant,
    onSelect: (EpgProgramme) -> Unit,
) {
    if (epg.loading && epg.data == null) item(key = "loading") { CenterMessage("Loading guide…") }
    epg.error?.let { item(key = "error") { ErrorText(it) } }
    if (epg.data?.isEmpty() == true) item(key = "empty") { CenterMessage("No guide data for this channel.") }
    epg.data?.takeIf { it.isNotEmpty() }?.let { epgItems(it, now, onSelect) }
}

fun plural(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"

/** Over the still picture while the player retries after a hiccup (spec CHD-13). */
@Composable
private fun ReconnectingPill(modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(VShapes.Pill)
            .background(Color.Black.copy(alpha = 0.7f))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
        Text("Reconnecting…", color = Color.White, style = VType.Small)
    }
}

/** Live TV stopped for good: the reason over the last frame, with "Try again" (spec CHD-13). */
@Composable
private fun BoxScope.StreamFailureNotice(message: String, starting: Boolean, onRetry: (() -> Unit)?) {
    val retryFocus = remember { FocusRequester() }
    Box(
        Modifier
            .matchParentSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        VCard(Modifier.widthIn(max = 420.dp)) {
            Text("Live TV stopped", style = VType.Strong)
            Muted(message)
            if (onRetry != null) {
                VButton(
                    if (starting) "Starting…" else "Try again",
                    onRetry,
                    style = BtnStyle.Primary,
                    enabled = !starting,
                    focusRequester = retryFocus,
                )
            }
        }
    }
    if (onRetry != null) AutoFocus(retryFocus)
}
