package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The value of each axis of the two production [ServerEnvironment]s, and the set of axes that the interface
 * declares. An axis added to [ServerEnvironment] or removed from it fails this spec until [axes] lists it. Other
 * specs check the behavior behind each axis.
 */
class ServerEnvironmentSpec : FunSpec({

    /** Every axis by name, with its reader, the only list of the axes in this spec. */
    val axes: Map<String, (ServerEnvironment) -> Boolean> = mapOf(
        "watchesParentProcess" to { e: ServerEnvironment -> e.watchesParentProcess },
        "registersFileWatchers" to { e: ServerEnvironment -> e.registersFileWatchers },
        "exitStopsProcess" to { e: ServerEnvironment -> e.exitStopsProcess },
        "advertisesPullDiagnostics" to { e: ServerEnvironment -> e.advertisesPullDiagnostics },
        "pullOwnsEvaluation" to { e: ServerEnvironment -> e.pullOwnsEvaluation },
    )

    fun matrixOf(environment: ServerEnvironment): Map<String, Boolean> =
        axes.mapValues { (_, read) -> read(environment) }

    test("the seam declares exactly the axes this spec pins") {
        val declared = ServerEnvironment::class.java.declaredMethods.map { it.name }.toSet()
        val pinned = axes.keys.map { "get" + it.replaceFirstChar(Char::uppercaseChar) }.toSet()
        declared shouldBe pinned
    }

    test("stdio: watchdogged, watching, process-owning, push-diagnostics") {
        matrixOf(ServerEnvironment.Stdio) shouldBe mapOf(
            "watchesParentProcess" to true,
            "registersFileWatchers" to true,
            "exitStopsProcess" to true,
            "advertisesPullDiagnostics" to false,
            "pullOwnsEvaluation" to false,
        )
    }

    test("socket: unwatchdogged, unwatching, connection-scoped, pull-diagnostics") {
        matrixOf(ServerEnvironment.Socket) shouldBe mapOf(
            "watchesParentProcess" to false,
            "registersFileWatchers" to false,
            "exitStopsProcess" to false,
            "advertisesPullDiagnostics" to true,
            "pullOwnsEvaluation" to true,
        )
    }

    test("a test flavor composes off a production one instead of adding a parameter") {
        // The environment of `ServerFixture`, which advertises pull diagnostics for the specs that request them,
        // and is otherwise stdio's. With the delegation, a change to `ServerEnvironment.Stdio` reaches it.
        val pipedStdio = object : ServerEnvironment by ServerEnvironment.Stdio {
            override val advertisesPullDiagnostics: Boolean get() = true
        }

        matrixOf(pipedStdio) shouldBe matrixOf(ServerEnvironment.Stdio) + ("advertisesPullDiagnostics" to true)
    }
})
