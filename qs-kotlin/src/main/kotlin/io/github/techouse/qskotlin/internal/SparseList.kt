package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.Undefined
import java.util.TreeMap

/**
 * An indexed list under construction. Keep logical length for append and overflow, but store only
 * occupied positions until the output shape is known. An explicit null occupies a slot. Merging
 * only writes positions or appends. Callers receive a growable ArrayList.
 */
internal class SparseList(
    val origin: MutableList<Any?>? = null,
    val isConflict: Boolean = false,
) : AbstractMutableList<Any?>() {
    private val slots = TreeMap<Int, Any?>()
    override var size: Int = 0
        private set

    val occupied: Int
        get() = slots.size

    fun forEachSlot(action: (Int, Any?) -> Unit) {
        for ((index, value) in slots) action(index, value)
    }

    fun allSlots(predicate: (Any?) -> Boolean): Boolean = slots.values.all(predicate)

    fun definedIndices(): IntArray {
        val out = IntArray(slots.size)
        var i = 0
        for (index in slots.keys) out[i++] = index
        return out
    }

    fun cloneDetached(preserveConflict: Boolean = true): SparseList {
        val copy = SparseList(origin = null, isConflict = preserveConflict && isConflict)
        copy.slots.putAll(slots)
        copy.size = size
        return copy
    }

    fun extendLength(minSize: Int) {
        if (minSize > size) size = minSize
    }

    override fun get(index: Int): Any? {
        if (index !in indices) throw IndexOutOfBoundsException()
        return slots.getOrDefault(index, Undefined.Instance)
    }

    fun write(index: Int, value: Any?) {
        size = maxOf(size, Math.addExact(index, 1))
        if (value is Undefined) slots.remove(index) else slots[index] = value
    }

    override fun set(index: Int, element: Any?): Any? {
        val previous = get(index)
        write(index, element)
        return previous
    }

    override fun add(index: Int, element: Any?) {
        if (index != size) throw UnsupportedOperationException()
        write(index, element)
    }

    override fun removeAt(index: Int): Nothing = throw UnsupportedOperationException()

    fun materialize(allowSparseLists: Boolean): MutableList<Any?> {
        val target = origin
        if (target != null) {
            if (!allowSparseLists) {
                val values = ArrayList(slots.values)
                target.clear()
                target.addAll(values)
            } else {
                val dense = ArrayList<Any?>(size)
                repeat(size) { dense.add(null) }
                forEachSlot { index, value -> dense[index] = value }
                target.clear()
                target.addAll(dense)
            }
            return target
        }
        if (!allowSparseLists) {
            return if (isConflict) Utils.ConflictList().apply { addAll(slots.values) }
            else ArrayList(slots.values)
        }
        val result: MutableList<Any?> = if (isConflict) Utils.ConflictList() else ArrayList(size)
        repeat(size) { result.add(null) }
        forEachSlot { index, value -> result[index] = value }
        return result
    }
}

internal fun List<*>.forEachDefined(action: (Int, Any?) -> Unit) {
    when (this) {
        is SingleSlotList -> if (element !is Undefined) action(slot, element)
        is SparseList -> forEachSlot(action)
        else -> forEachIndexed { i, value -> if (value !is Undefined) action(i, value) }
    }
}
