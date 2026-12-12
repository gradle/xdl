package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionKind
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.offsetToPosition

/**
 * [ComposeAsRefactor] offered by `Coordinator.computeCodeActions`, for a request with no action kind and for one
 * that asks for a kind (`wantsKind` in `Coordinator.kt`).
 */
class ComposeAsRefactorCoordinatorSpec : FunSpec({

    val schema = "root T { t { tags: [String] } }\n"
    val config = "t {\n  tags [\"a\", \"b\"]\n}\n"

    fun fixture(): Pair<CoordinatorFixture, String> {
        val fx = CoordinatorFixture()
        fx.openSchema("file:///s.xdls", schema)
        val uri = "file:///app.xdl"
        fx.open(uri, config)
        fx.awaitIdle()
        return fx to uri
    }

    val onTags = { config: String -> org.eclipse.lsp4j.Range(offsetToPosition(config, config.indexOf("tags")), offsetToPosition(config, config.indexOf("tags"))) }

    test("an unfiltered request offers 'Compose as append'/'Compose as prepend' on the cursor's container property") {
        val (fx, uri) = fixture()
        val actions = fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), onTags(config))
        actions.map { it.title } shouldBe listOf("Compose as 'append'", "Compose as 'prepend'")
        actions.forEach { it.kind shouldBe CodeActionKind.RefactorRewrite }
    }

    test("suppressed when the client requests only quickfixes") {
        val (fx, uri) = fixture()
        val onlyQuickFix = CodeActionContext(emptyList(), listOf(CodeActionKind.QuickFix))
        fx.coordinator.computeCodeActions(uri, onlyQuickFix, onTags(config)) shouldBe emptyList()
    }

    test("offered when the client explicitly requests 'refactor' (a broader kind than 'refactor.rewrite')") {
        val (fx, uri) = fixture()
        val onlyRefactor = CodeActionContext(emptyList(), listOf(CodeActionKind.Refactor))
        fx.coordinator.computeCodeActions(uri, onlyRefactor, onTags(config)).map { it.title } shouldBe
            listOf("Compose as 'append'", "Compose as 'prepend'")
    }

    test("no range means no cursor-driven refactor at all") {
        val (fx, uri) = fixture()
        fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), null) shouldBe emptyList()
    }
})
