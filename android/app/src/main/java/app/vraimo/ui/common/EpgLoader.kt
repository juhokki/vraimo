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
private const val DEBOUNCE_MS = 300L
private const val CHECK_MS = 60_000L
private const val STALE_MS = 15 * 60_000L

/**
 * Port of web/src/useChannelEpg.ts: full guide data, loaded only for rows that become visible, in
 * batches of at most 50 channels, and loaded again after 15 minutes (spec CH-14).
 * Must be used from the main thread (viewModelScope).
 */
class EpgLoader(private val scope: CoroutineScope, private val api: VraimoApi) {
    private val _data = MutableStateFlow<Map<Int, List<EpgProgramme>>>(emptyMap())
    val data: StateFlow<Map<Int, List<EpgProgramme>>> = _data.asStateFlow()

    /** Visible rows are waiting for their first data. */
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val requested = mutableSetOf<Int>()
    private val pending = linkedSetOf<Int>()
    private val firstLoads = mutableSetOf<Int>()
    private val loadedAt = mutableMapOf<Int, Long>()
    private var timer: Job? = null

    init {
        scope.launch {
            while (true) {
                delay(CHECK_MS)
                val cutoff = System.currentTimeMillis() - STALE_MS
                enqueue(loadedAt.filterValues { it <= cutoff }.keys.toList())
            }
        }
    }

    fun onVisible(ids: Collection<Int>) = enqueue(ids.filter { it !in requested })

    private fun enqueue(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        requested += ids
        pending += ids
        firstLoads += ids.filter { it !in _data.value }
        _loading.value = firstLoads.isNotEmpty()
        timer?.cancel()
        timer = scope.launch {
            delay(DEBOUNCE_MS)
            scope.launch { flush() }
        }
    }

    private suspend fun flush() {
        val ids = pending.toList()
        pending.clear()
        for (chunk in ids.chunked(BATCH)) {
            try {
                val result = api.epgBatch(chunk)
                val now = System.currentTimeMillis()
                chunk.forEach { loadedAt[it] = now }
                _data.update { prev -> prev + chunk.associateWith { result[it.toString()].orEmpty() } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Visible again later = asked again.
                requested -= chunk.toSet()
            } finally {
                firstLoads -= chunk.toSet()
                _loading.value = firstLoads.isNotEmpty()
            }
        }
    }
}
