package io.github.muqadarali.offlinesearch.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.muqadarali.offlinesearch.App
import io.github.muqadarali.offlinesearch.data.IndexState
import io.github.muqadarali.offlinesearch.data.SearchOutcome
import io.github.muqadarali.offlinesearch.index.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class SearchViewModel(app: Application) : AndroidViewModel(app) {

    private val graph = (app as App).graph

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /** Bumped on app resume so results always refresh after background indexing. */
    private val _resume = MutableStateFlow(0L)
    private var permissionHandled = false

    /**
     * Search-as-you-type: 60ms debounce on the text, re-runs whenever the indexer commits a change
     * (rename, new file, extracted text) so results never go stale.
     */
    val outcome: StateFlow<SearchOutcome> =
        combine(_query.debounce(60), graph.indexer.version, _resume) { q, version, resume -> Triple(q, version, resume) }
            .mapLatest { (q, _, _) -> q }
            .mapLatest { q -> withContext(Dispatchers.IO) { graph.search.search(q) } }
            .stateIn(
                viewModelScope, SharingStarted.WhileSubscribed(5_000),
                SearchOutcome(emptyList()),
            )

    val indexState: StateFlow<IndexState> = graph.indexer.state

    fun onQuery(value: String) {
        _query.value = value
    }

    fun onResume() {
        _resume.value = _resume.value + 1
    }

    /**
     * First time access is granted: start the indexer immediately, sweep in the foreground,
     * and hand the remaining work to WorkManager so closing the app does not stop indexing.
     */
    fun onPermissionChanged(granted: Boolean) {
        if (!granted) {
            permissionHandled = false
            return
        }
        if (permissionHandled) return
        permissionHandled = true
        val app = getApplication<Application>()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val wasStarted = graph.indexer.isStarted()
                graph.indexer.start()
                val empty = graph.indexer.totalCount() == 0
                if (!wasStarted) {
                    graph.indexer.sweepAll(full = false, extractImmediately = true)
                }
                Scheduler.enqueueSweep(app, full = empty)
                if (graph.indexer.pendingTextCount() > 0) {
                    Scheduler.enqueueText(app, chargingOnly = !graph.prefs.ocrOnBattery, replace = true)
                }
            }
        }
    }

    fun refresh() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                graph.indexer.sweepAll(full = false, extractImmediately = true)
                if (graph.indexer.pendingTextCount() > 0) {
                    Scheduler.enqueueText(app, chargingOnly = !graph.prefs.ocrOnBattery, replace = true)
                }
            }
        }
    }

    fun ocrOnBattery(): Boolean = graph.prefs.ocrOnBattery

    fun setOcrOnBattery(enabled: Boolean) {
        val changed = graph.prefs.ocrOnBattery != enabled
        graph.prefs.ocrOnBattery = enabled
        if (!changed) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (graph.indexer.pendingTextCount() > 0) {
                    // Replace the unique worker so its charging constraint follows the new setting.
                    Scheduler.enqueueText(app, chargingOnly = !enabled, replace = true)
                }
            }
        }
    }

    fun highlightColor(): Int = graph.prefs.highlightColor

    fun setHighlightColor(argb: Int) {
        graph.prefs.highlightColor = argb
    }
}
