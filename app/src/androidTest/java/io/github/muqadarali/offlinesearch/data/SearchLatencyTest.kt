package io.github.muqadarali.offlinesearch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * Budget check from AGENTS.md: with ~100k rows indexed, search p95 must stay under 50 ms.
 * Seeds a synthetic index (no real files, isolated test DB) and reports timings via logcat tag PERF.
 */
@RunWith(AndroidJUnit4::class)
class SearchLatencyTest {

    private lateinit var ctx: Context
    private lateinit var db: Db
    private lateinit var repo: SearchRepo

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.deleteDatabase(TEST_DB)
        db = Db(ctx, TEST_DB)
        repo = SearchRepo(db)
    }

    @After
    fun tearDown() {
        db.close()
        ctx.deleteDatabase(TEST_DB)
    }

    @Test
    fun searchLatencyAt100kRows() {
        val vocab = (0 until 8000).map { "word$it" }
        val rnd = Random(7)
        val now = System.currentTimeMillis()
        val docs = 100_000
        val startSeed = System.nanoTime()
        // Chunked transactions keep the seed fast while writing through the production index.
        for (chunk in (0 until docs).chunked(1000)) {
            db.write { w ->
                for (id in chunk) {
                    val name = "${vocab[rnd.nextInt(vocab.size)]}_${id}.jpg"
                    val text = (0 until 6).joinToString(" ") { vocab[rnd.nextInt(vocab.size)] }
                    val meta = "dcim camera jpeg 2025 2mb ${vocab[rnd.nextInt(vocab.size)]}"
                    w.execSQL(
                        "INSERT OR REPLACE INTO media(id, volume, uri, rel_path, name, name_norm, mime, size, " +
                            "date_added, date_modified, kind, content_key, meta, has_text, fav) " +
                            "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,1,0)",
                        arrayOf(id, "external", "u$id", "DCIM/Camera/", name, normalizeName(name), "image/jpeg",
                            1024L + id, now, now - rnd.nextInt(100_000_000), Kind.IMAGE, "k$id", meta),
                    )
                    w.execSQL(
                        "INSERT OR REPLACE INTO text_cache(key, text, source, engine_ver, bytes, created) " +
                            "VALUES (?,?,?,?,?,?)",
                        arrayOf("k$id", text, "ocr", 1, 1024L, now),
                    )
                    SearchIndex.replace(w, id.toLong(), name, text, meta)
                }
            }
        }
        val seedMs = (System.nanoTime() - startSeed) / 1_000_000
        val dbBytes = ctx.getDatabasePath(TEST_DB).length() +
            java.io.File(ctx.getDatabasePath(TEST_DB).path + "-wal").length()

        // Sample queries: rare terms (few hits) and common prefixes (many hits).
        val queries = (0 until 25).map { vocab[rnd.nextInt(vocab.size)] } +
            listOf("word1", "word12", "word123", "dcim", "camera", "2025", "word1 word2")

        // Warm-up (JIT + page cache) then measure.
        queries.take(5).forEach { repo.search(it) }
        val times = ArrayList<Long>()
        val queryTimings = ArrayList<Pair<String, Long>>()
        repeat(3) {
            for (q in queries) {
                val t0 = System.nanoTime()
                val out = repo.search(q)
                val ms = (System.nanoTime() - t0) / 1_000_000
                assertTrue("search error for $q: ${out.error}", out.error == null)
                times += ms
                queryTimings += q to ms
            }
        }
        times.sort()
        android.util.Log.i("PERF", "slowest-queries=" + queryTimings.sortedByDescending { it.second }.take(5).joinToString { "${it.first}:${it.second}ms" })
        val p50 = times[times.size / 2]
        val p95 = times[(times.size * 95) / 100]
        val max = times.last()
        android.util.Log.i(
            "PERF",
            "docs=$docs seedMs=$seedMs dbBytes=$dbBytes (${dbBytes * 10 / docs / 1024}KB per 10k) " +
                "search p50=${p50}ms p95=${p95}ms max=${max}ms n=${times.size}",
        )
        assertTrue("p95 search latency ${p95}ms exceeds 50ms budget", p95 <= 50)
    }

    private companion object {
        const val TEST_DB = "offlinesearch_perf.db"
    }
}
