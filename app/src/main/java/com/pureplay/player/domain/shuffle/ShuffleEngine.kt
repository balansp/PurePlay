package com.pureplay.player.domain.shuffle

import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import kotlin.random.Random

/** Minimal view of a queue entry for sequencing. Items are passed in visible (natural) queue order. */
data class SequenceItem(val id: String, val folderKey: String)

/**
 * Internal playback order, kept separate from the visible playlist.
 *
 * Rules (also documented in ARCHITECTURE.md and covered by ShuffleEngineTest):
 * - SHUFFLE_OFF: natural queue order. From the current track to the end.
 * - Shuffle modes build a *cycle* that contains every queue entry exactly once. Tracks already
 *   played in the cycle (before the cursor) are never repeated until the cycle is exhausted.
 * - Changing mode never changes the current track; only the upcoming order is rebuilt.
 * - Direct selection makes the selected track current. In shuffle modes the upcoming order is
 *   rebuilt around it; already-played tracks stay played.
 * - Queue additions are merged into the upcoming part of the cycle; removals are dropped.
 * - Repeat ONE repeats the current track on automatic advance only; manual next/previous move on.
 * - Repeat ALL starts a new cycle (re-shuffled for shuffle modes) once the cycle is exhausted.
 * - Repeat OFF ends playback after the last track of the cycle.
 * - Previous uses play history first, so it returns to what was actually heard.
 * - [peekNext] reports what [next] would play on automatic advance without changing anything. For a
 *   shuffled Repeat ALL wrap the next cycle is generated once at peek time and then used by [next],
 *   so the reported next track is the one that actually plays.
 */
class ShuffleEngine(private val random: Random = Random.Default) {

    var mode: ShuffleMode = ShuffleMode.SHUFFLE_OFF
        private set

    private var items: List<SequenceItem> = emptyList()
        set(value) {
            field = value
            folderOf = value.associate { it.id to it.folderKey }
        }
    private var folderOf: Map<String, String> = emptyMap()
    private var order: MutableList<String> = mutableListOf()
    private var cursor: Int = -1
    private val history = ArrayDeque<String>()
    /** Next shuffled cycle, prepared by [peekNext] at the end of a Repeat ALL cycle. */
    private var pendingCycle: List<String>? = null

    /** Incremented whenever a new Repeat ALL / wrap cycle starts. */
    var cycle: Int = 0
        private set

    val currentId: String? get() = order.getOrNull(cursor)
    val upcoming: List<String> get() = if (cursor < 0) order.toList() else order.drop(cursor + 1)
    val orderSnapshot: List<String> get() = order.toList()
    val historySnapshot: List<String> get() = history.toList()

    /**
     * Replace the queue entirely (e.g. "Play now"), optionally starting at [startId]. [played] are
     * tracks already completed in the current cycle (restored history); in shuffle modes they are
     * kept out of the upcoming order.
     */
    fun reset(newItems: List<SequenceItem>, newMode: ShuffleMode, startId: String? = null, played: Collection<String> = emptyList()) {
        items = newItems
        mode = newMode
        pendingCycle = null
        history.clear()
        order = mutableListOf()
        cursor = -1
        if (newItems.isEmpty()) return
        val start = startId?.takeIf { id -> newItems.any { it.id == id } }
        if (start == null && mode != ShuffleMode.SHUFFLE_OFF) {
            order = generate(newItems, anchor = null).toMutableList()
            cursor = 0
        } else {
            val first = start ?: newItems.first().id
            val ids = played.toHashSet()
            val prefix = if (mode == ShuffleMode.SHUFFLE_OFF) emptyList() else newItems.map { it.id }.filter { it in ids && it != first }
            rebuild(first, playedPrefix = prefix)
        }
    }

    fun setMode(newMode: ShuffleMode) {
        if (newMode == mode) return
        mode = newMode
        pendingCycle = null
        val current = currentId ?: return
        val prefix = if (newMode == ShuffleMode.SHUFFLE_OFF) emptyList() else order.take(cursor)
        rebuild(current, prefix)
    }

    /** Make [id] current because the user tapped it. Returns false if [id] is not queued. */
    fun select(id: String): Boolean {
        if (items.none { it.id == id }) return false
        currentId?.let { if (it != id) pushHistory(it) }
        val prefix = if (mode == ShuffleMode.SHUFFLE_OFF || cursor < 0) emptyList()
        else order.take(cursor + 1).filter { it != id }
        rebuild(id, prefix)
        return true
    }

