package app.vraimo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.ChannelLogo
import app.vraimo.ui.components.ErrorDialog
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.LiveBadge
import app.vraimo.ui.components.Notice
import app.vraimo.ui.components.PlayButton
import app.vraimo.ui.components.RecDot
import app.vraimo.ui.components.SectionTitle
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType

/** Port of ChannelDetail.tsx. */
@Composable
fun ChannelDetailScreen(channelId: Int, onBack: () -> Unit, onWatchRecording: (Int) -> Unit) {
    val vm = vraimoViewModel { container, api -> ChannelDetailViewModel(channelId, container, api) }
    val channel by vm.channel.state.collectAsStateWithLifecycle()
    val epg by vm.epg.state.collectAsStateWithLifecycle()
    val status by vm.status.state.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val now = rememberNow()

    // Live TV holds the provider's only connection; release it when the app goes to the background.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stopLive() }

    val s = status.data
    val recordingHere = s?.recordingActive == true && s.recordingChannelId == channelId
    val recordingElsewhere = s?.recordingActive == true && !recordingHere
    val name = channel.data?.name ?: "Channel"
    val onNow = epg.data?.firstOrNull { it.isOn(now) }

    val playing = vm.live != null
    var fullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(playing) { if (!playing) fullscreen = false }
    val videoFullscreen = playing && (tv || fullscreen)
    HideChrome(videoFullscreen)
    if (!tv) FullscreenEffect(videoFullscreen) { fullscreen = false }
    if (tv) BackHandler(playing) { vm.stopLive() }

    val playFocus = remember { FocusRequester() }
    if (tv) AutoFocus(playFocus, enabled = !playing && !recordingHere)

    if (videoFullscreen) {
        PlayerSurface(
            vm.controller,
            Modifier.fillMaxSize(),
            fullscreen = true,
            onFullscreenChange = if (tv) null else { on -> fullscreen = on },
            requestFocus = tv,
        )
    } else {
        val playerSlot = @Composable {
            when {
                playing -> PlayerSurface(
                    vm.controller,
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(VShapes.Radius),
                    fullscreen = false,
                    onFullscreenChange = { on -> fullscreen = on },
                )
                recordingHere && s.recording != null -> RecordingInfoCard(
                    s.recording,
                    onWatch = { onWatchRecording(s.recording.recordingId) },
                    onStopped = { vm.status.refresh() },
                )
                else -> PlayerPreview {
                    ChannelLogo(
                        channel.data?.logo,
                        Modifier.fillMaxHeight(0.7f).aspectRatio(1f).alpha(0.25f),
                        size = 160.dp,
                    )
                    PlayButton(
                        onClick = vm::watchLive,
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
        val recordNow = @Composable {
            VButton(onClick = { vm.recordNow(name) }) {
                RecDot(pulse = false)
                Text("Record now")
            }
        }
        val onRecord: (EpgProgramme) -> Unit = { vm.recordDefaults = programmeDefaults(it) }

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
                    recordNow()
                    vm.notice?.let { Notice(it) }
                }
                LazyColumn(
                    Modifier.weight(0.55f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "head") { SectionTitle("Programme guide") }
                    guideItems(epg, now, onRecord)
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
                        action = recordNow,
                    )
                    channel.error?.let { ErrorText(it) }
                    playerSlot()
                    vm.notice?.let { Notice(it) }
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
                    guideItems(epg, now, onRecord)
                }
            }
        }
    }

    vm.liveError?.let { message ->
        ErrorDialog(
            title = "Live TV unavailable",
            message = message,
            onClose = { vm.liveError = null },
            onRetry = if (recordingElsewhere) null else vm::watchLive,
        )
    }

    vm.recordDefaults?.let { defaults ->
        ScheduleFormSheet(
            channel = ChannelRef(channelId, name),
            defaults = defaults,
            onClose = { vm.recordDefaults = null },
            onSaved = { saved ->
                vm.recordDefaults = null
                vm.notice = "Scheduled \"${saved.title}\"."
            },
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.guideItems(
    epg: ResState<List<EpgProgramme>>,
    now: java.time.Instant,
    onRecord: (EpgProgramme) -> Unit,
) {
    if (epg.loading && epg.data == null) item(key = "loading") { CenterMessage("Loading guide…") }
    epg.error?.let { item(key = "error") { ErrorText(it) } }
    if (epg.data?.isEmpty() == true) item(key = "empty") { CenterMessage("No guide data for this channel.") }
    epg.data?.takeIf { it.isNotEmpty() }?.let { epgItems(it, now, onRecord) }
}
