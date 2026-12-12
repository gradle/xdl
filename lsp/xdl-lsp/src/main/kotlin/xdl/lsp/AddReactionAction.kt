package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CreateFile
import org.eclipse.lsp4j.CreateFileOptions
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ResourceOperation
import org.eclipse.lsp4j.SnippetTextEdit
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import xdl.conventions.JavaNames
import xdl.eval.QName
import xdl.lsp.internal.Uris
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeRef
import xdl.schema.ast.packageParts
import xdl.text.SourceMap
import java.nio.file.Files
import java.nio.file.Path

/**
 * The "Add Reaction" refactor code action. It is offered on a top-level root, extension, trait or record of an editable
 * source `.xdls`. It writes a Java `org.gradle.api.xdl.Reaction` class in the schema's package. The class is under the
 * source root `java` beside the schema's source directory ([reactionSourceFile]). For example, `Foo` in package `a.b`
 * of `<root>/src/main/xdl` gives `<root>/src/main/java/a/b/FooReaction.java`.
 *
 * The facade of a declaration has the Java name of its qname, so the reaction names it with no import. The class names
 * it through [JavaNames.javaName], the escape of the facade generator. For example, a declaration named `record` has
 * the facade `record_`. The reaction class keeps the schema's spelling, such as `recordReaction`, which an author
 * searches for. No name that ends in `Reaction` is a reserved word of Java.
 *
 * A reaction runs in one of two Gradle contexts, `Project` and `Settings`, and the target sets which:
 *
 * - a root gives `Project`;
 * - a record or a trait gives both, one action each;
 * - an extension gives the contexts of its `for` target ([extensionContexts]).
 *
 * The class has no effect until a carrier plugin binds it with `@BindReaction(FooReaction.class)`, which codegen writes
 * from the binding in a plugin descriptor ([ReactionBinding]).
 *
 * When the class does not exist, the action creates it by a [WorkspaceEdit] with a [CreateFile] operation, which a
 * client can preview and undo. A client that cannot apply one is offered no action. The action also binds the reaction.
 * With one descriptor beside the schema, the binding is part of the same edit. With none or several, the
 * [ReactionCommands.BIND] command runs after the edit. It reports that there is no descriptor, or asks which plugin
 * binds the reaction, and then opens the new file at its `// TODO`. When the class exists, the only action is "Go to
 * reaction", which opens it.
 */
internal object AddReactionAction {

    /** The Gradle contexts in which a reaction runs, each with its Java simple name and its import. */
    private enum class ReactionContext(val type: String, val import: String) {
        Project("Project", "org.gradle.api.Project"),
        Settings("Settings", "org.gradle.api.initialization.Settings"),
    }

    /** The bootstrap `Settings` root. A reaction to an extension for it runs only in a `Settings` context. */
    private val BOOTSTRAP_SETTINGS = QName(listOf("xdl", "gradle", "bootstrap", "Settings"))

    /** The comment of the generated class at which [openCommand] and [bindCommand] open the file. */
    private const val TODO_MARKER = "// TODO"

    /**
     * The file [fileName] of a reaction class of the package [packageParts], under the source root [sourceRoot] beside
     * [schemaDir]. It has a directory for each segment of the package. Beside `src/main/xdl`, the source root `java` is
     * `src/main/java`.
     */
    internal fun reactionSourceFile(
        schemaDir: Path,
        sourceRoot: String,
        packageParts: List<String>,
        fileName: String,
    ): Path =
        packageParts.fold(schemaDir.resolveSibling(sourceRoot)) { dir, part -> dir.resolve(part) }.resolve(fileName)

