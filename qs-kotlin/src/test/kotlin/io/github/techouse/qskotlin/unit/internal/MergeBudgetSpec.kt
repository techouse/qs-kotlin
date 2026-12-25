package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.internal.MergeBudget
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

private class Items(private val items: List<Any?>) : Iterable<Any?> {
    override fun iterator(): Iterator<Any?> = items.iterator()
}

class MergeBudgetSpec :
    DescribeSpec({
        describe("MergeBudget") {
            it("does not take what a copy shares with its original for a repeat") {
                val budget = MergeBudget()
                val set = linkedSetOf<Any?>("x")
                // A list of the caller's own type: copying it records its members.
                val original =
                    object : AbstractList<Any?>() {
                        override val size: Int
                            get() = 1

                        override fun get(index: Int): Any = set
                    }
                val copy = arrayListOf<Any?>(set)
                val source = Items(listOf(original))

                budget.note(set)
                budget.detached(copy, original)
                budget.noteMembers(source, listOf(copy))

                shouldNotThrowAny { budget.spend(Any(), 1_000_000) }
            }

            it("records the members of a source once") {
                val budget = MergeBudget()
                val member = arrayListOf<Any?>("x")
                val source = Items(listOf(member))

                budget.noteMembers(source, listOf(member))
                budget.noteMembers(source, listOf(member))
                budget.noteFrom(source, member)

                shouldNotThrowAny { budget.spend(Any(), 1_000_000) }
            }

            it("counts what joins a list taken over in place") {
                val budget = MergeBudget()
                val target = arrayListOf<Any?>()
                val source = List(10) { it }
                budget.built(target, 0)

                budget.mergedLists(target, target, source, source)
                target.addAll(source)

                budget.held(target, target.size) shouldBe 10
            }

            it("throws once a container that was met twice is over the limit") {
                val budget = MergeBudget()
                val member = arrayListOf<Any?>("x")
                budget.note(member)
                budget.note(member)

                shouldNotThrowAny { budget.spend(Any(), 100_000) }
                shouldThrow<IndexOutOfBoundsException> { budget.spend(Any(), 1) }
            }
        }
    })
