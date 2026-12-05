package com.pureplay.player.domain.playlist

import com.pureplay.player.domain.model.AudioFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Minimal file-tree abstraction so traversal is testable without Android storage. */
interface FileNode {
    val name: String
    val uri: String
    val isDirectory: Boolean
    val sizeBytes: Long?
    suspend fun children(): List<FileNode>
}

/** An audio file found during traversal, with its folder chain relative to the traversal root's parent. */
data class FoundAudioFile(val node: FileNode, val folderPath: List<String>)

/**
 * Deterministic depth-first traversal.
 *
 * Within each directory: audio files first (natural order), then sub-directories (natural order),
 * each fully expanded before the next. Tracks are never globally sorted by title.
 */
object FolderTraversal {

    suspend fun collect(root: FileNode, rootPath: List<String> = emptyList()): List<FoundAudioFile> {
        val out = ArrayList<FoundAudioFile>()
        if (root.isDirectory) visit(root, rootPath + root.name, out)
        else if (AudioFormat.isSupportedFile(root.name)) out += FoundAudioFile(root, rootPath)
        return out
    }

    private suspend fun visit(dir: FileNode, path: List<String>, out: MutableList<FoundAudioFile>) {
        currentCoroutineContext().ensureActive()
        // An unreadable directory (revoked grant, removed SD card) contributes nothing instead of failing the scan.
        val children = try { dir.children() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
        val (dirs, files) = sortChildren(children)
        files.forEach { out += FoundAudioFile(it, path) }
        dirs.forEach { visit(it, path + it.name, out) }
    }

    /** Splits children into (directories, supported audio files), both naturally ordered. Hidden entries are skipped. */
    fun sortChildren(children: List<FileNode>): Pair<List<FileNode>, List<FileNode>> {
        val visible = children.filterNot { it.name.startsWith('.') }
        // URI as final tie-breaker: identical names (possible on SAF) never swap between listings.
        val order = compareBy<FileNode, String>(NaturalOrderComparator) { it.name }.thenBy { it.uri }
        val dirs = visible.filter { it.isDirectory }.sortedWith(order)
        val files = visible.filter { !it.isDirectory && AudioFormat.isSupportedFile(it.name) }.sortedWith(order)
        return dirs to files
    }
}

/** A user selection in the folder browser. [path] is the folder chain from the browse root, inclusive. */
data class BrowserSelection(val node: FileNode, val path: List<String>)

object SelectionResolver {

    /**
     * Drops selections already covered by a selected ancestor folder, keeping the
     * remaining selections in natural browse order.
     */
    fun removeNested(selections: List<BrowserSelection>): List<BrowserSelection> {
        val folders = selections.filter { it.node.isDirectory }
        return selections
            .distinctBy { it.node.uri }
            .filterNot { sel ->
                folders.any { f -> f !== sel && f.node.uri != sel.node.uri && isAncestor(f.path, sel.path, sel.node.isDirectory) }
            }
            .sortedWith { a, b -> comparePaths(a.path, b.path) }
    }

    private fun isAncestor(folder: List<String>, candidate: List<String>, candidateIsDir: Boolean): Boolean {
        // A file's path is its containing folder; a folder's path includes itself.
        return if (candidateIsDir) candidate.size > folder.size && candidate.subList(0, folder.size) == folder
        else candidate.size >= folder.size && candidate.subList(0, folder.size) == folder
    }

    private fun comparePaths(a: List<String>, b: List<String>): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val c = NaturalOrderComparator.compare(a[i], b[i])
            if (c != 0) return c
        }
        return a.size - b.size
    }

    /** Removes duplicate files (by URI), keeping first occurrence. */
    fun <T> dedupe(items: List<T>, key: (T) -> String): List<T> {
        val seen = HashSet<String>()
        return items.filter { seen.add(key(it)) }
    }
}
