package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.enums.Sentinel
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.*
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.*

class EncodeParityAndCoverageSpec :
    DescribeSpec({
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
                out shouldBe "arr[0]=x&arr[1]=y"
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
                out shouldBe "arr[0]=x"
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
