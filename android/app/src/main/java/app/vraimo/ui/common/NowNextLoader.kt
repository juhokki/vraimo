package app.vraimo.ui.common

import app.vraimo.data.NowNext
import app.vraimo.data.VraimoApi
import app.vraimo.data.toInstant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

private const val BATCH = 50
private const val DEBOUNCE_MS = 300L
private const val REFRESH_MS = 60_000L

/**
 * Port of web/src/useNowNext.ts: loads now/next EPG only for channel rows that are visible.
 * Must be used from the main thread (viewModelScope).
 */
class NowNextLoader(private val scope: CoroutineScope, private val api: VraimoApi) {
    private val _data = MutableStateFlow<Map<Int, NowNext>>(emptyMap())
    val data: StateFlow<Map<Int, NowNext>> = _data.asStateFlow()

    private val requested = mutableSetOf<Int>()
    private val pending = linkedSetOf<Int>()
    private var timer: Job? = null

    init {
        scope.launch {
            while (true) {
                delay(REFRESH_MS)
                val now = Instant.now()
                enqueue(_data.value.filterValues { nn -> nn.now?.let { it.end.toInstant() <= now } == true }.keys)
            }
        }
    }

    fun onVisible(ids: Collection<Int>) = enqueue(ids.filter { it !in requested })

    private fun enqueue(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        requested += ids
        pending += ids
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
                val result = api.nowNext(chunk)
                _data.update { prev -> prev + chunk.associateWith { result[it.toString()] ?: NowNext() } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                requested -= chunk.toSet()
            }
        }
    }
}