    /**
     * The actions for the declaration at [position]. [descriptors] reads the plugin descriptors beside the schema,
     * which bind the reaction that an action creates. It lists the directory and parses each descriptor. This function
     * calls it only when it offers an "Add Reaction" action, since a client asks for code actions after most moves of
     * the cursor. Inside a reaction target with no reaction class, this function still calls it at each request.
     */
    fun actionsFor(
        file: SchemaFile,
        sourceMap: SourceMap,
        position: Position,
        sourceDir: Path,
        createFileSupported: Boolean,
        index: SchemaIndex,
        descriptors: () -> List<ReactionBinding.Descriptor>,
    ): List<CodeAction> {
        val cursor = sourceMap.offsetOfLspPosition(position)
        val decl = file.decls.firstOrNull { cursor in it.loc..it.endLoc } ?: return emptyList()
        val contexts = contextsFor(decl, index) ?: return emptyList()
        val typeName = decl.name.name
        val reactionName = ReactionBinding.reactionClassName(typeName)
        val packageParts = file.packageParts
        val target = reactionSourceFile(sourceDir, "java", packageParts, "$reactionName.java")
        val targetUri = Uris.toUri(target)
        if (Files.exists(target)) {
            // The action opens the class, which requires no `CreateFile` support from the client.
            return listOf(gotoAction(targetUri, reactionName, Range(Position(0, 0), Position(0, 0)), "Go to reaction"))
        }
        if (!createFileSupported) return emptyList()
        val classRef = ReactionBinding.classRefFor(packageParts, typeName)
        val bindable = descriptors()
        return contexts.map { ctx ->
            val content = boilerplate(packageParts, typeName, ctx, decl is TraitDecl)
            val title = if (contexts.size == 1) "Add Reaction" else "Add Reaction (${ctx.type})"
            CodeAction(title).apply {
                this.kind = CodeActionKind.Refactor
                val folded = bindable.singleOrNull()?.let { d -> ReactionBinding.appendEdit(d, classRef)?.let { d to it } }
                edit = createFileEdit(targetUri, content, folded)
                command = if (bindable.size == 1) {
                    openCommand(targetUri, content, reactionName)
                } else {
                    bindCommand(targetUri, content, reactionName, classRef, bindable.map { it.uri })
                }
            }
        }
    }

    /** The contexts of a reaction to [decl], or null when [decl] is not a reaction target. */
    private fun contextsFor(decl: TopLevelDecl, index: SchemaIndex): List<ReactionContext>? = when (decl) {
        is RootDecl -> listOf(ReactionContext.Project)
        is RecordDecl, is TraitDecl -> listOf(ReactionContext.Project, ReactionContext.Settings)
        is ExtensionDecl -> extensionContexts(decl, index)
        is TypeAliasDecl -> null
    }

    /**
     * The contexts of a reaction to the extension [decl], by its `for` target. The bootstrap `Settings` root gives
     * `Settings`, and another root gives `Project`. Any other target gives both, one action each: a trait, an
     * intersection, a target that does not resolve, an extension or a record.
     *
     * An extension target names the body of that extension wherever it is active, and a record target each instance of
     * the record (`docs/specs/extension-targets.md` §2.1). Either can be in a project or in the settings.
     *
     * Deliberate: the action does not follow the `for` chain of the target to narrow the contexts. It would compute the
     * applicability of the registry again, off a [SchemaIndex] that can be mid-edit, and a trait in the chain still
     * gives both.
     */
    private fun extensionContexts(decl: ExtensionDecl, index: SchemaIndex): List<ReactionContext> {
        val targetRoot = decl.targetTraits.singleOrNull()?.let { resolveRoot(it, index) }
        return when {
            targetRoot == null -> listOf(ReactionContext.Project, ReactionContext.Settings)
            targetRoot == BOOTSTRAP_SETTINGS -> listOf(ReactionContext.Settings)
            else -> listOf(ReactionContext.Project)
        }
    }

    /**
     * The qname of the root that [ref] names, or null when it names no root. A single-part [ref] resolves through
     * `SchemaIndex.findAnyBySimpleName`, whose TODO states where it resolves an ambiguous name.
     */
    private fun resolveRoot(ref: TypeRef, index: SchemaIndex): QName? {
        val parts = ref.name.parts.map { it.name }
        val indexed = if (parts.size > 1) index.findAnyByQName(QName(parts)) else index.findAnyBySimpleName(parts[0])
        return indexed?.takeIf { it.decl is RootDecl }?.qname
    }

    private fun gotoAction(targetUri: String, reactionName: String, at: Range, title: String): CodeAction =
        CodeAction(title).apply {
            kind = CodeActionKind.Refactor
            command = Command(
                "Open $reactionName.java", InlayHintCommands.GOTO,
                InlayHintCommands.gotoArgs(Location(targetUri, at)),
            )
        }

