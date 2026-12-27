package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.internal.Encoder
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.lang.ref.WeakReference
import java.time.Instant
import java.time.LocalDateTime
import java.util.AbstractList
import java.util.AbstractSequentialList
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedList
import java.util.RandomAccess
import org.junit.jupiter.api.Assumptions.assumeTrue

private enum class GcOutcome {
    COLLECTED,
    RETAINED,
    GC_UNAVAILABLE,
}

private fun unownedControlReference(): WeakReference<Any> = WeakReference(Any())

private fun awaitCollection(target: WeakReference<*>): GcOutcome {
    if (target.get() == null) return GcOutcome.COLLECTED
    val control = unownedControlReference()
    val deadline = System.nanoTime() + 3_000_000_000L
    var attempts = 0
    while (attempts < 50 && System.nanoTime() < deadline) {
        System.gc()
        attempts++
        if (target.get() == null) return GcOutcome.COLLECTED
        if (attempts >= 5 && control.get() == null) {
            repeat(10) {
                if (target.get() == null) return GcOutcome.COLLECTED
                System.gc()
                Thread.sleep(10)
            }
            return if (target.get() == null) GcOutcome.COLLECTED else GcOutcome.RETAINED
        }
        Thread.sleep(10)
    }
    return when {
        target.get() == null -> GcOutcome.COLLECTED
        control.get() == null -> GcOutcome.RETAINED
        else -> GcOutcome.GC_UNAVAILABLE
    }
}

private fun assertCollectedWhenGcAvailable(outcome: GcOutcome) {
    assumeTrue(
        outcome != GcOutcome.GC_UNAVAILABLE,
        "Explicit GC did not collect an unowned control reference",
    )
    (outcome == GcOutcome.COLLECTED).shouldBeTrue()
}

private fun date(year: Int): LocalDateTime = LocalDateTime.of(year, 1, 1, 0, 0)

/**
 * A list this large takes a preparation past the point where it starts remembering, so the tests
 * that are about that memory put it first. It is never changed.
 */
private val PRIMER: List<Any?> = List(Encoder.REMEMBER_AFTER) { "p" }

/** A clean list large enough to be remembered. */
private fun large(tag: String = "x"): MutableList<Any?> =
    ArrayList<Any?>().apply { repeat(100) { add("$tag$it") } }

/**
 * Encodes `a` as a comma list and writes down what reaches the date serializer and the encoder. A
 * list in [named] shows its name when it arrives as the same instance; a copy shows its elements,
 * with runs of plain strings shortened.
 */
private class Trace(vararg names: Pair<String, Any>) {
    private val named = IdentityHashMap<Any, String>()
    private val log = StringBuilder()

    init {
        named[PRIMER] = "p"
        names.forEach { (name, list) -> named[list] = name }
    }

    fun note(text: String) {
        log.append(text).append(' ')
    }

    fun describe(value: Any?, depth: Int = 0): String {
        if (value !is List<*>) return value.toString()
        named[value]?.let {
            return it
        }
        if (depth > 3) return "[..]"
        val parts = mutableListOf<String>()
        val strings = mutableListOf<String>()
        fun flush() {
            if (strings.size > 2) parts.add("${strings.size} strings") else parts.addAll(strings)
            strings.clear()
        }
        for (item in value.toTypedArray()) {
            // Plain strings, as opposed to the D1, D2, ... a date serializer returns
            if (item is String && !item.startsWith("D")) {
                strings.add(item)
            } else {
                flush()
                parts.add(describe(item, depth + 1))
            }
        }
        flush()
        return parts.joinToString(",", "[", "]")
    }

    fun run(values: Any, serializer: ((LocalDateTime) -> String?)? = null): String {
        var calls = 0
        val dates = serializer?.let { body ->
            { value: LocalDateTime ->
                calls++
                note("date${value.year}")
                body(value) ?: "D$calls"
            }
        }
        val options =
            EncodeOptions(
                listFormat = ListFormat.COMMA,
                encodeValuesOnly = true,
                dateSerializer = dates,
                encoder = { value, _, _ ->
                    note("<${describe(value)}>")
                    "."
                },
            )
        try {
            note(encode(mapOf("a" to values), options))
        } catch (e: RuntimeException) {
            note("threw ${e.javaClass.simpleName}")
        }
        return log.toString().trim()
    }
}

