package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.TextDocumentItem

/**
 * The wiring of the rebuild debouncer. A `.xdls` `didChange` reaches the rebuild through [xdl.lsp.internal.Debounce],
 * and does not rebuild once per change. `DebounceSpec` checks the coalescing of the class itself. This spec calls the
 * [Coordinator] directly, with no LSP4J pipe, and counts the rebuild batches it runs
 * ([Coordinator.rebuildBatchCount]).
 */
class CoordinatorDebounceWiringSpec : FunSpec({

    test("a rapid .xdls didChange storm coalesces its rebuilds through the debouncer") {
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(store, pool, contexts, DiagnosticsPublisher { null })

        val uri = "file:///w/s.xdls"
        coordinator.onDidOpen(TextDocumentItem(uri, "xdls", 1, "root A {\n  a {\n  }\n}\n"))
        check(coordinator.awaitIdle()) { "coordinator did not go idle" }
        coordinator.rebuildBatchCount shouldBe 1 // the open rebuilds with no debounce

        for (v in 2..6) coordinator.onDidChange(uri, v, "root A {\n  a {\n    p$v: Int\n  }\n}\n")
        check(coordinator.awaitIdle()) { "coordinator did not go idle" }

        // The five changes run as one batch, or as two when a stall between two writer tasks outlasts the
        // debounce window. A rebuild that bypasses the debouncer runs five.
        (coordinator.rebuildBatchCount - 1) shouldBeInRange 1..2

        coordinator.shutdown()
    }
})
