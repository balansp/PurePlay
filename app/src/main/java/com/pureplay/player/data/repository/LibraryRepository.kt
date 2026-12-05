package com.pureplay.player.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.pureplay.player.data.filesystem.SafFileNode
import com.pureplay.player.data.metadata.MetadataExtractor
import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playlist.BrowserSelection
import com.pureplay.player.domain.playlist.FileNode
import com.pureplay.player.domain.playlist.FolderTraversal
import com.pureplay.player.domain.playlist.SelectionResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class FolderCounts(val folders: Int, val songs: Int)

/** Library operations used by the folder browser (faked in UI tests). */
interface LibrarySource {
    suspend fun roots(): List<FileNode>
    suspend fun list(dir: FileNode): Pair<List<FileNode>, List<FileNode>>
    suspend fun counts(dir: FileNode): FolderCounts
    suspend fun resolve(selections: List<BrowserSelection>, onProgress: (Int) -> Unit = {}): List<Track>
    suspend fun addRoot(treeUri: String)
    suspend fun saveLocation(stack: List<FileNode>)
    suspend fun restoreLocation(): List<FileNode>
}

private const val COUNT_CACHE_SIZE = 2_000

@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val metadata: MetadataExtractor,
    private val settings: com.pureplay.player.data.preferences.SettingsRepository,
) : LibrarySource {
    private val resolver get() = context.contentResolver
    /** Bounded: browsing a huge library must not grow this without limit. */
    private val countCache = android.util.LruCache<String, FolderCounts>(COUNT_CACHE_SIZE)

    /** User-authorised roots (persisted SAF tree grants). Works for internal storage and SD cards. */
    override suspend fun roots(): List<FileNode> = withContext(Dispatchers.IO) {
        resolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .mapNotNull { SafFileNode.root(resolver, it.uri) }
            .sortedBy { it.name.lowercase() }
    }

    override suspend fun addRoot(treeUri: String) {
        resolver.takePersistableUriPermission(Uri.parse(treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun removeRoot(treeUri: Uri) {
        runCatching { resolver.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    override suspend fun saveLocation(stack: List<FileNode>) {
        val saf = stack.filterIsInstance<SafFileNode>()
        if (saf.isEmpty()) { settings.saveBrowseLocation(null); return }
        val encoded = listOf(saf.first().treeUri.toString()) + saf.map { Uri.encode(it.documentId) + ":" + Uri.encode(it.name) }
        settings.saveBrowseLocation(encoded.joinToString("|"))
    }

    override suspend fun restoreLocation(): List<FileNode> {
        val saved = settings.lastBrowseLocation() ?: return emptyList()
        val parts = saved.split('|')
        if (parts.size < 2) return emptyList()
        val tree = Uri.parse(parts[0])
        // Only restore if the grant is still held.
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) return emptyList()
        return parts.drop(1).mapNotNull { p ->
            val i = p.indexOf(':')
            if (i <= 0) null else SafFileNode(resolver, tree, Uri.decode(p.substring(0, i)), Uri.decode(p.substring(i + 1)), true, null)
        }
    }

    override suspend fun list(dir: FileNode): Pair<List<FileNode>, List<FileNode>> = withContext(Dispatchers.IO) {
        FolderTraversal.sortChildren(dir.children())
    }

    /** Immediate child folder and song counts (not recursive, to stay fast on large libraries). */
    override suspend fun counts(dir: FileNode): FolderCounts = withContext(Dispatchers.IO) {
        countCache[dir.uri]?.let { return@withContext it }
        val children = dir.children()
        val c = FolderCounts(children.count { it.isDirectory && !it.name.startsWith('.') }, children.count { !it.isDirectory && AudioFormat.isSupportedFile(it.name) })
        countCache.put(dir.uri, c)
        c
    }

    fun invalidateCounts() = countCache.evictAll()

    /**
     * Expands selections into tracks: nested selections are dropped, folders are walked
     * depth-first, duplicates removed, and metadata is extracted with bounded parallelism.
     */
    override suspend fun resolve(selections: List<BrowserSelection>, onProgress: (Int) -> Unit): List<Track> = withContext(Dispatchers.IO) {
        val files = SelectionResolver.removeNested(selections).flatMap { sel ->
            if (sel.node.isDirectory) FolderTraversal.collect(sel.node, sel.path.dropLast(1))
            else listOf(com.pureplay.player.domain.playlist.FoundAudioFile(sel.node, sel.path))
        }
        val unique = SelectionResolver.dedupe(files) { it.node.uri }
        val semaphore = Semaphore(4)
        var done = 0
        coroutineScope {
            unique.map { f ->
                async {
                    semaphore.withPermit {
                        metadata.extract(f.node.uri, f.node.name, f.folderPath, f.node.sizeBytes).also {
                            synchronized(this@LibraryRepository) { done++; onProgress(done) }
                        }
                    }
                }
            }.awaitAll()
        }
    }
}
