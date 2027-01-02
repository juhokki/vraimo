package app.vraimo.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.time.Instant

// Mirrors web/src/types.ts. Timestamps stay ISO strings, as the API sends them.

@Serializable
data class Category(val id: String, val name: String)

@Serializable
data class Channel(val id: Int, val name: String, val logo: String? = null, val categoryId: String? = null)

object Status {
    const val SCHEDULED = "scheduled"
    const val RECORDING = "recording"
    const val COMPLETED = "completed"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

@Serializable
data class Schedule(
    val id: Int,
    val channelId: Int,
    val channelName: String,
    val title: String,
    val startTime: String,
    val endTime: String,
    val durationMinutes: Int,
    val status: String,
    val error: String? = null,
)

@Serializable
data class ScheduleInput(
    val channelId: Int,
    val title: String,
    val startTime: String,
    val durationMinutes: Int,
)

@Serializable
data class Recording(
    val id: Int,
    val scheduleId: Int? = null,
    val channelName: String,
    val title: String,
    val filePath: String,
    val fileName: String,
    val startedAt: String,
    val endedAt: String? = null,
    val status: String,
    val retryCount: Int = 0,
    val error: String? = null,
    val sizeBytes: Long = 0,
) {
    val playable: Boolean get() = status != Status.FAILED && sizeBytes > 0
}

/** GET /api/recordings/storage (spec REC-06). */
@Serializable
data class RecordingStorage(
    val saveFolder: String,
    /** Disk holding the save folder; null when the server can't read it. */
    val disk: Disk? = null,
    val recordings: Totals,
    val playbackCacheBytes: Long = 0,
    /** Average data rate of finished recordings; null until there is enough to measure. */
    val bytesPerHour: Long? = null,
    val upcoming: Upcoming,
) {
    @Serializable
    data class Disk(val totalBytes: Long, val freeBytes: Long)

    @Serializable
    data class Totals(
        val count: Int,
        val completed: Int,
        val failed: Int,
        val inProgress: Int,
        val totalBytes: Long,
        val totalSeconds: Long,
    )

    @Serializable
    data class Upcoming(val count: Int, val minutes: Int, val estimatedBytes: Long? = null)
}

/** The programme's IMDb match, when the server found one (server EPG-06). */
@Serializable
data class ImdbRating(val id: String, val rating: Double, val votes: Int)

@Serializable
data class EpgProgramme(
    val title: String,
    val description: String = "",
    val start: String,
    val end: String,
    val imdb: ImdbRating? = null,
) {
    /** [start] and [end] in epoch ms, parsed once while loading (off the main thread): the guide reads them a lot. */
    @Transient val startMs: Long = start.toInstant().toEpochMilli()
    @Transient val endMs: Long = end.toInstant().toEpochMilli()

    fun isOn(now: Instant = Instant.now()): Boolean = now.toEpochMilli() in startMs..<endMs
}

@Serializable
data class NowNext(val now: EpgProgramme? = null, val next: EpgProgramme? = null)

/**
 * Live session or recording playback session. [streamUrl]: live TV's MPEG-TS stream (null from a server without
 * one, and for recordings); its stop reasons are read from [playlistUrl].
 */
@Serializable
data class StreamSession(
    val sessionId: String,
    val playlistUrl: String,
    val streamUrl: String? = null,
    val inProgress: Boolean = false,
)

@Serializable
data class ActiveRecording(
    val recordingId: Int,
    val channelId: Int,
    val channelName: String = "",
    val scheduleId: Int,
    val title: String,
    val startTime: String,
    val endTime: String,
)

@Serializable
data class LiveStatus(
    val recordingActive: Boolean = false,
    val recordingChannelId: Int? = null,
    val recordingId: Int? = null,
    val recording: ActiveRecording? = null,
    val liveChannelId: Int? = null,
    val live: LiveInfo? = null,
    /** Schedules that are upcoming or being recorded; none from older servers. */
    val activeSchedules: Int = 0,
)

/** The shared live stream, as seen by this device (others/watching use the X-Client-Id header). */
@Serializable
data class LiveInfo(
    val channelId: Int,
    val channelName: String,
    /** Devices watching, including this one. */
    val viewers: Int = 0,
    /** Devices watching other than this one. */
    val others: Int = 0,
    val watching: Boolean = false,
)

@Serializable
data class AudioTrack(
    val index: Int,
    /** ISO 639-2 code, e.g. "fin"; null when the broadcaster gives none. */
    val language: String? = null,
    val codec: String = "",
    /** Channel layout, e.g. "stereo" or "5.1(side)". */
    val channels: String = "",
    val flags: List<String> = emptyList(),
)

@Serializable
data class SubtitleTrack(
    val index: Int,
    val language: String? = null,
    val codec: String = "",
    val flags: List<String> = emptyList(),
)

/** Audio tracks are known once the channel has been watched; chosen = a preference is saved. */
@Serializable
data class ChannelAudio(val tracks: List<AudioTrack>? = null, val selected: Int = 0, val chosen: Boolean = false)

/** A recording's audio tracks and the subtitle tracks the player can draw (GET /api/recordings/:id/tracks). */
@Serializable
data class RecordingTracks(val audio: List<AudioTrack> = emptyList(), val subtitles: List<SubtitleTrack> = emptyList())

/** selected null = subtitles off. */
@Serializable
data class ChannelSubtitles(val tracks: List<SubtitleTrack>? = null, val selected: Int? = null, val chosen: Boolean = false)

/**
 * What the Audio & subtitles dialog saves (PUT /api/channels/:id/tracks).
 * audio null = audio wasn't offered; subtitles are sent only when offered, with null meaning off.
 */
data class TrackChoice(val audio: Int? = null, val subtitlesOffered: Boolean = false, val subtitles: Int? = null)

data class ChannelRef(val id: Int, val name: String)

data class ScheduleDefaults(val title: String, val start: Instant, val durationMinutes: Int)
