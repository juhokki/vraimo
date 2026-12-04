package app.vraimo.ui.common

import app.vraimo.data.EpgProgramme
import app.vraimo.data.VraimoApi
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

/**
 * Port of web/src/useChannelEpg.ts: full guide data for a whole channel list (a category or search
 * results), requested as soon as the list arrives, in batches of at most 50 channels in list order,
 * and loaded again after 15 minutes (spec CH-14). Must be used from the main thread (viewModelScope).
 */
class EpgLoader(private val scope: CoroutineScope, private val api: VraimoApi) {
    private val _data = MutableStateFlow<Map<Int, List<EpgProgramme>>>(emptyMap())
    val data: StateFlow<Map<Int, List<EpgProgramme>>> = _data.asStateFlow()

    /** The first batch of the current list (its top rows) hasn't arrived yet. */
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val loadedAt = mutableMapOf<Int, Long>()
    private var ids: List<Int> = emptyList()
    private var job: Job? = null

    init {
        scope.launch {
            while (true) {
                delay(CHECK_MS)
                if (job?.isActive != true) job = scope.launch { fetch(ids, first = false) }
            }
        }
    }

    /** Loads the guide for [channelIds], dropping batches still waiting for the previous list. */
    fun load(channelIds: List<Int>) {
        if (channelIds == ids && job?.isActive == true) return
        ids = channelIds
        job?.cancel()
        job = scope.launch { fetch(channelIds, first = true) }
    }

    private suspend fun fetch(wanted: List<Int>, first: Boolean) {
        val cutoff = System.currentTimeMillis() - STALE_MS
        val due = wanted.filter { (loadedAt[it] ?: 0L) <= cutoff }
        // Cleared once the first batch (the top rows) is back.
        if (first) _loading.value = due.isNotEmpty()
        // A cancelled run (new list) leaves the loading flag to the run that replaced it.
        due.chunked(BATCH).forEach { chunk ->
            try {
                val result = api.epgBatch(chunk)
                val now = System.currentTimeMillis()
                chunk.forEach { loadedAt[it] = now }
                _data.update { prev -> prev + chunk.associateWith { result[it.toString()].orEmpty() } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not marked as loaded: asked again on the next refresh check.
            }
            if (first) _loading.value = false
        }
    }
}
