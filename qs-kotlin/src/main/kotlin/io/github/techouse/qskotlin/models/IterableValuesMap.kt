package io.github.techouse.qskotlin.models

/**
 * A [Map] whose iteration is its [values] view. During structured decoding, qs reads this view from
 * its detached copy. Later expansions see in-place updates and tracked map widenings. If a merge
 * converts the iterable to a numbered map, other aliases keep the original detached values.
 */
interface IterableValuesMap<K, out V> : Map<K, V>, Iterable<V> {
    override fun iterator(): Iterator<V> = values.iterator()
}
