package org.xdl.ide

// The file types of the two languages, with their icons and the parts of plain text that a file type of its own does
// not get (`docs/specs/intellij-lsp4ij-plugin.md` §4.11).

import com.intellij.codeInsight.highlighting.BraceMatcher
import com.intellij.ide.FileIconProvider
import com.intellij.ide.highlighter.custom.impl.CustomFileTypeBraceMatcher
import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextLikeFileType
import com.intellij.openapi.fileTypes.PlainTextSyntaxHighlighterFactory
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.tree.IElementType
import javax.swing.Icon

/**
 * The file icons under `/icons/xdl/files` of the classpath. Each has a `_dark` variant, which [IconLoader] selects in a
 * dark theme. `docs/brand/icons.py` generates them.
 */
object XdlIcons {
    @JvmField val XDL: Icon = IconLoader.getIcon("/icons/xdl/files/xdl.svg", XdlIcons::class.java)
    @JvmField val XDLS: Icon = IconLoader.getIcon("/icons/xdl/files/xdls.svg", XdlIcons::class.java)
    /** The icon of a Gradle build or settings script: the Gradle elephant behind a small [XDL], as for Kotlin. */
    @JvmField val GRADLE_XDL: Icon = IconLoader.getIcon("/icons/xdl/files/gradleXdl.svg", XdlIcons::class.java)
}

/**
 * The file type of `.xdl` configurations, for the name and the icon that the IDE shows
 * (`docs/specs/intellij-lsp4ij-plugin.md` §4.11).
 *
 * Deliberate: it is not a language file type, so that the platform gives the files plain-text PSI. LSP4IJ's
 * semantic-token highlighting accepts only plain text.
 */
object XdlFileType : FileType, PlainTextLikeFileType {
    override fun getName(): String = "XDL"
    override fun getDescription(): String = "XDL configuration"
    override fun getDefaultExtension(): String = "xdl"
    override fun getIcon(): Icon = XdlIcons.XDL
    override fun isBinary(): Boolean = false
}

/** The file type of `.xdls` schemas, the same as [XdlFileType] is for configurations. */
object XdlsFileType : FileType, PlainTextLikeFileType {
    override fun getName(): String = "XDLS"
    override fun getDescription(): String = "XDL schema"
    override fun getDefaultExtension(): String = "xdls"
    override fun getIcon(): Icon = XdlIcons.XDLS
    override fun isBinary(): Boolean = false
}

/** The icon provider that gives a Gradle build or settings script in XDL (`*.gradle.xdl`) [XdlIcons.GRADLE_XDL]. */
class XdlGradleScriptIconProvider : FileIconProvider {
    override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? =
        if (isGradleScript(file.name)) XdlIcons.GRADLE_XDL else null

    companion object {
        fun isGradleScript(name: String): Boolean = name.endsWith(".gradle.xdl")
    }
}

/**
 * The highlighter of [XdlFileType] and [XdlsFileType], with the lexer of plain text. As file types of their own, they
 * get no highlighter by default. It colors nothing, since LSP4IJ's semantic tokens color the text. The platform reads
 * the braces from the tokens of its lexer, and closes an unmatched `{` on Enter with them.
 */
class XdlPlainTextHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer = PlainTextSyntaxHighlighterFactory.createPlainTextLexer()
    override fun getTokenHighlights(tokenType: IElementType?): Array<TextAttributesKey> = TextAttributesKey.EMPTY_ARRAY
}

/**
 * The brace matcher of plain text, for [XdlFileType] and [XdlsFileType]. The platform finds the brace matcher of
 * plain text by its language, but the brace matcher of a file type of its own by the file type. Without this
 * registration, these files would get the default matcher of the platform, which matches no braces. Enter after an
 * unmatched `{` would then not close it.
 */
class XdlBraceMatcher : BraceMatcher by CustomFileTypeBraceMatcher.INSTANCE
