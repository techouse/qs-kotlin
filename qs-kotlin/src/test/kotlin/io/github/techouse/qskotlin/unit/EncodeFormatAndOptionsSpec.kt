package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.fixtures.DummyEnum
import io.github.techouse.qskotlin.fixtures.data.EmptyTestCases
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.*
import io.kotest.assertions.throwables.shouldNotThrow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.*

class EncodeFormatAndOptionsSpec :
    DescribeSpec({
        describe("encode options and formats") {
            describe("encodes an empty list in different listFormat") {
                it("default parameters") {
                    encode(
                        mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                        EncodeOptions(encode = false),
                    ) shouldBe "b[0]=&c=c"
                }

                describe("listFormat default") {
                    it("uses different list formats") {
                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                        ) shouldBe "b[0]=&c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(encode = false, listFormat = ListFormat.BRACKETS),
                        ) shouldBe "b[]=&c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(encode = false, listFormat = ListFormat.REPEAT),
                        ) shouldBe "b=&c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(encode = false, listFormat = ListFormat.COMMA),
                        ) shouldBe "b=&c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.COMMA,
                                commaRoundTrip = true,
                            ),
                        ) shouldBe "b[]=&c=c"
                    }
                }

                describe("with strictNullHandling") {
                    it("handles null values strictly") {
                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.BRACKETS,
                                strictNullHandling = true,
                            ),
                        ) shouldBe "b[]&c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.REPEAT,
                                strictNullHandling = true,
                            ),
                        ) shouldBe "b&c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.COMMA,
                                strictNullHandling = true,
                            ),
                        ) shouldBe "b&c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.COMMA,
                                strictNullHandling = true,
                                commaRoundTrip = true,
                            ),
                        ) shouldBe "b[]&c=c"
                    }
                }

                describe("with skipNulls") {
                    it("skips null values") {
                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.INDICES,
                                skipNulls = true,
                            ),
                        ) shouldBe "c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.BRACKETS,
                                skipNulls = true,
                            ),
                        ) shouldBe "c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.REPEAT,
                                skipNulls = true,
                            ),
                        ) shouldBe "c=c"

                        encode(
                            mapOf("a" to emptyList<Any?>(), "b" to listOf(null), "c" to "c"),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.COMMA,
                                skipNulls = true,
                            ),
                        ) shouldBe "c=c"
                    }
                }
            }

            it("encodes a null map") {
                val obj = mutableMapOf<String, Any?>()
                obj["a"] = "b"
                encode(obj) shouldBe "a=b"
            }

            it("returns an empty string for invalid input") {
                encode(null) shouldBe ""
                encode(false) shouldBe ""
                encode("") shouldBe ""
            }

            it("encodes a map with a null map as a child") {
                val obj = mutableMapOf<String, Any?>("a" to mutableMapOf<String, Any?>())

                @Suppress("UNCHECKED_CAST") (obj["a"] as? MutableMap<String, Any?>)?.set("b", "c")

                encode(obj) shouldBe "a%5Bb%5D=c"
            }

            it("url encodes values") { encode(mapOf("a" to "b c")) shouldBe "a=b%20c" }

            it("encodes a date") {
                val now = LocalDateTime.now()
                val str = "a=${Utils.encode(now.toString())}"
                encode(mapOf("a" to now)) shouldBe str
            }

            it("encodes the weird map from qs") {
                encode(mapOf("my weird field" to "~q1!2\"'w\$5&7/z8)?")) shouldBe
                    "my%20weird%20field=~q1%212%22%27w%245%267%2Fz8%29%3F"
            }

            it("encodes boolean values") {
                encode(mapOf("a" to true)) shouldBe "a=true"

                encode(mapOf("a" to mapOf("b" to true))) shouldBe "a%5Bb%5D=true"

                encode(mapOf("b" to false)) shouldBe "b=false"

                encode(mapOf("b" to mapOf("c" to false))) shouldBe "b%5Bc%5D=false"
            }

            it("encodes buffer values") {
                encode(mapOf("a" to "test".toByteArray())) shouldBe "a=test"

                encode(mapOf("a" to mapOf("b" to "test".toByteArray()))) shouldBe "a%5Bb%5D=test"
            }

            it("encodes a map using an alternative delimiter") {
                encode(
                    mapOf("a" to "b", "c" to "d"),
                    EncodeOptions(delimiter = Delimiter.SEMICOLON),
                ) shouldBe "a=b;c=d"
            }

            it("does not crash when parsing circular references") {
                val a = mutableMapOf<String, Any?>()
                a["b"] = a

                shouldThrow<IndexOutOfBoundsException> {
                    encode(mapOf("foo[bar]" to "baz", "foo[baz]" to a))
                }

                val circular = mutableMapOf<String, Any?>("a" to "value")
                circular["a"] = circular
                shouldThrow<IndexOutOfBoundsException> { encode(circular) }

                val arr = listOf("a")
                shouldNotThrow<Exception> { encode(mapOf("x" to arr, "y" to arr)) }
            }

            it("non-circular duplicated references can still work") {
                val hourOfDay = mapOf("function" to "hour_of_day")

                val p1 = mapOf("function" to "gte", "arguments" to listOf(hourOfDay, 0))

                val p2 = mapOf("function" to "lte", "arguments" to listOf(hourOfDay, 23))

                encode(
                    mapOf("filters" to mapOf("\$and" to listOf(p1, p2))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe
                    "filters[\$and][0][function]=gte&filters[\$and][0][arguments][0][function]=hour_of_day&filters[\$and][0][arguments][1]=0&filters[\$and][1][function]=lte&filters[\$and][1][arguments][0][function]=hour_of_day&filters[\$and][1][arguments][1]=23"

                encode(
                    mapOf("filters" to mapOf("\$and" to listOf(p1, p2))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe
                    "filters[\$and][][function]=gte&filters[\$and][][arguments][][function]=hour_of_day&filters[\$and][][arguments][]=0&filters[\$and][][function]=lte&filters[\$and][][arguments][][function]=hour_of_day&filters[\$and][][arguments][]=23"

                encode(
                    mapOf("filters" to mapOf("\$and" to listOf(p1, p2))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.REPEAT),
                ) shouldBe
                    "filters[\$and][function]=gte&filters[\$and][arguments][function]=hour_of_day&filters[\$and][arguments]=0&filters[\$and][function]=lte&filters[\$and][arguments][function]=hour_of_day&filters[\$and][arguments]=23"
            }

            it("selects properties when filter = IterableFilter") {
                encode(
                    mapOf("a" to "b"),
                    EncodeOptions(filter = IterableFilter(listOf("a"))),
                ) shouldBe "a=b"

                encode(
                    mapOf("a" to 1),
                    EncodeOptions(filter = IterableFilter(emptyList<String>())),
                ) shouldBe ""

                encode(
                    mapOf("a" to mapOf("b" to listOf(1, 2, 3, 4), "c" to "d"), "c" to "f"),
                    EncodeOptions(
                        filter = IterableFilter(listOf("a", "b", 0, 2)),
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a%5Bb%5D%5B0%5D=1&a%5Bb%5D%5B2%5D=3"

                encode(
                    mapOf("a" to mapOf("b" to listOf(1, 2, 3, 4), "c" to "d"), "c" to "f"),
                    EncodeOptions(
                        filter = IterableFilter(listOf("a", "b", 0, 2)),
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a%5Bb%5D%5B%5D=1&a%5Bb%5D%5B%5D=3"

                encode(
                    mapOf("a" to mapOf("b" to listOf(1, 2, 3, 4), "c" to "d"), "c" to "f"),
                    EncodeOptions(filter = IterableFilter(listOf("a", "b", 0, 2))),
                ) shouldBe "a%5Bb%5D%5B0%5D=1&a%5Bb%5D%5B2%5D=3"
            }

            it("supports custom representations when filter = FunctionFilter") {
                var calls = 0
                val obj =
                    mapOf(
                        "a" to "b",
                        "c" to "d",
                        "e" to mapOf("f" to LocalDateTime.of(2009, 11, 10, 23, 0, 0)),
                    )

                val filterFunc = FunctionFilter { prefix, value ->
                    calls += 1
                    when {
                        calls == 1 -> {
                            prefix shouldBe ""
                            value shouldBe obj
                            value
                        }

                        prefix == "c" -> {
                            value shouldBe "d"
                            null
                        }

                        value is LocalDateTime -> {
                            prefix shouldBe "e[f]"
                            value.atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
                        }

                        else -> value
                    }
                }

                encode(obj, EncodeOptions(filter = filterFunc)) shouldBe
                    "a=b&c=&e%5Bf%5D=1257894000000"
                calls shouldBe 5
            }

            it("applies dateSerializer when filter = FunctionFilter") {
                val dt = LocalDateTime.of(2020, 1, 2, 3, 4, 5)
                val filter = FunctionFilter { _, value -> value }
                val serializeDate: DateSerializer = { d ->
                    d.toEpochSecond(ZoneOffset.UTC).toString()
                }
                val out =
                    encode(
                        mapOf("a" to dt),
                        EncodeOptions(
                            filter = filter,
                            dateSerializer = serializeDate,
                            encode = false,
                        ),
                    )
                out shouldBe "a=${serializeDate(dt)}"
            }

            it("applies dateSerializer to COMMA lists when filter = FunctionFilter") {
                val dt = LocalDateTime.of(2020, 1, 2, 3, 4, 5)
                val filter = FunctionFilter { _, value -> value }
                val serializeDate: DateSerializer = { d ->
                    d.toEpochSecond(ZoneOffset.UTC).toString()
                }
                val serialized = serializeDate(dt)
                val out =
                    encode(
                        mapOf("d" to listOf(dt, dt)),
                        EncodeOptions(
                            filter = filter,
                            dateSerializer = serializeDate,
                            listFormat = ListFormat.COMMA,
                            encode = false,
                        ),
                    )
                out shouldBe "d=${serialized},${serialized}"
            }

            it("can disable uri encoding") {
                encode(mapOf("a" to "b"), EncodeOptions(encode = false)) shouldBe "a=b"

                encode(mapOf("a" to mapOf("b" to "c")), EncodeOptions(encode = false)) shouldBe
                    "a[b]=c"

                encode(
                    mapOf("a" to "b", "c" to null),
                    EncodeOptions(encode = false, strictNullHandling = true),
                ) shouldBe "a=b&c"
            }

            it("encode=false stringifies byte arrays and buffers") {
                encode(mapOf("a" to "hi".toByteArray()), EncodeOptions(encode = false)) shouldBe
                    "a=hi"

                val buf = ByteBuffer.wrap("hi".toByteArray())
                encode(mapOf("a" to buf), EncodeOptions(encode = false)) shouldBe "a=hi"
            }

            it("can sort the keys") {
                val sort: Sorter = { a, b -> a.toString().compareTo(b.toString()) }

                encode(
                    mapOf("a" to "c", "z" to "y", "b" to "f"),
                    EncodeOptions(sort = sort),
                ) shouldBe "a=c&b=f&z=y"

                encode(
                    mapOf("a" to "c", "z" to mapOf("j" to "a", "i" to "b"), "b" to "f"),
                    EncodeOptions(sort = sort),
                ) shouldBe "a=c&b=f&z%5Bi%5D=b&z%5Bj%5D=a"
            }

            it("can sort the keys at depth 3 or more too") {
                val sort: Sorter = { a, b -> a.toString().compareTo(b.toString()) }

                encode(
                    mapOf(
                        "a" to "a",
                        "z" to
                            mapOf(
                                "zj" to mapOf("zjb" to "zjb", "zja" to "zja"),
                                "zi" to mapOf("zib" to "zib", "zia" to "zia"),
                            ),
                        "b" to "b",
                    ),
                    EncodeOptions(sort = sort, encode = false),
                ) shouldBe "a=a&b=b&z[zi][zia]=zia&z[zi][zib]=zib&z[zj][zja]=zja&z[zj][zjb]=zjb"

                encode(
                    mapOf(
                        "a" to "a",
                        "z" to
                            mapOf(
                                "zj" to mapOf("zjb" to "zjb", "zja" to "zja"),
                                "zi" to mapOf("zib" to "zib", "zia" to "zia"),
                            ),
                        "b" to "b",
                    ),
                    EncodeOptions(sort = null, encode = false),
                ) shouldBe "a=a&z[zj][zjb]=zjb&z[zj][zja]=zja&z[zi][zib]=zib&z[zi][zia]=zia&b=b"
            }

            it("can encode with custom encoding") {
                val encode: ValueEncoder = { str, _, _ ->
                    val strValue = str?.toString()
                    if (!strValue.isNullOrEmpty()) {
                        val charset = Charset.forName("Shift_JIS")
                        val bytes = strValue.toByteArray(charset)
                        val result = bytes.map { "%${(it.toInt() and 0xFF).toString(16)}" }
                        result.joinToString("")
                    } else {
                        ""
                    }
                }

                encode(mapOf("県" to "大阪府", "" to ""), EncodeOptions(encoder = encode)) shouldBe
                    "%8c%a7=%91%e5%8d%e3%95%7b&="
            }

            it("receives the default encoder as a second argument") {
                val obj = mapOf("a" to 1, "b" to LocalDateTime.now(), "c" to true, "d" to listOf(1))

                val encode: ValueEncoder = { str, _, _ ->
                    // Verify that str is one of the expected types
                    when (str) {
                        is String,
                        is Int,
                        is Boolean -> ""
                        else -> throw AssertionError("Unexpected type: ${str?.javaClass}")
                    }
                }

                encode(obj, EncodeOptions(encoder = encode))
            }

            it("can use custom encoder for a buffer map") {
                val buf = ByteArray(1) { 1 }

                val encode1: ValueEncoder = { buffer, _, _ ->
                    when (buffer) {
                        is String -> buffer
                        is ByteArray -> String(charArrayOf((buffer[0] + 97).toChar()))
                        else -> buffer?.toString() ?: ""
                    }
                }

                encode(mapOf("a" to buf), EncodeOptions(encoder = encode1)) shouldBe "a=b"

                val bufferWithText = "a b".toByteArray(Charsets.UTF_8)

                val encode2: ValueEncoder = { buffer, _, _ ->
                    when (buffer) {
                        is ByteArray -> String(buffer, Charsets.UTF_8)
                        else -> buffer?.toString() ?: ""
                    }
                }

                encode(mapOf("a" to bufferWithText), EncodeOptions(encoder = encode2)) shouldBe
                    "a=a b"
            }

            it("serializeDate option") {
                val date = LocalDateTime.now()

                encode(mapOf("a" to date)) shouldBe "a=${Utils.encode(date.toString())}"

                val serializeDate: DateSerializer = { d ->
                    d.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli().toString()
                }

                encode(mapOf("a" to date), EncodeOptions(dateSerializer = serializeDate)) shouldBe
                    "a=${date.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()}"

                val specificDate =
                    LocalDateTime.ofInstant(Instant.ofEpochMilli(6), ZoneId.systemDefault())

                val customSerializeDate: DateSerializer = { d ->
                    (d.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() * 7).toString()
                }

                encode(
                    mapOf("a" to specificDate),
                    EncodeOptions(dateSerializer = customSerializeDate),
                ) shouldBe "a=42"

                encode(
                    mapOf("a" to listOf(date)),
                    EncodeOptions(dateSerializer = serializeDate, listFormat = ListFormat.COMMA),
                ) shouldBe "a=${date.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()}"

                encode(
                    mapOf("a" to listOf(date)),
                    EncodeOptions(
                        dateSerializer = serializeDate,
                        listFormat = ListFormat.COMMA,
                        commaRoundTrip = true,
                    ),
                ) shouldBe
                    "a%5B%5D=${date.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()}"
            }

            it("RFC 1738 serialization") {
                encode(mapOf("a" to "b c"), EncodeOptions(format = Format.RFC1738)) shouldBe "a=b+c"

                encode(mapOf("a b" to "c d"), EncodeOptions(format = Format.RFC1738)) shouldBe
                    "a+b=c+d"

                encode(
                    mapOf("a b" to "a b".toByteArray(Charsets.UTF_8)),
                    EncodeOptions(format = Format.RFC1738),
                ) shouldBe "a+b=a+b"

                encode(mapOf("foo(ref)" to "bar"), EncodeOptions(format = Format.RFC1738)) shouldBe
                    "foo(ref)=bar"

                encode(
                    mapOf("a b" to null, "c d" to "e f"),
                    EncodeOptions(strictNullHandling = true, format = Format.RFC1738),
                ) shouldBe "a+b&c+d=e+f"
            }

            it("RFC 3986 spaces serialization") {
                encode(mapOf("a" to "b c"), EncodeOptions(format = Format.RFC3986)) shouldBe
                    "a=b%20c"

                encode(mapOf("a b" to "c d"), EncodeOptions(format = Format.RFC3986)) shouldBe
                    "a%20b=c%20d"

                encode(
                    mapOf("a b" to "a b".toByteArray(Charsets.UTF_8)),
                    EncodeOptions(format = Format.RFC3986),
                ) shouldBe "a%20b=a%20b"
            }

            it("Backward compatibility to RFC 3986") {
                encode(mapOf("a" to "b c")) shouldBe "a=b%20c"

                encode(mapOf("a b" to "a b".toByteArray(Charsets.UTF_8))) shouldBe "a%20b=a%20b"
            }

            it("encodeValuesOnly") {
                encode(
                    mapOf(
                        "a" to "b",
                        "c" to listOf("d", "e=f"),
                        "f" to listOf(listOf("g"), listOf("h")),
                    ),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a=b&c[0]=d&c[1]=e%3Df&f[0][0]=g&f[1][0]=h"

                encode(
                    mapOf(
                        "a" to "b",
                        "c" to listOf("d", "e=f"),
                        "f" to listOf(listOf("g"), listOf("h")),
                    ),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a=b&c[]=d&c[]=e%3Df&f[][]=g&f[][]=h"

                encode(
                    mapOf(
                        "a" to "b",
                        "c" to listOf("d", "e=f"),
                        "f" to listOf(listOf("g"), listOf("h")),
                    ),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.REPEAT),
                ) shouldBe "a=b&c=d&c=e%3Df&f=g&f=h"

                encode(
                    mapOf(
                        "a" to "b",
                        "c" to listOf("d", "e"),
                        "f" to listOf(listOf("g"), listOf("h")),
                    ),
                    EncodeOptions(listFormat = ListFormat.INDICES),
                ) shouldBe "a=b&c%5B0%5D=d&c%5B1%5D=e&f%5B0%5D%5B0%5D=g&f%5B1%5D%5B0%5D=h"

                encode(
                    mapOf(
                        "a" to "b",
                        "c" to listOf("d", "e"),
                        "f" to listOf(listOf("g"), listOf("h")),
                    ),
                    EncodeOptions(listFormat = ListFormat.BRACKETS),
                ) shouldBe "a=b&c%5B%5D=d&c%5B%5D=e&f%5B%5D%5B%5D=g&f%5B%5D%5B%5D=h"

                encode(
                    mapOf(
                        "a" to "b",
                        "c" to listOf("d", "e"),
                        "f" to listOf(listOf("g"), listOf("h")),
                    ),
                    EncodeOptions(listFormat = ListFormat.REPEAT),
                ) shouldBe "a=b&c=d&c=e&f=g&f=h"
            }

            it("encodeValuesOnly - strictNullHandling") {
                encode(
                    mapOf("a" to mapOf("b" to null)),
                    EncodeOptions(encodeValuesOnly = true, strictNullHandling = true),
                ) shouldBe "a[b]"
            }

            it("respects a charset of iso-8859-1") {
                encode(
                    mapOf("æ" to "æ"),
                    EncodeOptions(charset = StandardCharsets.ISO_8859_1),
                ) shouldBe "%E6=%E6"
            }

            it("encodes unrepresentable chars as numeric entities in iso-8859-1 mode") {
                encode(
                    mapOf("a" to "☺"),
                    EncodeOptions(charset = StandardCharsets.ISO_8859_1),
                ) shouldBe "a=%26%239786%3B"
            }

            it("respects an explicit charset of utf-8 (the default)") {
                encode(mapOf("a" to "æ"), EncodeOptions(charset = StandardCharsets.UTF_8)) shouldBe
                    "a=%C3%A6"
            }

            it("charsetSentinel option") {
                encode(
                    mapOf("a" to "æ"),
                    EncodeOptions(charsetSentinel = true, charset = StandardCharsets.UTF_8),
                ) shouldBe "utf8=%E2%9C%93&a=%C3%A6"

                encode(
                    mapOf("a" to "æ"),
                    EncodeOptions(charsetSentinel = true, charset = StandardCharsets.ISO_8859_1),
                ) shouldBe "utf8=%26%2310003%3B&a=%E6"
            }

            it("does not mutate the options argument") {
                val options = EncodeOptions()
                encode(emptyMap<String, Any>(), options)
                options shouldBe EncodeOptions()
            }

            it("strictNullHandling works with custom filter") {
                val options =
                    EncodeOptions(
                        strictNullHandling = true,
                        filter = FunctionFilter { _, value -> value },
                    )
                encode(mapOf("key" to null), options) shouldBe "key"
            }

            it("objects inside lists") {
                val obj = mapOf("a" to mapOf("b" to mapOf("c" to "d", "e" to "f")))
                val withList = mapOf("a" to mapOf("b" to listOf(mapOf("c" to "d", "e" to "f"))))

                encode(obj, EncodeOptions(encode = false)) shouldBe "a[b][c]=d&a[b][e]=f"

                encode(
                    obj,
                    EncodeOptions(encode = false, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[b][c]=d&a[b][e]=f"

                encode(obj, EncodeOptions(encode = false, listFormat = ListFormat.INDICES)) shouldBe
                    "a[b][c]=d&a[b][e]=f"

                encode(obj, EncodeOptions(encode = false, listFormat = ListFormat.REPEAT)) shouldBe
                    "a[b][c]=d&a[b][e]=f"

                encode(obj, EncodeOptions(encode = false, listFormat = ListFormat.COMMA)) shouldBe
                    "a[b][c]=d&a[b][e]=f"

                encode(withList, EncodeOptions(encode = false)) shouldBe "a[b][0][c]=d&a[b][0][e]=f"

                encode(
                    withList,
                    EncodeOptions(encode = false, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[b][][c]=d&a[b][][e]=f"

                encode(
                    withList,
                    EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                ) shouldBe "a[b][0][c]=d&a[b][0][e]=f"

                encode(
                    withList,
                    EncodeOptions(encode = false, listFormat = ListFormat.REPEAT),
                ) shouldBe "a[b][c]=d&a[b][e]=f"
            }

            it("encodes lists with nulls") {
                encode(
                    mapOf("a" to listOf(null, "2", null, null, "1")),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a[0]=&a[1]=2&a[2]=&a[3]=&a[4]=1"

                encode(
                    mapOf("a" to listOf(null, "2", null, null, "1")),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[]=&a[]=2&a[]=&a[]=&a[]=1"

                encode(
                    mapOf("a" to listOf(null, "2", null, null, "1")),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.REPEAT),
                ) shouldBe "a=&a=2&a=&a=&a=1"

                encode(
                    mapOf("a" to listOf(null, mapOf("b" to listOf(null, null, mapOf("c" to "1"))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a[0]=&a[1][b][0]=&a[1][b][1]=&a[1][b][2][c]=1"

                encode(
                    mapOf("a" to listOf(null, mapOf("b" to listOf(null, null, mapOf("c" to "1"))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[]=&a[][b][]=&a[][b][]=&a[][b][][c]=1"

                encode(
                    mapOf("a" to listOf(null, mapOf("b" to listOf(null, null, mapOf("c" to "1"))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.REPEAT),
                ) shouldBe "a=&a[b]=&a[b]=&a[b][c]=1"

                encode(
                    mapOf("a" to listOf(null, listOf(null, listOf(null, null, mapOf("c" to "1"))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a[0]=&a[1][0]=&a[1][1][0]=&a[1][1][1]=&a[1][1][2][c]=1"

                encode(
                    mapOf("a" to listOf(null, listOf(null, listOf(null, null, mapOf("c" to "1"))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[]=&a[][]=&a[][][]=&a[][][]=&a[][][][c]=1"

                encode(
                    mapOf("a" to listOf(null, listOf(null, listOf(null, null, mapOf("c" to "1"))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.REPEAT),
                ) shouldBe "a=&a=&a=&a=&a[c]=1"
            }

            it("encodes url") {
                encode(
                    mapOf("url" to "https://example.com?foo=bar&baz=qux"),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "url=https%3A%2F%2Fexample.com%3Ffoo%3Dbar%26baz%3Dqux"

                val uri = java.net.URI.create("https://example.com/some/path?foo=bar&baz=qux")
                encode(
                    mapOf("url" to uri),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "url=https%3A%2F%2Fexample.com%2Fsome%2Fpath%3Ffoo%3Dbar%26baz%3Dqux"
            }

            it("encodes Spatie map") {
                encode(
                    mapOf(
                        "filters" to
                            mapOf(
                                "\$or" to
                                    listOf(
                                        mapOf("date" to mapOf("\$eq" to "2020-01-01")),
                                        mapOf("date" to mapOf("\$eq" to "2020-01-02")),
                                    ),
                                "author" to mapOf("name" to mapOf("\$eq" to "John doe")),
                            ),
                    ),
                    EncodeOptions(encode = false, listFormat = ListFormat.BRACKETS),
                ) shouldBe
                    "filters[\$or][][date][\$eq]=2020-01-01&filters[\$or][][date][\$eq]=2020-01-02&filters[author][name][\$eq]=John doe"

                encode(
                    mapOf(
                        "filters" to
                            mapOf(
                                "\$or" to
                                    listOf(
                                        mapOf("date" to mapOf("\$eq" to "2020-01-01")),
                                        mapOf("date" to mapOf("\$eq" to "2020-01-02")),
                                    ),
                                "author" to mapOf("name" to mapOf("\$eq" to "John doe")),
                            ),
                    ),
                    EncodeOptions(listFormat = ListFormat.BRACKETS),
                ) shouldBe
                    "filters%5B%24or%5D%5B%5D%5Bdate%5D%5B%24eq%5D=2020-01-01&filters%5B%24or%5D%5B%5D%5Bdate%5D%5B%24eq%5D=2020-01-02&filters%5Bauthor%5D%5Bname%5D%5B%24eq%5D=John%20doe"
            }

            describe("encodes empty keys") {
                EmptyTestCases.forEach { element ->
                    it("encodes a map with empty string key with ${element["input"]}") {
                        @Suppress("UNCHECKED_CAST")
                        encode(
                            element["withEmptyKeys"] as Map<String, Any?>,
                            EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                        ) shouldBe (element["stringifyOutput"] as Map<String, String>)["indices"]

                        @Suppress("UNCHECKED_CAST")
                        encode(
                            element["withEmptyKeys"] as Map<String, Any?>,
                            EncodeOptions(encode = false, listFormat = ListFormat.BRACKETS),
                        ) shouldBe (element["stringifyOutput"] as Map<String, String>)["brackets"]

                        @Suppress("UNCHECKED_CAST")
                        encode(
                            element["withEmptyKeys"] as Map<String, Any?>,
                            EncodeOptions(encode = false, listFormat = ListFormat.REPEAT),
                        ) shouldBe (element["stringifyOutput"] as Map<String, String>)["repeat"]
                    }
                }

                it("edge case with map/lists") {
                    encode(
                        mapOf("" to mapOf("" to listOf(2, 3))),
                        EncodeOptions(encode = false),
                    ) shouldBe "[][0]=2&[][1]=3"

                    encode(
                        mapOf("" to mapOf("" to listOf(2, 3), "a" to 2)),
                        EncodeOptions(encode = false),
                    ) shouldBe "[][0]=2&[][1]=3&[a]=2"

                    encode(
                        mapOf("" to mapOf("" to listOf(2, 3))),
                        EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                    ) shouldBe "[][0]=2&[][1]=3"

                    encode(
                        mapOf("" to mapOf("" to listOf(2, 3), "a" to 2)),
                        EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                    ) shouldBe "[][0]=2&[][1]=3&[a]=2"
                }

                it("encodes non-String keys") {
                    encode(
                        mapOf("a" to "b", "false" to emptyMap<String, Any?>()),
                        EncodeOptions(
                            filter = IterableFilter(listOf("a", false, null)),
                            allowDots = true,
                            encodeDotInKeys = true,
                        ),
                    ) shouldBe "a=b"
                }
            }

            describe("encode non-Strings") {
                it("encodes a null value") { encode(mapOf("a" to null)) shouldBe "a=" }

                it("encodes a boolean value") {
                    encode(mapOf("a" to true)) shouldBe "a=true"
                    encode(mapOf("a" to false)) shouldBe "a=false"
                }

                it("encodes a number value") {
                    encode(mapOf("a" to 0)) shouldBe "a=0"
                    encode(mapOf("a" to 1)) shouldBe "a=1"
                    encode(mapOf("a" to 1.1)) shouldBe "a=1.1"
                }

                it("encodes a buffer value") {
                    encode(mapOf("a" to "test".toByteArray())) shouldBe "a=test"
                }

                it("encodes a date value") {
                    val now = LocalDateTime.now()
                    val str = "a=${Utils.encode(now.toString())}"
                    encode(mapOf("a" to now)) shouldBe str
                }

                it("encodes a Duration") {
                    val duration =
                        java.time.Duration.ofDays(1)
                            .plusHours(2)
                            .plusMinutes(3)
                            .plusSeconds(4)
                            .plusMillis(5)
                            .plusNanos(6000)
                    val str = "a=${Utils.encode(duration.toString())}"
                    encode(mapOf("a" to duration)) shouldBe str
                }

                it("encodes a BigInteger") {
                    val bigInt = java.math.BigInteger.valueOf(1234567890123456L)
                    val str = "a=${Utils.encode(bigInt.toString())}"
                    encode(mapOf("a" to bigInt)) shouldBe str
                }

                it("encodes a list value") {
                    encode(mapOf("a" to listOf(1, 2, 3))) shouldBe
                        "a%5B0%5D=1&a%5B1%5D=2&a%5B2%5D=3"
                }

                it("encodes a map value") {
                    encode(mapOf("a" to mapOf("b" to "c"))) shouldBe "a%5Bb%5D=c"
                }

                it("encodes a URI") {
                    encode(
                        mapOf("a" to java.net.URI("https://example.com?foo=bar&baz=qux")),
                    ) shouldBe "a=https%3A%2F%2Fexample.com%3Ffoo%3Dbar%26baz%3Dqux"
                }

                it("encodes a map with a null map as a child") {
                    val obj = mutableMapOf<String, Any?>("a" to mutableMapOf<String, Any?>())
                    @Suppress("UNCHECKED_CAST")
                    (obj["a"] as MutableMap<String, Any?>)["b"] = "c"
                    encode(obj) shouldBe "a%5Bb%5D=c"
                }

                it("encodes a map with an enum as a child") {
                    val obj =
                        mapOf(
                            "a" to DummyEnum.LOREM,
                            "b" to "foo",
                            "c" to 1,
                            "d" to 1.234,
                            "e" to true,
                        )
                    encode(obj) shouldBe "a=LOREM&b=foo&c=1&d=1.234&e=true"
                }

                it("does not encode an Undefined") { encode(mapOf("a" to Undefined())) shouldBe "" }
            }

            describe("fixed ljharb/qs issues") {
                it("ljharb/qs#493") {
                    encode(
                        mapOf("search" to mapOf("withbracket[]" to "foobar")),
                        EncodeOptions(encode = false),
                    ) shouldBe "search[withbracket[]]=foobar"
                }
            }

            describe("encodes Instant") {
                it("encodes Instant with encode=false as ISO_INSTANT (…Z)") {
                    val inst = Instant.ofEpochMilli(7)
                    encode(mapOf("a" to inst), EncodeOptions(encode = false)) shouldBe
                        "a=${inst}" // 1970-01-01T00:00:00.007Z
                }

                it("encodes Instant with default settings (percent-encoded)") {
                    val inst = Instant.parse("2020-01-02T03:04:05.006Z")
                    val expected = "a=${Utils.encode(inst.toString())}"
                    encode(mapOf("a" to inst)) shouldBe expected
                }

                it("COMMA list stringifies Instant elements before join (encode=false)") {
                    val a = Instant.parse("2020-01-02T03:04:05Z")
                    val b = Instant.parse("2021-02-03T04:05:06Z")

                    val opts = EncodeOptions(encode = false, listFormat = ListFormat.COMMA)

                    encode(mapOf("a" to listOf(a, b)), opts) shouldBe "a=${a},${b}"
                }

                it("COMMA list stringifies byte arrays and buffers (encode=false)") {
                    val buf = ByteBuffer.wrap("hi".toByteArray())
                    val bytes = "yo".toByteArray()

                    val opts = EncodeOptions(encode = false, listFormat = ListFormat.COMMA)

                    encode(mapOf("a" to listOf(buf, bytes)), opts) shouldBe "a=hi,yo"
                }

                it("COMMA list encodes comma when encode=true") {
                    val a = Instant.parse("2020-01-02T03:04:05Z")
                    val b = Instant.parse("2021-02-03T04:05:06Z")

                    val opts = EncodeOptions(listFormat = ListFormat.COMMA)
                    val joined = "${a},${b}"
                    val expected = "a=${Utils.encode(a.toString())},${Utils.encode(b.toString())}"

                    encode(mapOf("a" to listOf(a, b)), opts) shouldBe expected
                }

                it("single-item COMMA list: no [] by default") {
                    val only = Instant.parse("2020-01-02T03:04:05Z")
                    val opts = EncodeOptions(encode = false, listFormat = ListFormat.COMMA)

                    encode(mapOf("a" to listOf(only)), opts) shouldBe "a=$only"
                }

                it("single-item COMMA list adds [] when commaRoundTrip=true") {
                    val only = Instant.parse("2020-01-02T03:04:05Z")
                    val opts =
                        EncodeOptions(
                            encode = false,
                            listFormat = ListFormat.COMMA,
                            commaRoundTrip = true,
                        )

                    encode(mapOf("a" to listOf(only)), opts) shouldBe "a[]=$only"
                }

                it("indexed list (INDICES) with Instants") {
                    val a = Instant.parse("2020-01-02T03:04:05Z")
                    val b = Instant.parse("2021-02-03T04:05:06Z")

                    // Default listFormat is INDICES
                    val expected =
                        "a%5B0%5D=${Utils.encode(a.toString())}&a%5B1%5D=${Utils.encode(b.toString())}"
                    encode(mapOf("a" to listOf(a, b))) shouldBe expected
                }
            }

            describe("Encoder cycle detection") {
                it("throws on self-referential map") {
                    val a = mutableMapOf<String, Any?>()
                    a["self"] = a
                    shouldThrow<IndexOutOfBoundsException> { encode(mapOf("a" to a)) }
                }

                it("throws on self-referential list") {
                    val l = mutableListOf<Any?>()
                    l.add(l)
                    shouldThrow<IndexOutOfBoundsException> { encode(mapOf("l" to l)) }
                }
            }

            describe("Encoder comma list tail paths") {
                it("COMMA list with multiple elements returns a single scalar pair") {
                    val out =
                        encode(
                            mapOf("a" to listOf("x", "y")),
                            EncodeOptions(encode = false, listFormat = ListFormat.COMMA),
                        )
                    out shouldBe "a=x,y"
                }

                it("COMMA list with single element and round-trip adds []") {
                    val only = Instant.parse("2020-01-02T03:04:05Z")
                    val out =
                        encode(
                            mapOf("a" to listOf(only)),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.COMMA,
                                commaRoundTrip = true,
                            ),
                        )
                    out shouldBe "a[]=$only"
                }

                it("COMMA list with single element and round-trip disabled omits []") {
                    val only = "v"
                    val out =
                        encode(
                            mapOf("a" to listOf(only)),
                            EncodeOptions(
                                encode = false,
                                listFormat = ListFormat.COMMA,
                                commaRoundTrip = false,
                            ),
                        )
                    out shouldBe "a=v"
                }
            }
        }
    })
