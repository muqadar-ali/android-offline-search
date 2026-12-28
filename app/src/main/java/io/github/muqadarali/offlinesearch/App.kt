package io.github.muqadarali.offlinesearch

import android.app.Application
import android.content.Context
import io.github.muqadarali.offlinesearch.data.Db
import io.github.muqadarali.offlinesearch.data.Prefs
import io.github.muqadarali.offlinesearch.data.SearchRepo
import io.github.muqadarali.offlinesearch.index.Indexer
import io.github.muqadarali.offlinesearch.index.Scheduler
import io.github.muqadarali.offlinesearch.index.isGranted
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
        Scheduler.createChannel(this)
        Scheduler.ensurePeriodic(this)
        if (isGranted(this)) {
            graph.indexer.start()
            Scheduler.enqueueSweep(this)
        }
    }
}

/** Manual DI graph: one instance per process, no framework. */
class Graph(ctx: Context) {
    private val appCtx = ctx.applicationContext
    val db: Db = Db(appCtx)
    val prefs: Prefs = Prefs(appCtx)
    val search: SearchRepo = SearchRepo(db)
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val indexer: Indexer = Indexer(appCtx, db, prefs, scope)
}