/** Runs [body] on the first date only. */
private fun once(body: () -> Unit): (LocalDateTime) -> String? {
    var done = false
    return {
        if (!done) {
            done = true
            body()
        }
        null
    }
}

private class Calls {
    var size = 0
    var get = 0
    var iterator = 0
    var listIterator = 0
    var onGet: (Int) -> Unit = {}

    override fun toString(): String =
        "size=$size get=$get iterator=$iterator listIterator=$listIterator"
}

private class RandomList(private val backing: List<Any?>, private val calls: Calls) :
    AbstractList<Any?>(), RandomAccess {
    override val size: Int
        get() {
            calls.size++
            return backing.size
        }

    override fun get(index: Int): Any? {
        calls.onGet(++calls.get)
        return backing[index]
    }

    override fun iterator(): MutableIterator<Any?> {
        calls.iterator++
        return super.iterator()
    }
}

private class SequentialList(
    private val backing: MutableList<Any?>,
    private val calls: Calls,
) : AbstractSequentialList<Any?>() {
    override val size: Int
        get() {
            calls.size++
            return backing.size
        }

    override fun listIterator(index: Int): MutableListIterator<Any?> {
        calls.listIterator++
        val inner = backing.listIterator(index)
        return object : MutableListIterator<Any?> by inner {
            override fun next(): Any? {
                calls.onGet(++calls.get)
                return inner.next()
            }
        }
    }
}

private class ArraySubclass(items: List<Any?>, private val calls: Calls) : ArrayList<Any?>(items) {
    override fun get(index: Int): Any? {
        calls.onGet(++calls.get)
        return super.get(index)
    }
}

private class LinkedSubclass(items: List<Any?>, private val calls: Calls) :
    LinkedList<Any?>(items) {
    override fun get(index: Int): Any? {
        calls.onGet(++calls.get)
        return super.get(index)
    }

    override fun listIterator(index: Int): MutableListIterator<Any?> {
        calls.listIterator++
        return super.listIterator(index)
    }
}

/** Lists of the kinds that are not exact built-in classes, each counting its reads. */
private val untrustedKinds: List<Pair<String, (List<Any?>, Calls) -> List<Any?>>> =
    listOf(
        "ArrayList subclass" to { items, calls -> ArraySubclass(items, calls) },
        "LinkedList subclass" to { items, calls -> LinkedSubclass(items, calls) },
        "AbstractList" to { items, calls -> RandomList(items, calls) },
        "AbstractSequentialList" to
            { items, calls ->
                SequentialList(LinkedList(items), calls)
            },
        "unmodifiable list" to
            { items, calls ->
                Collections.unmodifiableList(RandomList(items, calls))
            },
        "synchronized list" to
            { items, calls ->
                Collections.synchronizedList(RandomList(items, calls))
            },
        "sublist" to
            { items, calls ->
                RandomList(items + "tail", calls).subList(0, items.size)
            },
    )

private const val READ_AFTER_SHARING =
    "date2027 date2027 date2027 date2027 date2027 date2027 <p> <s> <s> <[a,s,s,[100 strings,D1]]> <[100 strings,D2]> <[a,[100 strings,D3],[100 strings,D4],[100 strings,D5]]> <[100 strings,D6]> a=.,.,.,.,.,.,."

private const val READ_BEFORE_SHARING =
    "date2027 date2027 date2027 <custom> <p> <[100 strings,D1]> <[100 strings,D2]> <custom> <[100 strings,D3]> a=.,.,.,.,.,."

private const val NESTED = "date2027 <p> <s> <s> <[custom]> <[100 strings,D1]> a=.,.,.,.,."

