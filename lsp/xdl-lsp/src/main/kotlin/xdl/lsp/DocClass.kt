package xdl.lsp

import java.nio.file.Path

/**
 * The declared `generated` root that a `.xdls` or `.xdl` document is under, with the context that declares it and the
 * document's path. `Coordinator.generatedCopyMatch` builds it, and its doc comment says why it reads the roots of
 * every context and how [path] is normalized.
 */
internal class GeneratedMatch(val context: SchemaContext, val root: GeneratedRoot, val path: Path)

/**
 * The class of a `.xdls` or `.xdl` document, which `Coordinator.docClassOf` computes once per request. An authored
 * document is an [XdlsSchema] or an [XdlConfig], and every feature serves it. The other classes are derived documents,
 * which no context's universe holds and no author edits.
 *
 * A request site reads the two flags of a class, [editable] and [evaluable], or dispatches on the class with an
 * exhaustive `when`. A new class is then a compile error at each such site. A derived class has the flag of an authored
 * class where it is served as one, and its doc comment says which flags differ.
 */
internal sealed interface DocClass {
    /**
     * Whether rename, code actions and formatting act on a document of this class.
     *
     * TODO: Refuse formatting and code actions on a read-only member of a context
     * (`docs/specs/multiverse-manifest.md` §4.3). Today `Coordinator.docClassOf` classifies a read-only `.xdls`
     * member as [XdlsSchema], and formatting and code actions read only this flag, so they edit the member. Rename
     * refuses the member through `ParsedSchema.readOnly`.
     *
     * TODO: Refuse formatting and code actions on a generated copy, which a client opens read-only
     * (`docs/specs/multiverse-manifest.md` §4.2). Today this flag is `true` for a [GeneratedCopy], and formatting and
     * code actions edit the copy.
     */
    val editable: Boolean

    /**
     * Whether a document of this class is evaluated, and served the completion and the references that read a
     * universe. No context claims a derived document, so the universe of any context would give it wrong answers.
     */
    val evaluable: Boolean

    data object XdlsSchema : DocClass {
        override val editable = true
        override val evaluable = true
    }

    data object XdlConfig : DocClass {
        override val editable = true
        override val evaluable = true
    }

    /**
     * A packed copy of a source schema or descriptor, under a `generated` root that the manifest declares
     * (`docs/specs/multiverse-manifest.md` §4.2). It is not a schema member and is not evaluated. Hover and goto serve
     * it as an authored document of its extension, and a code lens leads to its source. Its [editable] is `true`, as
     * the TODO there says.
     */
    data class GeneratedCopy(val match: GeneratedMatch) : DocClass {
        override val editable = true
        override val evaluable = false
    }

    /**
     * The text that `xdl.showEffectiveDefinition` renders, served from its sidecar
     * (`docs/specs/effective-view.md` §5). No feature edits it, and it is not evaluated as a configuration.
     */
    data object EffectiveView : DocClass {
        override val editable = false
        override val evaluable = false
    }

    /**
     * A `<plugin-id>.xdl` that [PluginDefaultsScratch] writes, a copy of the defaults text a binary plugin carries. It
     * exists so that the origin of a contribution resolves to a file. No feature edits it, since nobody authors its
     * text. It is not evaluated, so no open or later dispatch of it publishes diagnostics (`Coordinator.handleUpsert`,
     * `Coordinator.dispatchXdlEval`).
     *
     * Hover and goto still serve it. `Coordinator.computeHover` and `Coordinator.computeDefinition` dispatch it by its
     * class to the `.xdl` handlers, which read the parse where no evaluated tree is cached. The file then stays a
     * target of navigation.
     */
    data object PluginScratch : DocClass {
        override val editable = false
        override val evaluable = false
    }

    /**
     * The descriptor of a binary dependency plugin, which the producer of the manifest writes under
     * `<build root>/.gradle/xdl/derived/` (`docs/specs/multiverse-manifest.md` §1 and §4.3). It is a member of no
     * context's registry, and `Coordinator.reachableSiblingDescriptors` reads it from
     * [SchemaContext.declaredDescriptorMembers]. Nobody in the workspace authors it, and the context it would fall
     * into, the fallback, would give it diagnostics that mean nothing. Hover and goto serve it as they serve a
     * [PluginScratch].
     */
    data object DerivedDescriptor : DocClass {
        override val editable = false
        override val evaluable = false
    }
}
