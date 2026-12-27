package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.Undefined
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Compact a nested Map or List structure by removing all Undefined values. This function traverses
 * the structure and removes any Undefined values, ensuring that the structure remains intact.
 *
 * @param root The root of the Map or List structure to compact.
 * @param allowSparseLists If true, allows sparse Lists (i.e., Lists with Undefined values). If
 *   false, removes all Undefined values from Lists.
 * @return The compacted Map or List structure.
 */
internal fun compact(
    root: MutableMap<String, Any?>,
    allowSparseLists: Boolean = false,
    copyState: CopyState? = null,
): MutableMap<String, Any?> {
    val hasReplacements = copyState != null && copyState.widenedReplacements.isNotEmpty()
    val materializedSparse = IdentityHashMap<Any, MutableList<Any?>>()
    val stack = ArrayDeque<Any>()
    stack.add(root)

    // Identity-based visited set to prevent cycles
    val visited: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())

    visited.add(root)
    if (hasReplacements) {
        for (replacement in copyState.widenedReplacements.values) {
            if (replacement is SparseList) {
                val dense = materializeSlots(replacement, allowSparseLists, materializedSparse)
                if (dense != null && visited.add(dense)) stack.add(dense)
            }
        }
    }
    if (copyState?.mergedSetOwner != null) {
        for (list in copyState.paddedLists) {
            val resolved =
                materializeSlots(
                    resolveReplacement(list, copyState),
                    allowSparseLists,
                    materializedSparse,
                )
            if (resolved != null && visited.add(resolved)) stack.add(resolved)
        }
    }

    while (stack.isNotEmpty()) {
        when (val node = stack.removeLast()) {
            is MutableMap<*, *> -> {
                @Suppress("UNCHECKED_CAST") val m = node as MutableMap<Any?, Any?>
                val it = m.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    var v = e.value
                    if (hasReplacements) {
                        val resolved = resolveReplacement(v, copyState)
                        if (resolved !== v) {
                            e.setValue(resolved)
                            v = resolved
                        }
                    }
                    if (v is SingleSlotList || v is SparseList) {
                        v = materializeSlots(v, allowSparseLists, materializedSparse)
                        e.setValue(v)
                    }
                    when (v) {
                        is Undefined -> {
                            val removedKey = e.key
                            it.remove()
                            invalidateCompactedGeneratedKey(m, removedKey)
                        }

                        is MutableMap<*, *> -> {
                            if (visited.add(v)) {
                                stack.add(v)
                            }
                        }

                        is MutableList<*> -> {
                            if (visited.add(v)) {
                                stack.add(v)
                            }
                        }
                    }
                }
            }

            is MutableList<*> -> {
                @Suppress("UNCHECKED_CAST") val list = node as MutableList<Any?>
                val it = list.listIterator()
                var hasHoles = false
                while (it.hasNext()) {
                    var v = it.next()
                    if (hasReplacements) {
                        val resolved = resolveReplacement(v, copyState)
                        if (resolved !== v) {
                            it.set(resolved)
                            v = resolved
                        }
                    }
                    if (v is SingleSlotList || v is SparseList) {
                        v = materializeSlots(v, allowSparseLists, materializedSparse)
                        it.set(v)
                    }
                    when (v) {
                        // removing one at a time would shift the tail for every hole
                        is Undefined -> if (allowSparseLists) it.set(null) else hasHoles = true

                        is MutableMap<*, *> -> {
                            if (visited.add(v)) {
                                stack.add(v)
                            }
                        }

                        is MutableList<*> -> {
                            if (visited.add(v)) {
                                stack.add(v)
                            }
                        }
                    }
                }
                if (hasHoles) list.removeAll { it is Undefined }
            }
        }
    }
    if (copyState?.mergedSetOwner != null)
        SetMemberGraph(copyState, allowSparseLists, materializedSparse).visit(root)
    return root
}

private fun materializeSlots(
    value: Any?,
    allowSparseLists: Boolean,
    materializedSparse: IdentityHashMap<Any, MutableList<Any?>>? = null,
): Any? =
    when (value) {
        is SingleSlotList ->
            if (materializedSparse != null) {
                materializedSparse.getOrPut(value) { value.materialize(allowSparseLists) }
            } else {
                value.materialize(allowSparseLists)
            }
        is SparseList ->
            if (materializedSparse != null) {
                materializedSparse.getOrPut(value) { value.materialize(allowSparseLists) }
            } else {
                value.materialize(allowSparseLists)
            }
        else -> value
    }

