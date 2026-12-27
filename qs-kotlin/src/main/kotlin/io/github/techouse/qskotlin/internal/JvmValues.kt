package io.github.techouse.qskotlin.internal

// Android before API 26 has no java.nio.file, so resolve by name to avoid a direct API-26 class
// reference.
private val pathClass: Class<*>? =
    try {
        Class.forName("java.nio.file.Path")
    } catch (_: ClassNotFoundException) {
        null
    } catch (_: LinkageError) {
        null
    }

/**
 * Whether [value] is a `java.nio.file.Path`. It iterates over its names, and each name over itself,
 * so it must be written as one value and never be walked.
 */
internal fun isPath(value: Any): Boolean = pathClass?.isInstance(value) == true

/** Whether [value] is an array written item by item. A ByteArray is one value: its text. */
internal fun isItemArray(value: Any?): Boolean =
    value != null && value.javaClass.isArray && value !is ByteArray

/** The items of an array, read like a List. It reads the live array and never writes to it. */
internal class ArrayView private constructor(val array: Any, private val items: List<Any?>) :
    AbstractList<Any?>(), RandomAccess {
    override val size: Int
        get() = items.size

    override fun get(index: Int): Any? = items[index]

    companion object {
        /** A view of [value] if [isItemArray], else null. */
        fun of(value: Any?): ArrayView? {
            if (value == null || !value.javaClass.isArray) return null
            val items: List<Any?> =
                when (value) {
                    is Array<*> -> value.asList()
                    is IntArray -> value.asList()
                    is LongArray -> value.asList()
                    is ShortArray -> value.asList()
                    is FloatArray -> value.asList()
                    is DoubleArray -> value.asList()
                    is BooleanArray -> value.asList()
                    is CharArray -> value.asList()
                    else -> return null
                }
            return ArrayView(value, items)
        }
    }
}
