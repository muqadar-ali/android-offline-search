package io.github.muqadarali.offlinesearch.index

/**
 * Rules for which MediaStore.Files rows belong in the universal index.
 *
 * MediaStore.Files also exposes directory entries, hidden app caches and encrypted backup
 * fragments. Those are not user search targets: index only real files in visible folders.
 */
object IndexFilter {

    private val SKIP_SUFFIXES = listOf(".tmp", ".thumb", ".crypt14")
    private val SKIP_PATHS = listOf("Android/data/", "Android/obb/")

    fun isIndexable(name: String, relPath: String, mime: String): Boolean {
        if (name.isBlank() || mime.isBlank()) return false
        if (name.startsWith(".")) return false

        val path = relPath.replace('\\', '/')
        if (path.split('/').any { it.startsWith(".") && it.isNotEmpty() }) return false

        val lower = name.lowercase()
        if (SKIP_SUFFIXES.any { lower.endsWith(it) }) return false

        val rel = path.trimStart('/')
        if (SKIP_PATHS.any { rel.startsWith(it) }) return false
        return true
    }
}
