package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.fixtures.data.EmptyTestCases
import io.github.techouse.qskotlin.internal.Decoder as InternalDecoder
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.kotest.assertions.throwables.shouldNotThrow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets

class DecodeOptionsAndLimitsSpec :
    DescribeSpec({
        describe("parses empty keys") {
            for (element in EmptyTestCases) {
                it("skips empty string key with ${element["input"]}") {
                    decode(element["input"] as String) shouldBe element["noEmptyKeys"]
                }
            }
        }

        describe("`duplicates` option") {
            it("duplicates: default, combine") {
                decode("foo=bar&foo=baz") shouldBe mapOf("foo" to listOf("bar", "baz"))
            }

            it("duplicates: combine") {
                decode("foo=bar&foo=baz", DecodeOptions(duplicates = Duplicates.COMBINE)) shouldBe
                    mapOf("foo" to listOf("bar", "baz"))
            }

            it("duplicates: combine with listLimit < 0 converts to map") {
                decode(
                    "foo=bar&foo=baz",
                    DecodeOptions(duplicates = Duplicates.COMBINE, listLimit = -1),
                ) shouldBe mapOf("foo" to mapOf("0" to "bar", "1" to "baz"))
            }

            it("duplicates: first") {
                decode("foo=bar&foo=baz", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                    mapOf("foo" to "bar")
            }

            it("duplicates: last") {
                decode("foo=bar&foo=baz", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                    mapOf("foo" to "baz")
            }

            it("bracket notation always combines regardless of duplicates") {
                decode("a=1&a=2&b[]=1&b[]=2", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                    mapOf("a" to "1", "b" to listOf("1", "2"))

                decode("a=1&a=2&b[]=1&b[]=2", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                    mapOf("a" to "2", "b" to listOf("1", "2"))
            }
        }

        describe("strictDepth option - throw cases") {
            it("throws an exception for multiple nested objects with strictDepth: true") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a[b][c][d][e][f][g][h][i]=j",
                        DecodeOptions(depth = 1, strictDepth = true),
                    )
                }
            }

            it("throws an exception for multiple nested lists with strictDepth: true") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode("a[0][1][2][3][4]=b", DecodeOptions(depth = 3, strictDepth = true))
                }
            }

            it("throws an exception for nested maps and lists with strictDepth: true") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode("a[b][c][0][d][e]=f", DecodeOptions(depth = 3, strictDepth = true))
                }
            }

            it("throws an exception for different types of values with strictDepth: true") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a[b][c][d][e]=true&a[b][c][d][f]=42",
                        DecodeOptions(depth = 3, strictDepth = true),
                    )
                }
            }
        }

        describe("strictDepth option - non-throw cases") {
            it("when depth is 0 and strictDepth true, do not throw") {
                shouldNotThrow<Exception> {
                    decode(
                        "a[b][c][d][e]=true&a[b][c][d][f]=42",
                        DecodeOptions(depth = 0, strictDepth = true),
                    )
                }
            }

            it("parses successfully when depth is within the limit with strictDepth: true") {
                decode("a[b]=c", DecodeOptions(depth = 1, strictDepth = true)) shouldBe
                    mapOf("a" to mapOf("b" to "c"))
            }

            it("does not throw an exception when depth exceeds the limit with strictDepth: false") {
                decode("a[b][c][d][e][f][g][h][i]=j", DecodeOptions(depth = 1)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("[c][d][e][f][g][h][i]" to "j")))
            }

            it("parses successfully when depth is within the limit with strictDepth: false") {
                decode("a[b]=c", DecodeOptions(depth = 1)) shouldBe mapOf("a" to mapOf("b" to "c"))
            }

            it("does not throw when depth is exactly at the limit with strictDepth: true") {
                decode("a[b][c]=d", DecodeOptions(depth = 2, strictDepth = true)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("c" to "d")))
            }
        }

        describe("parameter limit") {
            it("does not throw error when within parameter limit") {
                decode(
                    "a=1&b=2&c=3",
                    DecodeOptions(parameterLimit = 5, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to "1", "b" to "2", "c" to "3")
            }

            it("throws error when parameter limit exceeded") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a=1&b=2&c=3&d=4&e=5&f=6",
                        DecodeOptions(parameterLimit = 3, throwOnLimitExceeded = true),
                    )
                }
            }

            it("uses singular wording when parameterLimit is 1 and exceeded") {
                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a=1&b=2",
                            DecodeOptions(parameterLimit = 1, throwOnLimitExceeded = true),
                        )
                    }
                error.message shouldBe "Parameter limit exceeded. Only 1 parameter allowed."
            }

            it("silently truncates when throwOnLimitExceeded is not given") {
                decode("a=1&b=2&c=3&d=4&e=5", DecodeOptions(parameterLimit = 3)) shouldBe
                    mapOf("a" to "1", "b" to "2", "c" to "3")
            }

            it("silently truncates when parameter limit exceeded without error") {
                decode(
                    "a=1&b=2&c=3&d=4&e=5",
                    DecodeOptions(parameterLimit = 3, throwOnLimitExceeded = false),
                ) shouldBe mapOf("a" to "1", "b" to "2", "c" to "3")
            }

            it("ignores empty segments when applying parameter limit") {
                decode("&&a=b", DecodeOptions(parameterLimit = 1)) shouldBe mapOf("a" to "b")
            }

            it("does not count empty segments toward parameter limit when throwOnLimitExceeded") {
                shouldNotThrow<Exception> {
                    decode(
                        "&&a=b",
                        DecodeOptions(parameterLimit = 1, throwOnLimitExceeded = true),
                    ) shouldBe mapOf("a" to "b")
                }
            }

            it("allows unlimited parameters when parameterLimit set to Infinity") {
                decode(
                    "a=1&b=2&c=3&d=4&e=5&f=6",
                    DecodeOptions(parameterLimit = Int.MAX_VALUE),
                ) shouldBe
                    mapOf("a" to "1", "b" to "2", "c" to "3", "d" to "4", "e" to "5", "f" to "6")
            }

            it("filters empty segments with unlimited parameterLimit") {
                decode("&&a=1&&b=2&&", DecodeOptions(parameterLimit = Int.MAX_VALUE)) shouldBe
                    mapOf("a" to "1", "b" to "2")
            }

            it("supports throwOnLimitExceeded when parameterLimit is unlimited") {
                decode(
                    "&&a=1&&b=2&&",
                    DecodeOptions(parameterLimit = Int.MAX_VALUE, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to "1", "b" to "2")
            }
        }

        describe("list limit tests") {
            it("does not throw error when list is within limit") {
                decode(
                    "a[]=1&a[]=2&a[]=3",
                    DecodeOptions(listLimit = 5, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to listOf("1", "2", "3"))
            }

            it("throws error when list limit exceeded") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a[]=1&a[]=2&a[]=3&a[]=4",
                        DecodeOptions(listLimit = 3, throwOnLimitExceeded = true),
                    )
                }
            }

            it("converts list to map if length is greater than limit") {
                decode(
                    "a[1]=1&a[2]=2&a[3]=3&a[4]=4&a[5]=5&a[6]=6",
                    DecodeOptions(listLimit = 5),
                ) shouldBe
                    mapOf(
                        "a" to
                            mapOf(
                                "1" to "1",
                                "2" to "2",
                                "3" to "3",
                                "4" to "4",
                                "5" to "5",
                                "6" to "6",
                            ),
                    )
            }

            it("handles list limit of zero correctly") {
                decode("a[]=1&a[]=2", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("0" to "1", "1" to "2"))
            }

            it("handles negative list limit without throwing") {
                decode(
                    "a[]=1&a[]=2",
                    DecodeOptions(listLimit = -1, throwOnLimitExceeded = false),
                ) shouldBe mapOf("a" to mapOf("0" to "1", "1" to "2"))
            }

            it("throws on negative list limit when throwOnLimitExceeded=true") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a[]=1&a[]=2",
                        DecodeOptions(listLimit = -1, throwOnLimitExceeded = true),
                    )
                }
            }

            it("applies list limit to nested lists") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a[0][]=1&a[0][]=2&a[0][]=3&a[0][]=4",
                        DecodeOptions(listLimit = 3, throwOnLimitExceeded = true),
                    )
                }
            }

            it("enforces cumulative comma growth across duplicate keys") {
                val options =
                    DecodeOptions(comma = true, listLimit = 5, throwOnLimitExceeded = true)

                shouldThrow<IndexOutOfBoundsException> { decode("a=1,2,3&a=4,5,6", options) }
                shouldThrow<IndexOutOfBoundsException> {
                    decode("a=v,v,v,v,v&a=v,v,v,v,v&a=v,v,v,v,v", options)
                }
            }

            it("enforces duplicate and mixed list growth at the boundary") {
                val options = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)

                shouldThrow<IndexOutOfBoundsException> { decode("a=x&a=y", options) }
                shouldThrow<IndexOutOfBoundsException> { decode("a[]=x&a[]=y", options) }
                shouldThrow<IndexOutOfBoundsException> { decode("a=x&a[0]=y", options) }
                shouldThrow<IndexOutOfBoundsException> { decode("a[0]=x&a=y", options) }
                shouldThrow<IndexOutOfBoundsException> { decode("a[0]=x&a[]=y", options) }
            }

            it("converts cumulative and mixed list growth to overflow maps") {
                val options = DecodeOptions(listLimit = 1)
                val expected = mapOf("a" to mapOf("0" to "x", "1" to "y"))

                decode("a=x&a[0]=y", options) shouldBe expected
                decode("a[0]=x&a=y", options) shouldBe expected
                decode("a[0]=x&a[]=y", options) shouldBe expected
                decode("a[0]=x&a[1]=y&a=z", options) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z"))
                decode("a[0]=x&a[1]=y&a[]=z", options) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z"))

                decode("a=1,2,3&a=4,5,6", DecodeOptions(comma = true, listLimit = 5)) shouldBe
                    mapOf(
                        "a" to
                            mapOf(
                                "0" to "1",
                                "1" to "2",
                                "2" to "3",
                                "3" to "4",
                                "4" to "5",
                                "5" to "6",
                            ),
                    )

                decode("a=1,2,3&a=4,5", DecodeOptions(comma = true, listLimit = 2)) shouldBe
                    mapOf("a" to mapOf("0" to "1", "1" to "2", "2" to "3", "3" to "4", "4" to "5"))
            }

            it("spreads successive comma groups into an already-overflowed map") {
                val options = DecodeOptions(comma = true, listLimit = 5)
                val query = "a=1,2,3,4,5,6&a=7,8"
                decode(query, options) shouldBe
                    mapOf("a" to (0..7).associate { it.toString() to (it + 1).toString() })
                decode("$query&a=9,10", options) shouldBe
                    mapOf("a" to (0..9).associate { it.toString() to (it + 1).toString() })
            }

            it(
                "flattens an oversized later flat comma group into the overflow map, matching qs 6.17.2",
            ) {
                val options = DecodeOptions(comma = true, listLimit = 1)
                val query = "a=x,y&a=z,w"
                val first = mapOf("0" to "x", "1" to "y")
                val last = mapOf("0" to "z", "1" to "w")

                decode(query, options) shouldBe mapOf("a" to first + mapOf("2" to "z", "3" to "w"))
                decode(query, options.copy(duplicates = Duplicates.FIRST)) shouldBe
                    mapOf("a" to first)
                decode(query, options.copy(duplicates = Duplicates.LAST)) shouldBe
                    mapOf("a" to last)
                decode("a=x&a=y,z", options) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z"))
                decode("a[]=x,y&a[]=z,w", options) shouldBe
                    mapOf("a" to mapOf("0" to listOf("x", "y"), "1" to listOf("z", "w")))
            }

            it("preserves one nesting level for bracket comma groups appended after overflow") {
                decode(
                    "a[]=1&a[]=2&a[]=3&a[]=4,5",
                    DecodeOptions(comma = true, listLimit = 2),
                ) shouldBe
                    mapOf("a" to mapOf("0" to "1", "1" to "2", "2" to "3", "3" to listOf("4", "5")))
            }

            it("merges mixed list elements by index before enforcing the limit") {
                val query = "a[0][x]=1&a[1]=q&a[0][y]=2"
                val expected = mapOf("a" to listOf(mapOf("x" to "1", "y" to "2"), "q"))

                decode(query, DecodeOptions(listLimit = 2)) shouldBe expected
                decode(query, DecodeOptions(listLimit = 2, throwOnLimitExceeded = true)) shouldBe
                    expected

                val sparseQuery = "a[1][x]=1&a[1][z]=3&b=y"
                val sparseExpected = mapOf("a" to listOf(mapOf("x" to "1", "z" to "3")), "b" to "y")

                decode(sparseQuery, DecodeOptions(listLimit = 2)) shouldBe sparseExpected
                decode(
                    sparseQuery,
                    DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                ) shouldBe sparseExpected
            }

            it("keeps exact-limit and bracketed comma groups as lists") {
                decode(
                    "a=1,2,3&a=4",
                    DecodeOptions(comma = true, listLimit = 4, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to listOf("1", "2", "3", "4"))

                decode(
                    "a[]=1,2,3&a[]=4,5,6",
                    DecodeOptions(comma = true, listLimit = 3, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to listOf(listOf("1", "2", "3"), listOf("4", "5", "6")))
            }

            it("rejects oversized bracket comma groups before value decoding") {
                var decodedValues = 0
                val decoder = Decoder { value, charset, kind ->
                    if (kind == DecodeKind.VALUE) decodedValues += 1
                    Utils.decode(value, charset)
                }
                val options =
                    DecodeOptions(
                        comma = true,
                        listLimit = 3,
                        throwOnLimitExceeded = true,
                        decoder = decoder,
                    )

                for (query in listOf("a[]=1,2,3,4", "a[b][]=1,2,3,4", "a[][]=1,2,3,4")) {
                    shouldThrow<IndexOutOfBoundsException> { decode(query, options) }
                        .message shouldBe "List limit exceeded. Only 3 elements allowed in a list."
                }
                decodedValues shouldBe 0

                for (duplicates in listOf(Duplicates.FIRST, Duplicates.LAST)) {
                    shouldThrow<IndexOutOfBoundsException> {
                        decode("a[]=5&a[]=1,2,3,4", options.copy(duplicates = duplicates))
                    }
                }
                // The preceding scalar is decoded, but the oversized groups are not.
                decodedValues shouldBe 2
            }

            it("checks inner comma groups independently from the outer bracket list") {
                val strict = DecodeOptions(comma = true, listLimit = 3, throwOnLimitExceeded = true)
                decode("a[]=1,2,3&a[]=4,5,6&a[]=7", strict) shouldBe
                    mapOf("a" to listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), "7"))
                shouldThrow<IndexOutOfBoundsException> { decode(mapOf("a" to "1,2,3,4"), strict) }
                decode(mapOf("a" to "1,2,3"), strict) shouldBe mapOf("a" to listOf("1", "2", "3"))
                decode("a[]=1,2,3,4", strict.copy(throwOnLimitExceeded = false)) shouldBe
                    mapOf("a" to listOf(listOf("1", "2", "3", "4")))
            }

            it("throws before decoding an oversized flat comma value") {
                var decodedValues = 0
                val decoder = Decoder { value, charset, kind ->
                    if (kind == DecodeKind.VALUE) decodedValues += 1
                    Utils.decode(value, charset)
                }

                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a=1,2",
                        DecodeOptions(
                            comma = true,
                            listLimit = 1,
                            throwOnLimitExceeded = true,
                            decoder = decoder,
                        ),
                    )
                }
                decodedValues shouldBe 0
            }

            it("does not disable list parsing based on top-level parameter count") {
                val options = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)

                decode("a[0]=x&b=y", options) shouldBe mapOf("a" to listOf("x"), "b" to "y")
                decode("a[0]=x&b=y&c=z", options) shouldBe
                    mapOf("a" to listOf("x"), "b" to "y", "c" to "z")
            }
        }

        describe("encoded dot behavior in keys (%2E / %2e) - comprehensive coverage") {
            it(
                "allowDots=false, decodeDotInKeys=false: encoded dots decode to literal '.'; no dot-splitting",
            ) {
                decode(
                    "a%2Eb=c",
                    DecodeOptions(allowDots = false, decodeDotInKeys = false),
                ) shouldBe mapOf("a.b" to "c")
                decode(
                    "a%2eb=c",
                    DecodeOptions(allowDots = false, decodeDotInKeys = false),
                ) shouldBe mapOf("a.b" to "c")
            }

            it(
                "allowDots=true, decodeDotInKeys=false: double-encoded dots are preserved inside segments; encoded and plain dots split",
            ) {
                // Plain dot splits
                decode("a.b=c", DecodeOptions(allowDots = true, decodeDotInKeys = false)) shouldBe
                    mapOf("a" to mapOf("b" to "c"))
                // Encoded dot stays encoded inside segment (no extra split)
                decode(
                    "name%252Eobj.first=John",
                    DecodeOptions(allowDots = true, decodeDotInKeys = false),
                ) shouldBe mapOf("name%2Eobj" to mapOf("first" to "John"))
                // Lowercase variant inside first segment
                decode(
                    "a%2eb.c=d",
                    DecodeOptions(allowDots = true, decodeDotInKeys = false),
                ) shouldBe mapOf("a" to mapOf("b" to mapOf("c" to "d")))
            }

            it(
                "allowDots=true, decodeDotInKeys=true: encoded dots become literal '.' inside a segment (no extra split)",
            ) {
                decode(
                    "name%252Eobj.first=John",
                    DecodeOptions(allowDots = true, decodeDotInKeys = true),
                ) shouldBe mapOf("name.obj" to mapOf("first" to "John"))
                // Double-encoded single segment becomes a literal dot after post-split mapping
                decode(
                    "a%252Eb=c",
                    DecodeOptions(allowDots = true, decodeDotInKeys = true),
                ) shouldBe mapOf("a.b" to "c")
                // Lowercase mapping as well
                decode("a[%2e]=x", DecodeOptions(allowDots = true, decodeDotInKeys = true)) shouldBe
                    mapOf("a" to mapOf("." to "x"))
            }

            it("bracket segment: %2E mapped based on decodeDotInKeys; case-insensitive") {
                // When disabled, keep %2E literal (no conversion)
                decode(
                    "a[%2E]=x",
                    DecodeOptions(allowDots = false, decodeDotInKeys = false),
                ) shouldBe mapOf("a" to mapOf("." to "x"))
                decode(
                    "a[%2e]=x",
                    DecodeOptions(allowDots = true, decodeDotInKeys = false),
                ) shouldBe mapOf("a" to mapOf("." to "x"))
                // When enabled, convert to '.' regardless of case
                decode("a[%2E]=x", DecodeOptions(allowDots = true, decodeDotInKeys = true)) shouldBe
                    mapOf("a" to mapOf("." to "x"))
                shouldThrow<IllegalArgumentException> {
                        decode("a[%2e]=x", DecodeOptions(allowDots = false, decodeDotInKeys = true))
                    }
                    .message shouldBe "decodeDotInKeys requires allowDots to be true"
            }

            it("bare-key (no '='): behavior matches key decoding path") {
                // allowDots=false → %2E decodes to '.'; no splitting because allowDots=false
                decode(
                    "a%2Eb",
                    DecodeOptions(
                        allowDots = false,
                        decodeDotInKeys = false,
                        strictNullHandling = true,
                    ),
                ) shouldBe mapOf("a.b" to null)
                // allowDots=true & decodeDotInKeys=false → keep %2E inside key segment
                decode("a%2Eb", DecodeOptions(allowDots = true, decodeDotInKeys = false)) shouldBe
                    mapOf("a" to mapOf("b" to ""))
            }

            it("depth=0 with allowDots=true: normalizes dots but does not split key") {
                decode("a.b=c", DecodeOptions(allowDots = true, depth = 0)) shouldBe
                    mapOf("a[b]" to "c")
            }

            it("top-level dot→bracket conversion guardrails: leading/trailing/double dots") {
                // Leading dot: ".a" should yield { "a": ... } when allowDots=true
                decode(".a=x", DecodeOptions(allowDots = true, decodeDotInKeys = false)) shouldBe
                    mapOf("a" to "x")

                // Trailing dot: "a." should NOT create an empty bracket segment; remains literal
                decode("a.=x", DecodeOptions(allowDots = true, decodeDotInKeys = false)) shouldBe
                    mapOf("a." to "x")

                // Double dots: only the second dot (before a token) causes a split; the empty
                // middle
                // segment is preserved as a literal dot in the parent key (no `[]` is created)
                decode("a..b=x", DecodeOptions(allowDots = true, decodeDotInKeys = false)) shouldBe
                    mapOf("a." to mapOf("b" to "x"))
            }

            describe("C# parity: encoded dot behavior in keys (%2E / %2e)") {
                it(
                    "top-level: allowDots=true, decodeDotInKeys=true → plain dot splits; encoded dot also splits (upper/lower)",
                ) {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)

                    decode("a.b=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                    decode("a%2Eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                    decode("a%2eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                }

                it(
                    "top-level: allowDots=true, decodeDotInKeys=false → encoded dot also splits (upper/lower)",
                ) {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = false)

                    decode("a%2Eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                    decode("a%2eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                }

                it("allowDots=false, decodeDotInKeys=true is invalid") {
                    shouldThrow<IllegalArgumentException> {
                        decode("a%2Eb=c", DecodeOptions(allowDots = false, decodeDotInKeys = true))
                    }
                }

                it("bracket segment: maps to '.' when decodeDotInKeys=true (case-insensitive)") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)

                    decode("a[%2E]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                    decode("a[%2e]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                }

                it(
                    "bracket segment: when decodeDotInKeys=false, percent-decoding inside brackets yields '.' (case-insensitive)",
                ) {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = false)

                    // Note: key-decoder percent-decodes inside brackets, so %2E → "."
                    decode("a[%2E]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                    decode("a[%2e]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                }

                it("value tokens always decode %2E → '.'") {
                    decode("x=%2E") shouldBe mapOf("x" to ".")
                }

                it(
                    "latin1: allowDots=true, decodeDotInKeys=true behaves like UTF-8 for top-level & bracket segment",
                ) {
                    val opt =
                        DecodeOptions(
                            allowDots = true,
                            decodeDotInKeys = true,
                            charset = StandardCharsets.ISO_8859_1,
                        )

                    decode("a%2Eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                    decode("a[%2E]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                }

                it(
                    "latin1: allowDots=true, decodeDotInKeys=false also splits top-level and decodes inside brackets",
                ) {
                    val opt =
                        DecodeOptions(
                            allowDots = true,
                            decodeDotInKeys = false,
                            charset = StandardCharsets.ISO_8859_1,
                        )

                    decode("a%2Eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                    decode("a[%2E]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                }

                it("DecodeOptions.decode (KEY): percent-decoding applies inside brackets") {
                    val o1 = DecodeOptions(allowDots = false, decodeDotInKeys = false)
                    val o2 = DecodeOptions(allowDots = true, decodeDotInKeys = false)

                    o1.decode("a[%2Eb]", StandardCharsets.UTF_8, DecodeKind.KEY) shouldBe "a[.b]"
                    o1.decode("a[b%2Ec]", StandardCharsets.UTF_8, DecodeKind.KEY) shouldBe "a[b.c]"

                    o2.decode("a[%2Eb]", StandardCharsets.UTF_8, DecodeKind.KEY) shouldBe "a[.b]"
                    o2.decode("a[b%2Ec]", StandardCharsets.UTF_8, DecodeKind.KEY) shouldBe "a[b.c]"
                }

                it(
                    "mixed-case encoded brackets + encoded dot after brackets (allowDots=true, decodeDotInKeys=true)",
                ) {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)

                    // Uppercase
                    decode("a%5Bb%5D%5Bc%5D%2Ed=x", opt) shouldBe
                        mapOf("a" to mapOf("b" to mapOf("c" to mapOf("d" to "x"))))
                    // Lowercase
                    decode("a%5bb%5d%5bc%5d%2ed=x", opt) shouldBe
                        mapOf("a" to mapOf("b" to mapOf("c" to mapOf("d" to "x"))))
                }

                it("nested brackets inside a bracket segment (balanced as one segment)") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)

                    // "a[b%5Bc%5D].e=x" → key "b[c]" stays a single segment; then ".e" splits
                    // (allowDots)
                    decode("a[b%5Bc%5D].e=x", opt) shouldBe
                        mapOf("a" to mapOf("b[c]" to mapOf("e" to "x")))
                }

                it(
                    "mixed-case encoded brackets + encoded dot with allowDots=false & decodeDotInKeys=true throws",
                ) {
                    shouldThrow<IllegalArgumentException> {
                        decode(
                            "a%5Bb%5D%5Bc%5D%2Ed=x",
                            DecodeOptions(allowDots = false, decodeDotInKeys = true),
                        )
                    }
                }

                it("top-level encoded dot splits when allowDots=true, decodeDotInKeys=true") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)
                    decode("a%2Eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                }

                it("top-level encoded dot also splits when allowDots=true, decodeDotInKeys=false") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = false)
                    decode("a%2Eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                }

                it(
                    "top-level encoded dot does not split when allowDots=false, decodeDotInKeys=false",
                ) {
                    val opt = DecodeOptions(allowDots = false, decodeDotInKeys = false)
                    decode("a%2Eb=c", opt) shouldBe mapOf("a.b" to "c")
                }

                it("bracket then encoded dot to next segment with allowDots=true") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)

                    decode("a[b]%2Ec=x", opt) shouldBe mapOf("a" to mapOf("b" to mapOf("c" to "x")))
                    decode("a[b]%2ec=x", opt) shouldBe mapOf("a" to mapOf("b" to mapOf("c" to "x")))
                }

                it("mixed-case: top-level encoded dot then bracket with allowDots=true") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)
                    decode("a%2E[b]=x", opt) shouldBe mapOf("a." to mapOf("b" to "x"))
                }

                it(
                    "top-level lowercase encoded dot splits when allowDots=true (decodeDotInKeys=false)",
                ) {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = false)
                    decode("a%2eb=c", opt) shouldBe mapOf("a" to mapOf("b" to "c"))
                }

                it("dot before index with allowDots=true: index remains index") {
                    val opt = DecodeOptions(allowDots = true)
                    decode("foo[0].baz[0]=15&foo[0].bar=2", opt) shouldBe
                        mapOf("foo" to listOf(mapOf("baz" to listOf("15"), "bar" to "2")))
                }

                it("trailing dot ignored when allowDots=true") {
                    val opt = DecodeOptions(allowDots = true)
                    decode("user.email.=x", opt) shouldBe mapOf("user" to mapOf("email" to "x"))
                }

                it(
                    "bracket segment: encoded dot mapped to '.' (allowDots=true, decodeDotInKeys=true)",
                ) {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)
                    decode("a[%2E]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                    decode("a[%2e]=x", opt) shouldBe mapOf("a" to mapOf("." to "x"))
                }

                it("top-level encoded dot before bracket (lowercase) with allowDots=true") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)
                    // Node qs 6.17.2 keeps a dot that is followed by a bracket in the key
                    decode("a%2e[b]=x", opt) shouldBe mapOf("a." to mapOf("b" to "x"))
                }

                it("plain dot before bracket with allowDots=true") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)
                    // Node qs 6.17.2: `a.[b]` is `{"a." => {"b" => "x"}}`
                    decode("a.[b]=x", opt) shouldBe mapOf("a." to mapOf("b" to "x"))
                }

                it("kind-aware decoder receives KEY for top-level and bracketed keys") {
                    val calls = mutableListOf<Pair<String?, DecodeKind>>()
                    val opt =
                        DecodeOptions(
                            allowDots = true,
                            decodeDotInKeys = true,
                            decoder =
                                Decoder { s, _, kind ->
                                    calls.add(s to (kind ?: DecodeKind.VALUE))
                                    s
                                },
                        )

                    decode("a%2Eb=c&a[b]=d", opt)

                    calls.any {
                        it.second == DecodeKind.KEY && (it.first == "a%2Eb" || it.first == "a[b]")
                    } shouldBe true
                    calls.any {
                        it.second == DecodeKind.VALUE && (it.first == "c" || it.first == "d")
                    } shouldBe true
                }
            }
        }

        describe("splitKeyIntoSegments — remainder wrapping & strictDepth behavior") {
            it("allowDots=true, depth=1: wrap the remainder from the next unprocessed bracket") {
                // "a.b.c" -> dot-to-bracket first => "a[b][c]"
                // With maxDepth=1, we collect "[b]" and then wrap the remainder "[c]" as "[[c]]"
                val segs =
                    InternalDecoder.splitKeyIntoSegments(
                        originalKey = "a.b.c",
                        allowDots = true,
                        maxDepth = 1,
                        strictDepth = false,
                    )
                segs shouldBe listOf("a", "[b]", "[[c]]")
            }

            it(
                "bracketed input, depth=2: collect two groups, wrap remainder as a single synthetic segment",
            ) {
                // "a[b][c][d]" with maxDepth=2 -> ["a", "[b]", "[c]", "[[d]]"]
                val segs =
                    InternalDecoder.splitKeyIntoSegments(
                        originalKey = "a[b][c][d]",
                        allowDots = false,
                        maxDepth = 2,
                        strictDepth = false,
                    )
                segs shouldBe listOf("a", "[b]", "[c]", "[[d]]")
            }

            it(
                "unterminated bracket group: do not throw even with strictDepth=true; wrap raw remainder",
            ) {
                // Unterminated after first '[': "a[b[c" -> ["a", "[[b[c]"]
                val segs =
                    InternalDecoder.splitKeyIntoSegments(
                        originalKey = "a[b[c",
                        allowDots = false,
                        maxDepth = 5,
                        strictDepth = true,
                    )
                segs shouldBe listOf("a", "[[b[c]")
            }

            it("strictDepth=true: well-formed depth overflow raises IndexOutOfBoundsException") {
                // Well-formed: "a[b][c][d]" with maxDepth=2 should overflow and throw
                shouldThrow<IndexOutOfBoundsException> {
                    InternalDecoder.splitKeyIntoSegments(
                        originalKey = "a[b][c][d]",
                        allowDots = false,
                        maxDepth = 2,
                        strictDepth = true,
                    )
                }
            }

            it("depth=0: normalize dots and return one key segment") {
                val segs1 =
                    InternalDecoder.splitKeyIntoSegments(
                        originalKey = "a.b.c",
                        allowDots = true,
                        maxDepth = 0,
                        strictDepth = false,
                    )
                segs1 shouldBe listOf("a[b][c]")

                val segs2 =
                    InternalDecoder.splitKeyIntoSegments(
                        originalKey = "a[b][c]",
                        allowDots = false,
                        maxDepth = 0,
                        strictDepth = false,
                    )
                segs2 shouldBe listOf("a[b][c]")
            }
        }

        it("decode: Map input converts non-string keys to strings") {
            val input: Map<Any, Any> = linkedMapOf(1 to "a", true to "b")

            val out = decode(input)

            out.keys.shouldContainAll("1", "true")
            out["1"] shouldBe "a"
            out["true"] shouldBe "b"
        }

        it("decode: an empty key of Map input adds nothing") {
            decode(mapOf("" to "1")) shouldBe emptyMap<String, Any?>()
            decode(mapOf("" to "1", "a" to "2")) shouldBe mapOf("a" to "2")
            decode(mapOf("" to listOf("1"), "[]" to "x")) shouldBe mapOf("0" to "x")
        }

        it("returns empty map for null, empty string, and empty map inputs") {
            decode(null) shouldBe emptyMap()
            decode("") shouldBe emptyMap()
            decode(emptyMap<String, Any?>()) shouldBe emptyMap()
        }
    })
