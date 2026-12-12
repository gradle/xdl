package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.InitializeParams
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit

/**
 * The version of the build in the server's answer to `initialize`; see `SERVER_VERSION` in `XdlLanguageServer.kt`.
 */
class ServerVersionSpec : FunSpec({

    test("initialize reports the version of the build") {
        // The test task passes the version of the build as the system property `xdlVersion`
        // (`lsp/xdl-lsp/build.gradle.kts`).
        val version = System.getProperty("xdlVersion").shouldNotBeNull()
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            result.serverInfo.version shouldBe version
        }
    }
})