/** Reads of each kind of list in the two scenarios above. */
private val readCounts =
    mapOf(
        "ArrayList subclass" to
            ("size=0 get=14 iterator=0 listIterator=0" to "size=0 get=8 iterator=0 listIterator=0"),
        "LinkedList subclass" to
            ("size=0 get=14 iterator=0 listIterator=2" to "size=0 get=8 iterator=0 listIterator=0"),
        "AbstractList" to
            ("size=16 get=18 iterator=0 listIterator=0" to
                "size=6 get=8 iterator=0 listIterator=0"),
        "AbstractSequentialList" to
            ("size=14 get=18 iterator=0 listIterator=16" to
                "size=6 get=8 iterator=0 listIterator=8"),
        "unmodifiable list" to
            ("size=16 get=18 iterator=0 listIterator=0" to
                "size=6 get=8 iterator=0 listIterator=0"),
        "synchronized list" to
            ("size=16 get=18 iterator=0 listIterator=0" to
                "size=6 get=8 iterator=0 listIterator=0"),
        "sublist" to
            ("size=3 get=18 iterator=0 listIterator=0" to "size=1 get=8 iterator=0 listIterator=0"),
    )

/** Runs [block] on another thread, so that an exponential walk fails instead of hanging. */
private fun finishes(block: () -> Unit): Boolean {
    var failure: Throwable? = null
    val thread = Thread { runCatching(block).onFailure { failure = it } }
    thread.isDaemon = true
    thread.start()
    thread.join(20_000)
    failure?.let { throw it }
    return !thread.isAlive
}

private fun doubled(depth: Int, wrap: (Any, Any) -> List<Any?>): List<Any?> {
    var list: List<Any?> = listOf("x")
    repeat(depth) { list = wrap(list, list) }
    return list
}

private fun encodeAndDrop(): WeakReference<Any> {
    val shared = large()
    shouldThrow<IllegalStateException> {
        encode(
            mapOf("a" to listOf(PRIMER, shared, shared, shared, date(2026))),
            EncodeOptions(
                listFormat = ListFormat.COMMA,
                dateSerializer = { throw IllegalStateException("boom") },
            ),
        )
    }
    return WeakReference(shared)
}

/**
 * A holder of a list the walk remembers once [PRIMER] is behind it, and a weak reference to that
 * list. The list after it takes over what the walk's own variables still point at.
 */
private fun holding(list: () -> List<Any?>): Pair<MutableList<Any?>, WeakReference<Any>> {
    val remembered = list()
    return mutableListOf<Any?>(remembered, listOf(listOf("y"))) to WeakReference(remembered)
}

/**
 * KT-M13: the comma walk remembers shared lists with nothing to change. Every expected value here
 * is what the walk without that memory produces.
 */
