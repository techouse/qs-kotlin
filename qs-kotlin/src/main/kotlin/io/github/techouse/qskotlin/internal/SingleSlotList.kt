package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.Undefined

/**
 * The list a query-string key such as `a[7]=v` stands for: `Undefined` up to [slot], then
 * [element], without allocating the holes. Merging reads only the occupied slot, so decoding many
 * indexed keys stays linear. [Utils.compact] replaces any instance left in a result with a real
 * list.
 */
internal class SingleSlotList(val slot: Int, val element: Any?) :
    AbstractList<Any?>(), RandomAccess {
    override val size: Int
        get() = slot + 1

    override fun get(index: Int): Any? {
        if (index == slot) return element
        if (index < 0 || index > slot) {
            throw IndexOutOfBoundsException("Index: $index, size: $size")
        }
        return Undefined.Instance
    }

    fun materialize(allowSparseLists: Boolean): MutableList<Any?> =
        if (allowSparseLists) MutableList<Any?>(size) { null }.also { it[slot] = element }
        else arrayListOf(element)
}
