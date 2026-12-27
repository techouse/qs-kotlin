package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder

/** A decoder that returns [value] for the token `S` and passes every other token through. */
internal fun returning(value: Any?, base: DecodeOptions = DecodeOptions()): DecodeOptions =
    base.copy(decoder = Decoder { token, _, _ -> if (token == "S") value else token })

/** A plain copy of the maps and lists in [value], to compare a structure with itself later. */
internal fun snapshot(value: Any?): Any? =
    when (value) {
        is Map<*, *> -> value.entries.associate { it.key to snapshot(it.value) }
        is List<*> -> value.map { snapshot(it) }
        is Set<*> -> value.map { snapshot(it) }
        else -> value
    }

internal fun internalTypes(value: Any?): List<String> {
    val found = mutableListOf<String>()
    val pending = ArrayDeque<Any?>()
    pending.add(value)
    while (pending.isNotEmpty()) {
        val node = pending.removeLast() ?: continue
        val name = node.javaClass.name
        if (name.endsWith("SingleSlotList") || name.endsWith("SparseList")) found.add(name)
        if (name.contains("Undefined")) found.add(name)
        when (node) {
            is Map<*, *> -> node.values.forEach { pending.add(it) }
            is Iterable<*> -> node.forEach { pending.add(it) }
        }
    }
    return found
}