    /**
     * Advance. [automatic] is true when the previous track finished on its own.
     * Returns the new current id, or null when playback should end.
     */
    fun next(repeat: RepeatMode, automatic: Boolean): String? {
        val current = currentId ?: return null
        if (automatic && repeat == RepeatMode.ONE) return current
        if (cursor + 1 < order.size) {
            pushHistory(current)
            cursor++
            return currentId
        }
        val wraps = repeat == RepeatMode.ALL || (repeat == RepeatMode.ONE && !automatic)
        if (!wraps) return null
        pushHistory(current)
        order = nextCycle(current).toMutableList()
        pendingCycle = null
        cursor = 0
        cycle++
        return currentId
    }

    /**
     * The track [next] would make current on automatic advance, or null when playback would end.
     * Repeat ONE → the current track.
     */
    fun peekNext(repeat: RepeatMode): String? {
        val current = currentId ?: return null
        if (repeat == RepeatMode.ONE) return current
        order.getOrNull(cursor + 1)?.let { return it }
        if (repeat != RepeatMode.ALL) return null
        return nextCycle(current).firstOrNull()
    }

    private fun nextCycle(current: String): List<String> {
        if (mode == ShuffleMode.SHUFFLE_OFF) return items.map { it.id }
        val fresh = (pendingCycle ?: generate(items, anchor = null)).toMutableList()
        // Avoid hearing the same track twice in a row across a cycle boundary.
        if (fresh.size > 1 && fresh.first() == current) fresh.add(fresh.removeAt(0))
        pendingCycle = fresh
        return fresh
    }

    /** Go back to the previously heard track. Returns null when there is nothing earlier. */
    fun previous(repeat: RepeatMode): String? {
        val target = history.removeLastOrNull()
        if (target != null && items.any { it.id == target }) {
            val idx = order.indexOf(target)
            when {
                idx in 0 until cursor -> cursor = idx
                else -> {
                    if (idx >= 0) order.removeAt(idx)
                    order.add(cursor.coerceAtLeast(0), target)
                }
            }
            return currentId
        }
        if (cursor > 0) {
            cursor--
            return currentId
        }
        if (repeat == RepeatMode.ALL && mode == ShuffleMode.SHUFFLE_OFF && order.isNotEmpty()) {
            order = items.map { it.id }.toMutableList()
            cursor = order.lastIndex
            return currentId
        }
        return null
    }

    /**
     * The queue changed (append or removal). Played/upcoming state is preserved. If the current
     * track was removed, the track that takes its place in the order becomes current.
     */
    fun onQueueChanged(newItems: List<SequenceItem>) {
        val ids = newItems.mapTo(HashSet()) { it.id }
        items = newItems
        pendingCycle = null
        history.removeAll { it !in ids }
        if (newItems.isEmpty()) {
            order = mutableListOf(); cursor = -1; return
        }
        var current = currentId
        if (current != null && current !in ids) {
            current = order.drop(cursor + 1).firstOrNull { it in ids }
                ?: newItems.firstOrNull()?.id.takeIf { mode != ShuffleMode.SHUFFLE_OFF }
        }
        if (current == null) {
            if (cursor < 0) { order = items.map { it.id }.toMutableList(); cursor = 0 }
            else { order = order.filter { it in ids }.toMutableList(); cursor = order.size }
            return
        }
        val prefix = if (mode == ShuffleMode.SHUFFLE_OFF) emptyList()
        else order.take(cursor.coerceAtLeast(0)).filter { it in ids && it != current }
        rebuild(current, prefix)
    }

    data class FolderNavigation(val canPrevious: Boolean, val canNext: Boolean)

    /**
     * Folder order used for Previous/Next Folder: the active shuffled folder sequence in
     * SHUFFLE_FOLDERS, otherwise the original (natural, hierarchical) folder order. Folders without
     * queued tracks never appear, so empty folders are skipped by construction.
     */
    private fun folderSequence(): List<String> =
        if (mode == ShuffleMode.SHUFFLE_FOLDERS) order.mapNotNull(folderOf::get).distinct()
        else items.map { it.folderKey }.distinct()

