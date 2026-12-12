package xdl.lsp

import xdl.lsp.manifest.KIND_PLUGIN_SOURCES

/**
 * The proof that a `.xdl` document is a plugin descriptor by its role in the build, and not by how its head is
 * written. [ReactionBinding.descriptorHost] takes it, so that only such a document has its `defaults` and `presets`
 * slots read against the bootstrap `PluginDescriptor`, whatever its head names.
 *
 * The role matters when another root shares the block name `plugin` (`docs/specs/root-block-names.md` §6.1). The bare
 * head then names no root, and the build reports it ambiguous. A descriptor keeps its rules, since the build re-hosts
 * its text under the qualified head (`platforms/dsl/docs/xdl/gradle-scripting-language.md` §6). A configuration that
 * only writes `plugin { … }` has no such role, and the build extracts no rule from it.
 *
 * Code that holds only a parse cannot get a role, since each factory takes the fact of the role. Such code reads the
 * head as the evaluator's top level does. Each fact is one that the language server acts on already:
 *
 * - [homedIn]: the document is homed in a plugin-sources universe;
 * - [derived]: the document is a [DocClass.DerivedDescriptor];
 * - [of]: the manifest names the descriptor by a [DescriptorRef];
 * - [siblingOf]: sibling discovery found the descriptor from the authoring world of another descriptor;
 * - [appliedSourceOf]: the descriptor is the live `<plugin-id>.xdl` of an applied plugin.
 */
internal class DescriptorRole private constructor() {
    companion object {
        /**
         * The role of the document at [uri], or null. A document that is not a build script and is homed in a
         * plugin-sources universe has one. Only a `source` selector whose globs claim `.xdl` routes it there.
         * `Coordinator.isPluginSourceDescriptor` delegates to it.
         */
        fun homedIn(uri: String, home: SchemaContext): DescriptorRole? =
            if (home.manifest?.kind == KIND_PLUGIN_SOURCES && ReactionBinding.isDescriptorName(uri)) {
                DescriptorRole()
            } else null

        fun derived(docClass: DocClass): DescriptorRole? =
            if (docClass == DocClass.DerivedDescriptor) DescriptorRole() else null

        // The parameter is the fact of the role, which the factory takes and does not read.
        fun of(@Suppress("UNUSED_PARAMETER") ref: DescriptorRef): DescriptorRole = DescriptorRole()

        // The parameter is the fact of the role, which the factory takes and does not read. Only a descriptor has
        // siblings to discover, in its source directory or in a `library` directory it reaches.
        fun siblingOf(@Suppress("UNUSED_PARAMETER") owner: DescriptorRole): DescriptorRole = DescriptorRole()

        // The parameter is the fact of the role, which the factory takes and does not read.
        fun appliedSourceOf(@Suppress("UNUSED_PARAMETER") plugin: PluginDefault): DescriptorRole = DescriptorRole()
    }
}
