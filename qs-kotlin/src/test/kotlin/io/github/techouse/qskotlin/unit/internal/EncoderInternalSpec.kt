package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.internal.Encoder
import io.github.techouse.qskotlin.models.FunctionFilter
import io.github.techouse.qskotlin.models.IterableFilter
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.util.LinkedList

class EncoderInternalSpec :
    DescribeSpec({
        describe("Encoder.encode internals") {
            it("applies defaults when optional parameters are null") {
                val calls = mutableListOf<String>()
                val data = arrayOf("v1")
                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = null,
                        generateArrayPrefix = null,
                        commaRoundTrip = null,
                        encoder = { value, _, _ ->
                            val text = value?.toString() ?: "<null>"
                            calls += text
                            "enc:$text"
                        },
                        format = Format.RFC3986,
                        formatter = Format.RFC3986.formatter,
                        charset = StandardCharsets.UTF_8,
                        addQueryPrefix = true,
                    )

                result shouldBe listOf("enc:?[0]=enc:v1")
                calls shouldBe listOf("?[0]", "v1")
            }

            it("encodes arrays using indices generator") {
                val data = arrayOf("v0", "v1")
                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "arr",
                        generateArrayPrefix = ListFormat.INDICES.generator,
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                        format = Format.RFC3986,
                        formatter = Format.RFC3986.formatter,
                        charset = StandardCharsets.UTF_8,
                    )

                result shouldBe listOf("arr[0]=v0", "arr[1]=v1")
            }

            it("skips out-of-range array indices exposed by IterableFilter") {
                val result =
                    Encoder.encode(
                        data = arrayOf("only"),
                        undefined = false,
                        prefix = "arr",
                        generateArrayPrefix = ListFormat.INDICES.generator,
                        filter = IterableFilter(listOf(2)),
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                        format = Format.RFC3986,
                        formatter = Format.RFC3986.formatter,
                        charset = StandardCharsets.UTF_8,
                    )

                result shouldBe emptyList<Any?>()
            }

            it("handles unsupported object types by skipping values") {
                val result =
                    Encoder.encode(
                        data = Plain("value"),
                        undefined = false,
                        prefix = "plain",
                        generateArrayPrefix = ListFormat.INDICES.generator,
                        filter = IterableFilter(listOf("prop")),
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                        format = Format.RFC3986,
                        formatter = Format.RFC3986.formatter,
                        charset = StandardCharsets.UTF_8,
                    )

                result.shouldBeInstanceOf<String>()
                result shouldBe "plain=value"
            }

            it("serializes LocalDateTime values with custom serializer") {
                val stamp = LocalDateTime.parse("2024-05-01T10:15:00")
                val result =
                    Encoder.encode(
                        data = stamp,
                        undefined = false,
                        prefix = "ts",
                        serializeDate = { dt -> "X${dt.toLocalDate()}" },
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                        format = Format.RFC3986,
                        formatter = Format.RFC3986.formatter,
                        charset = StandardCharsets.UTF_8,
                    )

                result.shouldBeInstanceOf<String>()
                result shouldBe "ts=X2024-05-01"
            }

            it("uses the default date representation in scalar, comma, and linear-chain encoding") {
                val stamp = LocalDateTime.parse("2024-05-01T10:15:00")
                val value = stamp.toString()
                Encoder.encode(data = stamp, undefined = false, prefix = "ts") shouldBe "ts=$value"
                Encoder.encode(
                    data = listOf(stamp, "plain"),
                    undefined = false,
                    prefix = "ts",
                    generateArrayPrefix = ListFormat.COMMA.generator,
                    encodeValuesOnly = true,
                ) shouldBe listOf("ts=$value,plain")
                Encoder.encode(
                    data = mapOf("nested" to stamp),
                    undefined = false,
                    prefix = "ts",
                ) shouldBe listOf("ts[nested]=$value")
            }

            it("resolves only valid integer filter indices on an iterable snapshot") {
                val input = Iterable { listOf("zero", "one").iterator() }
                Encoder.encode(
                    data = input,
                    undefined = false,
                    prefix = "list",
                    filter = IterableFilter(listOf(-1, "1", 1, 3)),
                ) shouldBe listOf("list[1]=one")
            }

            it("pre-encodes comma lists when encodeValuesOnly is true") {
                val seenValues = mutableListOf<String>()
                val result =
                    Encoder.encode(
                        data = listOf("alpha"),
                        undefined = false,
                        prefix = "tags",
                        generateArrayPrefix = ListFormat.COMMA.generator,
                        encodeValuesOnly = true,
                        encoder = { value, _, _ ->
                            val text = value?.toString() ?: ""
                            seenValues += text
                            "enc:$text"
                        },
                    )

                seenValues shouldBe listOf("alpha")
                result shouldBe listOf("tags[]=enc:alpha")
            }

            it("uses iterable snapshot for non-list COMMA iterables") {
                val data =
                    object : Iterable<String> {
                        override fun iterator(): Iterator<String> = listOf("a", "b").iterator()
                    }

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "tags",
                        generateArrayPrefix = ListFormat.COMMA.generator,
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                        formatter = { value -> value },
                    )

                result shouldBe listOf("tags=a,b")
            }

            it("handles nullable COMMA items when encodeValuesOnly pre-encodes list values") {
                val seenValues = mutableListOf<String>()
                val data =
                    object : Iterable<String?> {
                        override fun iterator(): Iterator<String?> = listOf("a", null).iterator()
                    }

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "tags",
                        generateArrayPrefix = ListFormat.COMMA.generator,
                        encodeValuesOnly = true,
                        encoder = { value, _, _ ->
                            value?.toString()?.also { seenValues += it }?.let { "enc:$it" } ?: ""
                        },
                        formatter = { value -> value },
                    )

                seenValues shouldBe listOf("a")
                result shouldBe listOf("tags=enc:a,")
            }

            it("coerces binary values inside COMMA joins without custom encoder") {
                val result =
                    Encoder.encode(
                        data =
                            listOf(
                                "A".toByteArray(StandardCharsets.UTF_8),
                                ByteBuffer.wrap("B".toByteArray(StandardCharsets.UTF_8)),
                                null,
                                "C",
                            ),
                        undefined = false,
                        prefix = "bytes",
                        generateArrayPrefix = ListFormat.COMMA.generator,
                        formatter = { value -> value },
                    )

                result shouldBe listOf("bytes=A,B,,C")
            }

            it("supports custom list prefix generators for iterable children") {
                val customGenerator = { prefix: String, key: String? -> "$prefix<$key>" }

                val result =
                    Encoder.encode(
                        data = listOf("x"),
                        undefined = false,
                        prefix = "arr",
                        generateArrayPrefix = customGenerator,
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                        formatter = { value -> value },
                    )

                result shouldBe listOf("arr<0>=x")
            }

            it("returns empty suffix when allowEmptyLists enabled for empty iterable") {
                val result =
                    Encoder.encode(
                        data = emptyList<Any?>(),
                        undefined = false,
                        prefix = "items",
                        allowEmptyLists = true,
                    )

                result shouldBe "items[]"
            }

            it(
                "returns empty suffix for empty non-collection iterable when allowEmptyLists enabled",
            ) {
                val result =
                    Encoder.encode(
                        data =
                            object : Iterable<String> {
                                override fun iterator(): Iterator<String> =
                                    emptyList<String>().iterator()
                            },
                        undefined = false,
                        prefix = "items",
                        allowEmptyLists = true,
                    )

                result shouldBe "items[]"
            }

            it("uses iterableList size for commaRoundTrip with non-collection iterables") {
                val result =
                    Encoder.encode(
                        data =
                            object : Iterable<String> {
                                override fun iterator(): Iterator<String> =
                                    listOf("solo").iterator()
                            },
                        undefined = false,
                        prefix = "items",
                        generateArrayPrefix = ListFormat.INDICES.generator,
                        commaRoundTrip = true,
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                        formatter = { v -> v },
                    )

                result shouldBe listOf("items[][0]=solo")
            }

            it("uses collection size for commaRoundTrip with an indexed set") {
                Encoder.encode(
                    data = setOf("solo"),
                    undefined = false,
                    prefix = "items",
                    generateArrayPrefix = ListFormat.INDICES.generator,
                    commaRoundTrip = true,
                ) shouldBe listOf("items[][0]=solo")
            }

            it("leaves scalar keys unchanged when commaRoundTrip is enabled") {
                Encoder.encode(
                    data = mapOf("nested" to mapOf("leaf" to "value"), "null" to null),
                    undefined = false,
                    prefix = "items",
                    commaRoundTrip = true,
                    strictNullHandling = true,
                    encodeValuesOnly = true,
                    encoder = { value, _, _ -> "encoded-$value" },
                ) shouldBe listOf("items[nested][leaf]=encoded-value", "items[null]")
            }

            it("preserves a map-shaped filter key that is not a comma value") {
                val key = mapOf("group" to "nested")
                Encoder.encode(
                    data = mapOf(key to "value"),
                    undefined = false,
                    prefix = "items",
                    filter = IterableFilter(listOf(key)),
                ) shouldBe listOf("items[{group=nested}]=value")
            }

            it("skips filter entries on an empty scalar when skipNulls is enabled") {
                Encoder.encode(
                    data = "",
                    undefined = false,
                    prefix = "items",
                    skipNulls = true,
                    filter = IterableFilter(listOf("missing")),
                ) shouldBe emptyList<String>()
            }

            it("stringifies temporal comma lists when no serializer supplied") {
                val instant = Instant.parse("2020-01-01T00:00:00Z")
                val date = LocalDateTime.parse("2020-01-01T00:00:00")

                val result =
                    Encoder.encode(
                        data = listOf(instant, date),
                        undefined = false,
                        prefix = "ts",
                        generateArrayPrefix = ListFormat.COMMA.generator,
                        encoder = { value, _, _ -> value?.toString() ?: "" },
                    )

                result shouldBe listOf("ts=2020-01-01T00:00:00Z,2020-01-01T00:00")
            }

            it("serializes LocalDateTime with default ISO formatting when serializer null") {
                val stamp = LocalDateTime.parse("2024-01-02T03:04:05")

                val result = Encoder.encode(data = stamp, undefined = false, prefix = "ts")

                result shouldBe "ts=2024-01-02T03:04:05"
            }

            it("encodes deep single-key map chains as one fragment list") {
                var chain: Map<String, Any?> = mapOf("leaf" to "x")
                repeat(20) { chain = mapOf("a" to chain) }

                val result =
                    Encoder.encode(
                        data = chain,
                        undefined = false,
                        prefix = "root",
                        formatter = { value -> value },
                    )

                val expected = buildString {
                    append("root")
                    repeat(20) { append("[a]") }
                    append("[leaf]=x")
                }

                result shouldBe listOf(expected)
            }

            it("falls back when linear chain leaf is iterable") {
                val data = mapOf("a" to mapOf("b" to listOf("x", "y")))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[a][b][0]=x", "root[a][b][1]=y")
            }

            it("preserves strictNullHandling in linear chains") {
                val data = mapOf("a" to mapOf("b" to null))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        strictNullHandling = true,
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[a][b]")
            }

            it("serializes LocalDateTime leaf with custom serializer in linear chains") {
                val stamp = LocalDateTime.parse("2024-01-02T03:04:05")
                val data = mapOf("a" to mapOf("b" to stamp))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        serializeDate = { dt -> "X${dt.toLocalDate()}" },
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[a][b]=X2024-01-02")
            }

            it("preserves skipNulls in linear chains") {
                val data = mapOf("a" to mapOf("b" to null))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        skipNulls = true,
                        formatter = { value -> value },
                    )

                result shouldBe emptyList<Any?>()
            }

            it("skipNulls takes precedence over strictNullHandling in linear chains") {
                val data = mapOf("a" to mapOf("b" to null))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        skipNulls = true,
                        strictNullHandling = true,
                        formatter = { value -> value },
                    )

                result shouldBe emptyList<Any?>()
            }

            it("returns empty list for Undefined leaf in linear chains") {
                val data = mapOf("a" to mapOf("b" to Undefined()))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        formatter = { value -> value },
                    )

                result shouldBe emptyList<Any?>()
            }

            it(
                "preserves allowDots + encodeDotInKeys in linear chains without re-encoding separator dots",
            ) {
                val data = mapOf("k.v" to mapOf("n.m" to "x"))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "p%2Eq",
                        allowDots = true,
                        encodeDotInKeys = true,
                        formatter = { value -> value },
                    )

                result shouldBe listOf("p%2Eq.k%2Ev.n%2Em=x")
            }

            it("propagates undefined flag by returning empty mutable list") {
                val result = Encoder.encode(data = null, undefined = true, prefix = "ignored")

                result.shouldBeInstanceOf<MutableList<*>>().isEmpty() shouldBe true
            }

            it("detects cyclic references and throws") {
                val cycle = mutableMapOf<String, Any?>()
                cycle["self"] = cycle

                shouldThrow<IndexOutOfBoundsException> {
                        Encoder.encode(data = cycle, undefined = false, prefix = "self")
                    }
                    .message shouldBe "Cyclic object value"
            }

            it("detects cycles introduced by filter") {
                val root = mutableMapOf<String, Any?>()
                root["a"] = mutableMapOf("b" to "c")

                val filter = FunctionFilter { prefix, value ->
                    if (prefix.contains("a")) root else value
                }

                shouldThrow<IndexOutOfBoundsException> {
                        Encoder.encode(
                            data = root,
                            undefined = false,
                            prefix = "root",
                            filter = filter,
                        )
                    }
                    .message shouldBe "Cyclic object value"
            }

            it("encodes dot in keys when allowDots and encodeDotInKeys enabled") {
                val data = mapOf("a.b" to "v")

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        allowDots = true,
                        encodeDotInKeys = true,
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root.a%2Eb=v")
            }

            it("encodes ByteBuffer leaf via main encode path") {
                val buf = ByteBuffer.wrap("hi".toByteArray(StandardCharsets.UTF_8))

                val result =
                    Encoder.encode(
                        data = buf,
                        undefined = false,
                        prefix = "buf",
                        formatter = { value -> value },
                    )

                result shouldBe "buf=hi"
            }

            it("encodes ByteArray leaf via linear chain path") {
                val data = mapOf("k" to "AB".toByteArray(StandardCharsets.UTF_8))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[k]=AB")
            }

            it("encodes ByteBuffer leaf via linear chain path") {
                val data = mapOf("k" to ByteBuffer.wrap("CD".toByteArray(StandardCharsets.UTF_8)))

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[k]=CD")
            }

            it("compact nulls in comma-separated lists") {
                val result =
                    Encoder.encode(
                        data = listOf("a", null, "b"),
                        undefined = false,
                        prefix = "tags",
                        generateArrayPrefix = ListFormat.COMMA.generator,
                        commaCompactNulls = true,
                        formatter = { value -> value },
                    )

                result shouldBe listOf("tags=a,b")
            }

            it("handles empty comma list producing Undefined value") {
                val result =
                    Encoder.encode(
                        data = listOf<Any?>(),
                        undefined = false,
                        prefix = "tags",
                        generateArrayPrefix = ListFormat.COMMA.generator,
                        formatter = { value -> value },
                    )

                result shouldBe emptyList<Any?>()
            }

            it("sorts keys when sort comparator is provided") {
                val data = mapOf("b" to "2", "a" to "1")

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        sort = { a, b -> a.toString().compareTo(b.toString()) },
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[a]=1", "root[b]=2")
            }

            it("encodes with encodeValuesOnly and custom encoder") {
                val result =
                    Encoder.encode(
                        data = mapOf("k" to "v"),
                        undefined = false,
                        prefix = "root",
                        encodeValuesOnly = true,
                        encoder = { value, _, _ -> "E(${value})" },
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[k]=E(v)")
            }

            it("strictNullHandling with encoder and encodeValuesOnly false") {
                val result =
                    Encoder.encode(
                        data = null,
                        undefined = false,
                        prefix = "key",
                        strictNullHandling = true,
                        encoder = { value, _, _ -> "E(${value})" },
                        encodeValuesOnly = false,
                        formatter = { value -> value },
                    )

                result shouldBe "E(key)"
            }

            it("linear chain strictNullHandling with encoder and encodeValuesOnly") {
                val data = mapOf("a" to null as Any?)

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        strictNullHandling = true,
                        encodeValuesOnly = true,
                        encoder = { value, _, _ -> "E(${value})" },
                        formatter = { value -> value },
                    )

                result shouldBe listOf("root[a]")
            }

            it("linear chain with encoder and not encodeValuesOnly") {
                val data = mapOf("a" to "v")

                val result =
                    Encoder.encode(
                        data = data,
                        undefined = false,
                        prefix = "root",
                        encoder = { value, _, _ -> "E(${value})" },
                        encodeValuesOnly = false,
                        formatter = { value -> value },
                    )

                result shouldBe listOf("E(root[a])=E(v)")
            }

            it("sorted LinkedList snapshot handles all inert element types and ISO-8859-1") {
                val list =
                    LinkedList<Any?>(
                        listOf(
                            null,
                            "s",
                            true,
                            1.toByte(),
                            2.toShort(),
                            3,
                            4L,
                            1.5f,
                            2.5,
                            'c',
                            byteArrayOf(65),
                            Instant.EPOCH,
                            LocalDateTime.of(2020, 1, 1, 0, 0),
                            Undefined(),
                        ),
                    )
                val encoded =
                    io.github.techouse.qskotlin.encode(
                        mapOf("a" to list),
                        io.github.techouse.qskotlin.models.EncodeOptions(
                            sort = { a, b -> a.toString().compareTo(b.toString()) },
                            charset = StandardCharsets.ISO_8859_1,
                        ),
                    )
                encoded.contains("a%5B0%5D=") shouldBe true
                encoded.contains("a%5B1%5D=s") shouldBe true
            }

            it(
                "sorted LinkedList respects non-default callbacks and charsets without stale snapshot",
            ) {
                val small = LinkedList<Any?>(listOf("a", "b"))
                val sort: (Any?, Any?) -> Int = { a, b -> a.toString().compareTo(b.toString()) }
                val withFilter =
                    io.github.techouse.qskotlin.encode(
                        mapOf("a" to small),
                        io.github.techouse.qskotlin.models.EncodeOptions(
                            sort = sort,
                            filter = FunctionFilter { _, v -> v },
                        ),
                    )
                withFilter shouldBe "a%5B0%5D=a&a%5B1%5D=b"

                val withDate =
                    io.github.techouse.qskotlin.encode(
                        mapOf(
                            "a" to
                                LinkedList<Any?>(listOf(LocalDateTime.of(2020, 1, 1, 0, 0), "b")),
                        ),
                        io.github.techouse.qskotlin.models.EncodeOptions(
                            sort = sort,
                            dateSerializer = { "D" },
                        ),
                    )
                withDate shouldBe "a%5B0%5D=D&a%5B1%5D=b"

                val withEncoder =
                    io.github.techouse.qskotlin.encode(
                        mapOf("a" to small),
                        io.github.techouse.qskotlin.models.EncodeOptions(
                            sort = sort,
                            encoder = { v, _, _ -> "E($v)" },
                        ),
                    )
                withEncoder shouldBe "E(a[0])=E(a)&E(a[1])=E(b)"

                val withUtf16 =
                    Encoder.encode(
                        data = small,
                        undefined = false,
                        prefix = "a",
                        sort = sort,
                        charset = StandardCharsets.UTF_16,
                        formatter = { it },
                    )
                withUtf16 shouldBe listOf("a[0]=a", "a[1]=b")

                val large =
                    LinkedList<Any?>((0 until 40).map { if (it == 5) Plain("p") else "v$it" })
                val withLargeNonInert =
                    io.github.techouse.qskotlin.encode(
                        mapOf("a" to large),
                        io.github.techouse.qskotlin.models.EncodeOptions(sort = sort),
                    )
                withLargeNonInert.contains("a%5B5%5D=p") shouldBe true
            }
        }
    })

private class Plain(private val value: String) {
    override fun toString(): String = value
}
