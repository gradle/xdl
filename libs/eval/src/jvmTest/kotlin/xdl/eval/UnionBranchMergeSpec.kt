package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The resolved branches of a union that composes others (`docs/specs/union-branches.md` §1.2 and §1.3). The scenarios
 * of `libs/eval/src/jvmTest/resources/eval-scenarios/unions-branch-collision.yaml` assert the merge through evaluated
 * values, which do not show which docs a merged branch keeps.
 */
class UnionBranchMergeSpec : FunSpec({

    fun unionIn(schema: String, alias: String): ResolvedUnion {
        val built = SchemaRegistry.build(listOf(NamedSchema("s.xdls", schema.trimIndent())))
        val registry = when (built) {
            is RegistryBuildResult.Built -> built.registry
            is RegistryBuildResult.Errors -> error("registry build failed: ${built.errors.map { it.message }}")
        }
        return registry.typeAliases()[QName(listOf(alias))] as ResolvedUnion
    }

    fun labels(union: ResolvedUnion) = union.branches.map { renderTypeName(it) }

    test("composing two unions that share a type keeps one branch, in first-seen order") {
        val u3 = unionIn(
            """
            record R { r: Int }
            record S { s: Int }
            record T { t: Int }
            type U1 = R | S
            type U2 = R | T
            type U3 = U1 | U2
            """,
            "U3",
        )
        labels(u3) shouldBe listOf("R", "S", "T")
    }

    test("a direct branch and a flattened one merge whichever is written first") {
        val schema = """
            record R { r: Int }
            type A = Int | R
            type B = A | R
            type C = R | A
        """
        labels(unionIn(schema, "B")) shouldBe listOf("Int", "R")
        labels(unionIn(schema, "C")) shouldBe listOf("R", "Int")
    }

    test("the merge spans every branch kind, not records alone") {
        val schema = """
            type Port = Int where it in 1..65535
            record S { s: Int }
            type P1 = Bool | [Bool] | [String: Int] | Port
            type P2 = Bool | [Bool] | [String: Int] | Port | S
            type P3 = P1 | P2
        """
        labels(unionIn(schema, "P3")) shouldBe listOf("Bool", "[Bool]", "[String: Int]", "Port", "S")
    }

    test("a merged branch keeps the FIRST occurrence's docs") {
        val u3 = unionIn(
            """
            record R { r: Int }
            record S { s: Int }
            record T { t: Int }
            type U1 =
              /// The first spelling.
              R
              | S
            type U2 =
              /// The second spelling.
              R
              | T
            type U3 = U1 | U2
            """,
            "U3",
        )
        labels(u3) shouldBe listOf("R", "S", "T")
        u3.branchDocs.map { docs -> docs.joinToString("") { it.text } } shouldBe
            listOf("The first spelling.", "", "")
    }
})
