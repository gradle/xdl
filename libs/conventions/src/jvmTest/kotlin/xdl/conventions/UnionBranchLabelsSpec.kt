package xdl.conventions

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * The law that gives no two branches of a union one label, for the labels of [UnionBranchLabels]. The label of every
 * named or primitive branch is a primitive kind's name or a record's or refinement alias's simple name.
 */
class UnionBranchLabelsSpec : FunSpec({

    test("the two labels are distinct and non-empty") {
        UnionBranchLabels.LIST shouldNotBe UnionBranchLabels.MAP
        listOf(UnionBranchLabels.LIST, UnionBranchLabels.MAP).forEach { it.isNotEmpty() shouldBe true }
    }

    test("neither label is shaped like a Java identifier, as every named or primitive branch's label is") {
        listOf(UnionBranchLabels.LIST, UnionBranchLabels.MAP).forEach { label ->
            val isJavaIdentifier =
                label.first().let { it.isLetter() || it == '_' || it == '$' } &&
                    label.all { it.isLetterOrDigit() || it == '_' || it == '$' }
            isJavaIdentifier shouldBe false
        }
    }
})
