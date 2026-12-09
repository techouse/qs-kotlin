package io.github.techouse.qskotlin.models

/**
 * A [Map] whose iteration is its [values] view. During structured decoding, qs reads this view from
 * its detached copy, so alias merges are visible to later iterable expansions.
 */
interface IterableValuesMap<K, out V> : Map<K, V>, Iterable<V> {
    override fun iterator(): Iterator<V> = values.iterator()
}
