package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.internal.SingleSlotList
import io.github.techouse.qskotlin.internal.SparseList
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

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
