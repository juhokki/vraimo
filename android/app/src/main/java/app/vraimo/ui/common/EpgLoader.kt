package app.vraimo.ui.common

import app.vraimo.data.EpgProgramme
import app.vraimo.data.VraimoApi
import app.vraimo.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val BATCH = 50
private const val CHECK_MS = 60_000L
private const val STALE_MS = 15 * 60_000L

/** Waits before asking again for guide data that failed to load; after these, every [CHECK_MS]. */
private val RETRY_MS = listOf(5_000L, 10_000L, 20_000L, 40_000L)
/** Channel lists whose guide data is kept, so going back to a recent category is instant. */
private const val KEEP_LISTS = 3

/** Guide data that couldn't be loaded: the channels still without data, and the last error. */
data class EpgFailure(val channels: Set<Int>, val message: String)

/**
 * Port of web/src/useChannelEpg.ts: full guide data for a whole channel list (a category or search
 * results), requested as soon as the list arrives, in batches of at most 50 channels in list order,
 * and loaded again after 15 minutes, or sooner after a failure (spec CH-14). Must be used from the main
 * thread (viewModelScope).
 */
class EpgLoader(private val scope: CoroutineScope, private val api: VraimoApi) {
    private val _data = MutableStateFlow<Map<Int, List<EpgProgramme>>>(emptyMap())
    val data: StateFlow<Map<Int, List<EpgProgramme>>> = _data.asStateFlow()

    /** The first batch of the current list (its top rows) hasn't arrived yet. */
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Channels of the current list that have no data because loading it failed; null = none. */
    private val _failure = MutableStateFlow<EpgFailure?>(null)
    val failure: StateFlow<EpgFailure?> = _failure.asStateFlow()

    private val loadedAt = mutableMapOf<Int, Long>()
    private var ids: List<Int> = emptyList()
    /** The lists last shown, newest first. */
    private var recent: List<List<Int>> = emptyList()
    private var job: Job? = null
    private var fetching = false

    /** Loads the guide for [channelIds] and keeps it fresh, dropping batches still waiting for the previous list. */
    fun load(channelIds: List<Int>) {
        if (channelIds == ids && fetching) return
        if (channelIds != ids) {
            _failure.value = null
            recent = (listOf(channelIds) + (recent - setOf(channelIds))).take(KEEP_LISTS)
            val keep = recent.flatten().toSet()
            loadedAt.keys.retainAll(keep)
            _data.update { prev -> prev.filterKeys { it in keep } }
        }
        ids = channelIds
        job?.cancel()
        fetching = true
        job = scope.launch {
            var ok = fetch(channelIds, first = true)
            var retry = 0
            while (true) {
                fetching = false
                if (ok) retry = 0
                delay(if (ok) CHECK_MS else RETRY_MS.getOrElse(retry++) { CHECK_MS })
                fetching = true
                ok = fetch(channelIds, first = false)
            }
        }
    }

    /** Loads what is missing or old; false when a batch failed. */
    private suspend fun fetch(wanted: List<Int>, first: Boolean): Boolean {
        val cutoff = System.currentTimeMillis() - STALE_MS
        val due = wanted.filter { (loadedAt[it] ?: 0L) <= cutoff }
        var ok = true
        // Cleared once the first batch (the top rows) is back.
        if (first) _loading.value = due.isNotEmpty()
        // A cancelled run (new list) leaves the loading flag to the run that replaced it.
        due.chunked(BATCH).forEach { chunk ->
            try {
                val result = api.epgBatch(chunk)
                val now = System.currentTimeMillis()
                chunk.forEach { loadedAt[it] = now }
                _data.update { prev -> prev + chunk.associateWith { result[it.toString()].orEmpty() } }
                _failure.update { f -> f?.copy(channels = f.channels - chunk.toSet())?.takeIf { it.channels.isNotEmpty() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not marked as loaded: asked again soon. Channels with older data keep showing it.
                ok = false
                val missing = chunk.filter { it !in _data.value }
                if (missing.isNotEmpty()) {
                    _failure.update { f -> EpgFailure(f?.channels.orEmpty() + missing, e.userMessage()) }
                }
            }
            if (first) _loading.value = false
        }
        return ok
    }
}
