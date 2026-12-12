package org.xdl.ide.classref

import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import javax.swing.Icon
import org.xdl.ide.classref.ClassRef

/**
 * The source of the classes that a `ClassRef` slot offers (`docs/specs/intellij-lsp4ij-plugin.md` §4.9): the class
 * index of the IDE, which only the Java plugin provides. It is an extension point, so that the platform registers the
 * part that uses the Java plugin only where that plugin is installed (`xdl-java.xml`). In an IDE without the Java
 * plugin, there is no implementation, the slots offer no classes, and their fields stay plain.
 */
interface ClassRefLookup {

    /**
     * The classes that may go in a slot of [ref] and whose simple or qualified name [matcher] matches, at most [limit]
     * of them, and none while the IDE is indexing. It runs under a read action.
     */
    fun candidates(project: Project, ref: ClassRef, matcher: PrefixMatcher, limit: Int): List<ClassCandidate>

    companion object {
        val EP: ExtensionPointName<ClassRefLookup> = ExtensionPointName.create("org.xdl.ide.classRefLookup")

        /** Every registered lookup's candidates, deduplicated by qualified name, at most [limit]. */
        fun candidatesOf(project: Project, ref: ClassRef, matcher: PrefixMatcher, limit: Int): List<ClassCandidate> =
            EP.extensionList.flatMap { it.candidates(project, ref, matcher, limit) }.distinctBy { it.qualifiedName }.take(limit)

        fun available(): Boolean = EP.extensionList.isNotEmpty()
    }
}

/** One class that a `ClassRef` slot may take. */
class ClassCandidate(
    /** The name of the class in a symbol literal, after its `:`. */
    val qualifiedName: String,
    val simpleName: String,
    val packageName: String,
    val icon: Icon?,
    /** The class, for the documentation of a completion item. */
    val element: PsiElement?,
)