    fun folderNavigation(): FolderNavigation {
        val folder = currentId?.let(folderOf::get) ?: return FolderNavigation(false, false)
        val seq = folderSequence()
        val i = seq.indexOf(folder)
        if (seq.size <= 1 || i < 0) return FolderNavigation(false, false)
        return FolderNavigation(i > 0, i < seq.lastIndex)
    }

    /**
     * Makes the first track of the previous ([direction] = -1) or next (+1) folder current and
     * returns it, or null when there is no such folder. Explicit, so it ignores repeat mode.
     * The existing order is reused, never regenerated:
     * - OFF / SHUFFLE_FOLDERS / SHUFFLE_SONGS_WITHIN_FOLDERS: the cursor moves to the target inside
     *   the current order (folder blocks are contiguous there).
     * - SHUFFLE_ALL_SONGS: the target is moved to directly after the current track and becomes
     *   current; the remaining random order is untouched.
     * Target track: the folder's first track in its shuffled block for SHUFFLE_SONGS_WITHIN_FOLDERS,
     * otherwise its first track in original order.
     */
    fun jumpFolder(direction: Int): String? {
        val current = currentId ?: return null
        val seq = folderSequence()
        val i = seq.indexOf(folderOf[current])
        if (i < 0) return null
        val targetFolder = seq.getOrNull(i + direction) ?: return null
        val target = (if (mode == ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS) order.firstOrNull { folderOf[it] == targetFolder } else null)
            ?: items.first { it.folderKey == targetFolder }.id
        pushHistory(current)
        val idx = order.indexOf(target)
        if (mode == ShuffleMode.SHUFFLE_ALL_SONGS || idx < 0) {
            if (idx >= 0) {
                order.removeAt(idx)
                if (idx < cursor) cursor--
            }
            order.add(cursor + 1, target)
            cursor++
        } else {
            cursor = idx
        }
        return currentId
    }

    private fun pushHistory(id: String) {
        history.addLast(id)
        while (history.size > MAX_HISTORY) history.removeFirst()
    }

    private fun rebuild(current: String, playedPrefix: List<String>) {
        if (mode == ShuffleMode.SHUFFLE_OFF) {
            order = items.map { it.id }.toMutableList()
            cursor = order.indexOf(current)
            return
        }
        val played = playedPrefix.toHashSet()
        val remaining = items.filter { it.id != current && it.id !in played }
        order = (playedPrefix + current + generate(remaining, anchor = items.first { it.id == current }))
            .toMutableList()
        cursor = playedPrefix.size
    }

    /** Generates an order for [pool] (natural order input). [anchor] is the current track, not in [pool]. */
    private fun generate(pool: List<SequenceItem>, anchor: SequenceItem?): List<String> = when (mode) {
        ShuffleMode.SHUFFLE_OFF -> pool.map { it.id }
        ShuffleMode.SHUFFLE_ALL_SONGS -> pool.map { it.id }.shuffled(random)
        ShuffleMode.SHUFFLE_FOLDERS -> {
            val naturalIndex = items.withIndex().associate { it.value.id to it.index }
            val anchorIdx = anchor?.let { naturalIndex[it.id] } ?: -1
            // Rest of the current folder continues in order; the rest are whole folders in random order.
            val continuing = pool.filter { anchor != null && it.folderKey == anchor.folderKey && naturalIndex.getValue(it.id) > anchorIdx }
            val others = pool.filterNot { it in continuing }
            continuing.map { it.id } + groupByFolder(others).shuffled(random).flatten().map { it.id }
        }
        ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS -> {
            val groups = groupByFolder(pool)
            val startAt = anchor?.let { a -> groups.indexOfFirst { it.first().folderKey == a.folderKey } } ?: -1
            val rotated = if (startAt > 0) groups.drop(startAt) + groups.take(startAt) else groups
            rotated.flatMap { g -> g.map { it.id }.shuffled(random) }
        }
    }

    /** Groups contiguous runs by folder, preserving natural order (a folder split by the queue stays split). */
    private fun groupByFolder(pool: List<SequenceItem>): List<List<SequenceItem>> {
        val groups = mutableListOf<MutableList<SequenceItem>>()
        val byKey = LinkedHashMap<String, MutableList<SequenceItem>>()
        for (item in pool) byKey.getOrPut(item.folderKey) { mutableListOf<SequenceItem>().also { groups += it } } += item
        return groups
    }

    companion object {
        const val MAX_HISTORY = 500
    }
}
