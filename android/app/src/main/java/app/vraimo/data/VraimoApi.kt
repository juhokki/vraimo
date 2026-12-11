package app.vraimo.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** [details] is the error body's "details" object, e.g. {"code": "live_busy", ...}. */
class ApiError(val status: Int, message: String, val details: JsonObject? = null) : Exception(message) {
    val code: String? get() = details?.get("code")?.jsonPrimitive?.contentOrNull
}

val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

/** Reads `{"error": "..."}` from an API error body. */
fun parseErrorBody(body: String?): String? = try {
    body?.let { json.parseToJsonElement(it).jsonObject["error"]?.jsonPrimitive?.content }
} catch (_: Exception) {
    null
}

private fun parseErrorDetails(body: String?): JsonObject? = try {
    body?.let { json.parseToJsonElement(it).jsonObject["details"] as? JsonObject }
} catch (_: Exception) {
    null
}

fun Throwable.userMessage(): String = when (this) {
    is ApiError -> message ?: "Request failed"
    is IOException -> "Cannot reach the Vraimo server" + (message?.let { " ($it)" } ?: "")
    else -> message ?: toString()
}

/**
 * Normalises user input such as `192.168.1.10:8080` to `http://192.168.1.10:8080/`.
 * Returns null when it is not a usable http(s) URL.
 */
fun normalizeServerUrl(input: String): HttpUrl? {
    val trimmed = input.trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
    return "$withScheme/".toHttpUrlOrNull()
}

/** Port of web/src/api.ts. */
class VraimoApi(val baseUrl: HttpUrl, private val client: OkHttpClient) {

    /** Resolves server-relative URLs such as `/api/hls/<id>/index.m3u8`. */
    fun resolve(path: String): String = (baseUrl.resolve(path) ?: error("Bad URL: $path")).toString()

    private suspend fun <T> request(
        path: String,
        serializer: KSerializer<T>?,
        method: String = "GET",
        body: String? = null,
    ): T? = withContext(Dispatchers.IO) {
        val requestBody = body?.toRequestBody("application/json".toMediaType())
            ?: if (method == "POST") ByteArray(0).toRequestBody() else null
        val request = Request.Builder().url(resolve(path)).method(method, requestBody).build()
        client.newCall(request).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                throw ApiError(res.code, parseErrorBody(text) ?: "Request failed (${res.code})", parseErrorDetails(text))
            }
            if (res.code == 204 || serializer == null) null else json.decodeFromString(serializer, text)
        }
    }

    private suspend fun <T> get(path: String, serializer: KSerializer<T>): T = request(path, serializer)!!

    suspend fun categories(): List<Category> = get("/api/categories", ListSerializer(Category.serializer()))

    suspend fun channels(categoryId: String? = null): List<Channel> {
        val q = buildList {
            if (!categoryId.isNullOrEmpty()) add("categoryId=" + java.net.URLEncoder.encode(categoryId, "UTF-8"))
        }.joinToString("&")
        return get("/api/channels?$q", ListSerializer(Channel.serializer()))
    }

    suspend fun channel(id: Int): Channel = get("/api/channels/$id", Channel.serializer())

    suspend fun schedules(): List<Schedule> = get("/api/schedules", ListSerializer(Schedule.serializer()))

    suspend fun createSchedule(input: ScheduleInput): Schedule =
        request("/api/schedules", Schedule.serializer(), "POST", json.encodeToString(ScheduleInput.serializer(), input))!!

    suspend fun updateSchedule(id: Int, input: ScheduleInput): Schedule =
        request("/api/schedules/$id", Schedule.serializer(), "PUT", json.encodeToString(ScheduleInput.serializer(), input))!!

    suspend fun deleteSchedule(id: Int) {
        request<Unit>("/api/schedules/$id", null, "DELETE")
    }

    suspend fun recordings(): List<Recording> = get("/api/recordings", ListSerializer(Recording.serializer()))

    /** Disk space and recording totals for the Recordings storage dialog (spec REC-06). */
    suspend fun recordingStorage(): RecordingStorage = get("/api/recordings/storage", RecordingStorage.serializer())

    suspend fun recording(id: Int): Recording = get("/api/recordings/$id", Recording.serializer())

    /** The recording's audio and subtitle tracks, for the player's settings (spec PLY-09). */
    suspend fun recordingTracks(id: Int): RecordingTracks = get("/api/recordings/$id/tracks", RecordingTracks.serializer())

    suspend fun deleteRecording(id: Int) {
        request<Unit>("/api/recordings/$id", null, "DELETE")
    }

    suspend fun playRecording(id: Int): StreamSession =
        request("/api/recordings/$id/play", StreamSession.serializer(), "POST")!!

    suspend fun epg(channelId: Int): List<EpgProgramme> =
        get("/api/epg/$channelId", ListSerializer(EpgProgramme.serializer()))

    suspend fun nowNext(ids: List<Int>): Map<String, NowNext> =
        get("/api/epg/now-next?ids=${ids.joinToString(",")}", MapSerializer(String.serializer(), NowNext.serializer()))

    suspend fun liveStatus(): LiveStatus = get("/api/live/status", LiveStatus.serializer())

    /**
     * Joins or starts live TV. [replaces] is this device's previous viewer id (rejoin, retry), so it never
     * counts as "another device" to itself; [takeover] stops another device's channel (after asking).
     * Asks for the MPEG-TS stream (spec CHD-04), so the server answers as soon as it can be played.
     */
    suspend fun startLive(channelId: Int, takeover: Boolean = false, replaces: String? = null): StreamSession {
        val body = buildJsonObject {
            if (takeover) put("takeover", true)
            replaces?.let { put("replaces", it) }
            put("format", "ts")
        }
        return request("/api/live/$channelId", StreamSession.serializer(), "POST", body.toString())!!
    }

    suspend fun channelAudio(id: Int): ChannelAudio = get("/api/channels/$id/audio", ChannelAudio.serializer())

    suspend fun channelSubtitles(id: Int): ChannelSubtitles = get("/api/channels/$id/subtitles", ChannelSubtitles.serializer())

    /** Saves the channel's audio and/or subtitle preference in one request (each device's starting choice). */
    suspend fun setChannelTracks(id: Int, choice: TrackChoice) {
        val body = buildJsonObject {
            choice.audio?.let { put("audio", it) }
            if (choice.subtitlesOffered) put("subtitles", choice.subtitles?.let(::JsonPrimitive) ?: JsonNull)
        }
        request<Unit>("/api/channels/$id/tracks", null, "PUT", body.toString())
    }

    suspend fun epgBatch(ids: List<Int>): Map<String, List<EpgProgramme>> =
        get("/api/epg?ids=${ids.joinToString(",")}", MapSerializer(String.serializer(), ListSerializer(EpgProgramme.serializer())))

    suspend fun favoriteCategories(): List<String> = get("/api/favorites/categories", ListSerializer(String.serializer()))

    suspend fun addFavoriteCategory(id: String) {
        request<Unit>("/api/favorites/categories/" + java.net.URLEncoder.encode(id, "UTF-8"), null, "PUT", "{}")
    }

    suspend fun removeFavoriteCategory(id: String) {
        request<Unit>("/api/favorites/categories/" + java.net.URLEncoder.encode(id, "UTF-8"), null, "DELETE")
    }

    suspend fun stopLive(sessionId: String) {
        request<Unit>("/api/live/$sessionId", null, "DELETE")
    }
}
