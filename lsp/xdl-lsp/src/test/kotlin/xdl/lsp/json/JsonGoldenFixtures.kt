package xdl.lsp.json

// The fixtures of the JSON export goldens whose subject exists only with defaults in play, such as composed
// containers, seal windows, poison and presets.
//
// Deliberate: the fixtures compose the defaults as the server does, with `DefaultsComposer.contributionsFor` for
// each source and one `DefaultsComposer.resolve` over them all, and build no `DefaultsEnvironment` by hand. Each
// golden then checks the composition that the server runs.

import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.DefaultsResolution
import xdl.defaults.Layers
import xdl.defaults.LayerId
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/** The ladder of the layers of a Gradle build, as `gradleLayers` in `Coordinator.kt` spells it. */
internal val LADDER = Layers.of(listOf("plugin", "settings", "project", "init").map { LayerId(it) })

/** A source of defaults at [layer]. Its [documentName] is also its contributor id. */
internal data class DefaultsSource(val documentName: String, val layer: String, val source: String)

internal fun registryOf(schema: String): SchemaRegistry {
    val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schema)))
    check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
    return build.registry
}

/**
 * The [DefaultsResolution] of [sources] over [LADDER]. No contributor outranks another ([AuthorityOrder.NONE]). A
 * fixture separates its contributors by layer, which the exports render, or puts two on one layer so that they
 * conflict.
 */
internal fun resolveDefaults(registry: SchemaRegistry, vararg sources: DefaultsSource): DefaultsResolution {
    val contributions = sources.flatMap { (documentName, layer, source) ->
        val parsed = Parser.parse(documentName, source) as ParseResult.Valid
        DefaultsComposer.contributionsFor(
            documentName, parsed.file, registry, LayerId(layer), ContributorId(documentName),
        )
    }
    return DefaultsComposer.resolve(contributions, LADDER, AuthorityOrder.NONE, registry)
}
