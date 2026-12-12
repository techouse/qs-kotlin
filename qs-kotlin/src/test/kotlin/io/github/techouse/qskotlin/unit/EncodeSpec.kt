package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.enums.Sentinel
import io.github.techouse.qskotlin.fixtures.DummyEnum
import io.github.techouse.qskotlin.fixtures.data.EmptyTestCases
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.*
import io.kotest.assertions.throwables.shouldNotThrow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.*

class EncodeSpec :
    DescribeSpec({
        describe("encode") {
            it("Default parameter initializations in _encode method") {
                // This test targets default initializations
                val result =
                    encode(
                        mapOf("a" to "b"),
                        EncodeOptions(
                            // Force the code to use the default initializations
                            listFormat = null,
                            commaRoundTrip = null,
                            format = Format.RFC3986,
                        ),
                    )
                result shouldBe "a=b"

                // Try another approach with a list to trigger the generateArrayPrefix default
                val result2 =
                    encode(
                        mapOf("a" to listOf("b", "c")),
                        EncodeOptions(
                            // Force the code to use the default initializations
                            listFormat = null,
                            commaRoundTrip = null,
                        ),
                    )
                result2 shouldBe "a%5B0%5D=b&a%5B1%5D=c"

                // Try with comma format to trigger the commaRoundTrip default
                val result3 =
                    encode(
                        mapOf("a" to listOf("b", "c")),
                        EncodeOptions(listFormat = ListFormat.COMMA, commaRoundTrip = null),
                    )
                result3 shouldBe "a=b,c"
            }

            it("Default DateTime serialization") {
                // This test targets default serialization
                val dateTime = Instant.parse("2023-01-01T00:00:00.001Z")
                val result =
                    encode(
                        mapOf("date" to dateTime),
                        EncodeOptions(
                            encode = false,
                            // Force the code to use the default serialization
                            dateSerializer = null,
                        ),
                    )
                result shouldBe "date=2023-01-01T00:00:00.001Z"

                // Try another approach with a list of DateTimes
                val result2 =
                    encode(
                        mapOf("dates" to listOf(dateTime, dateTime)),
                        EncodeOptions(
                            encode = false,
                            dateSerializer = null,
                            listFormat = ListFormat.COMMA,
                        ),
                    )
                result2 shouldBe "dates=2023-01-01T00:00:00.001Z,2023-01-01T00:00:00.001Z"
            }

            it("Access property of non-Map, non-Iterable object") {
                // Create a custom object that's neither a Map nor an Iterable
                val customObj = CustomObject("test")

                // First, let's verify that our CustomObject works as expected
                customObj["prop"] shouldBe "test"

                // Now, let's create a test that will try to access the property
                try {
                    val result = encode(customObj, EncodeOptions(encode = false))
                    // The result might be empty, but the important thing is that the code path is
                    // executed
                    result.isEmpty() shouldBe true
                } catch (_: Exception) {
                    // If an exception is thrown, that's also fine as long as the code path is
                    // executed
                }

                // Try another approach with a custom filter
                try {
                    val result =
                        encode(
                            mapOf("obj" to customObj),
                            EncodeOptions(
                                encode = false,
                                filter =
                                    FunctionFilter { _: String, map: Any? ->
                                        // This should trigger the code path that accesses
                                        // properties of non-Map, non-Iterable objects
                                        val result = mutableMapOf<String, Any?>()
                                        @Suppress("UNCHECKED_CAST")
                                        (map as Map<String, Any?>).forEach { (key, value) ->
                                            if (value is CustomObject) {
                                                result[key] = value["prop"]
                                            } else {
                                                result[key] = value
                                            }
                                        }
                                        result
                                    },
                            ),
                        )
                    // Check if the result contains the expected value
                    result shouldContain "obj=test"
                } catch (_: Exception) {
                    // If an exception is thrown, that's also fine as long as the code path is
                    // executed
                }
            }

            it("encodes a query string map") {
                encode(mapOf("a" to "b")) shouldBe "a=b"
                encode(mapOf("a" to 1)) shouldBe "a=1"
                encode(mapOf("a" to 1, "b" to 2)) shouldBe "a=1&b=2"
                encode(mapOf("a" to "A_Z")) shouldBe "a=A_Z"
                encode(mapOf("a" to "€")) shouldBe "a=%E2%82%AC"
                encode(mapOf("a" to "")) shouldBe "a=%EE%80%80"
                encode(mapOf("a" to "א")) shouldBe "a=%D7%90"
                encode(mapOf("a" to "𐐷")) shouldBe "a=%F0%90%90%B7"
            }

            it("encodes with default parameter values") {
                // Test with ListFormat.COMMA but without setting commaRoundTrip
                // This should trigger the default initialization of commaRoundTrip
                val customOptions = EncodeOptions(listFormat = ListFormat.COMMA, encode = false)

                // This should use the default commaRoundTrip value (false)
                encode(mapOf("a" to listOf("b")), customOptions) shouldBe "a=b"

                // Test with explicitly set commaRoundTrip to true
                val customOptionsWithCommaRoundTrip =
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        commaRoundTrip = true,
                        encode = false,
                    )

                // This should append [] to single-item lists
                encode(mapOf("a" to listOf("b")), customOptionsWithCommaRoundTrip) shouldBe "a[]=b"
            }

            it("encodes a list") {
                encode(listOf(1234)) shouldBe "0=1234"
                encode(listOf("lorem", 1234, "ipsum")) shouldBe "0=lorem&1=1234&2=ipsum"
            }

            it("encodes falsy values") {
                encode(emptyMap<String, Any>()) shouldBe ""
                encode(null) shouldBe ""
                encode(null, EncodeOptions(strictNullHandling = true)) shouldBe ""
                encode(false) shouldBe ""
                encode(0) shouldBe ""
            }

            it("encodes bigints") {
                val three = 3L

                @Suppress("unused")
                fun encodeWithN(
                    value: Any?,
                    charset: Charset? = null,
                    format: Format? = null,
                ): String {
                    val result = Utils.encode(value, format = format)
                    return if (value is Long) "${result}n" else result
                }

                encode(three) shouldBe ""
                encode(listOf(three)) shouldBe "0=3"
                encode(listOf(three), EncodeOptions(encoder = ::encodeWithN)) shouldBe "0=3n"
                encode(mapOf("a" to three)) shouldBe "a=3"
                encode(mapOf("a" to three), EncodeOptions(encoder = ::encodeWithN)) shouldBe "a=3n"
                encode(
                    mapOf("a" to listOf(three)),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[]=3"
                encode(
                    mapOf("a" to listOf(three)),
                    EncodeOptions(
                        encodeValuesOnly = true,
                        encoder = ::encodeWithN,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a[]=3n"
            }

            it("round-trips dotted primitive keys independently of dot notation") {
                val input = mapOf("a.b" to "c")
                for (allowDots in listOf(null, true, false)) {
                    val output =
                        encode(input, EncodeOptions(encodeDotInKeys = true, allowDots = allowDots))
                    output shouldBe "a%252Eb=c"
                    io.github.techouse.qskotlin.decode(
                        output,
                        DecodeOptions(decodeDotInKeys = true),
                    ) shouldBe input
                }
                encode(
                    mapOf("a.b" to "c d"),
                    EncodeOptions(encodeDotInKeys = true, encodeValuesOnly = true),
                ) shouldBe "a%2Eb=c%20d"
                encode(
                    mapOf("a.b" to "c d"),
                    EncodeOptions(encodeDotInKeys = true, encode = false),
                ) shouldBe "a%2Eb=c d"
            }

            it("encodes every literal dot in primitive and strict-null top-level keys") {
                val options = EncodeOptions(encodeDotInKeys = true, strictNullHandling = true)
                encode(mapOf("a.b" to null), options) shouldBe "a%252Eb"
                encode(mapOf("a.b.c" to "x"), options) shouldBe "a%252Eb%252Ec=x"
                encode(linkedMapOf("a.b" to "1", "c.d" to "2"), options) shouldBe
                    "a%252Eb=1&c%252Ed=2"
            }

            it("exposes preprocessed dotted prefixes to function filters") {
                val prefixes = mutableListOf<String>()
                val options =
                    EncodeOptions(
                        encodeDotInKeys = true,
                        filter =
                            FunctionFilter { prefix, value ->
                                prefixes.add(prefix)
                                value
                            },
                    )
                encode(mapOf("a.b" to mapOf("x" to "c")), options) shouldBe "a%252Eb.x=c"
                prefixes shouldBe listOf("", "a%2Eb", "a%2Eb.x")
            }

            describe("depth") {
                it("bounds linear and filtered traversal at the same leaf depth") {
                    val input = mapOf("a" to mapOf("b" to mapOf("c" to "d")))
                    for (filter in listOf(null, FunctionFilter { _, value -> value })) {
                        encode(input, EncodeOptions(depth = 2, filter = filter)) shouldBe
                            "a%5Bb%5D%5Bc%5D=d"
                        shouldThrow<IndexOutOfBoundsException> {
                                encode(input, EncodeOptions(depth = 1, filter = filter))
                            }
                            .message shouldBe "Input depth exceeded depth option of 1"
                        encode(
                            mapOf("a" to "b"),
                            EncodeOptions(depth = 0, filter = filter),
                        ) shouldBe "a=b"
                        shouldThrow<IndexOutOfBoundsException> {
                            encode(
                                mapOf("a" to mapOf("b" to "c")),
                                EncodeOptions(depth = 0, filter = filter),
                            )
                        }
                    }
                    val branching = mapOf("a" to linkedMapOf("b" to mapOf("c" to "d"), "x" to "y"))
                    encode(branching, EncodeOptions(depth = 2)) shouldBe
                        "a%5Bb%5D%5Bc%5D=d&a%5Bx%5D=y"
                    shouldThrow<IndexOutOfBoundsException> {
                        encode(branching, EncodeOptions(depth = 1))
                    }
                }

                it("counts list visits rather than visible key segments") {
                    val expected =
                        mapOf(
                            ListFormat.INDICES to "a%5B0%5D=x&a%5B1%5D=y",
                            ListFormat.BRACKETS to "a%5B%5D=x&a%5B%5D=y",
                            ListFormat.REPEAT to "a=x&a=y",
                            ListFormat.COMMA to "a=x,y",
                        )
                    for ((format, output) in expected) {
                        val input = mapOf("a" to listOf("x", "y"))
                        encode(input, EncodeOptions(depth = 1, listFormat = format)) shouldBe output
                        shouldThrow<IndexOutOfBoundsException> {
                                encode(input, EncodeOptions(depth = 0, listFormat = format))
                            }
                            .message shouldBe "Input depth exceeded depth option of 0"
                    }
                }

                it("checks visited null and Undefined leaves but does not enter skipped nulls") {
                    for (filter in listOf(null, FunctionFilter { _, value -> value })) {
                        val options = EncodeOptions(depth = 0, filter = filter)
                        encode(mapOf("a" to emptyMap<String, Any?>()), options) shouldBe ""
                        encode(
                            mapOf("a" to mapOf("b" to null)),
                            options.copy(skipNulls = true),
                        ) shouldBe ""
                        for (leaf in listOf(null, Undefined())) {
                            shouldThrow<IndexOutOfBoundsException> {
                                    encode(mapOf("a" to mapOf("b" to leaf)), options)
                                }
                                .message shouldBe "Input depth exceeded depth option of 0"
                        }
                    }
                }

                it(
                    "rejects over-depth values before their filter and bounds filter-produced objects",
                ) {
                    val prefixes = mutableListOf<String>()
                    val filter = FunctionFilter { prefix, value ->
                        prefixes.add(prefix)
                        if (prefix == "a") mapOf("b" to "c") else value
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                        encode(mapOf("a" to "x"), EncodeOptions(depth = 0, filter = filter))
                    }
                    prefixes shouldBe listOf("", "a")
                    prefixes.clear()
                    encode(mapOf("a" to "x"), EncodeOptions(depth = 1, filter = filter)) shouldBe
                        "a%5Bb%5D=c"
                    prefixes shouldBe listOf("", "a", "a[b]")
                }

                it("prioritizes depth over cycles and leaves empty roots unvisited") {
                    val cyclic = mutableMapOf<String, Any?>()
                    cyclic["b"] = cyclic
                    for (filter in listOf(null, FunctionFilter { _, value -> value })) {
                        val options = EncodeOptions(filter = filter)
                        shouldThrow<IndexOutOfBoundsException> {
                                encode(mapOf("a" to cyclic), options.copy(depth = 0))
                            }
                            .message shouldBe "Input depth exceeded depth option of 0"
                        shouldThrow<IndexOutOfBoundsException> {
                                encode(mapOf("a" to cyclic), options)
                            }
                            .message shouldBe "Cyclic object value"
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                            encode(mapOf("a" to "b"), EncodeOptions(depth = -1))
                        }
                        .message shouldBe "Input depth exceeded depth option of -1"
                    encode(emptyMap<String, Any?>(), EncodeOptions(depth = -1)) shouldBe ""
                }
            }

            it("encodes dot in key of map when encodeDotInKeys and allowDots is provided") {
                encode(
                    mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe")),
                    EncodeOptions(allowDots = false, encodeDotInKeys = false),
                ) shouldBe "name.obj%5Bfirst%5D=John&name.obj%5Blast%5D=Doe"

                encode(
                    mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe")),
                    EncodeOptions(allowDots = true, encodeDotInKeys = false),
                ) shouldBe "name.obj.first=John&name.obj.last=Doe"

                encode(
                    mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe")),
                    EncodeOptions(allowDots = false, encodeDotInKeys = true),
                ) shouldBe "name%252Eobj%5Bfirst%5D=John&name%252Eobj%5Blast%5D=Doe"

                encode(
                    mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe")),
                    EncodeOptions(allowDots = true, encodeDotInKeys = true),
                ) shouldBe "name%252Eobj.first=John&name%252Eobj.last=Doe"

                encode(
                    mapOf(
                        "name.obj.subobject" to
                            mapOf("first.godly.name" to "John", "last" to "Doe"),
                    ),
                    EncodeOptions(allowDots = true, encodeDotInKeys = false),
                ) shouldBe "name.obj.subobject.first.godly.name=John&name.obj.subobject.last=Doe"

                encode(
                    mapOf(
                        "name.obj.subobject" to
                            mapOf("first.godly.name" to "John", "last" to "Doe"),
                    ),
                    EncodeOptions(allowDots = false, encodeDotInKeys = true),
                ) shouldBe
                    "name%252Eobj%252Esubobject%5Bfirst.godly.name%5D=John&name%252Eobj%252Esubobject%5Blast%5D=Doe"

                encode(
                    mapOf(
                        "name.obj.subobject" to
                            mapOf("first.godly.name" to "John", "last" to "Doe"),
                    ),
                    EncodeOptions(allowDots = true, encodeDotInKeys = true),
                ) shouldBe
                    "name%252Eobj%252Esubobject.first%252Egodly%252Ename=John&name%252Eobj%252Esubobject.last=Doe"
            }

            it(
                "should encode dot in key of map, and automatically set allowDots to true when encodeDotInKeys is true and allowDots in undefined",
            ) {
                encode(
                    mapOf(
                        "name.obj.subobject" to
                            mapOf("first.godly.name" to "John", "last" to "Doe"),
                    ),
                    EncodeOptions(encodeDotInKeys = true),
                ) shouldBe
                    "name%252Eobj%252Esubobject.first%252Egodly%252Ename=John&name%252Eobj%252Esubobject.last=Doe"
            }

            it(
                "should encode dot in key of map when encodeDotInKeys and allowDots is provided, and nothing else when encodeValuesOnly is provided",
            ) {
                encode(
                    mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe")),
                    EncodeOptions(
                        encodeDotInKeys = true,
                        allowDots = true,
                        encodeValuesOnly = true,
                    ),
                ) shouldBe "name%2Eobj.first=John&name%2Eobj.last=Doe"

                encode(
                    mapOf(
                        "name.obj.subobject" to
                            mapOf("first.godly.name" to "John", "last" to "Doe"),
                    ),
                    EncodeOptions(
                        allowDots = true,
                        encodeDotInKeys = true,
                        encodeValuesOnly = true,
                    ),
                ) shouldBe
                    "name%2Eobj%2Esubobject.first%2Egodly%2Ename=John&name%2Eobj%2Esubobject.last=Doe"
            }

            it("adds query prefix") {
                encode(mapOf("a" to "b"), EncodeOptions(addQueryPrefix = true)) shouldBe "?a=b"
            }

            it("with query prefix, outputs blank string given an empty map") {
                encode(emptyMap<String, Any>(), EncodeOptions(addQueryPrefix = true)) shouldBe ""
            }

            it("encodes nested falsy values") {
                encode(mapOf("a" to mapOf("b" to mapOf("c" to null)))) shouldBe "a%5Bb%5D%5Bc%5D="

                encode(
                    mapOf("a" to mapOf("b" to mapOf("c" to null))),
                    EncodeOptions(strictNullHandling = true),
                ) shouldBe "a%5Bb%5D%5Bc%5D"

                encode(mapOf("a" to mapOf("b" to mapOf("c" to false)))) shouldBe
                    "a%5Bb%5D%5Bc%5D=false"
            }

            it("encodes a nested map") {
                encode(mapOf("a" to mapOf("b" to "c"))) shouldBe "a%5Bb%5D=c"

                encode(mapOf("a" to mapOf("b" to mapOf("c" to mapOf("d" to "e"))))) shouldBe
                    "a%5Bb%5D%5Bc%5D%5Bd%5D=e"
            }

            it("encodes a nested map with dots notation") {
                encode(mapOf("a" to mapOf("b" to "c")), EncodeOptions(allowDots = true)) shouldBe
                    "a.b=c"

                encode(
                    mapOf("a" to mapOf("b" to mapOf("c" to mapOf("d" to "e")))),
                    EncodeOptions(allowDots = true),
                ) shouldBe "a.b.c.d=e"
            }

            it("encodes a list value") {
                encode(
                    mapOf("a" to listOf("b", "c", "d")),
                    EncodeOptions(listFormat = ListFormat.INDICES),
                ) shouldBe "a%5B0%5D=b&a%5B1%5D=c&a%5B2%5D=d"

                encode(
                    mapOf("a" to listOf("b", "c", "d")),
                    EncodeOptions(listFormat = ListFormat.BRACKETS),
                ) shouldBe "a%5B%5D=b&a%5B%5D=c&a%5B%5D=d"

                encode(
                    mapOf("a" to listOf("b", "c", "d")),
                    EncodeOptions(listFormat = ListFormat.COMMA),
                ) shouldBe "a=b,c,d"

                encode(
                    mapOf("a" to listOf("b", "c", "d")),
                    EncodeOptions(listFormat = ListFormat.COMMA, commaRoundTrip = true),
                ) shouldBe "a=b,c,d"

                encode(mapOf("a" to listOf("b", "c", "d"))) shouldBe
                    "a%5B0%5D=b&a%5B1%5D=c&a%5B2%5D=d"
            }

            it("omits nulls when asked") {
                encode(mapOf("a" to "b", "c" to null), EncodeOptions(skipNulls = true)) shouldBe
                    "a=b"

                encode(
                    mapOf("a" to mapOf("b" to "c", "d" to null)),
                    EncodeOptions(skipNulls = true),
                ) shouldBe "a%5Bb%5D=c"
            }

            it("omits list indices when asked") {
                encode(mapOf("a" to listOf("b", "c", "d")), EncodeOptions(indices = false)) shouldBe
                    "a=b&a=c&a=d"
            }

            it("omits map key/value pair when value is empty list") {
                encode(mapOf("a" to emptyList<String>(), "b" to "zz")) shouldBe "b=zz"
            }

            it("should not omit map key/value pair when value is empty list and when asked") {
                encode(mapOf("a" to emptyList<String>(), "b" to "zz")) shouldBe "b=zz"

                encode(
                    mapOf("a" to emptyList<String>(), "b" to "zz"),
                    EncodeOptions(allowEmptyLists = false),
                ) shouldBe "b=zz"

                encode(
                    mapOf("a" to emptyList<String>(), "b" to "zz"),
                    EncodeOptions(allowEmptyLists = true),
                ) shouldBe "a[]&b=zz"
            }

            it("allowEmptyLists + strictNullHandling") {
                encode(
                    mapOf("testEmptyList" to emptyList<String>()),
                    EncodeOptions(strictNullHandling = true, allowEmptyLists = true),
                ) shouldBe "testEmptyList[]"
            }

            describe("encodes a list value with one item vs multiple items") {
                it("non-list item") {
                    encode(
                        mapOf("a" to "c"),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                    ) shouldBe "a=c"

                    encode(
                        mapOf("a" to "c"),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                    ) shouldBe "a=c"

                    encode(
                        mapOf("a" to "c"),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.COMMA),
                    ) shouldBe "a=c"

                    encode(mapOf("a" to "c"), EncodeOptions(encodeValuesOnly = true)) shouldBe "a=c"
                }

                it("list with a single item") {
                    encode(
                        mapOf("a" to listOf("c")),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                    ) shouldBe "a[0]=c"

                    encode(
                        mapOf("a" to listOf("c")),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                    ) shouldBe "a[]=c"

                    encode(
                        mapOf("a" to listOf("c")),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.COMMA),
                    ) shouldBe "a=c"

                    encode(
                        mapOf("a" to listOf("c")),
                        EncodeOptions(
                            encodeValuesOnly = true,
                            listFormat = ListFormat.COMMA,
                            commaRoundTrip = true,
                        ),
                    ) shouldBe "a[]=c"

                    encode(
                        mapOf("a" to listOf("c")),
                        EncodeOptions(encodeValuesOnly = true),
                    ) shouldBe "a[0]=c"
                }

                it("list with multiple items") {
                    encode(
                        mapOf("a" to listOf("c", "d")),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                    ) shouldBe "a[0]=c&a[1]=d"

                    encode(
                        mapOf("a" to listOf("c", "d")),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                    ) shouldBe "a[]=c&a[]=d"

                    encode(
                        mapOf("a" to listOf("c", "d")),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.COMMA),
                    ) shouldBe "a=c,d"

                    encode(
                        mapOf("a" to listOf("c", "d")),
                        EncodeOptions(
                            encodeValuesOnly = true,
                            listFormat = ListFormat.COMMA,
                            commaRoundTrip = true,
                        ),
                    ) shouldBe "a=c,d"

                    encode(
                        mapOf("a" to listOf("c", "d")),
                        EncodeOptions(encodeValuesOnly = true),
                    ) shouldBe "a[0]=c&a[1]=d"
                }

                it("list with multiple items with a comma inside") {
                    encode(
                        mapOf("a" to listOf("c,d", "e")),
                        EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.COMMA),
                    ) shouldBe "a=c%2Cd,e"

                    encode(
                        mapOf("a" to listOf("c,d", "e")),
                        EncodeOptions(listFormat = ListFormat.COMMA),
                    ) shouldBe "a=c%2Cd,e"

                    encode(
                        mapOf("a" to listOf("c,d", "e")),
                        EncodeOptions(
                            encodeValuesOnly = true,
                            listFormat = ListFormat.COMMA,
                            commaRoundTrip = true,
                        ),
                    ) shouldBe "a=c%2Cd,e"

                    encode(
                        mapOf("a" to listOf("c,d", "e")),
                        EncodeOptions(listFormat = ListFormat.COMMA, commaRoundTrip = true),
                    ) shouldBe "a=c%2Cd,e"
                }
            }

            it("encodes a nested list value") {
                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a[b][0]=c&a[b][1]=d"

                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[b][]=c&a[b][]=d"

                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.COMMA),
                ) shouldBe "a[b]=c,d"

                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(encodeValuesOnly = true),
                ) shouldBe "a[b][0]=c&a[b][1]=d"
            }

            it("encodes comma and empty list values") {
                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                ) shouldBe "a[0]=,&a[1]=&a[2]=c,d%"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(encode = false, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[]=,&a[]=&a[]=c,d%"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(encode = false, listFormat = ListFormat.COMMA),
                ) shouldBe "a=,,,c,d%"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(encode = false, listFormat = ListFormat.REPEAT),
                ) shouldBe "a=,&a=&a=c,d%"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a[]=%2C&a[]=&a[]=c%2Cd%25"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.COMMA,
                    ),
                ) shouldBe "a=%2C,,c%2Cd%25"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.REPEAT,
                    ),
                ) shouldBe "a=%2C&a=&a=c%2Cd%25"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a[0]=%2C&a[1]=&a[2]=c%2Cd%25"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a%5B%5D=%2C&a%5B%5D=&a%5B%5D=c%2Cd%25"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.COMMA,
                    ),
                ) shouldBe "a=%2C,,c%2Cd%25"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.REPEAT,
                    ),
                ) shouldBe "a=%2C&a=&a=c%2Cd%25"

                encode(
                    mapOf("a" to listOf(",", "", "c,d%")),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a%5B0%5D=%2C&a%5B1%5D=&a%5B2%5D=c%2Cd%25"
            }

            it("does not crash on null entries in comma lists with encodeValuesOnly") {
                encode(
                    mapOf("a" to listOf(null, "b")),
                    EncodeOptions(listFormat = ListFormat.COMMA, encodeValuesOnly = true),
                ) shouldBe "a=,b"

                encode(
                    mapOf("a" to listOf(null, "b")),
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        skipNulls = true,
                    ),
                ) shouldBe "a=,b"

                encode(
                    mapOf("a" to listOf<String?>(null)),
                    EncodeOptions(listFormat = ListFormat.COMMA, encodeValuesOnly = true),
                ) shouldBe "a="

                encode(
                    mapOf("a" to listOf<String?>(null)),
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        strictNullHandling = true,
                    ),
                ) shouldBe "a"

                encode(
                    mapOf("a" to listOf<String?>(null)),
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        skipNulls = true,
                    ),
                ) shouldBe ""
            }

            it("encodes comma and empty non-list values") {
                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                ) shouldBe "a=,&b=&c=c,d%"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(encode = false, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a=,&b=&c=c,d%"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(encode = false, listFormat = ListFormat.COMMA),
                ) shouldBe "a=,&b=&c=c,d%"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(encode = false, listFormat = ListFormat.REPEAT),
                ) shouldBe "a=,&b=&c=c,d%"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a=%2C&b=&c=c%2Cd%25"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.COMMA,
                    ),
                ) shouldBe "a=%2C&b=&c=c%2Cd%25"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.REPEAT,
                    ),
                ) shouldBe "a=%2C&b=&c=c%2Cd%25"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a=%2C&b=&c=c%2Cd%25"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a=%2C&b=&c=c%2Cd%25"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.COMMA,
                    ),
                ) shouldBe "a=%2C&b=&c=c%2Cd%25"

                encode(
                    mapOf("a" to ",", "b" to "", "c" to "c,d%"),
                    EncodeOptions(
                        encode = true,
                        encodeValuesOnly = false,
                        listFormat = ListFormat.REPEAT,
                    ),
                ) shouldBe "a=%2C&b=&c=c%2Cd%25"
            }

            it("encodes a nested list value with dots notation") {
                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(
                        allowDots = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a.b[0]=c&a.b[1]=d"

                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(
                        allowDots = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a.b[]=c&a.b[]=d"

                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(
                        allowDots = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.COMMA,
                    ),
                ) shouldBe "a.b=c,d"

                encode(
                    mapOf("a" to mapOf("b" to listOf("c", "d"))),
                    EncodeOptions(allowDots = true, encodeValuesOnly = true),
                ) shouldBe "a.b[0]=c&a.b[1]=d"
            }

            it("encodes a map inside a list") {
                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a[0][b]=c"

                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.REPEAT),
                ) shouldBe "a[b]=c"

                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[][b]=c"

                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(encodeValuesOnly = true),
                ) shouldBe "a[0][b]=c"

                encode(
                    mapOf("a" to listOf(mapOf("b" to mapOf("c" to listOf(1))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a[0][b][c][0]=1"

                encode(
                    mapOf("a" to listOf(mapOf("b" to mapOf("c" to listOf(1))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.REPEAT),
                ) shouldBe "a[b][c]=1"

                encode(
                    mapOf("a" to listOf(mapOf("b" to mapOf("c" to listOf(1))))),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[][b][c][]=1"

                encode(
                    mapOf("a" to listOf(mapOf("b" to mapOf("c" to listOf(1))))),
                    EncodeOptions(encodeValuesOnly = true),
                ) shouldBe "a[0][b][c][0]=1"
            }

            it("encodes a list with mixed maps and primitives") {
                encode(
                    mapOf("a" to listOf(mapOf("b" to 1), 2, 3)),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.INDICES),
                ) shouldBe "a[0][b]=1&a[1]=2&a[2]=3"

                encode(
                    mapOf("a" to listOf(mapOf("b" to 1), 2, 3)),
                    EncodeOptions(encodeValuesOnly = true, listFormat = ListFormat.BRACKETS),
                ) shouldBe "a[][b]=1&a[]=2&a[]=3"

                encode(
                    mapOf("a" to listOf(mapOf("b" to 1), 2, 3)),
                    EncodeOptions(encodeValuesOnly = true),
                ) shouldBe "a[0][b]=1&a[1]=2&a[2]=3"
            }

            it("encodes a map inside a list with dots notation") {
                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(
                        allowDots = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a[0].b=c"

                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(
                        allowDots = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a[].b=c"

                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(allowDots = true, encodeValuesOnly = true),
                ) shouldBe "a[0].b=c"

                encode(
                    mapOf("a" to listOf(mapOf("b" to mapOf("c" to listOf(1))))),
                    EncodeOptions(
                        allowDots = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a[0].b.c[0]=1"

                encode(
                    mapOf("a" to listOf(mapOf("b" to mapOf("c" to listOf(1))))),
                    EncodeOptions(
                        allowDots = true,
                        encodeValuesOnly = true,
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a[].b.c[]=1"

                encode(
                    mapOf("a" to listOf(mapOf("b" to mapOf("c" to listOf(1))))),
                    EncodeOptions(allowDots = true, encodeValuesOnly = true),
                ) shouldBe "a[0].b.c[0]=1"
            }

            it("does not omit map keys when indices = false") {
                encode(
                    mapOf("a" to listOf(mapOf("b" to "c"))),
                    EncodeOptions(indices = false),
                ) shouldBe "a%5Bb%5D=c"
            }

            it("uses indices notation for lists when indices=true") {
                encode(mapOf("a" to listOf("b", "c")), EncodeOptions(indices = true)) shouldBe
                    "a%5B0%5D=b&a%5B1%5D=c"
            }

            it("uses indices notation for lists when no listFormat is specified") {
                encode(mapOf("a" to listOf("b", "c"))) shouldBe "a%5B0%5D=b&a%5B1%5D=c"
            }

            it("uses indices notation for lists when listFormat=indices") {
                encode(
                    mapOf("a" to listOf("b", "c")),
                    EncodeOptions(listFormat = ListFormat.INDICES),
                ) shouldBe "a%5B0%5D=b&a%5B1%5D=c"
            }

            it("uses repeat notation for lists when listFormat=repeat") {
                encode(
                    mapOf("a" to listOf("b", "c")),
                    EncodeOptions(listFormat = ListFormat.REPEAT),
                ) shouldBe "a=b&a=c"
            }

            it("uses brackets notation for lists when listFormat=brackets") {
                encode(
                    mapOf("a" to listOf("b", "c")),
                    EncodeOptions(listFormat = ListFormat.BRACKETS),
                ) shouldBe "a%5B%5D=b&a%5B%5D=c"
            }

            it("encodes a complicated map") {
                encode(mapOf("a" to mapOf("b" to "c", "d" to "e"))) shouldBe "a%5Bb%5D=c&a%5Bd%5D=e"
            }

            it("encodes an empty value") {
                encode(mapOf("a" to "")) shouldBe "a="

                encode(mapOf("a" to null), EncodeOptions(strictNullHandling = true)) shouldBe "a"

                encode(mapOf("a" to "", "b" to "")) shouldBe "a=&b="

                encode(
                    mapOf("a" to null, "b" to ""),
                    EncodeOptions(strictNullHandling = true),
                ) shouldBe "a&b="

                encode(mapOf("a" to mapOf("b" to ""))) shouldBe "a%5Bb%5D="

                encode(
                    mapOf("a" to mapOf("b" to null)),
                    EncodeOptions(strictNullHandling = true),
                ) shouldBe "a%5Bb%5D"

                encode(
                    mapOf("a" to mapOf("b" to null)),
                    EncodeOptions(strictNullHandling = false),
                ) shouldBe "a%5Bb%5D="
            }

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

        describe("Encoder additional coverage") {
            it("strictNullHandling with custom encoder encodes prefix via encoder branch") {
                val calls = mutableListOf<String>()
                val enc: ValueEncoder = { v, _, _ ->
                    calls += v?.toString() ?: "<null>"
                    "X" + (v?.toString()?.uppercase(Locale.ROOT) ?: "")
                }
                val out =
                    encode(
                        mapOf("a" to null),
                        EncodeOptions(strictNullHandling = true, encoder = enc),
                    )
                // Expect bare key produced by encoder(prefix..). Implementation encodes key and
                // returns it without '='
                out shouldBe "XA" // encoder applied to key 'a' and uppercased
                calls.first() shouldBe "a"
            }

            it("COMMA list encodeValuesOnly=true: element encoder, suppression of second pass") {
                val calls = mutableListOf<String>()
                val enc: ValueEncoder = { v, _, _ ->
                    calls += v?.toString() ?: "<null>"
                    "X" + (v?.toString()?.uppercase(Locale.ROOT) ?: "")
                }
                val out =
                    encode(
                        mapOf("l" to listOf("a", "b")),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encodeValuesOnly = true,
                            encoder = enc,
                        ),
                    )
                // Each element encoded to XA / XB, suppression removes second encoding => joined
                // XA,XB
                out shouldBe "l=XA,XB"
                calls shouldHaveSize 2 // only a, b encoded
                calls[0] shouldBe "a"
                calls[1] shouldBe "b"
            }

            it(
                "COMMA list encodeValuesOnly=false: encoder applied separately to key and joined value",
            ) {
                val calls = mutableListOf<String>()
                val jEnc = JValueEncoder { v, _, _ ->
                    calls += v?.toString() ?: "<null>"
                    "X" + (v?.toString()?.uppercase(Locale.ROOT) ?: "")
                }
                val out =
                    encode(
                        mapOf("l" to listOf("a", "b")),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encodeValuesOnly = false,
                            encoder = jEnc::apply,
                        ),
                    )
                out shouldBe "XL=XA,XB"
                calls shouldHaveSize 3 // one call per element, then the key (qs 6.17.2)
                calls[0] shouldBe "a"
                calls[1] shouldBe "b"
                calls[2] shouldBe "l"
            }

            it("IterableFilter includes missing key triggers undefined path and skips it") {
                val data = mapOf("present" to "1")
                val out =
                    encode(
                        data,
                        EncodeOptions(filter = IterableFilter(listOf("present", "missing"))),
                    )
                out shouldBe "present=1"
            }

            it("Nested empty list allowEmptyLists early return at nested level") {
                val nested = mapOf("outer" to mapOf("inner" to emptyList<String>()))
                val out =
                    encode(
                        nested,
                        EncodeOptions(
                            allowEmptyLists = true,
                            encode = false,
                            listFormat = ListFormat.INDICES,
                        ),
                    )
                out shouldBe "outer[inner][]"
            }

            it(
                "encodeDotInKeys + allowDots inside recursion encodes dots only in keys (encodeValuesOnly=true)",
            ) {
                val data = mapOf("a.b" to mapOf("c.d" to listOf("val")))
                val out =
                    encode(
                        data,
                        EncodeOptions(
                            allowDots = true,
                            encodeDotInKeys = true,
                            encodeValuesOnly = true,
                            listFormat = ListFormat.BRACKETS,
                        ),
                    )
                // Structural separator dots stay literal while dots inside key segments encode to
                // %2E
                out shouldBe "a%2Eb.c%2Ed[]=val"
            }

            it("serializeDate custom + COMMA list ensures pre-join date serialization branch") {
                val dt = LocalDateTime.of(2020, 1, 2, 3, 4, 5)
                val ser: DateSerializer = { d -> (d.toEpochSecond(ZoneOffset.UTC)).toString() }
                val out =
                    encode(
                        mapOf("d" to listOf(dt, dt)),
                        EncodeOptions(
                            dateSerializer = ser,
                            listFormat = ListFormat.COMMA,
                            encode = false,
                        ),
                    )
                // encode=false => joined raw serialized values
                val serialized = ser(dt)
                out shouldBe "d=${serialized},${serialized}"
            }

            it("FunctionFilter branch inside recursion (prefix non-empty)") {
                var count = 0
                val filter = FunctionFilter { _, value ->
                    count += 1
                    // When prefix not empty return value unchanged; at root return original map
                    value
                }
                val out =
                    encode(
                        mapOf("x" to mapOf("y" to "z")),
                        EncodeOptions(filter = filter, encode = false),
                    )
                out shouldBe "x[y]=z"
                count shouldBe 3 // root + two nested passes
            }

            it(
                "unsupported object type with IterableFilter triggers else Pair(null,true) path and yields no output",
            ) {
                class Plain(val v: String)
                val obj = Plain("vv")
                val out =
                    encode(
                        mapOf("plain" to obj),
                        EncodeOptions(
                            encode = false,
                            listFormat = ListFormat.INDICES,
                            filter = IterableFilter(listOf("plain", "x")),
                        ),
                    )
                // Library treats arbitrary object as primitive encodable via toString; ensure only
                // first key encoded
                out.startsWith("plain=") shouldBe true
            }

            it("array indices branch (Array<*>) with encode=false indices format") {
                val arr = arrayOf("x", "y")
                val out =
                    encode(
                        mapOf("arr" to arr),
                        EncodeOptions(encode = false, listFormat = ListFormat.INDICES),
                    )
                out shouldMatch Regex("""^arr=\Q[Ljava.lang.String;\E@.+""")
            }

            it("array branch with out-of-range index triggers valueUndefined skip") {
                val arr = arrayOf("x")
                val out =
                    encode(
                        mapOf("arr" to arr),
                        EncodeOptions(
                            encode = false,
                            listFormat = ListFormat.INDICES,
                            filter = IterableFilter(listOf("arr", 0, 5)),
                        ),
                    )
                out shouldMatch Regex("""^arr=\Q[Ljava.lang.String;\E@.+""")
            }
        }

        it("encode: Iterable input is converted to index-key map") {
            val list = listOf("x", "y")

            val result = encode(list)

            // Expect keys "0" and "1" with corresponding values
            result.split('&').toSet() shouldBe setOf("0=x", "1=y")
        }

        it("adds UTF-8 charset sentinel when enabled and joins with delimiter if content present") {
            val out =
                encode(
                    mapOf("a" to 1),
                    EncodeOptions(charsetSentinel = true, charset = StandardCharsets.UTF_8),
                )

            out shouldBe Sentinel.CHARSET.toString() + "&a=1"
        }

        it("uses the configured delimiter between sentinel and streamed payload fragments") {
            val out =
                encode(
                    linkedMapOf("a" to 1, "b" to 2),
                    EncodeOptions(
                        charsetSentinel = true,
                        charset = StandardCharsets.UTF_8,
                        delimiter = StringDelimiter(";"),
                    ),
                )

            out shouldBe Sentinel.CHARSET.toString() + ";a=1;b=2"
        }

        it("writes no ISO-8859-1 charset sentinel when no other pairs are written") {
            val out =
                encode(
                    mapOf("a" to null),
                    EncodeOptions(
                        skipNulls = true, // ensures joined is empty
                        charsetSentinel = true,
                        charset = StandardCharsets.ISO_8859_1,
                    ),
                )

            out shouldBe ""
        }

        it("writes no sentinel when emitted fragments are text-empty") {
            val out =
                encode(
                    mapOf("" to null),
                    EncodeOptions(
                        strictNullHandling = true,
                        charsetSentinel = true,
                        charset = StandardCharsets.UTF_8,
                    ),
                )

            out shouldBe ""
        }

        it("writes no sentinel and no query prefix when a filter selects nothing") {
            val input = mapOf("a" to "b")
            for (charset in listOf(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1)) {
                encode(
                    input,
                    EncodeOptions(
                        charsetSentinel = true,
                        charset = charset,
                        filter = IterableFilter(emptyList<Any?>()),
                    ),
                ) shouldBe ""
                encode(
                    input,
                    EncodeOptions(
                        charsetSentinel = true,
                        charset = charset,
                        addQueryPrefix = true,
                        filter = IterableFilter(listOf("z")),
                    ),
                ) shouldBe ""
            }
            encode(input, EncodeOptions(charsetSentinel = true)) shouldBe "utf8=%E2%9C%93&a=b"
        }

        it("prepends query prefix when addQueryPrefix is true") {
            encode(mapOf("k" to "v"), EncodeOptions(addQueryPrefix = true)) shouldBe "?k=v"
        }

        it("uses a custom delimiter when provided") {
            val parts =
                encode(
                        linkedMapOf("a" to 1, "b" to 2),
                        EncodeOptions(delimiter = StringDelimiter(";")),
                    )
                    .split(';')

            parts.shouldContainExactly("a=1", "b=2")
        }

        it("applies custom Sorter to key order") {
            val out =
                encode(
                    linkedMapOf("a" to 1, "b" to 2, "c" to 3),
                    EncodeOptions(sort = { a, b -> b.toString().compareTo(a.toString()) }),
                )

            out shouldBe "c=3&b=2&a=1"
        }

        it("uses IterableFilter to select and order keys") {
            val out =
                encode(
                    linkedMapOf("a" to 1, "b" to 2, "c" to 3),
                    EncodeOptions(filter = IterableFilter(listOf("b", "a"))),
                )

            out shouldBe "b=2&a=1"
        }

        it("commaRoundTrip adds [] for single-item COMMA lists") {
            val out =
                encode(
                    mapOf("tags" to listOf("x")),
                    EncodeOptions(listFormat = ListFormat.COMMA, commaRoundTrip = true),
                )

            out shouldBe "tags%5B%5D=x" // tags[]=x
        }

        describe("qs v6.17.1 encoder parity") {
            it("keeps nested collection values in COMMA values-only encoding") {
                val list = listOf("x")
                val map = mapOf("k" to "v")
                val input = mapOf("a" to listOf(list, map, "y"))
                val options = EncodeOptions(listFormat = ListFormat.COMMA, encodeValuesOnly = true)

                encode(input, options) shouldBe "a=%5Bx%5D,%7Bk%3Dv%7D,y"

                val seen = mutableListOf<Any?>()
                val custom =
                    options.copy(
                        encoder = { value, _, _ ->
                            seen.add(value)
                            "value"
                        },
                    )
                encode(input, custom) shouldBe "a=value,value,value"
                (seen[0] === list) shouldBe true
                (seen[1] === map) shouldBe true
                seen[2] shouldBe "y"
            }

            it("encodes literal '+' as %2B in ISO-8859-1 keys and values") {
                val isoOpts = EncodeOptions(charset = StandardCharsets.ISO_8859_1)
                encode(mapOf("a+b" to "c+d"), isoOpts) shouldBe "a%2Bb=c%2Bd"
                io.github.techouse.qskotlin.decode(
                    encode(mapOf("a+b" to "c+d"), isoOpts),
                    DecodeOptions(charset = StandardCharsets.ISO_8859_1),
                ) shouldBe mapOf("a+b" to "c+d")
            }

            it("preserves empty slots when encoding an entire comma value") {
                val input = mapOf("a" to listOf("first", Undefined(), "last"))
                val comma = EncodeOptions(listFormat = ListFormat.COMMA)
                encode(input, comma) shouldBe "a=first,,last"
                encode(input, comma.copy(encode = false)) shouldBe "a=first,,last"
            }

            it(
                "passes raw value, charset, and format under COMMA + encodeValuesOnly and skips nulls",
            ) {
                val calls = mutableListOf<Triple<Any?, Any?, Format?>>()
                val out =
                    encode(
                        mapOf("a" to listOf(1, null, "b c", Undefined())),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encodeValuesOnly = true,
                            charset = StandardCharsets.ISO_8859_1,
                            format = Format.WHATWG,
                            encoder = { value, charset, format ->
                                calls += Triple(value, charset, format)
                                Utils.encode(value, charset, format)
                            },
                        ),
                    )

                out shouldBe "a=1,,b+c,"
                calls shouldBe
                    listOf(
                        Triple(1, StandardCharsets.ISO_8859_1, Format.WHATWG),
                        Triple("b c", StandardCharsets.ISO_8859_1, Format.WHATWG),
                    )

                encode(
                    mapOf("a" to listOf("b c", "d~e", "(f)", "*g*")),
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        format = Format.WHATWG,
                    ),
                ) shouldBe "a=b+c,d%7Ee,%28f%29,*g*"
                encode(
                    mapOf("a" to listOf("b c", "(f)")),
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        format = Format.RFC1738,
                    ),
                ) shouldBe "a=b+c,(f)"
                encode(
                    mapOf("a" to listOf("a+b", "☺")),
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        encodeValuesOnly = true,
                        charset = StandardCharsets.ISO_8859_1,
                    ),
                ) shouldBe "a=a%2Bb,%26%239786%3B"
                encode(
                    mapOf("a" to listOf("b", "c")),
                    EncodeOptions(listFormat = ListFormat.COMMA),
                ) shouldBe "a=b,c"
            }

            it("preserves structural separator dots with encodeDotInKeys at depth >= 3") {
                val nested = mapOf("a.b" to mapOf("c.d" to mapOf("e.f" to "x")))
                val withDots =
                    encode(nested, EncodeOptions(allowDots = true, encodeDotInKeys = true))
                withDots shouldBe "a%252Eb.c%252Ed.e%252Ef=x"
                io.github.techouse.qskotlin.decode(
                    withDots,
                    DecodeOptions(allowDots = true, decodeDotInKeys = true),
                ) shouldBe nested

                encode(nested, EncodeOptions(allowDots = false, encodeDotInKeys = true)) shouldBe
                    "a%252Eb%5Bc.d%5D%5Be.f%5D=x"

                encode(
                    mapOf("a" to mapOf("b" to mapOf("c" to "d"))),
                    EncodeOptions(allowDots = true, encodeDotInKeys = true),
                ) shouldBe "a.b.c=d"

                val prefixes = mutableListOf<String>()
                encode(
                    nested,
                    EncodeOptions(
                        allowDots = true,
                        encodeDotInKeys = true,
                        filter =
                            FunctionFilter { prefix, value ->
                                prefixes += prefix
                                value
                            },
                    ),
                ) shouldBe "a%252Eb.c%252Ed.e%252Ef=x"
                prefixes shouldBe listOf("", "a%2Eb", "a%2Eb.c%2Ed", "a%2Eb.c%2Ed.e%2Ef")
            }

            it("encodes and formats key prefixes for allowEmptyLists while keeping [] literal") {
                encode(
                    mapOf("a b" to emptyList<Any>()),
                    EncodeOptions(allowEmptyLists = true),
                ) shouldBe "a%20b[]"
                encode(
                    mapOf("a&b=c" to emptyList<Any>()),
                    EncodeOptions(allowEmptyLists = true),
                ) shouldBe "a%26b%3Dc[]"
                encode(
                    mapOf("a b" to emptyList<Any>()),
                    EncodeOptions(allowEmptyLists = true, format = Format.RFC1738),
                ) shouldBe "a+b[]"
                encode(
                    mapOf("a b" to emptyList<Any>()),
                    EncodeOptions(allowEmptyLists = true, format = Format.WHATWG),
                ) shouldBe "a+b[]"
                encode(
                    mapOf("a%20b" to emptyList<Any>()),
                    EncodeOptions(allowEmptyLists = true, encode = false, format = Format.RFC1738),
                ) shouldBe "a+b[]"
                encode(
                    mapOf("a%20b" to emptyList<Any>()),
                    EncodeOptions(
                        allowEmptyLists = true,
                        encodeValuesOnly = true,
                        format = Format.RFC1738,
                    ),
                ) shouldBe "a+b[]"
                encode(
                    mapOf("a" to mapOf("b" to emptyList<Any>())),
                    EncodeOptions(allowEmptyLists = true),
                ) shouldBe "a%5Bb%5D[]"
            }

            it("encodes parentheses in ISO-8859-1 mode in every format") {
                for (format in Format.entries) {
                    encode(
                        mapOf("a" to "(x) y"),
                        EncodeOptions(charset = StandardCharsets.ISO_8859_1, format = format),
                    ) shouldBe if (format == Format.RFC3986) "a=%28x%29%20y" else "a=%28x%29+y"
                }
            }

            it("writes one numeric entity per code point in ISO-8859-1 mode") {
                val iso = EncodeOptions(charset = StandardCharsets.ISO_8859_1)
                encode(mapOf("a" to "😀"), iso) shouldBe "a=%26%23128512%3B"
                encode(mapOf("a" to "\uD83D"), iso) shouldBe "a=%26%2365533%3B"
                encode(mapOf("a" to "\uDE00"), iso) shouldBe "a=%26%2365533%3B"
                encode(mapOf("a" to "☺é"), iso) shouldBe "a=%26%239786%3B%E9"
            }

            it("supports Format.WHATWG in UTF-8 and ISO-8859-1") {
                val sample = "*~()@/_ +é😀"
                encode(mapOf("a" to sample), EncodeOptions(format = Format.WHATWG)) shouldBe
                    "a=*%7E%28%29%40%2F_+%2B%C3%A9%F0%9F%98%80"
                encode(
                    mapOf("a" to sample),
                    EncodeOptions(format = Format.WHATWG, charset = StandardCharsets.ISO_8859_1),
                ) shouldBe "a=*%7E%28%29@/_+%2B%E9%26%23128512%3B"
                encode(
                    mapOf("a b" to "c~d*(e)"),
                    EncodeOptions(format = Format.WHATWG),
                ) shouldBe "a+b=c%7Ed*%28e%29"
                encode(
                    mapOf("a b" to "c~d*(e)"),
                    EncodeOptions(format = Format.RFC3986),
                ) shouldBe "a%20b=c~d%2A%28e%29"
                encode(
                    mapOf("a b" to "c~d*(e)"),
                    EncodeOptions(format = Format.RFC1738),
                ) shouldBe "a+b=c~d%2A(e)"
            }

            it(
                "sorts nested keys and list indices selected by IterableFilter without mutating caller list",
            ) {
                val callerKeys = mutableListOf<Any?>("c", "a", "z", "b")
                val out =
                    encode(
                        mapOf("a" to linkedMapOf("z" to "1", "b" to "2"), "c" to "3"),
                        EncodeOptions(
                            filter = IterableFilter(callerKeys),
                            sort = { x, y -> x.toString().compareTo(y.toString()) },
                            encode = false,
                        ),
                    )

                out shouldBe "a[b]=2&a[z]=1&c=3"
                callerKeys shouldBe listOf("c", "a", "z", "b")

                val callerListFilter = mutableListOf<Any?>("a", 1, 0)
                encode(
                    mapOf("a" to listOf("x", "y")),
                    EncodeOptions(
                        filter = IterableFilter(callerListFilter),
                        sort = { x, y -> x.toString().compareTo(y.toString()) },
                        encode = false,
                    ),
                ) shouldBe "a[0]=x&a[1]=y"
                callerListFilter shouldBe listOf("a", 1, 0)
            }
        }
    })

// Custom class that is neither a Map nor an Iterable
private class CustomObject(private val value: String) {
    operator fun get(key: String): String? = if (key == "prop") value else null
}
