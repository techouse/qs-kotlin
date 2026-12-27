package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDateTime
import java.util.AbstractSequentialList
import java.util.concurrent.CopyOnWriteArrayList

private class ReadOnce(
    elements: List<Any?>,
    private val position: Int,
    private val action: (MutableList<Any?>) -> Unit,
) : AbstractSequentialList<Any?>() {
    private val backing = CopyOnWriteArrayList(elements)
    private var fired = false
    var starts = 0
        private set

    var reads = 0
        private set

    override val size: Int
        get() = backing.size

    override fun listIterator(index: Int): MutableListIterator<Any?> {
        starts++
        val snapshot = backing.listIterator(index)
        return object : MutableListIterator<Any?> by snapshot {
            override fun next(): Any? {
                reads++
                val nextIndex = snapshot.nextIndex()
                val item = snapshot.next()
                if (!fired && nextIndex == position) {
                    fired = true
                    action(backing)
                }
                return item
            }
        }
    }
}

private data class CommaObservation(
    val text: String?,
    val exception: Class<out Throwable>?,
    val dates: List<LocalDateTime>,
    val sameSource: Boolean?,
)

// The Stage B3 slot read, reference comparison, and prefix copy for these flat lists.
private fun prepareWithLiveReads(
    source: List<*>,
    serializeDate: (LocalDateTime) -> String,
): List<*> {
    var copy: MutableList<Any?>? = null
    var index = 0
    while (index < source.size) {
        val value = source[index]
        val prepared = if (value is LocalDateTime) serializeDate(value) else value
        if (copy == null && prepared !== source[index]) {
            copy = ArrayList<Any?>(source.size).apply { addAll(source.subList(0, index)) }
        }
        copy?.add(prepared)
        index++
    }
    return copy ?: source
}

class StageE8498EffectfulListSpec :
    DescribeSpec({
        val date = LocalDateTime.of(2026, 1, 2, 3, 4)
        val earlier = date.minusYears(1)

        describe("effectful sequential reads") {
            val actions: Map<String, (MutableList<Any?>, Int) -> Unit> =
                mapOf(
                    "replace current" to { values, index -> values[index] = date },
                    "replace future" to { values, index -> values[index + 1] = date },
                    "clear" to { values, _ -> values.clear() },
                    "remove first" to { values, _ -> values.removeAt(0) },
                    "append" to { values, _ -> values.add(date) },
                    "prepend" to { values, _ -> values.add(0, date) },
                    "replace first" to { values, _ -> values[0] = date },
                    "clear and refill" to
                        { values, _ ->
                            values.clear()
                            values.addAll(listOf("new", date))
                        },
                )

            for ((name, action) in actions) {
                for (position in 0..1) {
                    it("preserves COMMA live reads when a read at index $position can $name") {
                        val values =
                            if (position == 0) listOf("a", "b") else listOf(earlier, "a", "b")
                        for (wrap in listOf(false, true)) {
                            for (mode in listOf("raw", "default", "capture")) {
                                for (customDate in listOf(false, true)) {
                                    fun observe(reference: Boolean): CommaObservation {
                                        val source =
                                            ReadOnce(values, position) { action(it, position) }
                                        val dates = mutableListOf<LocalDateTime>()
                                        val serializer: ((LocalDateTime) -> String)? =
                                            if (customDate) {
                                                { value ->
                                                    dates.add(value)
                                                    "D${value.year}"
                                                }
                                            } else null
                                        var sameSource: Boolean? = null
                                        val options =
                                            EncodeOptions(
                                                listFormat = ListFormat.COMMA,
                                                encode = mode != "raw",
                                                encodeValuesOnly = true,
                                                dateSerializer = serializer,
                                                encoder =
                                                    if (mode == "capture") {
                                                        { value, _, _ ->
                                                            val list =
                                                                if (wrap)
                                                                    (value as List<*>).single()
                                                                else value
                                                            sameSource = list === source
                                                            value.toString()
                                                        }
                                                    } else null,
                                            )
                                        return try {
                                            val text =
                                                if (reference) {
                                                    val inner =
                                                        prepareWithLiveReads(
                                                            source,
                                                            serializer ?: LocalDateTime::toString,
                                                        )
                                                    if (mode == "capture")
                                                        sameSource = inner === source
                                                    val prepared =
                                                        if (wrap) listOf(inner) else inner
                                                    // Render the prepared text without preparing
                                                    // the list again.
                                                    encode(
                                                        mapOf("k" to listOf(prepared.toString())),
                                                        options.copy(
                                                            encoder = null,
                                                            encode = mode == "default",
                                                        ),
                                                    )
                                                } else {
                                                    val nested =
                                                        if (wrap) arrayListOf(source) else source
                                                    encode(mapOf("k" to listOf(nested)), options)
                                                }
                                            CommaObservation(text, null, dates, sameSource)
                                        } catch (error: IndexOutOfBoundsException) {
                                            CommaObservation(
                                                null,
                                                error.javaClass,
                                                dates,
                                                sameSource,
                                            )
                                        }
                                    }
                                    withClue("wrap=$wrap, mode=$mode, customDate=$customDate") {
                                        observe(false) shouldBe observe(true)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            for (format in listOf(ListFormat.INDICES, ListFormat.BRACKETS, ListFormat.REPEAT)) {
                it("reads live $format slots with and without sorting") {
                    for (sort in
                        listOf<((Any?, Any?) -> Int)?>(
                            null,
                            { a, b -> (a as Int).compareTo(b as Int) },
                        )) {
                        for (clear in listOf(false, true)) {
                            val source =
                                ReadOnce(listOf("a", "b"), 0) {
                                    if (clear) it.clear() else it[1] = "UPDATED"
                                }
                            val options =
                                EncodeOptions(listFormat = format, encode = false, sort = sort)
                            val expected =
                                when (format) {
                                    ListFormat.INDICES ->
                                        if (clear) "k[0]=a" else "k[0]=a&k[1]=UPDATED"
                                    ListFormat.BRACKETS ->
                                        if (clear) "k[]=a" else "k[]=a&k[]=UPDATED"
                                    ListFormat.REPEAT -> if (clear) "k=a" else "k=a&k=UPDATED"
                                    ListFormat.COMMA -> error("unexpected format")
                                }
                            encode(mapOf("k" to source), options) shouldBe expected
                        }
                    }
                }
            }

            for (format in ListFormat.entries) {
                it("propagates the original $format exception after exactly one read") {
                    val marker = ConcurrentModificationException("read failed")
                    val source = ReadOnce(List(200) { "x" }, 0) { throw marker }
                    val input = if (format == ListFormat.COMMA) listOf(source) else source
                    val thrown =
                        shouldThrow<ConcurrentModificationException> {
                            encode(mapOf("k" to input), EncodeOptions(listFormat = format))
                        }
                    (thrown === marker) shouldBe true
                    source.starts shouldBe 1
                    source.reads shouldBe 1
                }
            }
        }
    })
