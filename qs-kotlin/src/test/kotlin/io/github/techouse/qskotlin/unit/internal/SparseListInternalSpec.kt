package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.internal.SingleSlotList
import io.github.techouse.qskotlin.internal.SparseList
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeSameInstanceAs

class SparseListInternalSpec :
    DescribeSpec({
        describe("SparseList internals") {
            it("reads a hole as Undefined, keeps an explicit null, and rejects other indices") {
                val list = SparseList().apply { write(3, null) }

                list.size shouldBe 4
                list.occupied shouldBe 1
                list[0].shouldBeInstanceOf<Undefined>()
                list[3] shouldBe null
                shouldThrow<IndexOutOfBoundsException> { list[4] }
                shouldThrow<IndexOutOfBoundsException> { list[-1] }
            }

            it("frees a slot written with Undefined but keeps the length") {
                val list =
                    SparseList().apply {
                        write(0, "a")
                        write(2, "b")
                        write(2, Undefined())
                    }

                list.size shouldBe 3
                list.occupied shouldBe 1
                list[2].shouldBeInstanceOf<Undefined>()
                list.materialize(allowSparseLists = false) shouldBe listOf("a")
            }

            it("only appends, and never shortens its length") {
                val list = SparseList().apply { write(1, "b") }

                list.add("c")
                list[2] shouldBe "c"
                shouldThrow<UnsupportedOperationException> { list.add(0, "x") }
                shouldThrow<UnsupportedOperationException> { list.removeAt(1) }
                list.extendLength(2)
                list.size shouldBe 3
                list.extendLength(5)
                list.size shouldBe 5
                list.occupied shouldBe 2
            }

            it("clones into an independent list that may drop the conflict marker") {
                val origin = mutableListOf<Any?>("a")
                val list =
                    SparseList(origin = origin, isConflict = true).apply {
                        write(0, "a")
                        write(5, "b")
                    }

                val clone = list.cloneDetached()
                clone.origin shouldBe null
                clone.isConflict shouldBe true
                clone.size shouldBe 6
                clone.write(1, "c")
                list.occupied shouldBe 2
                list[1].shouldBeInstanceOf<Undefined>()

                list.cloneDetached(preserveConflict = false).isConflict shouldBe false
                origin shouldBe listOf("a")
            }
        }

        describe("merging into a sparse list that another decode step holds") {
            fun sparse(conflict: Boolean = false) =
                SparseList(isConflict = conflict).apply {
                    write(0, "a")
                    write(1_000_000, "b")
                }

            for (source in listOf<Any>("c", listOf("c"))) {
                it("appends $source without filling the gap or changing the list") {
                    val target = sparse()

                    val merged =
                        Utils.merge(target, source, DecodeOptions(listLimit = 100))
                            .shouldBeInstanceOf<SparseList>()

                    merged shouldNotBeSameInstanceAs target
                    merged.definedIndices() shouldBe intArrayOf(0, 1_000_000, 1_000_001)
                    target.occupied shouldBe 2
                }
            }

            it("keeps the conflict marker of the list it copies") {
                val merged =
                    Utils.merge(sparse(conflict = true), "c", DecodeOptions(listLimit = 100))
                        .shouldBeInstanceOf<SparseList>()

                merged.isConflict shouldBe true
                merged.occupied shouldBe 3
            }
        }

        describe("SingleSlotList internals") {
            it("reads Undefined before its slot and rejects indices outside it") {
                val list = SingleSlotList(2, "x")

                list.size shouldBe 3
                list[0].shouldBeInstanceOf<Undefined>()
                list[2] shouldBe "x"
                shouldThrow<IndexOutOfBoundsException> { list[3] }.message shouldBe
                    "Index: 3, size: 3"
                shouldThrow<IndexOutOfBoundsException> { list[-1] }
            }
        }
    })