class StageECommaMemoSpec :
    DescribeSpec({
        describe("a date serializer that changes a list already walked") {
            it("appends a date to a sibling") {
                val s = large()
                Trace("s" to s)
                    .run(listOf(PRIMER, s, s, date(2026), s, s), once { s.add(date(2027)) }) pins
                    "date2026 date2027 date2027 <p> <s> <s> <D1> <[100 strings,D2]> <[100 strings,D3]> a=.,.,.,.,.,."
            }

            it("appends a date to a sibling before a nested date") {
                val s = large()
                Trace("s" to s)
                    .run(
                        listOf(PRIMER, s, s, listOf(date(2026)), s),
                        once { s.add(date(2027)) },
                    ) pins "date2026 date2027 <p> <s> <s> <[D1]> <[100 strings,D2]> a=.,.,.,.,."
            }

            it("removes elements from a sibling") {
                val s = large()
                Trace("s" to s)
                    .run(
                        listOf(PRIMER, s, s, date(2026), s),
                        once { s.subList(0, 98).clear() },
                    ) pins "date2026 <p> <s> <s> <D1> <s> a=.,.,.,.,."
            }

            it("replaces a nested list inside a sibling") {
                val inner = large("i")
                val s = large().apply { add(inner) }
                Trace("s" to s, "inner" to inner)
                    .run(
                        listOf(PRIMER, s, s, date(2026), s),
                        once { s[s.lastIndex] = listOf(date(2027)) },
                    ) pins "date2026 date2027 <p> <s> <s> <D1> <[100 strings,[D2]]> a=.,.,.,.,."
            }

            it("introduces a cycle into a sibling") {
                val s = large()
                Trace("s" to s)
                    .run(
                        listOf(PRIMER, s, s, date(2026), s),
                        once { s.add(listOf(s, date(2027))) },
                    ) pins "date2026 date2027 <p> <s> <s> <D1> <[100 strings,[s,D2]]> a=.,.,.,.,."
            }

            it("deepens a sibling") {
                val s = large()
                var deep: Any = date(2027)
                repeat(2_000) { deep = listOf(deep) }
                Trace("s" to s).run(listOf(PRIMER, s, s, date(2026), s), once { s.add(deep) }) pins
                    "date2026 date2027 <p> <s> <s> <D1> <[100 strings,[[[[..]]]]]> a=.,.,.,.,."
            }

            it("adds a second date to a deeply shared sibling") {
                val s = large()
                val pair = listOf(s, s)
                Trace("s" to s, "pair" to pair)
                    .run(
                        listOf(PRIMER, pair, pair, date(2026), pair),
                        once { s.add(date(2027)) },
                    ) pins
                    "date2026 date2027 date2027 <p> <pair> <pair> <D1> <[[100 strings,D2],[100 strings,D3]]> a=.,.,.,.,."
            }

            val remembered =
                listOf<Pair<String, () -> List<Any?>>>(
                    "of plain values" to { large() },
                    "of lists" to { MutableList<Any?>(100) { listOf("y") } },
                )
            for ((kind, list) in remembered) {
                it("releases a remembered list $kind before it is called") {
                    val (holder, dropped) = holding(list)
                    var outcome = GcOutcome.RETAINED
                    encode(
                        mapOf("a" to listOf(PRIMER, holder, date(2026))),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            dateSerializer = {
                                holder.removeAt(0)
                                outcome = awaitCollection(dropped)
                                "D"
                            },
                        ),
                    )
                    assertCollectedWhenGcAvailable(outcome)
                }
            }

            val edits =
                listOf<Triple<String, (MutableList<Any?>) -> Unit, String>>(
                    Triple("replaces the tail", { it[2] = "new" }, "[T1, T2, new]"),
                    Triple("appends a string", { it.add("more") }, "[T1, T2, tail, more]"),
                    Triple("removes the last item", { it.removeAt(2) }, "[T1, T2]"),
                    Triple("appends a date", { it.add(date(3)) }, "[T1, T2, tail, T3]"),
                    Triple("inserts at the head", { it.add(0, "head") }, "[T1, T2, T2, tail]"),
                )
            val kinds =
                listOf<Pair<String, (List<Any?>) -> MutableList<Any?>>>(
                    "ArrayList" to { ArrayList(it) },
                    "LinkedList" to { LinkedList(it) },
                )
            for ((kind, make) in kinds) {
                for ((name, edit, expected) in edits) {
                    it("$name of the $kind being prepared, after a date was replaced") {
                        val list = make(listOf(date(1), date(2), "tail"))
                        var calls = 0
                        encode(
                            mapOf("a" to listOf("p", list)),
                            EncodeOptions(
                                listFormat = ListFormat.COMMA,
                                encodeValuesOnly = true,
                                encoder = { value, _, _ -> value.toString() },
                                dateSerializer = { value ->
                                    if (++calls == 2) edit(list)
                                    "T${value.year}"
                                },
                            ),
                        ) shouldBe "a=p,$expected"
                    }
                }
            }

            it("changes an active ancestor") {
                val s = large()
                val parent = ArrayList<Any?>()
                parent.addAll(listOf(PRIMER, s, s, date(2026), s))
                Trace("s" to s, "parent" to parent)
                    .run(
                        listOf(parent),
                        once {
                            parent[0] = "changed"
                            parent.add(s)
                            parent.add(date(2027))
                        },
                    ) pins "date2026 date2027 <[changed,s,s,D1,s,s,D2]> a=."
            }

            it("changes the outer comma list") {
                val s = large()
                val outer = mutableListOf<Any?>(PRIMER, s, s, date(2026), s)
                Trace("s" to s).run(outer, once { outer.add("late") }) pins
                    "date2026 threw ConcurrentModificationException"
            }

            it("throws, and leaves nothing behind") {
                val s = large()
                val boom = IllegalStateException("boom")
                val values = listOf(PRIMER, s, s, s, listOf(s, date(2026)), s)
                val options =
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        dateSerializer = { throw boom },
                    )

                shouldThrow<IllegalStateException> { encode(mapOf("a" to values), options) }
                    .shouldBeSameInstanceAs(boom)

                s.add(date(2027))
                Trace("s" to s).run(listOf(PRIMER, s, s), { null }) pins
                    "date2027 date2027 <p> <[100 strings,D1]> <[100 strings,D2]> a=.,.,."

                val dropped = encodeAndDrop()
                assertCollectedWhenGcAvailable(awaitCollection(dropped))
            }

            it("encodes the same lists again from inside the call") {
                val s = large()
                val inner = mutableListOf<String>()
                Trace("s" to s)
                    .run(
                        listOf(PRIMER, s, s, date(2026), s),
                        once {
                            inner.add(Trace("s" to s).run(listOf(PRIMER, s, s, s)))
                            s.add(date(2027))
                            inner.add(Trace("s" to s).run(listOf(PRIMER, s, s, s), { null }))
                        },
                    ) pins "date2026 date2027 <p> <s> <s> <D1> <[100 strings,D2]> a=.,.,.,.,."
                inner.joinToString(" | ") pins
                    "<p> <s> <s> <s> a=.,.,.,. | date2027 date2027 date2027 <p> <[100 strings,D1]> <[100 strings,D2]> <[100 strings,D3]> a=.,.,.,."
            }
        }

        describe("lists that are not exact built-in classes") {
            for ((kind, make) in untrustedKinds) {
                it("are read in the same way: $kind") {
                    val s = large()
                    val calls = Calls()
                    val custom = make(listOf("a", s, s, s), calls)
                    val trace = Trace("s" to s, "custom" to custom)
                    // The second pass over the custom list changes a list walked before it.
                    calls.onGet = { if (it == 6) s.add(date(2027)) }
                    trace.run(listOf(PRIMER, s, s, custom, s, custom, s), { null }) pins
                        READ_AFTER_SHARING
                    calls.toString() pins readCounts.getValue(kind).first
                }

                it("stay untrusted when met before any list is shared: $kind") {
                    val s = large()
                    val calls = Calls()
                    val custom = make(listOf("a", "b"), calls)
                    val trace = Trace("s" to s, "custom" to custom)
                    calls.onGet = { if (it == 3) s.add(date(2027)) }
                    trace.run(listOf(custom, PRIMER, s, s, custom, s), { null }) pins
                        READ_BEFORE_SHARING
                    calls.toString() pins readCounts.getValue(kind).second
                }

                it("make a list already walked be read again when met inside a list: $kind") {
                    val s = large()
                    val calls = Calls()
                    val custom = make(listOf("a", "b"), calls)
                    calls.onGet = { if (it == 1) s.add(date(2027)) }
                    Trace("s" to s, "custom" to custom)
                        .run(listOf(PRIMER, s, s, listOf(custom), s), { null }) pins NESTED
                }
            }

            it("are not trusted as the outer comma list") {
                val s = large()
                val calls = Calls()
                calls.onGet = { if (it == 3) s.add(date(2027)) }
                Trace("s" to s).run(RandomList(listOf(PRIMER, s, s, s, s), calls), { null }) pins
                    "date2027 date2027 date2027 <p> <s> <[100 strings,D1]> <[100 strings,D2]> <[100 strings,D3]> a=.,.,.,.,."
                calls.toString() pins "size=7 get=5 iterator=1 listIterator=0"
            }

            it("trusts only the JDK's own immutable list classes") {
                Encoder.isJdkImmutableList(java.util.List.of<Any>(1).javaClass).shouldBeTrue()
                Encoder.isJdkImmutableList(java.util.List.of<Any>(1, 2, 3).javaClass).shouldBeTrue()
                // What Android's D8 makes of List.of on old releases
                Encoder.isJdkImmutableList(
                        Collections.unmodifiableList(ArrayList<Any>()).javaClass,
                    )
                    .shouldBeFalse()
            }
        }

        describe("cycles, identity and speed") {
            it("does not remember a list whose walk met a cycle") {
                val y = ArrayList<Any?>()
                val x = ArrayList<Any?>()
                x.add(y)
                x.add(Instant.EPOCH)
                y.add(x)
                y.addAll(large())
                Trace("x" to x, "y" to y).run(listOf(PRIMER, x, x, y, y)) pins
                    "<p> <[y,1970-01-01T00:00:00Z]> <[y,1970-01-01T00:00:00Z]> <[[y,1970-01-01T00:00:00Z],100 strings]> <[[y,1970-01-01T00:00:00Z],100 strings]> a=.,.,.,.,."
            }

            it("does not remember a list that was partly walked when the memory started") {
                // The back reference is met before the memory starts, further down the same list.
                val y = ArrayList<Any?>()
                val x = ArrayList<Any?>()
                x.add(y)
                x.add(Instant.EPOCH)
                y.add(x)
                y.add(PRIMER)
                y.addAll(large())
                Trace("x" to x, "y" to y).run(listOf(x, y, y)) pins
                    "<[y,1970-01-01T00:00:00Z]> <[[y,1970-01-01T00:00:00Z],p,100 strings]> <[[y,1970-01-01T00:00:00Z],p,100 strings]> a=.,.,."
            }

            it("leaves an active list as itself") {
                val s = large()
                val x = ArrayList<Any?>()
                x.addAll(listOf(s, s, x, s))
                Trace("x" to x, "s" to s).run(listOf(PRIMER, x, x, listOf(s, x))) pins
                    "<p> <x> <x> <[s,x]> a=.,.,.,."
            }

            it("still leaves an active list as itself after a date serializer has run") {
                val x = mutableListOf<Any?>(date(1))
                x.add(x)
                Trace("x" to x).run(listOf(PRIMER, x), { null }) pins "date1 <p> <[D1,x]> a=.,."
            }

            it("keeps every unchanged instance and copies changed lists at every occurrence") {
                val clean = large()
                val dirty = large().apply { add(Instant.EPOCH) }
                val received = mutableListOf<Any>()
                encode(
                    mapOf("a" to listOf(PRIMER, clean, clean, dirty, clean, dirty, dirty)),
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        encoder = { value, _, _ ->
                            received.add(value!!)
                            "."
                        },
                    ),
                )

                listOf(1, 2, 4).forEach { received[it].shouldBeSameInstanceAs(clean) }
                val copies = listOf(received[3], received[5], received[6])
                Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
                    .apply { addAll(copies) }
                    .size shouldBe 3
                copies.forEach { (it === dirty).shouldBeFalse() }
            }

            it("keeps the memory off once a date serializer has run") {
                val s = large()
                Trace("s" to s).run(listOf(listOf(date(2026), PRIMER, s, s)), { null }) pins
                    "date2026 <[D1,p,s,s]> a=."
            }

            it("keeps the memory off once a custom list has been read") {
                val s = large()
                val calls = Calls()
                val custom = RandomList(listOf("a", s), calls)
                Trace("s" to s, "custom" to custom).run(listOf(listOf(custom, PRIMER, s, s))) pins
                    "<[custom,p,s,s]> a=."
                calls.toString() pins "size=3 get=4 iterator=0 listIterator=0"
            }

            it("renders the same when the memory starts partway through a list") {
                val s = large()
                val dated = listOf(Instant.EPOCH, s)
                Trace("s" to s)
                    .run(listOf(listOf(dated, s, PRIMER, s, dated), s, listOf(PRIMER, s))) pins
                    "<[[1970-01-01T00:00:00Z,s],s,p,s,[1970-01-01T00:00:00Z,s]]> <s> <[p,s]> a=.,.,."
            }

            val constant =
                EncodeOptions(
                    listFormat = ListFormat.COMMA,
                    encodeValuesOnly = true,
                    encoder = { _, _, _ -> "." },
                )
            val wrappers: List<Pair<String, (Any, Any) -> List<Any?>>> =
                listOf(
                    "ArrayList" to { a, b -> arrayListOf(a, b) },
                    "LinkedList" to { a, b -> LinkedList<Any?>(listOf(a, b)) },
                    "Arrays.asList" to { a, b -> listOf(a, b) },
                    "singletonList" to { a, b -> listOf(listOf(a, b)) },
                    "List.of" to { a, b -> java.util.List.of(a, b) },
                )
            for ((kind, wrap) in wrappers) {
                it("walks a shared list once per distinct list: $kind") {
                    val deep = doubled(40, wrap)
                    finishes {
                        encode(mapOf("a" to listOf(deep)), constant) shouldBe "a=."
                        encode(mapOf("a" to listOf(deep, deep)), constant) shouldBe "a=.,."
                    }
                        .shouldBeTrue()
                }
            }

            it("still reaches a shared list below a date") {
                val deep = doubled(40) { a, b -> listOf(a, b) }
                finishes {
                    encode(
                        mapOf("a" to listOf(listOf(Instant.EPOCH, deep), deep)),
                        constant,
                    ) shouldBe "a=.,."
                }
                    .shouldBeTrue()
            }

            it("does not remember a list that was open when a custom list was read") {
                val calls = Calls()
                val custom = RandomList(listOf("a", "b"), calls)
                // Large enough to be remembered, and unchanged when it is finished.
                val open = large().apply { add(custom) }
                // The second pass over the custom list changes the list finished before it.
                calls.onGet = { if (it == 5) open.add(date(2027)) }
                Trace("open" to open, "custom" to custom)
                    .run(listOf(PRIMER, listOf(open), custom, open), { null }) pins
                    "date2027 <p> <[open]> <custom> <[100 strings,custom,D1]> a=.,.,.,."
            }

            it("still reaches a shared list below a date that no serializer sees") {
                val deep = doubled(40) { a, b -> listOf(a, b) }
                finishes {
                    encode(mapOf("a" to listOf(date(2026), deep)), constant) shouldBe "a=.,."
                }
                    .shouldBeTrue()
            }

            it("walks a shared list once when it also holds empty and longer immutable lists") {
                val deep =
                    doubled(40) { a, b ->
                        java.util.List.of(
                            a,
                            b,
                            emptyList<Any?>(),
                            Collections.emptyList<Any?>(),
                            java.util.List.of<Any>(),
                        )
                    }
                finishes { encode(mapOf("a" to listOf(deep)), constant) shouldBe "a=." }
                    .shouldBeTrue()
            }

            it("does not walk a long list again at each place in the outer list") {
                val long = MutableList<Any?>(200_000) { "p" }.apply { add(0, listOf(listOf("x"))) }
                val outer = MutableList<Any?>(200_000) { long }
                finishes { encode(mapOf("a" to outer), constant).length shouldBe 400_001 }
                    .shouldBeTrue()
            }

            it("does not read a long plain list again at each reference to it") {
                val plain = MutableList<Any?>(500_000) { "p" }
                val references = MutableList<Any?>(500_000) { plain }
                finishes {
                    encode(mapOf("a" to listOf(references)), constant) shouldBe "a=."
                }
                    .shouldBeTrue()
            }

            it("does not read a long list again at each reference to itself") {
                val cyclic = MutableList<Any?>(500_000) { "p" }
                repeat(500_000) { cyclic.add(cyclic) }
                finishes { encode(mapOf("a" to listOf(cyclic)), constant) shouldBe "a=." }
                    .shouldBeTrue()
            }
        }
    })

private infix fun String.pins(expected: String) {
    this shouldBe expected
}
