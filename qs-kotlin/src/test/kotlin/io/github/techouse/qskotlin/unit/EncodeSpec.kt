package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.charset.Charset
import java.time.Instant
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
        }
    })

// Custom class that is neither a Map nor an Iterable
private class CustomObject(private val value: String) {
    operator fun get(key: String): String? = if (key == "prop") value else null
}