private enum class SetMemberVisit {
    ACTIVE,
    ACYCLIC,
    CYCLIC,
}

private class SetMemberFrame(val node: Any, val children: Iterator<Any?>) {
    var reachesCycle = false
    val isMap = node is Map<*, *>
    var countNext = true
}

internal class SetMemberGraph(
    private val copyState: CopyState? = null,
    private val allowSparseLists: Boolean = false,
    private val materializedSparse: IdentityHashMap<Any, MutableList<Any?>>? = null,
) {
    // Materialize only parser-created slots, before hashing the final members. Borrowed
    // sets and their members need no rebuilding, even for very deep or cyclic graphs.
    private fun resolveMember(value: Any?): Any? {
        val resolved = resolveReplacement(value, copyState)
        return if (owner != null) {
            materializeSlots(resolved, allowSparseLists, materializedSparse)
        } else {
            resolved
        }
    }

    private val visits = IdentityHashMap<Any, SetMemberVisit>()
    private val owner = copyState?.mergedSetOwner

    // A node is final once visited, so a container in many sets is hashed once.
    private val hashes by lazy(LazyThreadSafetyMode.NONE) { SetContentHashes(copyState?.budget) }

    fun reachesCycle(value: Any?): Boolean = visits[value] == SetMemberVisit.CYCLIC

    private fun children(node: Any): Iterator<Any?>? =
        when (node) {
            // Only detached maps are replacement keys. An edge that needs writeback was
            // copied or created during this decode, even if its parent was made by merging.
            is Map<*, *> -> sequence {
                    for (entry in node.entries) {
                        val original = entry.value
                        val resolved = resolveMember(original)
                        if (resolved !== original) {
                            @Suppress("UNCHECKED_CAST")
                            (entry as MutableMap.MutableEntry<Any?, Any?>).setValue(resolved)
                        }
                        yield(entry.key)
                        yield(resolved)
                    }
                }
                    .iterator()
            is SingleSlotList ->
                if (node.element is Undefined) emptySequence<Any?>().iterator()
                else sequenceOf(resolveMember(node.element)).iterator()
            is SparseList -> sequence {
                    for (index in node.definedIndices()) {
                        yield(resolveMember(node[index]))
                    }
                }
                    .iterator()
            is List<*> -> sequence {
                    val iterator = node.listIterator()
                    while (iterator.hasNext()) {
                        val original = iterator.next()
                        val resolved = resolveMember(original)
                        if (resolved !== original) {
                            @Suppress("UNCHECKED_CAST")
                            (iterator as MutableListIterator<Any?>).set(resolved)
                        }
                        yield(resolved)
                    }
                }
                    .iterator()
            is MergedSet -> {
                if (node.owner === owner) {
                    node.candidates.replaceAll { resolveMember(it) }
                }
                node.mergeCandidates().iterator()
            }
            is Set<*> -> node.iterator()
            else -> null
        }

    /** Walks what [root] holds and tells how many entries that read. */
    fun visit(root: Any?): Int {
        val stack = ArrayDeque<SetMemberFrame>()
        var read = 0

        fun enter(value: Any?) {
            val node = resolveMember(value) ?: return
            if (visits[node] == null) {
                val children = children(node) ?: return
                visits[node] = SetMemberVisit.ACTIVE
                stack.addLast(SetMemberFrame(node, children))
            } else if (visits[node] != SetMemberVisit.ACYCLIC) {
                visits[node] = SetMemberVisit.CYCLIC
                stack.lastOrNull()?.reachesCycle = true
            }
        }

        enter(root)
        while (stack.isNotEmpty()) {
            val frame = stack.last()
            if (frame.children.hasNext()) {
                if (!frame.isMap || frame.countNext) read++
                if (frame.isMap) frame.countNext = !frame.countNext
                enter(frame.children.next())
            } else {
                stack.removeLast()
                val node = frame.node
                if (frame.reachesCycle) {
                    visits[node] = SetMemberVisit.CYCLIC
                    stack.lastOrNull()?.reachesCycle = true
                } else {
                    visits[node] = SetMemberVisit.ACYCLIC
                }
                if (node is MergedSet && node.owner === owner) {
                    node.finalizeMembers(hashes, ::reachesCycle)
                }
            }
        }
        return read
    }
}