    /** The command that opens [targetUri] at the line of [TODO_MARKER], when the action's edit binds the reaction. */
    private fun openCommand(targetUri: String, content: String, reactionName: String): Command {
        val line = todoLineOf(content)
        return Command(
            "Open $reactionName.java", InlayHintCommands.GOTO,
            InlayHintCommands.gotoArgs(Location(targetUri, Range(Position(line, 0), Position(line, 0)))),
        )
    }

    /** The [ReactionCommands.BIND] command, which binds the reaction when the action's edit does not. */
    private fun bindCommand(
        targetUri: String,
        content: String,
        reactionName: String,
        classRef: String,
        descriptorUris: List<String>,
    ): Command =
        Command(
            "Bind $reactionName", ReactionCommands.BIND,
            ReactionCommands.bindArgs(targetUri, todoLineOf(content), classRef, descriptorUris),
        )

    private fun todoLineOf(content: String): Int {
        val o = content.indexOf(TODO_MARKER)
        return if (o >= 0) content.substring(0, o).count { it == '\n' } else 0
    }

    private fun createFileEdit(
        targetUri: String,
        content: String,
        descriptorEdit: Pair<ReactionBinding.Descriptor, TextEdit>?,
    ): WorkspaceEdit {
        val create: ResourceOperation = CreateFile(targetUri, CreateFileOptions().apply { overwrite = false; ignoreIfExists = true })
        val fill = TextDocumentEdit(
            VersionedTextDocumentIdentifier(targetUri, null),
            listOf(Either.forLeft<TextEdit, SnippetTextEdit>(TextEdit(Range(Position(0, 0), Position(0, 0)), content))),
        )
        // A client applies the document changes in order. The binding of one descriptor goes first, with the version
        // of its open buffer, so that a client refuses it when that buffer has changed. A client that applies the
        // changes one by one then stops before it creates the class, and the action is offered again.
        val changes = mutableListOf<Either<TextDocumentEdit, ResourceOperation>>()
        descriptorEdit?.let { (descriptor, textEdit) ->
            changes += Either.forLeft(
                TextDocumentEdit(
                    VersionedTextDocumentIdentifier(descriptor.uri, descriptor.version),
                    listOf(Either.forLeft<TextEdit, SnippetTextEdit>(textEdit)),
                ),
            )
        }
        changes += Either.forRight(create)
        changes += Either.forLeft(fill)
        return WorkspaceEdit(changes)
    }

    private fun boilerplate(
        packageParts: List<String>,
        typeName: String,
        ctx: ReactionContext,
        isTrait: Boolean,
    ): String {
        val reactionName = ReactionBinding.reactionClassName(typeName)
        // Only the facade takes the escape. The reaction class, the trait note and the TODO keep the schema's
        // spelling (see the class doc comment).
        val facade = JavaNames.javaName(typeName)
        val pkg = if (packageParts.isEmpty()) "" else "package ${packageParts.joinToString(".")};\n\n"
        val traitNote = if (isTrait) {
            "\n        // A trait reaction fires for every root, extension, or record declared `with $typeName`."
        } else {
            ""
        }
        return pkg +
            "import ${ctx.import};\n" +
            "import org.gradle.api.xdl.Reaction;\n" +
            "import org.gradle.api.xdl.ReactionScope;\n" +
            "\n" +
            "public class $reactionName implements Reaction<$facade, ${ctx.type}> {\n" +
            "    @Override\n" +
            "    public void on($facade data, ${ctx.type} context, ReactionScope scope) {\n" +
            "        $TODO_MARKER: react to the evaluated `$typeName` configuration.\n" +
            "        // `data` exposes the typed facade accessors; `context` is the live Gradle ${ctx.type} to configure;\n" +
            "        // `scope` navigates enclosing facades via scope.ancestor(SomeFacade.class).$traitNote\n" +
            "        // Inert until a carrier plugin binds it with @BindReaction($reactionName.class).\n" +
            "    }\n" +
            "}\n"
    }
}
