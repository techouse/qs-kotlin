package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.FunctionFilter
import io.github.techouse.qskotlin.models.IterableFilter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.LocalDateTime

// Node has no counterpart to JVM arrays or Paths. An array is expected to read like a List of the
// same items, and a Path like a String of the same text.
class EncodeArrayAndPathSpec :
    DescribeSpec({
        fun plain(format: ListFormat = ListFormat.INDICES) =
            EncodeOptions(encode = false, listFormat = format)

        val date = LocalDateTime.of(2024, 1, 2, 3, 4, 5)

        describe("arrays are encoded like lists") {
            val cases: List<Pair<Any, List<Any?>>> =
                listOf(
                    arrayOf("a b", null, "") to listOf("a b", null, ""),
                    intArrayOf(1, -2) to listOf(1, -2),
                    longArrayOf(3L, Long.MAX_VALUE) to listOf(3L, Long.MAX_VALUE),
                    shortArrayOf(4, 5) to listOf<Short>(4, 5),
                    floatArrayOf(1.5f, 1.0e21f, -0.0f) to listOf(1.5f, 1.0e21f, -0.0f),
                    doubleArrayOf(0.1, 1.0e21, Double.NaN) to listOf(0.1, 1.0e21, Double.NaN),
                    booleanArrayOf(true, false) to listOf(true, false),
                    charArrayOf('x', '&') to listOf('x', '&'),
                    emptyArray<String>() to emptyList(),
                )

            it("writes every array type like a list in every list format") {
                for ((array, list) in cases) {
                    for (format in ListFormat.entries) {
                        for (encoded in listOf(true, false)) {
                            val options = EncodeOptions(listFormat = format, encode = encoded)
                            withClue("$list $format encode=$encoded") {
                                encode(mapOf("a" to array), options) shouldBe
                                    encode(mapOf("a" to list), options)
                            }
                        }
                    }
                }
            }

            it("writes the items, with the number text of boxed values") {
                encode(mapOf("a" to intArrayOf(1, 2)), plain()) shouldBe "a[0]=1&a[1]=2"
                encode(mapOf("a" to intArrayOf(1, 2)), plain(ListFormat.BRACKETS)) shouldBe
                    "a[]=1&a[]=2"
                encode(mapOf("a" to intArrayOf(1, 2)), plain(ListFormat.REPEAT)) shouldBe "a=1&a=2"
                encode(
                    mapOf("a" to doubleArrayOf(1.0e21, -0.0, 2.0)),
                    plain(ListFormat.COMMA),
                ) shouldBe "a=1e+21,0,2"
                encode(mapOf("a" to floatArrayOf(1.0e21f, 0.1f)), plain(ListFormat.COMMA)) shouldBe
                    "a=1e+21,0.1"
            }

            it("writes nested arrays, also inside lists and maps") {
                val value =
                    arrayOf(
                        listOf(intArrayOf(1), arrayOf("x")),
                        mapOf("b" to charArrayOf('c')),
                        arrayOf("hi".toByteArray()),
                    )

                encode(mapOf("a" to value), plain()) shouldBe
                    "a[0][0][0]=1&a[0][1][0]=x&a[1][b][0]=c&a[2][0]=hi"
            }

            it("treats an array at the root like a list at the root") {
                encode(arrayOf("x", "y")) shouldBe "0=x&1=y"
                encode(intArrayOf(7)) shouldBe "0=7"
                encode(emptyArray<String>()) shouldBe ""
            }

            it("follows allowEmptyLists, commaRoundTrip and commaCompactNulls") {
                encode(mapOf("a" to IntArray(0)), EncodeOptions(allowEmptyLists = true)) shouldBe
                    "a[]"
                encode(mapOf("a" to IntArray(0))) shouldBe ""
                encode(
                    mapOf("a" to arrayOf("x")),
                    EncodeOptions(
                        encode = false,
                        listFormat = ListFormat.COMMA,
                        commaRoundTrip = true,
                    ),
                ) shouldBe "a[]=x"
                encode(
                    mapOf("a" to arrayOf("x", null, "y")),
                    EncodeOptions(
                        encode = false,
                        listFormat = ListFormat.COMMA,
                        commaCompactNulls = true,
                    ),
                ) shouldBe "a=x,y"
            }

            it("writes arrays inside a comma list as collection text") {
                val comma = plain(ListFormat.COMMA)

                encode(mapOf("a" to arrayOf(intArrayOf(1, 2), "z")), comma) shouldBe "a=[1, 2],z"
                encode(mapOf("a" to listOf(listOf(arrayOf("x")))), comma) shouldBe "a=[[x]]"
                encode(mapOf("a" to listOf(mapOf("b" to intArrayOf(1)))), comma) shouldBe
                    "a={b=[1]}"
                encode(mapOf("a" to listOf(setOf(intArrayOf(1)))), comma) shouldBe "a=[[1]]"
            }

            it("writes a ByteArray inside a comma list item as its text") {
                val comma = plain(ListFormat.COMMA)
                val bytes = "a b".toByteArray()

                encode(mapOf("a" to listOf(listOf(bytes), "z")), comma) shouldBe "a=[a b],z"
                encode(mapOf("a" to listOf(mapOf("b" to bytes))), comma) shouldBe "a={b=a b}"
                encode(mapOf("a" to listOf(setOf(arrayOf(bytes)))), comma) shouldBe "a=[[a b]]"

                // In the charset of the call, as for a ByteArray that is an item itself.
                val latin = "\u00e9".toByteArray(StandardCharsets.ISO_8859_1)
                for (encoded in listOf(true, false)) {
                    val options =
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            charset = StandardCharsets.ISO_8859_1,
                            encode = encoded,
                        )
                    withClue("encode=$encoded") {
                        encode(mapOf("a" to listOf(listOf(latin), latin)), options) shouldBe
                            if (encoded) "a=%5B%E9%5D,%E9" else "a=[\u00e9],\u00e9"
                    }
                }
            }

            it("serializes the dates inside arrays and leaves the arrays as they were") {
                val inner = arrayOf<Any>(date)
                val outer = arrayOf<Any>(inner, date)
                for ((format, expected) in
                    listOf(
                        ListFormat.COMMA to "a=[D],D",
                        ListFormat.INDICES to "a[0][0]=D&a[1]=D",
                    )) {
                    encode(
                        mapOf("a" to outer),
                        EncodeOptions(
                            encode = false,
                            listFormat = format,
                            dateSerializer = { "D" },
                        ),
                    ) shouldBe expected
                }

                encode(
                    mapOf("a" to listOf(listOf(inner))),
                    EncodeOptions(
                        encode = false,
                        listFormat = ListFormat.COMMA,
                        dateSerializer = { "D" },
                    ),
                ) shouldBe "a=[[D]]"
                outer[0] shouldBeSameInstanceAs inner
                inner[0] shouldBeSameInstanceAs date
                outer[1] shouldBeSameInstanceAs date
            }

            it("gives a custom encoder the items, and a List for an array in a comma list") {
                val values = mutableListOf<Any?>()
                val options =
                    EncodeOptions(
                        encodeValuesOnly = true,
                        encoder = { value, _, _ ->
                            values.add(value)
                            "v"
                        },
                    )

                encode(mapOf("a" to intArrayOf(1, 2)), options)
                values shouldBe listOf(1, 2)

                values.clear()
                encode(
                    mapOf("a" to arrayOf(intArrayOf(1, 2))),
                    options.copy(listFormat = ListFormat.COMMA),
                )
                values shouldBe listOf(listOf(1, 2))
            }

            it("passes the array to a FunctionFilter and writes a returned array like a list") {
                val array = arrayOf("x")
                var seen: Any? = null
                val filter = FunctionFilter { prefix, value ->
                    if (prefix == "a") seen = value
                    if (prefix == "b") intArrayOf(1, 2) else value
                }

                encode(
                    mapOf("a" to array, "b" to "replaced"),
                    EncodeOptions(encode = false, filter = filter),
                ) shouldBe "a[0]=x&b[0]=1&b[1]=2"
                seen shouldBeSameInstanceAs array
            }

            it("follows an IterableFilter and a sorter") {
                encode(
                    mapOf("a" to arrayOf("x", "y")),
                    EncodeOptions(encode = false, filter = IterableFilter(listOf("a", 1, 5))),
                ) shouldBe "a[1]=y"
                encode(
                    mapOf("a" to arrayOf("x", "y")),
                    EncodeOptions(
                        encode = false,
                        sort = { first, second -> second.toString().compareTo(first.toString()) },
                    ),
                ) shouldBe "a[1]=y&a[0]=x"
            }

            it("counts arrays towards the depth") {
                shouldThrow<IndexOutOfBoundsException> {
                        encode(mapOf("a" to arrayOf(arrayOf("x"))), EncodeOptions(depth = 1))
                    }
                    .message shouldBe "Input depth exceeded depth option of 1"
            }

            it("rejects an array that holds itself") {
                val array = arrayOfNulls<Any?>(1)
                array[0] = array

                for (format in listOf(ListFormat.INDICES, ListFormat.BRACKETS, ListFormat.REPEAT)) {
                    for (data in listOf<Any>(mapOf("a" to array), array)) {
                        shouldThrow<IndexOutOfBoundsException> { encode(data, plain(format)) }
                            .message shouldBe "Cyclic object value"
                    }
                }
            }

            it("marks an array that holds itself in a comma list") {
                val array = arrayOf<Any?>("x", null)
                array[1] = array

                encode(mapOf("a" to array), plain(ListFormat.COMMA)) shouldBe
                    "a=x,[x, (this Collection)]"
            }

            // Walking every path through these would take 2^40 steps.
            it("walks shared arrays in a comma list only once") {
                var value: Any = arrayOf<Any>("v")
                repeat(40) { value = arrayOf(value, value) }

                encode(
                    mapOf("a" to listOf(value)),
                    EncodeOptions(
                        encodeValuesOnly = true,
                        listFormat = ListFormat.COMMA,
                        encoder = { item, _, _ ->
                            if (item is List<*>) "list${item.size}" else "?"
                        },
                    ),
                ) shouldBe "a=list2"
            }
        }

        // Without a depth limit, expanding a Path runs out of memory: each name holds itself.
        describe("a Path is one value") {
            val file = Path.of("var", "data", "f.txt")
            val text = file.toString()

            fun bounded(format: ListFormat = ListFormat.INDICES) =
                EncodeOptions(encode = false, listFormat = format, depth = 6)

            it("is written as its text in every list format") {
                fun data(value: Any) =
                    mapOf(
                        "a" to value,
                        "b" to listOf(value, "x"),
                        "c" to mapOf("d" to listOf(listOf(value))),
                        "e" to arrayOf(value),
                    )

                for (format in ListFormat.entries) {
                    for (encoded in listOf(true, false)) {
                        val options =
                            EncodeOptions(listFormat = format, encode = encoded, depth = 6)
                        withClue("$format encode=$encoded") {
                            encode(data(file), options) shouldBe encode(data(text), options)
                        }
                    }
                }
                encode(mapOf("a" to file), bounded()) shouldBe "a=$text"
                encode(mapOf("a" to file), bounded(ListFormat.COMMA)) shouldBe "a=$text"
            }

            it("is not a container at the root, like other single values") {
                encode(file, bounded()) shouldBe ""
            }

            it("reaches a custom encoder as itself") {
                val values = mutableListOf<Any?>()
                encode(
                    mapOf("a" to file),
                    EncodeOptions(
                        encodeValuesOnly = true,
                        depth = 6,
                        encoder = { value, _, _ ->
                            values.add(value)
                            "v"
                        },
                    ),
                )

                values shouldBe listOf(file)
                values.single() shouldBeSameInstanceAs file
            }

            it("is one value when a FunctionFilter returns it") {
                val filter = FunctionFilter { prefix, value -> if (prefix == "a") file else value }

                encode(mapOf("a" to "replaced"), bounded().copy(filter = filter)) shouldBe "a=$text"
            }

            it("is kept by skipNulls, also when its text is empty") {
                encode(mapOf("a" to Path.of("")), bounded().copy(skipNulls = true)) shouldBe "a="
            }
        }
    })
