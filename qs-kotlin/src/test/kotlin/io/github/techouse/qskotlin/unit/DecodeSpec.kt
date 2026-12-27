package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.fixtures.data.EmptyTestCases
import io.github.techouse.qskotlin.internal.Decoder as InternalDecoder
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.github.techouse.qskotlin.models.Delimiter
import io.github.techouse.qskotlin.models.RegexDelimiter
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldNotThrow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedList
import java.util.SortedMap
import java.util.TreeMap
import kotlin.time.Duration.Companion.seconds

class DecodeSpec :
    DescribeSpec({
        describe("decode") {
            it("throws IllegalArgumentException when parameter limit is not positive") {
                shouldThrow<IllegalArgumentException> {
                    decode("a=b&c=d", DecodeOptions(parameterLimit = 0))
                }
            }

            it("Nested list handling in parseObject method") {
                // This test targets nested list handling in the parseObject method
                // We need to create a scenario where value is a List and parentKey exists in the
                // list

                // First, create a list with a nested list at index 0
                val list = listOf(listOf("nested"))

                // Convert to a query string
                val queryString = encode(mapOf("a" to list))

                // Now decode it back, which should exercise the code path we're targeting
                val result = decode(queryString)

                // Verify the result
                result shouldBe mapOf("a" to listOf(listOf("nested")))

                // Try another approach with a more complex structure
                // This creates a query string like 'a[0][0]=value'
                val result2 = decode("a[0][0]=value", DecodeOptions(depth = 5))

                // This should create a nested list structure
                result2 shouldBe mapOf("a" to listOf(listOf("value")))

                // Try a more complex approach that should trigger the specific code path
                // First, create a query string that will create a list with a specific index
                val queryString3 = "a[0][]=first&a[0][]=second"

                // Now decode it, which should create a list with a nested list
                val result3 = decode(queryString3)

                // Verify the result
                result3 shouldBe mapOf("a" to listOf(listOf("first", "second")))

                // Now try to add to the existing list
                val queryString4 = "a[0][2]=third"

                // Decode it with the existing result as the input
                val result4 = decode(queryString4)

                // Verify the result
                result4 shouldBe mapOf("a" to listOf(listOf("third")))
            }

            it("throws IllegalArgumentException if the input is not a String or a Map") {
                shouldThrow<IllegalArgumentException> { decode(123) }
            }

            it("parses a simple string") {
                decode("0=foo") shouldBe mapOf("0" to "foo")
                decode("foo=c++") shouldBe mapOf("foo" to "c  ")
                decode("a[>=]=23") shouldBe mapOf("a" to mapOf(">=" to "23"))
                decode("a[<=>]==23") shouldBe mapOf("a" to mapOf("<=>" to "=23"))
                decode("a[==]=23") shouldBe mapOf("a" to mapOf("==" to "23"))
                decode("foo", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("foo" to null)
                decode("foo") shouldBe mapOf("foo" to "")
                decode("foo=") shouldBe mapOf("foo" to "")
                decode("foo=bar") shouldBe mapOf("foo" to "bar")
                decode(" foo = bar = baz ") shouldBe mapOf(" foo " to " bar = baz ")
                decode("foo=bar=baz") shouldBe mapOf("foo" to "bar=baz")
                decode("foo=bar&bar=baz") shouldBe mapOf("foo" to "bar", "bar" to "baz")
                decode("foo2=bar2&baz2=") shouldBe mapOf("foo2" to "bar2", "baz2" to "")
                decode("foo=bar&baz", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("foo" to "bar", "baz" to null)
                decode("foo=bar&baz") shouldBe mapOf("foo" to "bar", "baz" to "")
                decode("cht=p3&chd=t:60,40&chs=250x100&chl=Hello|World") shouldBe
                    mapOf(
                        "cht" to "p3",
                        "chd" to "t:60,40",
                        "chs" to "250x100",
                        "chl" to "Hello|World",
                    )
            }

            it("ignores empty segments and empty keys") {
                decode("a=b&&c=d") shouldBe mapOf("a" to "b", "c" to "d")
                decode("a=b&") shouldBe mapOf("a" to "b")
                decode("=a") shouldBe emptyMap()
                decode("a=b&=c&d=e") shouldBe mapOf("a" to "b", "d" to "e")
            }

            it("preserves flat query behavior for non-structured keys") {
                decode("k0=v0&k1=v1&k2=v2") shouldBe mapOf("k0" to "v0", "k1" to "v1", "k2" to "v2")
            }

            it("preserves flat query behavior with comma and duplicate keys") {
                decode("a=1,2&a=3", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf("1", "2", "3"))
            }

            it("preserves flat query behavior with charset sentinel enabled") {
                decode(
                    "utf8=%E2%9C%93&k0=v0&k1=v1",
                    DecodeOptions(charsetSentinel = true, charset = StandardCharsets.ISO_8859_1),
                ) shouldBe mapOf("k0" to "v0", "k1" to "v1")
            }

            it("preserves mixed flat and structured key merge behavior") {
                decode("a=1&a[b]=2") shouldBe mapOf("a" to listOf("1", mapOf("b" to "2")))
            }

            it("comma: false") {
                decode("a[]=b&a[]=c") shouldBe mapOf("a" to listOf("b", "c"))
                decode("a[0]=b&a[1]=c") shouldBe mapOf("a" to listOf("b", "c"))
                decode("a=b,c") shouldBe mapOf("a" to "b,c")
                decode("a=b&a=c") shouldBe mapOf("a" to listOf("b", "c"))
            }

            it("comma: true") {
                decode("a[]=b&a[]=c", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf("b", "c"))
                decode("a[0]=b&a[1]=c", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf("b", "c"))
                decode("a=b,c", DecodeOptions(comma = true)) shouldBe mapOf("a" to listOf("b", "c"))
                decode("a=b&a=c", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf("b", "c"))
            }

            it("comma: true with list limit exceeded throws error") {
                shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a=b,c,d,e,f",
                            DecodeOptions(comma = true, throwOnLimitExceeded = true, listLimit = 3),
                        )
                    }
                    .message shouldBe "List limit exceeded. Only 3 elements allowed in a list."
            }

            it("comma: true converts to a map when list limit exceeded without throwing") {
                decode(
                    "a=b,c",
                    DecodeOptions(comma = true, throwOnLimitExceeded = false, listLimit = 1),
                ) shouldBe mapOf("a" to mapOf("0" to "b", "1" to "c"))
            }

            it("comma: true applies list limit after bracket list wrapping") {
                decode(
                    "a[]=b,c,d",
                    DecodeOptions(comma = true, throwOnLimitExceeded = false, listLimit = 0),
                ) shouldBe mapOf("a" to mapOf("0" to listOf("b", "c", "d")))
            }

            it("comma: true treats negative list limit as exceeded") {
                decode(
                    "a=b,c",
                    DecodeOptions(comma = true, throwOnLimitExceeded = false, listLimit = -1),
                ) shouldBe mapOf("a" to mapOf("0" to "b", "1" to "c"))
            }

            it("comma: true counts existing list length across duplicates") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a=b,c&a=d",
                        DecodeOptions(comma = true, throwOnLimitExceeded = true, listLimit = 2),
                    )
                }
            }

            it("comma: true preserves duplicate comma values as a map when over list limit") {
                decode(
                    "a=b,c&a=d,e",
                    DecodeOptions(comma = true, throwOnLimitExceeded = false, listLimit = 2),
                ) shouldBe mapOf("a" to mapOf("0" to "b", "1" to "c", "2" to "d", "3" to "e"))
            }

            it("allows enabling dot notation") {
                decode("a.b=c") shouldBe mapOf("a.b" to "c")
                decode("a.b=c", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a" to mapOf("b" to "c"))
            }

            it("decode dot keys correctly") {
                decode(
                    "name%252Eobj.first=John&name%252Eobj.last=Doe",
                    DecodeOptions(allowDots = false, decodeDotInKeys = false),
                ) shouldBe mapOf("name%2Eobj.first" to "John", "name%2Eobj.last" to "Doe")
                decode(
                    "name.obj.first=John&name.obj.last=Doe",
                    DecodeOptions(allowDots = true, decodeDotInKeys = false),
                ) shouldBe
                    mapOf("name" to mapOf("obj" to mapOf("first" to "John", "last" to "Doe")))
                decode(
                    "name%252Eobj.first=John&name%252Eobj.last=Doe",
                    DecodeOptions(allowDots = true, decodeDotInKeys = false),
                ) shouldBe mapOf("name%2Eobj" to mapOf("first" to "John", "last" to "Doe"))
                decode(
                    "name%252Eobj.first=John&name%252Eobj.last=Doe",
                    DecodeOptions(allowDots = true, decodeDotInKeys = true),
                ) shouldBe mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe"))
                decode(
                    "name%252Eobj%252Esubobject.first%252Egodly%252Ename=John&name%252Eobj%252Esubobject.last=Doe",
                    DecodeOptions(allowDots = false, decodeDotInKeys = false),
                ) shouldBe
                    mapOf(
                        "name%2Eobj%2Esubobject.first%2Egodly%2Ename" to "John",
                        "name%2Eobj%2Esubobject.last" to "Doe",
                    )
                decode(
                    "name.obj.subobject.first.godly.name=John&name.obj.subobject.last=Doe",
                    DecodeOptions(allowDots = true, decodeDotInKeys = false),
                ) shouldBe
                    mapOf(
                        "name" to
                            mapOf(
                                "obj" to
                                    mapOf(
                                        "subobject" to
                                            mapOf(
                                                "first" to
                                                    mapOf("godly" to mapOf("name" to "John")),
                                                "last" to "Doe",
                                            ),
                                    ),
                            ),
                    )
                decode(
                    "name%252Eobj%252Esubobject.first%252Egodly%252Ename=John&name%252Eobj%252Esubobject.last=Doe",
                    DecodeOptions(allowDots = true, decodeDotInKeys = true),
                ) shouldBe
                    mapOf(
                        "name.obj.subobject" to
                            mapOf("first.godly.name" to "John", "last" to "Doe"),
                    )
                decode("name%252Eobj.first=John&name%252Eobj.last=Doe") shouldBe
                    mapOf("name%2Eobj.first" to "John", "name%2Eobj.last" to "Doe")
                decode(
                    "name%252Eobj.first=John&name%252Eobj.last=Doe",
                    DecodeOptions(decodeDotInKeys = false),
                ) shouldBe mapOf("name%2Eobj.first" to "John", "name%2Eobj.last" to "Doe")
                decode(
                    "name%252Eobj.first=John&name%252Eobj.last=Doe",
                    DecodeOptions(decodeDotInKeys = true),
                ) shouldBe mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe"))
            }

            it(
                "should decode dot in key of map, and allow enabling dot notation when decodeDotInKeys is set to true and allowDots is undefined",
            ) {
                decode(
                    "name%252Eobj%252Esubobject.first%252Egodly%252Ename=John&name%252Eobj%252Esubobject.last=Doe",
                    DecodeOptions(decodeDotInKeys = true),
                ) shouldBe
                    mapOf(
                        "name.obj.subobject" to
                            mapOf("first.godly.name" to "John", "last" to "Doe"),
                    )
            }

            it("allows empty lists in obj values") {
                decode("foo[]&bar=baz", DecodeOptions(allowEmptyLists = true)) shouldBe
                    mapOf("foo" to emptyList<String>(), "bar" to "baz")
                decode("foo[]&bar=baz", DecodeOptions(allowEmptyLists = false)) shouldBe
                    mapOf("foo" to listOf(""), "bar" to "baz")
            }

            it("allowEmptyLists + strictNullHandling") {
                decode(
                    "testEmptyList[]",
                    DecodeOptions(strictNullHandling = true, allowEmptyLists = true),
                ) shouldBe mapOf("testEmptyList" to emptyList<String>())
            }

            it("keeps structured null and non-empty values distinct from empty lists") {
                val options = DecodeOptions(allowEmptyLists = true)
                decode(mapOf("a[]" to null), options) shouldBe mapOf("a" to listOf(null))
                decode(mapOf("a[]" to null), options.copy(strictNullHandling = true)) shouldBe
                    mapOf("a" to emptyList<String>())
                decode("a[]=value", options.copy(strictNullHandling = true)) shouldBe
                    mapOf("a" to listOf("value"))
            }

            it("parses a single nested string") {
                decode("a[b]=c") shouldBe mapOf("a" to mapOf("b" to "c"))
            }

            it("parses a double nested string") {
                decode("a[b][c]=d") shouldBe mapOf("a" to mapOf("b" to mapOf("c" to "d")))
            }

            it("defaults to a depth of 5") {
                decode("a[b][c][d][e][f][g][h]=i") shouldBe
                    mapOf(
                        "a" to
                            mapOf(
                                "b" to
                                    mapOf(
                                        "c" to
                                            mapOf(
                                                "d" to
                                                    mapOf(
                                                        "e" to mapOf("f" to mapOf("[g][h]" to "i")),
                                                    ),
                                            ),
                                    ),
                            ),
                    )
            }

            it("only parses one level when depth = 1") {
                decode("a[b][c]=d", DecodeOptions(depth = 1)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("[c]" to "d")))
                decode("a[b][c][d]=e", DecodeOptions(depth = 1)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("[c][d]" to "e")))
            }

            it("normalizes dots before keeping a single key when depth = 0") {
                decode("a[0]=b&a[1]=c", DecodeOptions(depth = 0)) shouldBe
                    mapOf("a[0]" to "b", "a[1]" to "c")
                decode("a[0][0]=b&a[0][1]=c&a[1]=d&e=2", DecodeOptions(depth = 0)) shouldBe
                    mapOf("a[0][0]" to "b", "a[0][1]" to "c", "a[1]" to "d", "e" to "2")
                decode("a.b=c", DecodeOptions(depth = 0, allowDots = true)) shouldBe
                    mapOf("a[b]" to "c")
            }

            it("parses a simple list") { decode("a=b&a=c") shouldBe mapOf("a" to listOf("b", "c")) }

            it("parses an explicit list") {
                decode("a[]=b") shouldBe mapOf("a" to listOf("b"))
                decode("a[]=b&a[]=c") shouldBe mapOf("a" to listOf("b", "c"))
                decode("a[]=b&a[]=c&a[]=d") shouldBe mapOf("a" to listOf("b", "c", "d"))
            }

            it("parses a mix of simple and explicit lists") {
                decode("a=b&a[]=c") shouldBe mapOf("a" to listOf("b", "c"))
                decode("a[]=b&a=c") shouldBe mapOf("a" to listOf("b", "c"))
                decode("a[0]=b&a=c") shouldBe mapOf("a" to listOf("b", "c"))
                decode("a=b&a[0]=c") shouldBe mapOf("a" to listOf("b", "c"))
                decode("[a]=1&a=2") shouldBe mapOf("a" to listOf("1", "2"))
                decode("a=2&[a]=1") shouldBe mapOf("a" to listOf("2", "1"))
                decode("[0]=x&0=y") shouldBe mapOf("0" to listOf("y", "x"))
                decode("[]=x&0=y") shouldBe mapOf("0" to listOf("y", "x"))
                decode(".a=x&a=y", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a" to listOf("x", "y"))
                decode(".a[b]=x&a=y", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a" to listOf(mapOf("b" to "x"), "y"))

                decode("a[]=b&a=") shouldBe mapOf("a" to listOf("b", ""))
                decode("a[0]=b&a=") shouldBe mapOf("a" to listOf("b", ""))
                decode("a[20]=b&a=") shouldBe mapOf("a" to mapOf("20" to "b", "21" to ""))
                decode("a[b]=c&a=") shouldBe mapOf("a" to listOf(mapOf("b" to "c"), ""))

                decode("a[1]=b&a=c", DecodeOptions(listLimit = 20)) shouldBe
                    mapOf("a" to listOf("b", "c"))
                decode("a[]=b&a=c", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("0" to "b", "1" to "c"))
                decode("a[]=b&a=c") shouldBe mapOf("a" to listOf("b", "c"))

                decode("a=b&a[1]=c", DecodeOptions(listLimit = 20)) shouldBe
                    mapOf("a" to listOf("b", "c"))
                decode("a=b&a[]=c", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("0" to "b", "1" to "c"))
                decode("a=b&a[]=c") shouldBe mapOf("a" to listOf("b", "c"))
            }

            it("parses a nested list") {
                decode("a[b][]=c&a[b][]=d") shouldBe mapOf("a" to mapOf("b" to listOf("c", "d")))
                decode("a[>=]=25") shouldBe mapOf("a" to mapOf(">=" to "25"))
            }

            it("decodes nested lists with parentKey not null") {
                decode("a[0][]=b") shouldBe mapOf("a" to listOf(listOf("b")))
            }

            it("allows to specify list indices") {
                decode("a[1]=c&a[0]=b&a[2]=d") shouldBe mapOf("a" to listOf("b", "c", "d"))
                decode("a[1]=c&a[0]=b") shouldBe mapOf("a" to listOf("b", "c"))
                decode("a[1]=c", DecodeOptions(listLimit = 20)) shouldBe mapOf("a" to listOf("c"))
                decode("a[1]=c", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("1" to "c"))
                decode("a[1]=c") shouldBe mapOf("a" to listOf("c"))
                decode("a[0]=b&a[2]=c", DecodeOptions(parseLists = false)) shouldBe
                    mapOf("a" to mapOf("0" to "b", "2" to "c"))
                decode("a[0]=b&a[2]=c", DecodeOptions(parseLists = true)) shouldBe
                    mapOf("a" to listOf("b", "c"))
                decode("a[1]=b&a[15]=c", DecodeOptions(parseLists = false)) shouldBe
                    mapOf("a" to mapOf("1" to "b", "15" to "c"))
                decode("a[1]=b&a[15]=c", DecodeOptions(parseLists = true)) shouldBe
                    mapOf("a" to listOf("b", "c"))
            }

            it("limits specific list indices to listLimit") {
                decode("a[19]=a", DecodeOptions(listLimit = 20)) shouldBe mapOf("a" to listOf("a"))
                decode("a[20]=a", DecodeOptions(listLimit = 20)) shouldBe
                    mapOf("a" to mapOf("20" to "a"))

                decode("a[19]=a") shouldBe mapOf("a" to listOf("a"))
                decode("a[20]=a") shouldBe mapOf("a" to mapOf("20" to "a"))
            }

            it("supports keys that begin with a number") {
                decode("a[12b]=c") shouldBe mapOf("a" to mapOf("12b" to "c"))
            }

            it("supports encoded = signs") {
                decode("he%3Dllo=th%3Dere") shouldBe mapOf("he=llo" to "th=ere")
            }

            it("is ok with url encoded strings") {
                decode("a[b%20c]=d") shouldBe mapOf("a" to mapOf("b c" to "d"))
                decode("a[b]=c%20d") shouldBe mapOf("a" to mapOf("b" to "c d"))
            }

            it("allows brackets in the value") {
                decode("pets=[\"tobi\"]") shouldBe mapOf("pets" to "[\"tobi\"]")
                decode("operators=[\">=\", \"<=\"]") shouldBe
                    mapOf("operators" to "[\">=\", \"<=\"]")
                decode("a=foo[]=bar") shouldBe mapOf("a=foo" to listOf("bar"))
            }

            it("allows empty values") {
                decode("") shouldBe emptyMap()
                decode(null) shouldBe emptyMap()
            }

            it("transforms lists to maps") {
                decode("foo[0]=bar&foo[bad]=baz") shouldBe
                    mapOf("foo" to mapOf("0" to "bar", "bad" to "baz"))
                decode("foo[bad]=baz&foo[0]=bar") shouldBe
                    mapOf("foo" to mapOf("bad" to "baz", "0" to "bar"))
                decode("foo[bad]=baz&foo[]=bar") shouldBe
                    mapOf("foo" to mapOf("bad" to "baz", "0" to "bar"))
                decode("foo[]=bar&foo[bad]=baz") shouldBe
                    mapOf("foo" to mapOf("0" to "bar", "bad" to "baz"))
                decode("foo[bad]=baz&foo[]=bar&foo[]=foo") shouldBe
                    mapOf("foo" to mapOf("bad" to "baz", "0" to "bar", "1" to "foo"))
                decode("foo[0][a]=a&foo[0][b]=b&foo[1][a]=aa&foo[1][b]=bb") shouldBe
                    mapOf(
                        "foo" to
                            listOf(mapOf("a" to "a", "b" to "b"), mapOf("a" to "aa", "b" to "bb")),
                    )
            }

            it("transforms lists to maps (dot notation)") {
                decode("foo[0].baz=bar&fool.bad=baz", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("foo" to listOf(mapOf("baz" to "bar")), "fool" to mapOf("bad" to "baz"))
                decode("foo[0].baz=bar&fool.bad.boo=baz", DecodeOptions(allowDots = true)) shouldBe
                    mapOf(
                        "foo" to listOf(mapOf("baz" to "bar")),
                        "fool" to mapOf("bad" to mapOf("boo" to "baz")),
                    )
                decode("foo[0][0].baz=bar&fool.bad=baz", DecodeOptions(allowDots = true)) shouldBe
                    mapOf(
                        "foo" to listOf(listOf(mapOf("baz" to "bar"))),
                        "fool" to mapOf("bad" to "baz"),
                    )
                decode("foo[0].baz[0]=15&foo[0].bar=2", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("foo" to listOf(mapOf("baz" to listOf("15"), "bar" to "2")))
                decode(
                    "foo[0].baz[0]=15&foo[0].baz[1]=16&foo[0].bar=2",
                    DecodeOptions(allowDots = true),
                ) shouldBe mapOf("foo" to listOf(mapOf("baz" to listOf("15", "16"), "bar" to "2")))
                decode("foo.bad=baz&foo[0]=bar", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("foo" to mapOf("bad" to "baz", "0" to "bar"))
                decode("foo.bad=baz&foo[]=bar", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("foo" to mapOf("bad" to "baz", "0" to "bar"))
                decode("foo[]=bar&foo.bad=baz", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("foo" to mapOf("0" to "bar", "bad" to "baz"))
                decode("foo.bad=baz&foo[]=bar&foo[]=foo", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("foo" to mapOf("bad" to "baz", "0" to "bar", "1" to "foo"))
                decode(
                    "foo[0].a=a&foo[0].b=b&foo[1].a=aa&foo[1].b=bb",
                    DecodeOptions(allowDots = true),
                ) shouldBe
                    mapOf(
                        "foo" to
                            listOf(mapOf("a" to "a", "b" to "b"), mapOf("a" to "aa", "b" to "bb")),
                    )
            }

            it("correctly prunes undefined values when converting a list to a map") {
                decode("a[2]=b&a[99999999]=c") shouldBe
                    mapOf("a" to mapOf("2" to "b", "99999999" to "c"))
            }

            it("supports malformed uri characters") {
                decode("{%:%}", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("{%:%}" to null)
                decode("{%:%}=") shouldBe mapOf("{%:%}" to "")
                decode("foo=%:%}") shouldBe mapOf("foo" to "%:%}")
            }

            it("does not produce empty keys") { decode("_r=1&") shouldBe mapOf("_r" to "1") }

            it("parses lists of maps") {
                decode("a[][b]=c") shouldBe mapOf("a" to listOf(mapOf("b" to "c")))
                decode("a[0][b]=c") shouldBe mapOf("a" to listOf(mapOf("b" to "c")))
            }

            it("allows for empty strings in lists") {
                decode("a[]=b&a[]=&a[]=c") shouldBe mapOf("a" to listOf("b", "", "c"))

                decode(
                    "a[0]=b&a[1]&a[2]=c&a[19]=",
                    DecodeOptions(strictNullHandling = true, listLimit = 20),
                ) shouldBe mapOf("a" to listOf("b", null, "c", ""))

                decode(
                    "a[]=b&a[]&a[]=c&a[]=",
                    DecodeOptions(strictNullHandling = true, listLimit = 0),
                ) shouldBe mapOf("a" to mapOf("0" to "b", "1" to null, "2" to "c", "3" to ""))

                decode(
                    "a[0]=b&a[1]=&a[2]=c&a[19]",
                    DecodeOptions(strictNullHandling = true, listLimit = 20),
                ) shouldBe mapOf("a" to listOf("b", "", "c", null))

                decode(
                    "a[]=b&a[]=&a[]=c&a[]",
                    DecodeOptions(strictNullHandling = true, listLimit = 0),
                ) shouldBe mapOf("a" to mapOf("0" to "b", "1" to "", "2" to "c", "3" to null))

                decode("a[]=&a[]=b&a[]=c") shouldBe mapOf("a" to listOf("", "b", "c"))
            }

            it("compacts sparse lists") {
                decode("a[10]=1&a[2]=2", DecodeOptions(listLimit = 20)) shouldBe
                    mapOf("a" to listOf("2", "1"))
                decode("a[1][b][2][c]=1", DecodeOptions(listLimit = 20)) shouldBe
                    mapOf("a" to listOf(mapOf("b" to listOf(mapOf("c" to "1")))))
                decode("a[1][2][3][c]=1", DecodeOptions(listLimit = 20)) shouldBe
                    mapOf("a" to listOf(listOf(listOf(mapOf("c" to "1")))))
                decode("a[1][2][3][c][1]=1", DecodeOptions(listLimit = 20)) shouldBe
                    mapOf("a" to listOf(listOf(listOf(mapOf("c" to listOf("1"))))))
            }

            it("parses semi-parsed strings") {
                decode("a[b]=c") shouldBe mapOf("a" to mapOf("b" to "c"))
                decode("a[b]=c&a[d]=e") shouldBe mapOf("a" to mapOf("b" to "c", "d" to "e"))
            }

            it("parses buffers correctly") {
                val b = "test".toByteArray()
                decode(mapOf("a" to b)) shouldBe mapOf("a" to b)
            }

            it("parses jquery-param strings") {
                val encoded =
                    "filter%5B0%5D%5B%5D=int1&filter%5B0%5D%5B%5D=%3D&filter%5B0%5D%5B%5D=77&filter%5B%5D=and&filter%5B2%5D%5B%5D=int2&filter%5B2%5D%5B%5D=%3D&filter%5B2%5D%5B%5D=8"
                val expected =
                    mapOf(
                        "filter" to
                            listOf(listOf("int1", "=", "77"), "and", listOf("int2", "=", "8")),
                    )
                decode(encoded) shouldBe expected
            }

            it("continues parsing when no parent is found") {
                decode("[]=&a=b") shouldBe mapOf("0" to "", "a" to "b")
                decode("[]&a=b", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("0" to null, "a" to "b")
                decode("[foo]=bar") shouldBe mapOf("foo" to "bar")
            }

            it("does not error when parsing a very long list") {
                val str = StringBuilder("a[]=a")
                while (str.toString().toByteArray().size < 128 * 1024) {
                    str.append("&")
                    str.append(str)
                }

                shouldNotThrow<Exception> { decode(str.toString()) }
            }

            it("parses a string with an alternative string delimiter") {
                decode("a=b;c=d", DecodeOptions(delimiter = Delimiter.SEMICOLON)) shouldBe
                    mapOf("a" to "b", "c" to "d")
            }

            it("parses a string with an alternative RegExp delimiter") {
                decode("a=b; c=d", DecodeOptions(delimiter = RegexDelimiter("[;,] *"))) shouldBe
                    mapOf("a" to "b", "c" to "d")
            }

            it("allows overriding parameter limit") {
                decode("a=b&c=d", DecodeOptions(parameterLimit = 1)) shouldBe mapOf("a" to "b")
            }

            it("allows setting the parameter limit to Int.MAX_VALUE") {
                decode("a=b&c=d", DecodeOptions(parameterLimit = Int.MAX_VALUE)) shouldBe
                    mapOf("a" to "b", "c" to "d")
            }

            it("allows overriding list limit") {
                decode("a[0]=b", DecodeOptions(listLimit = -1)) shouldBe
                    mapOf("a" to mapOf("0" to "b"))
                decode("a[0]=b", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("0" to "b"))

                decode("a[-1]=b", DecodeOptions(listLimit = -1)) shouldBe
                    mapOf("a" to mapOf("-1" to "b"))
                decode("a[-1]=b", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("-1" to "b"))

                decode("a[0]=b&a[1]=c", DecodeOptions(listLimit = -1)) shouldBe
                    mapOf("a" to mapOf("0" to "b", "1" to "c"))
                decode("a[0]=b&a[1]=c", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("0" to "b", "1" to "c"))
            }

            it("allows disabling list parsing") {
                decode("a[0]=b&a[1]=c", DecodeOptions(parseLists = false)) shouldBe
                    mapOf("a" to mapOf("0" to "b", "1" to "c"))
                decode("a[]=b", DecodeOptions(parseLists = false)) shouldBe
                    mapOf("a" to mapOf("0" to "b"))
            }

            it("allows for query string prefix") {
                decode("?foo=bar", DecodeOptions(ignoreQueryPrefix = true)) shouldBe
                    mapOf("foo" to "bar")
                decode("foo=bar", DecodeOptions(ignoreQueryPrefix = true)) shouldBe
                    mapOf("foo" to "bar")
                decode("?foo=bar", DecodeOptions(ignoreQueryPrefix = false)) shouldBe
                    mapOf("?foo" to "bar")
            }

            it("parses a map") {
                val input = mapOf("user[name]" to mapOf("pop[bob]" to 3), "user[email]" to null)

                val expected =
                    mapOf("user" to mapOf("name" to mapOf("pop[bob]" to 3), "email" to null))

                decode(input) shouldBe expected
            }

            it("parses string with comma as list divider") {
                decode("foo=bar,tee", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf("bar", "tee"))
                decode("foo[bar]=coffee,tee", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to mapOf("bar" to listOf("coffee", "tee")))
                decode("foo=", DecodeOptions(comma = true)) shouldBe mapOf("foo" to "")
                decode("foo", DecodeOptions(comma = true)) shouldBe mapOf("foo" to "")
                decode("foo", DecodeOptions(comma = true, strictNullHandling = true)) shouldBe
                    mapOf("foo" to null)

                decode("a[0]=c") shouldBe mapOf("a" to listOf("c"))
                decode("a[]=c") shouldBe mapOf("a" to listOf("c"))
                decode("a[]=c", DecodeOptions(comma = true)) shouldBe mapOf("a" to listOf("c"))

                decode("a[0]=c&a[1]=d") shouldBe mapOf("a" to listOf("c", "d"))
                decode("a[]=c&a[]=d") shouldBe mapOf("a" to listOf("c", "d"))
                decode("a=c,d", DecodeOptions(comma = true)) shouldBe mapOf("a" to listOf("c", "d"))
            }

            it("parses values with comma as list divider") {
                decode(mapOf("foo" to "bar,tee"), DecodeOptions(comma = false)) shouldBe
                    mapOf("foo" to "bar,tee")
                decode(mapOf("foo" to "bar,tee"), DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf("bar", "tee"))
            }

            it("use number decoder, parses string that has one number with comma option enabled") {
                val decoder = Decoder { str, charset, _ ->
                    str?.toIntOrNull() ?: Utils.decode(str, charset)
                }

                decode("foo=1", DecodeOptions(comma = true, decoder = decoder)) shouldBe
                    mapOf("foo" to 1)
                decode("foo=0", DecodeOptions(comma = true, decoder = decoder)) shouldBe
                    mapOf("foo" to 0)
                // ensure keys are not coerced to numbers
                decode("1=foo", DecodeOptions(decoder = decoder)) shouldBe mapOf("1" to "foo")
            }

            it(
                "parses brackets holds list of lists when having two parts of strings with comma as list divider",
            ) {
                decode("foo[]=1,2,3&foo[]=4,5,6", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf(listOf("1", "2", "3"), listOf("4", "5", "6")))
                decode("foo[]=1,2,3&foo[]=", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf(listOf("1", "2", "3"), ""))
                decode("foo[]=1,2,3&foo[]=,", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf(listOf("1", "2", "3"), listOf("", "")))
                decode("foo[]=1,2,3&foo[]=a", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf(listOf("1", "2", "3"), "a"))
            }

            it(
                "parses comma delimited list while having percent-encoded comma treated as normal text",
            ) {
                decode("foo=a%2Cb", DecodeOptions(comma = true)) shouldBe mapOf("foo" to "a,b")
                decode("foo=a%2C%20b,d", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf("a, b", "d"))
                decode("foo=a%2C%20b,c%2C%20d", DecodeOptions(comma = true)) shouldBe
                    mapOf("foo" to listOf("a, b", "c, d"))
            }

            it("parses a map in dot notation") {
                decode(
                    mapOf("user.name" to mapOf("pop[bob]" to 3), "user.email." to null),
                    DecodeOptions(allowDots = true),
                ) shouldBe mapOf("user" to mapOf("name" to mapOf("pop[bob]" to 3), "email" to null))
            }

            it("parses a map and not child values") {
                decode(
                    mapOf(
                        "user[name]" to mapOf("pop[bob]" to mapOf("test" to 3)),
                        "user[email]" to null,
                    ),
                ) shouldBe
                    mapOf(
                        "user" to
                            mapOf(
                                "name" to mapOf("pop[bob]" to mapOf("test" to 3)),
                                "email" to null,
                            ),
                    )
            }

            it("does not crash when parsing circular references") {
                val a = mutableMapOf<String, Any?>()
                a["b"] = a

                lateinit var parsed: Map<String, Any?>

                shouldNotThrow<Exception> {
                    parsed = decode(mapOf("foo[bar]" to "baz", "foo[baz]" to a))
                }

                parsed.containsKey("foo") shouldBe true
                (parsed["foo"] as Map<*, *>).containsKey("bar") shouldBe true
                (parsed["foo"] as Map<*, *>).containsKey("baz") shouldBe true
                (parsed["foo"] as Map<*, *>)["bar"] shouldBe "baz"
                val baz = (parsed["foo"] as Map<*, *>)["baz"] as Map<*, *>
                // Detached copy preserves self-cycle without aliasing the caller's map (U11 / D5)
                (baz !== a) shouldBe true
                baz["b"] shouldBeSameInstanceAs baz
            }

            it("does not crash or time out when parsing deep maps").config(timeout = 5.seconds) {
                val depth = 5000

                val str = StringBuilder("foo")
                repeat(depth) { str.append("[p]") }
                str.append("=bar")

                lateinit var parsed: Map<String, Any?>

                shouldNotThrow<Exception> {
                    parsed = decode(str.toString(), DecodeOptions(depth = depth))
                }

                parsed.containsKey("foo") shouldBe true

                var actualDepth = 0
                var ref: Any? = parsed["foo"]
                while (ref != null && ref is Map<*, *> && ref.containsKey("p")) {
                    ref = ref["p"]
                    actualDepth++
                }

                actualDepth shouldBe depth
            }

            it("parses null maps correctly") {
                val a = mapOf("b" to "c")
                decode(a) shouldBe mapOf("b" to "c")
                decode(mapOf("a" to a)) shouldBe mapOf("a" to a)
            }

            it("parses dates correctly") {
                val now = java.time.LocalDateTime.now()
                decode(mapOf("a" to now)) shouldBe mapOf("a" to now)
            }

            it("parses regular expressions correctly") {
                val re = Regex("^test$")
                decode(mapOf("a" to re)) shouldBe mapOf("a" to re)
            }

            it("params containing a closing bracket") {
                decode("]=toString") shouldBe mapOf("]" to "toString")
                decode("]]=toString") shouldBe mapOf("]]" to "toString")
                decode("]hello]=toString") shouldBe mapOf("]hello]" to "toString")
                decode("foo]bar=toString") shouldBe mapOf("foo]bar" to "toString")
            }

            it("params starting with a starting bracket") {
                decode("[=toString") shouldBe mapOf("[" to "toString")
                decode("[[=toString") shouldBe mapOf("[[" to "toString")
                decode("[hello[=toString") shouldBe mapOf("[hello[" to "toString")
            }

            it("add keys to maps") { decode("a[b]=c") shouldBe mapOf("a" to mapOf("b" to "c")) }

            it("parses literal bracket text inside bracket groups") {
                decode("search[withbracket[]]=foobar") shouldBe
                    mapOf("search" to mapOf("withbracket[]" to "foobar"))
                decode("a[b[]]=c") shouldBe mapOf("a" to mapOf("b[]" to "c"))
                decode("list[][x[]]=y") shouldBe mapOf("list" to listOf(mapOf("x[]" to "y")))
                decode("a[b[c[]]]=d") shouldBe mapOf("a" to mapOf("b[c[]]" to "d"))
                decode("a[b[c[]]][d]=e", DecodeOptions(depth = 1)) shouldBe
                    mapOf("a" to mapOf("b[c[]]" to mapOf("[d]" to "e")))
                decode("a[[]b=c") shouldBe mapOf("a" to mapOf("[[]b" to "c"))
            }

            it("parses unbalanced bracket keys leniently") {
                val cases =
                    listOf(
                        "a[bc=v" to mapOf("a" to mapOf("[bc" to "v")),
                        "a[=v" to mapOf("a" to mapOf("[" to "v")),
                        "a[b][c=v" to mapOf("a" to mapOf("b" to mapOf("[c" to "v"))),
                        "a[b]c[d=v" to mapOf("a" to mapOf("b" to mapOf("[d" to "v"))),
                        "filters[customtags:Env: Prod=v" to
                            mapOf("filters" to mapOf("[customtags:Env: Prod" to "v")),
                        "][a=v" to mapOf("]" to mapOf("[a" to "v")),
                        "a][b=v" to mapOf("a]" to mapOf("[b" to "v")),
                        "a[b[c=v" to mapOf("a" to mapOf("[b[c" to "v")),
                        "a[b[c]=v" to mapOf("a" to mapOf("[b[c]" to "v")),
                        "a[b][c[d=v" to mapOf("a" to mapOf("b" to mapOf("[c[d" to "v"))),
                        "[abc=v" to mapOf("[abc" to "v"),
                        "[[]b=v" to mapOf("[[]b" to "v"),
                        "a]b=v" to mapOf("a]b" to "v"),
                        "a[b]extra=v" to mapOf("a" to mapOf("b" to "v")),
                    )

                for ((query, expected) in cases) {
                    decode(query) shouldBe expected
                }

                decode("a[b]c[d]e[f=v", DecodeOptions(depth = 1)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("[d]e[f" to "v")))
                decode("a[bc=v", DecodeOptions(depth = 0)) shouldBe mapOf("a[bc" to "v")
                decode("a.b[c=v", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("[c" to "v")))
            }

            it("does not mangle percent-encoded bracket text") {
                decode("a%25255Bb=c") shouldBe mapOf("a%255Bb" to "c")
                decode("a%25255Db=c") shouldBe mapOf("a%255Db" to "c")
                decode("a%5Bb%25255Bc%5D=d") shouldBe mapOf("a" to mapOf("b%255Bc" to "d"))
            }

            it("strictMerge wraps object and scalar conflicts by default") {
                decode("a[b]=c&a=d") shouldBe mapOf("a" to listOf(mapOf("b" to "c"), "d"))
                decode("a=d&a[b]=c") shouldBe mapOf("a" to listOf("d", mapOf("b" to "c")))
                decode("a[b]=c&a=toString") shouldBe
                    mapOf("a" to listOf(mapOf("b" to "c"), "toString"))
            }

            it("strictMerge=false restores legacy object scalar merge behavior") {
                decode("a[b]=c&a=d", DecodeOptions(strictMerge = false)) shouldBe
                    mapOf("a" to mapOf("b" to "c", "d" to true))
                decode("a[b]=c&a=", DecodeOptions(strictMerge = false)) shouldBe
                    mapOf("a" to mapOf("b" to "c"))
            }

            @Suppress("UNCHECKED_CAST")
            it("can return null maps") {
                val expected = mutableMapOf<String, Any?>()
                expected["a"] = mutableMapOf<String, Any?>()
                (expected["a"] as MutableMap<String, Any?>)["b"] = "c"
                (expected["a"] as MutableMap<String, Any?>)["hasOwnProperty"] = "d"
                decode("a[b]=c&a[hasOwnProperty]=d") shouldBe expected

                decode(null) shouldBe emptyMap<String, Any?>()

                val expectedList = mutableMapOf<Any, Any?>()
                expectedList["a"] = mutableMapOf<Any, Any?>()
                (expectedList["a"] as MutableMap<Any, Any?>)["0"] = "b"
                (expectedList["a"] as MutableMap<Any, Any?>)["c"] = "d"
                decode("a[]=b&a[c]=d") shouldBe expectedList
            }

            it("can parse with custom encoding") {
                val expected = mapOf("県" to "大阪府")

                val customDecoder = Decoder { str, _, _ ->
                    str?.replace("%8c%a7", "県")?.replace("%91%e5%8d%e3%95%7b", "大阪府")
                }

                decode("%8c%a7=%91%e5%8d%e3%95%7b", DecodeOptions(decoder = customDecoder)) shouldBe
                    expected
            }

            it("ignores keys when the custom decoder returns null for a key") {
                val decoder = Decoder { str, charset, kind ->
                    if (kind == DecodeKind.KEY && str == "drop") null
                    else Utils.decode(str, charset)
                }

                decode("drop=value&keep=value", DecodeOptions(decoder = decoder)) shouldBe
                    mapOf("keep" to "value")
            }

            it("parses an iso-8859-1 string if asked to") {
                val expected = mapOf("¢" to "½")

                decode("%A2=%BD", DecodeOptions(charset = StandardCharsets.ISO_8859_1)) shouldBe
                    expected
            }

            describe("charset") {
                it("throws an exception when given an unknown charset") {
                    @Suppress("CHARSET")
                    shouldThrow<Exception> {
                        decode("a=b", DecodeOptions(charset = Charset.forName("foo")))
                    }
                }

                val urlEncodedCheckmarkInUtf8 = "%E2%9C%93"
                val urlEncodedOSlashInUtf8 = "%C3%B8"
                val urlEncodedNumCheckmark = "%26%2310003%3B"
                val urlEncodedNumSmiley = "%26%239786%3B"

                it(
                    "prefers an utf-8 charset specified by the utf8 sentinel to a default charset of iso-8859-1",
                ) {
                    decode(
                        "utf8=$urlEncodedCheckmarkInUtf8&$urlEncodedOSlashInUtf8=$urlEncodedOSlashInUtf8",
                        DecodeOptions(
                            charsetSentinel = true,
                            charset = StandardCharsets.ISO_8859_1,
                        ),
                    ) shouldBe mapOf("ø" to "ø")
                }

                it(
                    "prefers an iso-8859-1 charset specified by the utf8 sentinel to a default charset of utf-8",
                ) {
                    decode(
                        "utf8=$urlEncodedNumCheckmark&$urlEncodedOSlashInUtf8=$urlEncodedOSlashInUtf8",
                        DecodeOptions(charsetSentinel = true, charset = StandardCharsets.UTF_8),
                    ) shouldBe mapOf("Ã¸" to "Ã¸")
                }

                it(
                    "does not require the utf8 sentinel to be defined before the parameters whose decoding it affects",
                ) {
                    decode(
                        "a=$urlEncodedOSlashInUtf8&utf8=$urlEncodedNumCheckmark",
                        DecodeOptions(charsetSentinel = true, charset = StandardCharsets.UTF_8),
                    ) shouldBe mapOf("a" to "Ã¸")
                }

                it("should ignore an utf8 sentinel with an unknown value") {
                    decode(
                        "utf8=foo&$urlEncodedOSlashInUtf8=$urlEncodedOSlashInUtf8",
                        DecodeOptions(charsetSentinel = true, charset = StandardCharsets.UTF_8),
                    ) shouldBe mapOf("ø" to "ø")
                }

                it("uses the utf8 sentinel to switch to utf-8 when no default charset is given") {
                    decode(
                        "utf8=$urlEncodedCheckmarkInUtf8&$urlEncodedOSlashInUtf8=$urlEncodedOSlashInUtf8",
                        DecodeOptions(charsetSentinel = true),
                    ) shouldBe mapOf("ø" to "ø")
                }

                it(
                    "uses the utf8 sentinel to switch to iso-8859-1 when no default charset is given",
                ) {
                    decode(
                        "utf8=$urlEncodedNumCheckmark&$urlEncodedOSlashInUtf8=$urlEncodedOSlashInUtf8",
                        DecodeOptions(charsetSentinel = true),
                    ) shouldBe mapOf("Ã¸" to "Ã¸")
                }

                it("interprets numeric entities in iso-8859-1 when `interpretNumericEntities`") {
                    decode(
                        "foo=$urlEncodedNumSmiley",
                        DecodeOptions(
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                        ),
                    ) shouldBe mapOf("foo" to "☺")
                }

                it(
                    "handles a custom decoder returning `null`, in the `iso-8859-1` charset, when `interpretNumericEntities`",
                ) {
                    val decoder = Decoder { str, charset, _ ->
                        if (!str.isNullOrEmpty()) Utils.decode(str, charset) else null
                    }

                    decode(
                        "foo=&bar=$urlEncodedNumSmiley",
                        DecodeOptions(
                            charset = StandardCharsets.ISO_8859_1,
                            decoder = decoder,
                            interpretNumericEntities = true,
                        ),
                    ) shouldBe mapOf("foo" to null, "bar" to "☺")
                }

                it(
                    "does not interpret numeric entities in iso-8859-1 when `interpretNumericEntities` is absent",
                ) {
                    decode(
                        "foo=$urlEncodedNumSmiley",
                        DecodeOptions(charset = StandardCharsets.ISO_8859_1),
                    ) shouldBe mapOf("foo" to "&#9786;")
                }

                it(
                    "`interpretNumericEntities` with comma:true and iso-8859-1 charset preserves comma lists",
                ) {
                    decode(
                        "b&a[]=1,$urlEncodedNumSmiley",
                        DecodeOptions(
                            comma = true,
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                        ),
                    ) shouldBe mapOf("b" to "", "a" to listOf(listOf("1", "☺")))
                }

                it(
                    "does not interpret numeric entities when the charset is utf-8, even when `interpretNumericEntities`",
                ) {
                    decode(
                        "foo=$urlEncodedNumSmiley",
                        DecodeOptions(
                            charset = StandardCharsets.UTF_8,
                            interpretNumericEntities = true,
                        ),
                    ) shouldBe mapOf("foo" to "&#9786;")
                }

                it("does not interpret %uXXXX syntax in iso-8859-1 mode") {
                    decode(
                        "%u263A=%u263A",
                        DecodeOptions(charset = StandardCharsets.ISO_8859_1),
                    ) shouldBe mapOf("%u263A" to "%u263A")
                }
            }
        }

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

        describe("Vulnerability / DOS Protection") {
            it("DOS test - should limit array length and convert to object") {
                val arr = ArrayList<String>()
                for (i in 0 until 105) {
                    arr.add("x")
                }
                val attack = "a[]=" + arr.joinToString("&a[]=")
                val options = DecodeOptions(listLimit = 100)
                val result = decode(attack, options)
                val a = result["a"]

                // In vulnerable version, a will be a List
                // In fixed version, a should be a Map (object) because limit is 100 and we have 105
                // items
                (a is List<*>) shouldBe false
                (a is Map<*, *>) shouldBe true
                (a as Map<*, *>).size shouldBe 105
            }

            it("arrayLimit boundary conditions - exactly at limit") {
                val result = decode("a[]=1&a[]=2&a[]=3", DecodeOptions(listLimit = 3))
                val a = result["a"]
                (a is List<*>) shouldBe true
                a shouldBe listOf("1", "2", "3")
            }

            it("arrayLimit boundary conditions - one over limit") {
                val result = decode("a[]=1&a[]=2&a[]=3&a[]=4", DecodeOptions(listLimit = 3))
                val a = result["a"]
                (a is List<*>) shouldBe false
                (a is Map<*, *>) shouldBe true
                val expected = mapOf("0" to "1", "1" to "2", "2" to "3", "3" to "4")
                a shouldBe expected
            }

            describe("GHSA-w7fw-mjwx-w883 regression (comma + listLimit)") {
                it("comma-separated values within listLimit stay as a list") {
                    decode("a=1,2,3", DecodeOptions(comma = true, listLimit = 5)) shouldBe
                        mapOf("a" to listOf("1", "2", "3"))
                }

                it("comma-separated values over listLimit throw when throwOnLimitExceeded=true") {
                    shouldThrow<IndexOutOfBoundsException> {
                            decode(
                                "a=1,2,3,4",
                                DecodeOptions(
                                    comma = true,
                                    listLimit = 3,
                                    throwOnLimitExceeded = true,
                                ),
                            )
                        }
                        .message shouldBe "List limit exceeded. Only 3 elements allowed in a list."
                }

                it(
                    "comma-separated values over listLimit convert to a map when throwOnLimitExceeded=false",
                ) {
                    decode(
                        "a=1,2,3,4",
                        DecodeOptions(comma = true, listLimit = 3, throwOnLimitExceeded = false),
                    ) shouldBe mapOf("a" to mapOf("0" to "1", "1" to "2", "2" to "3", "3" to "4"))
                }

                it("advisory-shaped payload throws when comma split exceeds listLimit") {
                    shouldThrow<IndexOutOfBoundsException> {
                            decode(
                                "a=" + ",".repeat(25),
                                DecodeOptions(
                                    comma = true,
                                    listLimit = 5,
                                    throwOnLimitExceeded = true,
                                ),
                            )
                        }
                        .message shouldBe "List limit exceeded. Only 5 elements allowed in a list."
                }
            }

            describe("qs v6.17.1 decoder tokenization, limits, entities, and depth-0 parity") {
                it("anchors empty-bracket key check at the key/value split point (U3 / D8)") {
                    decode(
                        "a[b]=1&a[b]=2[]=3",
                        DecodeOptions(duplicates = Duplicates.FIRST),
                    ) shouldBe mapOf("a" to mapOf("b" to "1"))
                    decode(
                        "a[b]=1&a[b]=2[]=3",
                        DecodeOptions(duplicates = Duplicates.LAST),
                    ) shouldBe mapOf("a" to mapOf("b" to "2[]=3"))
                    decode("a[b]=1,2[]=3", DecodeOptions(comma = true)) shouldBe
                        mapOf("a" to mapOf("b" to listOf("1", "2[]=3")))
                    // A bare a[] (no '=') is an empty-bracket key too, so it always combines
                    // regardless of `duplicates` (Node qs 6.17.2)
                    decode("a[]=1&a[]", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                        mapOf("a" to listOf("1", ""))
                    decode("a[]&a[]", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                        mapOf("a" to listOf("", ""))
                    decode("a[]=1&a[]", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                        mapOf("a" to listOf("1", ""))
                    decode("a[]&a[]=1", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                        mapOf("a" to listOf("", "1"))
                    // Mixed percent-encoded brackets work even when parseLists=false
                    decode(
                        "a%5B]=1&a[%5d=2",
                        DecodeOptions(parseLists = false, duplicates = Duplicates.FIRST),
                    ) shouldBe mapOf("a" to mapOf("0" to listOf("1", "2")))
                    decode(
                        "a%5b%5d=1&a%5B%5D=2",
                        DecodeOptions(duplicates = Duplicates.FIRST),
                    ) shouldBe mapOf("a" to listOf("1", "2"))
                }

                it("only rewrites top-level dots with allowDots and clamps stray ']' (U6)") {
                    decode(
                        "outer[a.b]=1&a].b=c&a]].b[c.d]=e",
                        DecodeOptions(allowDots = true),
                    ) shouldBe
                        mapOf(
                            "outer" to mapOf("a.b" to "1"),
                            "a]" to mapOf("b" to "c"),
                            "a]]" to mapOf("b" to mapOf("c.d" to "e")),
                        )
                }

                it("pins ']=' split behavior for parser-differential security guidance (U12)") {
                    decode("a=b[c]=d") shouldBe mapOf("a=b" to mapOf("c" to "d"))
                    // Node qs 6.17.2: an encoded bracket after the first `=` never moves the split
                    decode("q=%5B1%5D=2") shouldBe mapOf("q" to "[1]=2")
                    decode("role=guest%5Bx%5Dy%5D=z") shouldBe mapOf("role" to "guest[x]y]=z")
                    decode("role=guest%5D=admin") shouldBe mapOf("role" to "guest]=admin")
                    decode("q=x%5B%5D=1") shouldBe mapOf("q" to "x[]=1")
                    decode("next=/search?filter%5Bname%5D=x") shouldBe
                        mapOf("next" to "/search?filter[name]=x")
                    decode("a=%5Bx%5D=1&b=%5By%5D=2") shouldBe mapOf("a" to "[x]=1", "b" to "[y]=2")
                    // a group that opens before the first `=` still ends the key at its `]=`
                    decode("a[>=]=23") shouldBe mapOf("a" to mapOf(">=" to "23"))
                    decode("a%5B>=%5D=23") shouldBe mapOf("a" to mapOf(">=" to "23"))
                    decode("a%5Bk=v]=w") shouldBe mapOf("a" to mapOf("k=v" to "w"))
                }

                it(
                    "allows scalars and empty lists at listLimit <= 0 while rejecting non-empty lists (U16)",
                ) {
                    for (limit in listOf(0, -1)) {
                        val strict = DecodeOptions(listLimit = limit, throwOnLimitExceeded = true)
                        decode("a=b", strict) shouldBe mapOf("a" to "b")
                        decode(
                            "a[]=",
                            strict.copy(allowEmptyLists = true),
                        ) shouldBe mapOf("a" to emptyList<Any?>())
                        decode(
                            "a[]",
                            strict.copy(allowEmptyLists = true, strictNullHandling = true),
                        ) shouldBe mapOf("a" to emptyList<Any?>())
                        shouldThrow<IndexOutOfBoundsException> { decode("a[]=b", strict) }
                        shouldThrow<IndexOutOfBoundsException> {
                            decode("a[]=", strict.copy(allowEmptyLists = false))
                        }
                        shouldThrow<IndexOutOfBoundsException> { decode("a[0]=b", strict) }
                        shouldThrow<IndexOutOfBoundsException> {
                            decode("a=b,c", strict.copy(comma = true))
                        }
                    }
                }

                it(
                    "gates existing list length on COMBINE/[] while still enforcing incoming comma limits (U16)",
                ) {
                    decode(
                        "a=x,y&a=z",
                        DecodeOptions(
                            comma = true,
                            listLimit = 2,
                            duplicates = Duplicates.FIRST,
                            throwOnLimitExceeded = true,
                        ),
                    ) shouldBe mapOf("a" to listOf("x", "y"))

                    decode(
                        "a=x,y&a=z",
                        DecodeOptions(
                            comma = true,
                            listLimit = 2,
                            duplicates = Duplicates.LAST,
                            throwOnLimitExceeded = true,
                        ),
                    ) shouldBe mapOf("a" to "z")

                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a=1&a=2,3,4",
                            DecodeOptions(
                                comma = true,
                                listLimit = 2,
                                duplicates = Duplicates.FIRST,
                                throwOnLimitExceeded = true,
                            ),
                        )
                    }
                }

                it(
                    "preserves comma lists, falsy custom values, and overflow maps under interpretNumericEntities (U17)",
                ) {
                    val isoEntities =
                        DecodeOptions(
                            comma = true,
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                        )
                    decode("a=%26%239786%3B,%26%239786%3B", isoEntities) shouldBe
                        mapOf("a" to listOf("☺", "☺"))
                    decode("a=,%26%239786%3B", isoEntities) shouldBe mapOf("a" to listOf("", "☺"))
                    decode("a=%26%2344%3B,b", isoEntities) shouldBe mapOf("a" to listOf(",", "b"))
                    decode(
                        "utf8=%26%2310003%3B&a=%26%239786%3B,b",
                        DecodeOptions(
                            comma = true,
                            charset = StandardCharsets.UTF_8,
                            charsetSentinel = true,
                            interpretNumericEntities = true,
                        ),
                    ) shouldBe mapOf("a" to listOf("☺", "b"))
                    decode(
                        "a=b,c%20d,e%2Bf",
                        isoEntities.copy(listLimit = 2),
                    ) shouldBe mapOf("a" to mapOf("0" to "b", "1" to "c d", "2" to "e+f"))

                    val typedDecoder =
                        DecodeOptions(
                            comma = true,
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                            decoder =
                                Decoder { value, _, kind ->
                                    if (kind == DecodeKind.KEY) value
                                    else
                                        when (value) {
                                            "null" -> null
                                            "zero" -> 0
                                            "false" -> false
                                            "empty" -> ""
                                            else -> Utils.decode(value, StandardCharsets.ISO_8859_1)
                                        }
                                },
                        )
                    decode("a=null,zero,false,empty,%26%2365%3B", typedDecoder) shouldBe
                        mapOf("a" to listOf(null, 0, false, "", "A"))
                    decode("a=zero&b=false", typedDecoder) shouldBe mapOf("a" to 0, "b" to false)
                }

                it("decodes mixed-case %2E/%2e dots in parent and child keys (U18)") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)
                    decode("a%252eb.c%252Ed=1", opt) shouldBe mapOf("a.b" to mapOf("c.d" to "1"))
                    decode("a%252Eb.c%252ed=1", opt) shouldBe mapOf("a.b" to mapOf("c.d" to "1"))
                }

                it(
                    "strips wrapping brackets at depth=0 only when both '[' and ']' wrap the key (U20)",
                ) {
                    decode("[a]=b", DecodeOptions(depth = 0)) shouldBe mapOf("a" to "b")
                    decode("[]=x", DecodeOptions(depth = 0)) shouldBe mapOf("0" to "x")
                    decode("[]=x", DecodeOptions(depth = 0, parseLists = false)) shouldBe
                        mapOf("0" to "x")
                    decode("[[toString]]=foo", DecodeOptions(depth = 0)) shouldBe
                        mapOf("[toString]" to "foo")
                    decode("x[toString]=foo", DecodeOptions(depth = 0)) shouldBe
                        mapOf("x[toString]" to "foo")
                    decode("[abc=v", DecodeOptions(depth = 0)) shouldBe mapOf("[abc" to "v")
                    decode("[a[b]=v", DecodeOptions(depth = 0)) shouldBe mapOf("a[b" to "v")
                    decode("[a]b=foo", DecodeOptions(depth = 0)) shouldBe mapOf("[a]b" to "foo")
                    decode("[a]b=1&[a]b=2", DecodeOptions(depth = 0)) shouldBe
                        mapOf("[a]b" to listOf("1", "2"))
                }

                it("retains outer '0' wrapper for [] overflow when parseLists=false (U23)") {
                    decode(
                        "a[]=b",
                        DecodeOptions(parseLists = false),
                    ) shouldBe mapOf("a" to mapOf("0" to "b"))
                    decode(
                        "a[]=1&a[]=2&a[]=3",
                        DecodeOptions(parseLists = false, listLimit = 2),
                    ) shouldBe mapOf("a" to mapOf("0" to mapOf("0" to "1", "1" to "2", "2" to "3")))
                }

                it("decodes astral numeric entities and maps >0x10FFFF to U+FFFD (Decision A)") {
                    val opt =
                        DecodeOptions(
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                        )
                    decode("a=%26%23128512%3B", opt) shouldBe mapOf("a" to "😀")
                    decode("a=%26%231114111%3B", opt) shouldBe
                        mapOf("a" to String(Character.toChars(0x10FFFF)))
                    decode("a=%26%231114112%3B", opt) shouldBe mapOf("a" to "\uFFFD")
                    decode("a=%26%234294967361%3B", opt) shouldBe mapOf("a" to "\uFFFD")
                    decode("a=%26%2355357%3B", opt) shouldBe mapOf("a" to "\uFFFD")
                    decode("a=%26%2355357%3B%26%2356832%3B", opt) shouldBe mapOf("a" to "😀")
                    decode("a=x%26%2356832%3B%26%2355357%3B%26%2356832%3By", opt) shouldBe
                        mapOf("a" to "x\uFFFD😀y")
                }
            }

            describe(
                "qs v6.17.1 conflict tracking, limited pairs, sparse merge, boundaries, and copyInput",
            ) {
                it(
                    "bounds alternating strictMerge conflicts and preserves overflow precedence (U1)",
                ) {
                    decode("a[z]=o&a=p&a[y]=q&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf("0" to mapOf("z" to "o"), "1" to "p", "y" to "q", "2" to "r"),
                        )
                    decode("a[z]=o&a=p&a[y]=q&a[5]=v&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to mapOf("z" to "o"),
                                    "1" to "p",
                                    "y" to "q",
                                    "5" to "v",
                                    "6" to "r",
                                ),
                        )
                    // Leading-zero numeric keys do not update conflictMax
                    decode("a[z]=o&a=p&a[y]=q&a[05]=v&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to mapOf("z" to "o"),
                                    "1" to "p",
                                    "y" to "q",
                                    "05" to "v",
                                    "2" to "r",
                                ),
                        )
                    // Strict conflict limit throws when nextConflict >= listLimit
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[z]=o&a=p&a[y]=q&[a]=r",
                            DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                        )
                    }
                    decode(
                        "a[z]=o&a=p&a[y]=q&[a]=r",
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = false),
                    ) shouldBe
                        mapOf(
                            "a" to
                                mapOf("0" to mapOf("z" to "o"), "1" to "p", "y" to "q", "2" to "r"),
                        )
                    // Overflow runs before conflict
                    decode("a[z]=o&a=p&a[21]=v&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to mapOf("z" to "o"),
                                    "1" to "p",
                                    "21" to "v",
                                    "22" to "r",
                                ),
                        )
                    // Overflow seeding from target max numeric key (0d415f3)
                    decode("a[5]=v&a[21]=x&a=y") shouldBe
                        mapOf("a" to mapOf("5" to "v", "21" to "x", "22" to "y"))
                    decode("a[100]=v&a[21]=x&a=y") shouldBe
                        mapOf("a" to mapOf("100" to "v", "21" to "x", "101" to "y"))
                    // Primitive-first strictMerge conflicts also append later conflicts (qs 6.17.2)
                    decode("a=p&a[z]=o&a[y]=q&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to "p",
                                    "1" to mapOf("z" to "o"),
                                    "2" to "r",
                                    "y" to "q",
                                ),
                        )
                }

                it("enforces listLimit on 2-element colliding pairs (U2)") {
                    for (limit in listOf(0, 1)) {
                        val soft = DecodeOptions(listLimit = limit)
                        val strict = DecodeOptions(listLimit = limit, throwOnLimitExceeded = true)

                        decode("[a]=x&a=y", soft) shouldBe
                            mapOf("a" to mapOf("0" to "x", "1" to "y"))
                        shouldThrow<IndexOutOfBoundsException> { decode("[a]=x&a=y", strict) }

                        decode("a[b]=x&a=y", soft) shouldBe
                            mapOf("a" to mapOf("0" to mapOf("b" to "x"), "1" to "y"))
                        shouldThrow<IndexOutOfBoundsException> { decode("a[b]=x&a=y", strict) }

                        // Overflowed object-first pair continues appending as overflow
                        decode("a[b]=x&a=y&[a]=z", soft) shouldBe
                            mapOf("a" to mapOf("0" to mapOf("b" to "x"), "1" to "y", "2" to "z"))
                    }
                }

                it("merges sparse and dense lists by occupied element count and placement (U21)") {
                    decode("a[]=x&a[2]=z&a[1]=y") shouldBe mapOf("a" to listOf("x", "y", "z"))
                    decode("a[]=new&a[19]=19&a[0]=0") shouldBe
                        mapOf("a" to listOf("new", "19", "0"))
                    decode("a[19]=x&a=y") shouldBe mapOf("a" to listOf("x", "y"))

                    decode("a[1]=x&a[]=y&a[]=z", DecodeOptions(listLimit = 2)) shouldBe
                        mapOf("a" to mapOf("0" to "y", "1" to "x", "2" to "z"))
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[1]=x&a[]=y&a[]=z",
                            DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                        )
                    }

                    // qs 6.17.2 counts occupied elements, so these sparse merges stay lists
                    // and never trip the limit.
                    decode(
                        "a=s&a[1]=x",
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                    ) shouldBe mapOf("a" to listOf("s", "x"))
                    decode("a=s&a[1]=x", DecodeOptions(listLimit = 2)) shouldBe
                        mapOf("a" to listOf("s", "x"))

                    decode(
                        "a[q][1]=v&a[0]=x&a[0][1]=z&a[][1]=",
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                    ) shouldBe
                        mapOf(
                            "a" to mapOf("0" to listOf("x", "z"), "1" to "", "q" to listOf("v")),
                        )
                    decode(
                        "a[q][1]=v&a[0]=x&a[0][1]=z&a[][1]=",
                        DecodeOptions(listLimit = 2),
                    ) shouldBe
                        mapOf(
                            "a" to mapOf("0" to listOf("x", "z"), "1" to "", "q" to listOf("v")),
                        )
                    decode("a[][1]=w&a[2]=x&a[1]=z") shouldBe mapOf("a" to listOf("w", "x", "z"))
                    decode(
                        "a=&a[1][1]=q,x,y&[a]=q,x,y",
                        DecodeOptions(comma = true, listLimit = 2),
                    ) shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to "",
                                    "1" to "x",
                                    "2" to listOf(mapOf("0" to "q", "1" to "x", "2" to "y")),
                                    "3" to "q",
                                    "4" to "y",
                                ),
                        )
                }

                it(
                    "enforces complete canonical index boundary matrix across all 8 boundaries (D9 / F01)",
                ) {
                    val hugeDigits = "9".repeat(4301)
                    data class BoundaryCase(
                        val n: String,
                        val isOverflow: Boolean,
                        val next1: String? = null,
                        val next2: String? = null,
                    )

                    val cases =
                        listOf(
                            BoundaryCase("2147483647", true, "2147483648", "2147483649"),
                            BoundaryCase("2147483648", true, "2147483649", "2147483650"),
                            BoundaryCase("4294967295", true, "4294967296", "4294967297"),
                            BoundaryCase(
                                "9007199254740991",
                                true,
                                "9007199254740992",
                                "9007199254740993",
                            ),
                            BoundaryCase("9007199254740992", false),
                            BoundaryCase("9007199254740993", false),
                            BoundaryCase("18446744073709551615", false),
                            BoundaryCase(hugeDigits, false),
                        )

                    for (c in cases) {
                        // Duplicate-combine produces exact v6.17.1 parity at EVERY boundary
                        decode("a[${c.n}]=x&a=y&a=z") shouldBe
                            mapOf("a" to mapOf("0" to "y", "1" to "z", c.n to "x"))

                        if (c.isOverflow) {
                            decode("a[${c.n}]=x&a=y") shouldBe
                                mapOf("a" to mapOf(c.n to "x", c.next1!! to "y"))
                            decode("a=y&a[${c.n}]=x") shouldBe
                                mapOf("a" to mapOf("0" to "y", c.n to "x"))
                            decode("a=y&a[${c.n}]=x&[a]=z") shouldBe
                                mapOf("a" to mapOf("0" to "y", c.n to "x", c.next1 to "z"))
                            decode("a[${c.n}]=x&a=y&[a]=z") shouldBe
                                mapOf("a" to mapOf(c.n to "x", c.next1 to "y", c.next2!! to "z"))
                        } else {
                            decode("a[${c.n}]=x&a=y") shouldBe
                                mapOf("a" to listOf(mapOf(c.n to "x"), "y"))
                            decode("a=y&a[${c.n}]=x") shouldBe
                                mapOf("a" to listOf("y", mapOf(c.n to "x")))
                            decode("a[${c.n}]=x&a=y&[a]=z") shouldBe
                                mapOf("a" to listOf(mapOf(c.n to "x"), "y", "z"))
                        }
                    }

                    // Occupied explicit key before/after append and shift at 2^53 boundary
                    decode("a[9007199254740991]=x&a[9007199254740992]=kept&a=y") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "9007199254740991" to "x",
                                    "9007199254740992" to "kept",
                                    "9007199254740993" to "y",
                                ),
                        )
                    decode("a[9007199254740991]=x&a=y&a[9007199254740992]=kept") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "9007199254740991" to "x",
                                    "9007199254740992" to listOf("y", "kept"),
                                ),
                        )
                    // Scalar-first merges shift only when the source holds key 0 (qs 6.17.2), so
                    // the explicit keys stay where they are.
                    decode("a=y&a[9007199254740991]=x&a[9007199254740992]=kept") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to "y",
                                    "9007199254740991" to "x",
                                    "9007199254740992" to "kept",
                                ),
                        )
                }

                it(
                    "does not mutate caller-owned structured inputs and preserves special collections (U11 / F03)",
                ) {
                    // Plain Map & List non-mutation on merge and Undefined compaction
                    val innerMap = mutableMapOf<String, Any?>("keep" to "1", "drop" to Undefined())
                    val innerList = mutableListOf<Any?>(Undefined(), "item")
                    val input =
                        linkedMapOf<String, Any?>(
                            "a" to innerMap,
                            "a[added]" to "2",
                            "b" to innerList,
                        )
                    val decoded = decode(input)
                    decoded shouldBe
                        mapOf(
                            "a" to mapOf("keep" to "1", "added" to "2"),
                            "b" to listOf("item"),
                        )
                    innerMap.containsKey("added") shouldBe false
                    innerMap.containsKey("drop") shouldBe true
                    innerList.size shouldBe 2
                    innerList[0].shouldBeInstanceOf<Undefined>()
                    decoded["a"] shouldNotBeSameInstanceAs innerMap
                    decoded["b"] shouldNotBeSameInstanceAs innerList

                    // F03 Fixture 1: Generic non-List/non-Set Iterable retained as element 0
                    val customIter =
                        object : Iterable<String> {
                            override fun iterator(): Iterator<String> = listOf("x").iterator()
                        }
                    val iterMerged = decode(linkedMapOf("a" to customIter, "[a]" to "y"))
                    val iterList = iterMerged["a"].shouldBeInstanceOf<List<*>>()
                    iterList.size shouldBe 2
                    iterList[0] shouldBeSameInstanceAs customIter
                    iterList[1] shouldBe "y"

                    // F03 Fixture 2: Identity-backed Set preserves equal-but-distinct instances
                    val idSet = Collections.newSetFromMap(IdentityHashMap<String, Boolean>())
                    idSet.add(String(charArrayOf('k')))
                    idSet.add(String(charArrayOf('k')))
                    val setRes = decode(mapOf("a" to idSet))
                    val keptSet = setRes["a"].shouldBeInstanceOf<Set<*>>()
                    keptSet shouldBeSameInstanceAs idSet
                    keptSet.size shouldBe 2

                    // F03 Fixture 3: Single-entry bracket folding copies unpacked Set / Iterable
                    // elements
                    val dSet = mutableMapOf<String, Any?>("keep" to "v", "drop" to Undefined())
                    val foldedSet = decode(mapOf("a[]" to setOf(dSet)))
                    foldedSet shouldBe mapOf("a" to listOf(mapOf("keep" to "v")))
                    dSet.containsKey("drop") shouldBe true

                    val dIter = mutableMapOf<String, Any?>("keep" to "v", "drop" to Undefined())
                    val customIterOfD =
                        object : Iterable<Any?> {
                            override fun iterator(): Iterator<Any?> = listOf(dIter).iterator()
                        }
                    val foldedIter = decode(mapOf("a[]" to customIterOfD))
                    foldedIter shouldBe mapOf("a" to listOf(mapOf("keep" to "v")))
                    dIter.containsKey("drop") shouldBe true

                    // F03 Fixture 4: Multi-entry merge unpacking leaves original map inside
                    // Set/Iterable untouched
                    val fixtures =
                        listOf<Pair<Boolean, (Any?) -> Iterable<Any?>>>(
                            true to { el -> setOf(el) },
                            false to
                                { el ->
                                    object : Iterable<Any?> {
                                        override fun iterator(): Iterator<Any?> =
                                            listOf(el).iterator()
                                    }
                                },
                        )
                    for ((expectSet, wrap) in fixtures) {
                        val d1 = mutableMapOf<String, Any?>("old" to "v", "drop" to Undefined())
                        val resMap =
                            decode(linkedMapOf("a" to wrap(d1), "[a]" to mapOf("1" to "y")))
                        resMap shouldBe mapOf("a" to mapOf("0" to mapOf("old" to "v"), "1" to "y"))
                        d1.containsKey("drop") shouldBe true

                        val d2 = mutableMapOf<String, Any?>("old" to "v", "drop" to Undefined())
                        val resList =
                            decode(
                                linkedMapOf("a" to wrap(d2), "[a]" to listOf(mapOf("new" to "x"))),
                            )
                        val aVal = resList["a"]
                        if (expectSet) {
                            // Compaction keeps Undefined entries reachable only through Sets.
                            val set = aVal.shouldBeInstanceOf<Set<*>>()
                            set.size shouldBe 1
                            val elem = set.first().shouldBeInstanceOf<Map<*, *>>()
                            elem shouldNotBeSameInstanceAs d2
                            elem["old"] shouldBe "v"
                            elem["new"] shouldBe "x"
                        } else {
                            aVal.shouldBeInstanceOf<List<*>>() shouldBe
                                listOf(mapOf("old" to "v", "new" to "x"))
                        }
                        d2.containsKey("new") shouldBe false
                        d2.containsKey("drop") shouldBe true
                    }
                }

                it("uses the last value for top-level key coercion collisions") {
                    for (value in listOf(false, 0, "", null)) {
                        val decoded =
                            decode(linkedMapOf<Any, Any?>("1" to "x", "middle" to "v", 1 to value))
                        decoded.keys.toList() shouldBe listOf("1", "middle")
                        decoded["1"] shouldBe value
                    }

                    val first = String("dup".toCharArray())
                    val second = String("dup".toCharArray())
                    val identity =
                        IdentityHashMap<Any, Any?>().apply {
                            put(first, "one")
                            put(second, "two")
                            put(2, "two as a key")
                        }
                    val decoded = decode(identity)
                    decoded["dup"].shouldBeInstanceOf<List<*>>().toSet() shouldBe
                        setOf("one", "two")
                    decoded["2"] shouldBe "two as a key"
                }

                it("keeps membership valid when a merged Set contains a shared map") {
                    for (updateFirst in listOf(false, true)) {
                        val original = linkedMapOf("x" to "v")
                        val setEntries = listOf("a" to setOf(original), "[a]" to "tail")
                        val mapEntries = listOf("b" to original, "b[y]" to "z")
                        val entries =
                            if (updateFirst) mapEntries + setEntries else setEntries + mapEntries
                        val decoded = decode(linkedMapOf(*entries.toTypedArray()))
                        val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                        val shared = decoded["b"].shouldBeInstanceOf<Map<*, *>>()

                        set.first() shouldBeSameInstanceAs shared
                        set.contains(shared) shouldBe true
                        set.contains(mapOf("x" to "v", "y" to "z")) shouldBe true
                        original shouldBe mapOf("x" to "v")
                    }
                }

                it("deduplicates Set members after updates to equal but distinct maps") {
                    for (updateFirst in listOf(false, true)) {
                        val first = linkedMapOf("x" to "v")
                        val second = linkedMapOf("x" to "v")
                        val source = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                        source.add(first)
                        source.add(second)
                        val setEntries = listOf("a" to source, "[a]" to "tail")
                        val mapEntries = listOf("b" to second, "b[y]" to "z")
                        val entries =
                            if (updateFirst) mapEntries + setEntries else setEntries + mapEntries
                        val decoded = decode(linkedMapOf(*entries.toTypedArray()))
                        val result = decoded["a"].shouldBeInstanceOf<Set<*>>()
                        result shouldBe
                            setOf(mapOf("x" to "v"), mapOf("x" to "v", "y" to "z"), "tail")
                        result.single { it == decoded["b"] } shouldBeSameInstanceAs decoded["b"]
                        second shouldBe first
                    }
                }

                it(
                    "writes widened aliases through nested Set members, including singleton merges",
                ) {
                    for (singleton in listOf(false, true)) {
                        val child = sortedMapOf(1 to "one")
                        val parent =
                            linkedMapOf<String, Any?>(
                                "map" to child,
                                "list" to mutableListOf(child, Undefined()),
                                "keepUndefined" to Undefined(),
                            )
                        val operand = if (singleton) listOf(mapOf("added" to "value")) else "tail"
                        val decoded =
                            decode(
                                linkedMapOf(
                                    "a" to setOf(parent),
                                    "[a]" to operand,
                                    "b" to child,
                                    "b[new]" to "two",
                                ),
                            )
                        val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                        val member = set.first().shouldBeInstanceOf<Map<*, *>>()
                        val widened = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                        widened["new"] shouldBe "two"
                        member["map"] shouldBeSameInstanceAs widened
                        val nested = member["list"].shouldBeInstanceOf<List<*>>()
                        nested[0] shouldBeSameInstanceAs widened
                        nested[1].shouldBeInstanceOf<Undefined>()
                        member["keepUndefined"].shouldBeInstanceOf<Undefined>()
                        set.contains(member) shouldBe true
                        child shouldBe sortedMapOf(1 to "one")
                    }
                }

                it("keeps a Set member that becomes cyclic through an alias") {
                    for (cycleFirst in listOf(false, true)) {
                        val original = linkedMapOf<String, Any?>("x" to "v")
                        val setEntries = listOf("a" to setOf(original), "[a]" to "tail")
                        val mapEntries = listOf("b" to original, "b[self]" to original)
                        val entries =
                            if (cycleFirst) mapEntries + setEntries else setEntries + mapEntries
                        val decoded = decode(linkedMapOf(*entries.toTypedArray()))
                        val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                        val shared = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                        set.size shouldBe 2
                        set.first() shouldBeSameInstanceAs shared
                        shared["self"] shouldBeSameInstanceAs shared
                        set.contains(shared) shouldBe true
                        set.contains("tail") shouldBe true
                        original shouldBe mapOf("x" to "v")
                    }
                }

                it("numbers distinct Set members in encounter order when a merge produces a map") {
                    val repeated =
                        decode(linkedMapOf("a" to setOf("x"), "[a]" to "x", "a[tag]" to "z"))
                    repeated["a"] shouldBe mapOf("0" to "x", "tag" to "z")
                    val distinct =
                        decode(linkedMapOf("a" to setOf("x"), "[a]" to "y", "a[tag]" to "z"))
                    distinct["a"] shouldBe mapOf("0" to "x", "1" to "y", "tag" to "z")
                    val equalMaps =
                        decode(
                            linkedMapOf(
                                "a" to setOf(mapOf("value" to "x")),
                                "[a]" to listOf("separator", mapOf("value" to "x")),
                                "a[tag]" to "z",
                            ),
                        )
                    equalMaps["a"] shouldBe
                        mapOf("0" to mapOf("value" to "x"), "1" to "separator", "tag" to "z")
                }

                it("retains pending equal candidates across consecutive Set merges") {
                    val first = linkedMapOf("x" to "v")
                    val second = linkedMapOf("x" to "v")
                    val both = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                    both.add(first)
                    both.add(second)
                    val decoded =
                        decode(
                            linkedMapOf(
                                "a.items" to both,
                                "a[items]" to "first tail",
                                "[a][items]" to "second tail",
                                "b" to second,
                                "b[y]" to "z",
                            ),
                            DecodeOptions(allowDots = true),
                        )
                    val nested = decoded["a"].shouldBeInstanceOf<Map<*, *>>()
                    nested["items"] shouldBe
                        setOf(first, mapOf("x" to "v", "y" to "z"), "first tail", "second tail")
                }

                it("uses distinct Set positions before a sparse merge with lists disabled") {
                    val member = mapOf("x" to "v")
                    val both = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                    both.add(member)
                    both.add(linkedMapOf("x" to "v"))
                    val decoded =
                        decode(
                            linkedMapOf(
                                "a.items" to both,
                                "a[items]" to emptyList<Any?>(),
                                "[a][items]" to listOf(Undefined(), mapOf("new" to "value")),
                            ),
                            DecodeOptions(allowDots = true, parseLists = false),
                        )
                    val nested = decoded["a"].shouldBeInstanceOf<Map<*, *>>()
                    nested["items"] shouldBe mapOf("0" to member, "1" to mapOf("new" to "value"))
                }

                it("looks up absent and reinserted cyclic Set members without hashing them") {
                    val original = linkedMapOf<String, Any?>("x" to "v")
                    val decoded =
                        decode(
                            linkedMapOf(
                                "a" to setOf(original),
                                "[a]" to listOf("tail", mapOf("stable" to "v")),
                                "b" to original,
                                "b[self]" to original,
                            ),
                        )
                    val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()
                    val shared = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                    val anotherCycle = linkedMapOf<String, Any?>()
                    anotherCycle["self"] = anotherCycle

                    set.remove(shared) shouldBe true
                    set.contains(shared) shouldBe false
                    set.remove(shared) shouldBe false
                    set.add(shared) shouldBe true
                    set.contains(shared) shouldBe true
                    set.contains(anotherCycle) shouldBe false
                    set.add(anotherCycle) shouldBe true
                    set.contains(anotherCycle) shouldBe true
                    set.contains(mapOf("stable" to "v")) shouldBe true
                }

                it("walks caller-owned sequential lists without indexed reads") {
                    var indexedReads = 0
                    val list =
                        object : LinkedList<Any?>() {
                            override fun get(index: Int): Any? {
                                indexedReads++
                                return super.get(index)
                            }
                        }
                    repeat(256) { list.add(it) }
                    val original = setOf(list)
                    val result =
                        decode(
                            linkedMapOf("a" to setOf("first"), "[a]" to "second", "b" to original),
                        )

                    result["a"] shouldBe setOf("first", "second")
                    result["b"] shouldBeSameInstanceAs original
                    original.single() shouldBeSameInstanceAs list
                    indexedReads shouldBe 0
                }

                it("finalizes a singleton Set without hashing its shared acyclic graph") {
                    var hashes = 0
                    val leafKey =
                        object {
                            override fun hashCode(): Int {
                                hashes++
                                return 11
                            }
                        }
                    var original: Map<*, *> = linkedMapOf(leafKey to "value")
                    repeat(12) { original = linkedMapOf("left" to original, "right" to original) }
                    hashes = 0

                    val decoded =
                        decode(
                            linkedMapOf(
                                "a" to setOf(original),
                                "[a]" to listOf(mapOf("added" to "value")),
                            ),
                        )
                    val result = decoded["a"].shouldBeInstanceOf<Set<*>>()
                    val member = result.single().shouldBeInstanceOf<Map<*, *>>()
                    member["left"] shouldBeSameInstanceAs member["right"]
                    member["added"] shouldBe "value"
                    result.contains(member) shouldBe true
                    (hashes <= 2) shouldBe true
                }

                it("indexes shared acyclic graphs without rehashing repeated edges") {
                    for (turnIntoMap in listOf(true, false)) {
                        var hashes = 0
                        val leafKey =
                            object {
                                override fun hashCode(): Int {
                                    hashes++
                                    return 11
                                }
                            }
                        fun sharedGraph(): Map<*, *> {
                            var node: Map<*, *> = linkedMapOf(leafKey to "value")
                            repeat(12) { node = linkedMapOf("left" to node, "right" to node) }
                            return node
                        }
                        val first = sharedGraph()
                        val equal = sharedGraph()
                        val candidates = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                        candidates.add(first)
                        candidates.add(equal)
                        hashes = 0
                        val input = linkedMapOf("a" to candidates, "[a]" to "tail")
                        if (turnIntoMap) input["a[tag]"] = "value"

                        val result = decode(input)["a"]
                        val member =
                            if (turnIntoMap) {
                                    val map = result.shouldBeInstanceOf<Map<*, *>>()
                                    map.keys.toList() shouldBe listOf("0", "1", "tag")
                                    map["1"] shouldBe "tail"
                                    map["tag"] shouldBe "value"
                                    map["0"]
                                } else {
                                    val set = result.shouldBeInstanceOf<Set<*>>()
                                    set.size shouldBe 2
                                    set.contains(equal) shouldBe true
                                    set.contains("tail") shouldBe true
                                    set.first()
                                }
                                .shouldBeInstanceOf<Map<*, *>>()
                        member["left"] shouldBeSameInstanceAs member["right"]
                        (hashes <= 32) shouldBe true
                    }
                }

                it("indexes deep acyclic maps and lists without using the JVM call stack") {
                    fun nested(): Pair<Any, Int> {
                        var value: Any = "leaf"
                        var hash = value.hashCode()
                        repeat(2500) {
                            value = listOf(linkedMapOf("next" to value))
                            hash = 31 + ("next".hashCode() xor hash)
                        }
                        return value to hash
                    }
                    val (original, hash) = nested()
                    val (equal, _) = nested()
                    val set =
                        decode(linkedMapOf("a" to setOf(original), "[a]" to "tail"))["a"]
                            .shouldBeInstanceOf<Set<*>>()

                    set.size shouldBe 2
                    set.contains(equal) shouldBe true
                    set.hashCode() shouldBe hash + "tail".hashCode()
                }

                it("deduplicates unordered nested Sets by value even with colliding hashes") {
                    val first = mapOf("values" to linkedSetOf("AaAa", "BBBB"), "missing" to null)
                    val equal = mapOf("values" to linkedSetOf("BBBB", "AaAa"), "missing" to null)
                    val other = mapOf("values" to linkedSetOf("AaBB", "BBAa"), "missing" to null)
                    first.hashCode() shouldBe other.hashCode()
                    val input = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                    input.add(first)
                    input.add(equal)
                    input.add(other)
                    val decoded = decode(linkedMapOf("a" to input, "[a]" to "tail"))
                    val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                    set.size shouldBe 3
                    set.contains(first) shouldBe true
                    set.contains(equal) shouldBe true
                    set.contains(other) shouldBe true
                    set.hashCode() shouldBe setOf(first, other, "tail").hashCode()
                }

                it("keeps unequal container members with the same structural hash") {
                    val pairs =
                        listOf(
                            mapOf("a" to "") to mapOf("a" to "", "extra" to "extra"),
                            mapOf("Aa" to null) to mapOf("BB" to null),
                            emptyList<Int>() to listOf(-30),
                            listOf(0, 31) to listOf(1, 0),
                            emptySet<Int>() to setOf(0),
                            setOf(1, 4) to setOf(2, 3),
                        )
                    for ((first, second) in pairs) {
                        first.hashCode() shouldBe second.hashCode()
                        val candidates = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                        candidates.add(first)
                        candidates.add(second)
                        val merged =
                            decode(linkedMapOf("a" to candidates, "[a]" to "tail"))["a"]
                                .shouldBeInstanceOf<Set<*>>()

                        merged.size shouldBe 3
                        merged.contains(first) shouldBe true
                        merged.contains(second) shouldBe true
                        merged.hashCode() shouldBe
                            first.hashCode() + second.hashCode() + "tail".hashCode()
                    }
                }

                it("keeps the Set ordered and mutable after final deduplication") {
                    val first = linkedMapOf("x" to "v")
                    val second = linkedMapOf("x" to "v")
                    val input = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                    input.add(first)
                    input.add(second)
                    val decoded = decode(linkedMapOf("a" to input, "[a]" to listOf("tail", "tail")))
                    val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()

                    set.toList() shouldBe listOf(first, "tail")
                    set.hashCode() shouldBe setOf(first, "tail").hashCode()
                    set.add(second) shouldBe false
                    set.remove(second) shouldBe true
                    set.remove(second) shouldBe false
                    set.add(null) shouldBe true
                    set.add(null) shouldBe false
                    set.toList() shouldBe listOf("tail", null)
                    input.size shouldBe 2
                }

                it("supports adding a second member to a singleton merged Set") {
                    val original = setOf(mapOf("old" to "value"))
                    val decoded =
                        decode(
                            linkedMapOf("a" to original, "[a]" to listOf(mapOf("new" to "value"))),
                        )
                    val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()
                    val expected = mapOf("old" to "value", "new" to "value")

                    set.add(expected) shouldBe false
                    set.add("tail") shouldBe true
                    set.toList() shouldBe listOf(expected, "tail")
                    set.hashCode() shouldBe setOf(expected, "tail").hashCode()
                    set.remove(expected) shouldBe true
                    set.contains(expected) shouldBe false
                }

                it("uses occupied entries when applying list limits to structured list merges") {
                    val left = listOf("first", "second")
                    val right = listOf("third", "fourth")
                    val input = linkedMapOf("a" to left, "[a]" to right)

                    decode(input, DecodeOptions(listLimit = 4))["a"] shouldBe left + right
                    decode(input, DecodeOptions(listLimit = 3))["a"] shouldBe
                        mapOf("0" to "first", "1" to "second", "2" to "third", "3" to "fourth")
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(input, DecodeOptions(listLimit = 3, throwOnLimitExceeded = true))
                    }
                    val sparse =
                        linkedMapOf(
                            "a" to listOf(Undefined(), "x"),
                            "[a]" to listOf(Undefined(), "y"),
                        )
                    decode(sparse, DecodeOptions(parseLists = false))["a"] shouldBe
                        mapOf("1" to "x", "2" to "y")
                    decode(linkedMapOf("a" to emptySet<Any?>(), "[a]" to emptyList<Any?>()))[
                        "a"] shouldBe emptySet<Any?>()
                }

                it("writes sparse list entries into sorted maps according to their key policy") {
                    val comparable = sortedMapOf("1" to "old")
                    val incompatible = sortedMapOf(1 to "integer")
                    val sparse = listOf(Undefined(), "item")
                    val decoded =
                        decode(
                            linkedMapOf(
                                "a" to comparable,
                                "[a]" to sparse,
                                "b" to incompatible,
                                "[b]" to sparse,
                            ),
                        )
                    val a = decoded["a"].shouldBeInstanceOf<SortedMap<*, *>>()
                    val b = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                    a shouldBe mapOf("1" to listOf("old", "item"))
                    b shouldBe mapOf(1 to "integer", "1" to "item")
                    comparable shouldBe sortedMapOf("1" to "old")
                    incompatible shouldBe sortedMapOf(1 to "integer")
                }

                it("preserves a cyclic map in a singleton merged Set") {
                    val original = linkedMapOf<String, Any?>()
                    original["self"] = original
                    val decoded =
                        decode(
                            linkedMapOf("a" to setOf(original), "[a]" to listOf(mapOf("y" to "z"))),
                        )
                    val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()
                    val merged = set.single().shouldBeInstanceOf<Map<*, *>>()

                    merged["self"] shouldBeSameInstanceAs merged
                    merged["y"] shouldBe "z"
                    set.contains(merged) shouldBe true
                    set.remove(merged) shouldBe true
                    set.isEmpty() shouldBe true
                    set.add(merged) shouldBe true
                    set.add("tail") shouldBe true
                    set.first() shouldBeSameInstanceAs merged
                    set.contains(merged) shouldBe true
                    original.containsKey("y") shouldBe false
                }

                it(
                    "preserves singleton and two-entry IdentityHashMap semantics across copy, merge, overflow, and conflict (F03)",
                ) {
                    // F03 Fixture 5: Singleton IdentityHashMap
                    val k1 = String(charArrayOf('k'))
                    val k2 = String(charArrayOf('k'))
                    val singletonId = IdentityHashMap<Any?, Any?>().apply { put(k1, 1) }

                    val copiedOnly =
                        decode(mapOf("a" to singletonId))["a"].shouldBeInstanceOf<
                            IdentityHashMap<*, *>,
                        >()
                    copiedOnly shouldNotBeSameInstanceAs singletonId
                    copiedOnly[k1] shouldBe 1
                    copiedOnly[k2] shouldBe null

                    val mergedSingleton =
                        decode(linkedMapOf("a" to singletonId, "[a]" to mapOf("extra" to "z")))["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    mergedSingleton shouldNotBeSameInstanceAs singletonId
                    mergedSingleton[k1] shouldBe 1
                    mergedSingleton[k2] shouldBe null
                    mergedSingleton["extra"] shouldBe "z"
                    singletonId.containsKey("extra") shouldBe false

                    // F03 Fixture 6: Two-entry IdentityHashMap
                    val twoId =
                        IdentityHashMap<Any?, Any?>().apply {
                            put(k1, "first")
                            put(k2, "second")
                        }

                    val twoCopied =
                        decode(mapOf("a" to twoId))["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    twoCopied shouldNotBeSameInstanceAs twoId
                    twoCopied.size shouldBe 2
                    twoCopied[k1] shouldBe "first"
                    twoCopied[k2] shouldBe "second"

                    val leftMerged =
                        decode(linkedMapOf("a" to twoId, "[a]" to mapOf("extra" to "z")))["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    leftMerged.size shouldBe 3
                    leftMerged[k1] shouldBe "first"
                    leftMerged[k2] shouldBe "second"

                    val rightMerged =
                        decode(linkedMapOf("a" to mapOf("extra" to "z"), "[a]" to twoId))["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    rightMerged.size shouldBe 3
                    rightMerged[k1] shouldBe "first"
                    rightMerged[k2] shouldBe "second"

                    // Overflow-left + append
                    val ovLeftRaw =
                        decode(linkedMapOf("a[21]" to "x", "[a]" to twoId, "a" to "y"))["a"]
                    (ovLeftRaw is Utils.OverflowMap) shouldBe false
                    val ovLeft = ovLeftRaw.shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    Utils.isOverflow(ovLeft) shouldBe true
                    ovLeft.size shouldBe 4
                    ovLeft[k1] shouldBe "first"
                    ovLeft[k2] shouldBe "second"
                    ovLeft.entries.first { it.key == "21" }.value shouldBe "x"
                    ovLeft.entries.first { it.key == "22" }.value shouldBe "y"

                    // Overflow-left with two distinct "555" identity keys + shift
                    val s555a = String(charArrayOf('5', '5', '5'))
                    val s555b = String(charArrayOf('5', '5', '5'))
                    val two555 =
                        IdentityHashMap<Any?, Any?>().apply {
                            put(s555a, "first555")
                            put(s555b, "second555")
                        }
                    val ov555 =
                        decode(linkedMapOf("a[21]" to "x", "[a]" to two555))["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    ov555.size shouldBe 3
                    ov555[s555a] shouldBe "first555"
                    ov555[s555b] shouldBe "second555"

                    val shifted555 =
                        Utils.merge("s", ov555).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    shifted555.size shouldBe 4
                    val shifted555ByKey =
                        shifted555.entries.associate { it.key.toString() to it.value }
                    shifted555ByKey.keys.size shouldBe 4
                    shifted555ByKey["0"] shouldBe "s"
                    shifted555ByKey["21"] shouldBe "x"
                    setOf(shifted555ByKey["555"], shifted555ByKey["556"]) shouldBe
                        setOf("first555", "second555")

                    // Overflow-right + append
                    val ovRight =
                        decode(linkedMapOf("a" to twoId, "a[21]" to "x", "[a]" to "y"))["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    Utils.isOverflow(ovRight) shouldBe true
                    ovRight.size shouldBe 4
                    ovRight[k1] shouldBe "first"
                    ovRight[k2] shouldBe "second"

                    // Conflict-list conversion with IdentityHashMap
                    val confId =
                        decode(linkedMapOf("a[b]" to "x", "a" to "y", "[a]" to twoId))["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    confId.size shouldBe 4
                    confId[k1] shouldBe "first"
                    confId[k2] shouldBe "second"

                    // Occupied numeric-slot skip on pure identity map
                    val id9007 =
                        IdentityHashMap<Any?, Any?>().apply {
                            put(String("9007199254740992".toCharArray()), "kept")
                        }
                    val skipped =
                        decode(
                                linkedMapOf(
                                    "a[9007199254740991]" to "x",
                                    "[a]" to id9007,
                                    "a" to "y",
                                ),
                            )["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    skipped.size shouldBe 3
                    skipped.entries.count { it.key == "9007199254740992" } shouldBe 1
                    skipped.entries.first { it.key == "9007199254740992" }.value shouldBe "kept"
                    skipped.entries.first { it.key == "9007199254740993" }.value shouldBe "y"

                    // Later explicit synthesized numeric key merges into ONE entry
                    val mergedSynth =
                        decode(
                                linkedMapOf(
                                    "a[9007199254740991]" to "x",
                                    "[a]" to twoId,
                                    "a" to "y",
                                    "a[9007199254740992]" to "kept",
                                ),
                            )["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    mergedSynth.entries.count { it.key == "9007199254740992" } shouldBe 1
                    mergedSynth.entries.first { it.key == "9007199254740992" }.value shouldBe
                        listOf("y", "kept")

                    // Merging exact reference k1 updates ONLY k1, leaving k2 untouched
                    val updatedK1 =
                        decode(linkedMapOf("a" to twoId, "[a]" to mapOf(k1 to "updated")))["a"]
                            .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    updatedK1.size shouldBe 2
                    updatedK1[k1] shouldBe listOf("first", "updated")
                    updatedK1[k2] shouldBe "second"
                }

                it(
                    "preserves TreeMap comparators, collision-checked right priming, and HybridIdentityMap widening (F03)",
                ) {
                    // Case-insensitive TreeMap
                    val ciTree =
                        TreeMap<String, Any?>(String.CASE_INSENSITIVE_ORDER).apply { put("A", "1") }

                    val ciCopied =
                        decode(mapOf("a" to ciTree))["a"].shouldBeInstanceOf<TreeMap<*, *>>()
                    ciCopied shouldNotBeSameInstanceAs ciTree
                    ciCopied["a"] shouldBe "1"

                    val ciExtra =
                        decode(linkedMapOf("a" to ciTree, "[a]" to mapOf("extra" to "z")))["a"]
                            .shouldBeInstanceOf<TreeMap<*, *>>()
                    ciExtra["a"] shouldBe "1"
                    ciExtra["EXTRA"] shouldBe "z"
                    ciTree.containsKey("extra") shouldBe false

                    val ciMerged =
                        decode(linkedMapOf("a" to ciTree, "[a]" to mapOf("a" to "2")))["a"]
                            .shouldBeInstanceOf<TreeMap<*, *>>()
                    ciMerged["A"] shouldBe listOf("1", "2")
                    ciMerged["a"] shouldBe listOf("1", "2")

                    // Null key triggers NPE widening to LinkedHashMap
                    val ciNullWidened =
                        decode(linkedMapOf("a" to ciTree, "[a]" to mapOf<Any?, Any?>(null to "z")))[
                                "a"]
                            .shouldBeInstanceOf<LinkedHashMap<*, *>>()
                    ciNullWidened["A"] shouldBe "1"
                    ciNullWidened[null] shouldBe "z"

                    // Right-hand compatible TreeMap under overflow stays unwrapped TreeMap
                    val ciRightOvRaw = decode(linkedMapOf("a[21]" to "x", "[a]" to ciTree))["a"]
                    (ciRightOvRaw is Utils.OverflowMap) shouldBe false
                    val ciRightOv = ciRightOvRaw.shouldBeInstanceOf<TreeMap<*, *>>()
                    Utils.isOverflow(ciRightOv) shouldBe true
                    ciRightOv["a"] shouldBe "1"
                    ciRightOv["21"] shouldBe "x"

                    // Right-hand TreeMap priming collision abort preserves BOTH "A" and "a"
                    val ciB =
                        TreeMap<String, Any?>(String.CASE_INSENSITIVE_ORDER).apply { put("B", "3") }
                    val ciAborted =
                        decode(
                                linkedMapOf(
                                    "a" to linkedMapOf("A" to "1", "a" to "2"),
                                    "[a]" to ciB,
                                ),
                            )["a"]
                            .shouldBeInstanceOf<LinkedHashMap<*, *>>()
                    ciAborted shouldBe mapOf("A" to "1", "a" to "2", "B" to "3")

                    // Comparator-distinct equals-equal Box keys in TreeMap
                    class Box(val label: String, val order: Int) {
                        override fun equals(other: Any?): Boolean =
                            other is Box && other.label == label

                        override fun hashCode(): Int = label.hashCode()
                    }
                    val b1 = Box("k", 1)
                    val b2 = Box("k", 2)
                    val boxTree =
                        TreeMap<Box, Any?>(compareBy { it.order }).apply {
                            put(b1, "first")
                            put(b2, "second")
                        }

                    // Left-operand CCE widening -> unwrapped HybridIdentityMap
                    val boxLeftExtra =
                        decode(linkedMapOf("a" to boxTree, "[a]" to mapOf("extra" to "z")))["a"]
                            .shouldBeInstanceOf<Utils.HybridIdentityMap>()
                    boxLeftExtra.size shouldBe 3
                    boxLeftExtra[b1] shouldBe "first"
                    boxLeftExtra[b2] shouldBe "second"
                    boxLeftExtra[Box("k", 99)] shouldBe null
                    boxLeftExtra["extra"] shouldBe "z"
                    boxTree.size shouldBe 2

                    // Left-operand NPE widening -> unwrapped HybridIdentityMap
                    val boxLeftNull =
                        decode(
                                linkedMapOf(
                                    "a" to boxTree,
                                    "[a]" to mapOf<Any?, Any?>(null to "z"),
                                ),
                            )["a"]
                            .shouldBeInstanceOf<Utils.HybridIdentityMap>()
                    boxLeftNull.size shouldBe 3
                    boxLeftNull[b1] shouldBe "first"
                    boxLeftNull[b2] shouldBe "second"
                    boxLeftNull[null] shouldBe "z"

                    // Right-operand plain merge -> unwrapped HybridIdentityMap
                    val boxRightPlain =
                        decode(linkedMapOf("a" to mapOf("extra" to "z"), "[a]" to boxTree))["a"]
                            .shouldBeInstanceOf<Utils.HybridIdentityMap>()
                    boxRightPlain.size shouldBe 3
                    boxRightPlain[b1] shouldBe "first"
                    boxRightPlain[b2] shouldBe "second"
                    boxRightPlain["extra"] shouldBe "z"

                    // Overflow-left + append -> unwrapped HybridIdentityMap tracked in
                    // WeakIdentityTable
                    val boxOvLeftRaw =
                        decode(linkedMapOf("a[21]" to "x", "[a]" to boxTree, "a" to "y"))["a"]
                    (boxOvLeftRaw is Utils.OverflowMap) shouldBe false
                    val boxOvLeft = boxOvLeftRaw.shouldBeInstanceOf<Utils.HybridIdentityMap>()
                    Utils.isOverflow(boxOvLeft) shouldBe true
                    boxOvLeft.size shouldBe 4
                    boxOvLeft["21"] shouldBe "x"
                    boxOvLeft["22"] shouldBe "y"
                    boxOvLeft[b1] shouldBe "first"
                    boxOvLeft[b2] shouldBe "second"
                    boxTree.size shouldBe 2
                }

                it(
                        "terminates cleanly when cyclic structured inputs meet during merge (D6 / 6b64e77 safety guard)",
                    )
                    .config(timeout = 5.seconds) {
                        // Two cyclic maps meeting on the same path
                        val c1 = mutableMapOf<String, Any?>("x" to "1")
                        c1["self"] = c1
                        val c2 = mutableMapOf<String, Any?>("y" to "2")
                        c2["self"] = c2

                        val mergedMaps = decode(linkedMapOf("a" to c1, "[a]" to c2))
                        val aMap = mergedMaps["a"].shouldBeInstanceOf<Map<*, *>>()
                        aMap shouldNotBeSameInstanceAs c1
                        aMap shouldNotBeSameInstanceAs c2
                        aMap["x"] shouldBe "1"
                        aMap["y"] shouldBe "2"
                        aMap.containsKey("self") shouldBe true
                        c1.containsKey("y") shouldBe false
                        c2.containsKey("x") shouldBe false

                        // Two cyclic lists meeting on the same path
                        val l1 = mutableListOf<Any?>()
                        l1.add(l1)
                        val l2 = mutableListOf<Any?>()
                        l2.add(l2)
                        val mergedLists = decode(linkedMapOf("a" to l1, "[a]" to l2))
                        val aList = mergedLists["a"].shouldBeInstanceOf<List<*>>()
                        aList shouldNotBeSameInstanceAs l1
                        aList shouldNotBeSameInstanceAs l2
                        l1.size shouldBe 1
                        l2.size shouldBe 1

                        // Cross-type cyclic list + cyclic map meeting on the same path
                        val lc = mutableListOf<Any?>()
                        lc.add(lc)
                        val mc = mutableMapOf<String, Any?>("extra" to "z")
                        mc["0"] = mc
                        val mergedCross = decode(linkedMapOf("a" to lc, "[a]" to mc))
                        val aCross = mergedCross["a"].shouldBeInstanceOf<Map<*, *>>()
                        aCross["extra"] shouldBe "z"
                        aCross.containsKey("0") shouldBe true

                        // Mutual 2-cycles meeting
                        val a1 = mutableMapOf<String, Any?>("k1" to "v1")
                        val a2 = mutableMapOf<String, Any?>("k2" to "v2")
                        a1["next"] = a2
                        a2["next"] = a1
                        val b1 = mutableMapOf<String, Any?>("m1" to "w1")
                        val b2 = mutableMapOf<String, Any?>("m2" to "w2")
                        b1["next"] = b2
                        b2["next"] = b1
                        val mergedMutual = decode(linkedMapOf("a" to a1, "[a]" to b1))
                        val aMut = mergedMutual["a"].shouldBeInstanceOf<Map<*, *>>()
                        aMut["k1"] shouldBe "v1"
                        aMut["m1"] shouldBe "w1"
                        val nextMut = aMut["next"].shouldBeInstanceOf<Map<*, *>>()
                        nextMut["k2"] shouldBe "v2"
                        nextMut["m2"] shouldBe "w2"

                        // Shared non-cyclic diamond references preserve alias identity and merge
                        // both branches into the shared copied map, matching Node qs v6.17.1
                        val shared = mutableMapOf<String, Any?>("x" to "1")
                        val diamond =
                            decode(
                                linkedMapOf(
                                    "a" to mapOf("p" to shared, "q" to shared),
                                    "[a]" to
                                        mapOf(
                                            "p" to mapOf("y" to "2"),
                                            "q" to mapOf("y" to "3"),
                                        ),
                                ),
                            )
                        val diamondA = diamond["a"].shouldBeInstanceOf<Map<*, *>>()
                        (diamondA["p"] === diamondA["q"]) shouldBe true
                        diamond shouldBe
                            mapOf(
                                "a" to
                                    mapOf(
                                        "p" to mapOf("x" to "1", "y" to listOf("2", "3")),
                                        "q" to mapOf("x" to "1", "y" to listOf("2", "3")),
                                    ),
                            )
                        shared shouldBe mapOf("x" to "1")
                    }

                it("preserves explicit null targets when merging into maps and overflow maps") {
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a&a[b]=x",
                            DecodeOptions(
                                strictNullHandling = true,
                                listLimit = 1,
                                throwOnLimitExceeded = true,
                            ),
                        )
                    }
                    decode(
                        "a&a[b]=x",
                        DecodeOptions(strictNullHandling = true, listLimit = 1),
                    ) shouldBe mapOf("a" to mapOf("0" to null, "1" to mapOf("b" to "x")))
                    decode(
                        "a&a[b]=x",
                        DecodeOptions(strictNullHandling = true, listLimit = 2),
                    ) shouldBe mapOf("a" to listOf(null, mapOf("b" to "x")))

                    decode(
                        "a&a[2]=x&[a]=y",
                        DecodeOptions(strictNullHandling = true, listLimit = 1),
                    ) shouldBe mapOf("a" to mapOf("0" to null, "2" to "x", "3" to "y"))

                    // null as occupied list element vs absent key insertion vs null source no-op
                    decode(
                        "a&a=y",
                        DecodeOptions(strictNullHandling = true, listLimit = 2),
                    ) shouldBe mapOf("a" to listOf(null, "y"))
                    decode("a=1&b", DecodeOptions(strictNullHandling = true)) shouldBe
                        mapOf("a" to "1", "b" to null)
                    decode(linkedMapOf("a" to "keep", "[a]" to null)) shouldBe
                        mapOf("a" to listOf("keep", null))
                }

                it(
                    "enforces canonical numeric-root currentListLength for lists and UTF-16 strings independent of parseLists (D10)",
                ) {
                    val strict = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                    val strictNoLists =
                        DecodeOptions(
                            listLimit = 1,
                            throwOnLimitExceeded = true,
                            parseLists = false,
                        )

                    for (opts in listOf(strict, strictNoLists)) {
                        shouldThrow<IndexOutOfBoundsException> {
                            decode(mapOf("0[]" to listOf(listOf("a", "b"))), opts)
                        }
                        shouldThrow<IndexOutOfBoundsException> {
                            decode(mapOf("0[]" to listOf("ab")), opts)
                        }
                        shouldThrow<IndexOutOfBoundsException> {
                            decode(mapOf("0[]" to listOf("😀")), opts)
                        }
                    }

                    // Non-canonical, bracketed, non-numeric, or out-of-range parent keys do not
                    // trigger
                    decode(mapOf("[0][]" to listOf(listOf("a", "b"))), strict) shouldBe
                        mapOf("0" to listOf(listOf("a", "b")))
                    decode(mapOf("a[0][]" to listOf(listOf("a", "b"))), strict) shouldBe
                        mapOf("a" to listOf(listOf(listOf("a", "b"))))
                    decode(mapOf("00[]" to listOf(listOf("a", "b"))), strict) shouldBe
                        mapOf("00" to listOf(listOf("a", "b")))
                    decode(mapOf("1[]" to listOf(listOf("a", "b"))), strict) shouldBe
                        mapOf("1" to listOf(listOf("a", "b")))
                    decode(mapOf("0[]" to "abc"), strict) shouldBe mapOf("0" to listOf("abc"))
                    decode(mapOf("+0[]" to listOf(listOf("a", "b"))), strict) shouldBe
                        mapOf("+0" to listOf(listOf("a", "b")))
                    decode(
                        mapOf("9007199254740992[]" to listOf(listOf("a", "b"))),
                        strict,
                    ) shouldBe mapOf("9007199254740992" to listOf(listOf("a", "b")))

                    // Non-list/non-string entries and Decision D10 (map "length" / "map[]") do not
                    // throw
                    decode(mapOf("0[]" to listOf(1)), strict) shouldBe mapOf("0" to listOf(1))
                    decode(mapOf("0[]" to listOf(null)), strict) shouldBe mapOf("0" to listOf(null))
                    decode(mapOf("0[]" to listOf(true)), strict) shouldBe mapOf("0" to listOf(true))
                    decode(mapOf("0[]" to listOf(mapOf("a" to 1, "b" to 2))), strict) shouldBe
                        mapOf("0" to listOf(mapOf("a" to 1, "b" to 2)))
                    decode(mapOf("0[]" to listOf(mapOf("length" to 1))), strict) shouldBe
                        mapOf("0" to listOf(mapOf("length" to 1)))
                    decode(mapOf("map[]" to listOf("x")), strict) shouldBe
                        mapOf("map" to listOf("x"))
                }
            }
        }
    })
