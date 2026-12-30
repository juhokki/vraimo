package app.vraimo.ui.common

import app.vraimo.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ResState<T>(val data: T? = null, val error: String? = null, val loading: Boolean = true)

/**
 * Port of web/src/useApi.ts: loads data, keeps the last good value, optionally polls.
 * Loading and polling only run while someone collects [state] (i.e. the screen is visible).
 */
class Resource<T>(
    private val scope: CoroutineScope,
    private val pollMs: Long? = null,
    private val fetch: suspend () -> T,
) {
    private val _state = MutableStateFlow(ResState<T>())
    val state: StateFlow<ResState<T>> = _state.asStateFlow()
    private val mutex = Mutex()

    init {
        scope.launch {
            _state.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { active ->
                if (!active) return@collectLatest
                if (_state.value.data == null || pollMs != null) load()
                if (pollMs != null) {
                    while (true) {
                        delay(pollMs)
                        load()
                    }
                }
            }
        }
    }

    suspend fun reload() = load()

    fun refresh() {
        scope.launch { load() }
    }

    private var latest: Job? = null

    /** Loads again without waiting for an earlier [reloadLatest] still running: that one is dropped. */
    fun reloadLatest() {
        latest?.cancel()
        latest = scope.launch { load() }
    }

    private suspend fun load() = mutex.withLock {
        _state.update { it.copy(loading = true) }
        try {
            val data = fetch()
            _state.value = ResState(data, null, false)
        } catch (e: CancellationException) {
            _state.update { it.copy(loading = false) }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(error = e.userMessage(), loading = false) }
        }
    }
}
