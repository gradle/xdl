package org.xdl.ide

import com.github.weisj.jsvg.parser.SVGLoader
import com.intellij.ide.FileIconProvider
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * The `.xdl` and `.xdls` file types in a headless IDE: their registration, their plain-text PSI (see [XdlFileType]),
 * and their icons.
 */
class XdlFileTypesTest : BasePlatformTestCase() {

    fun testTheExtensionsMapToTheirFileTypes() {
        val manager = FileTypeManager.getInstance()
        assertSame(XdlFileType, manager.getFileTypeByFileName("lib.xdl"))
        assertSame(XdlFileType, manager.getFileTypeByFileName("build.gradle.xdl"))
        assertSame(XdlsFileType, manager.getFileTypeByFileName("sample.jvm.xdls"))
    }

    fun testTheFilesStayPlainText() {
        assertSame(PlainTextLanguage.INSTANCE, myFixture.configureByText("build.gradle.xdl", "app {}").language)
        assertSame(PlainTextLanguage.INSTANCE, myFixture.configureByText("app.xdls", "record R {}").language)
    }

    fun testGradleScriptsTakeTheGradleIcon() {
        val provider = FileIconProvider.EP_NAME.extensionList.filterIsInstance<XdlGradleScriptIconProvider>().single()
        val build = myFixture.configureByText("build.gradle.xdl", "app {}").virtualFile
        val lib = myFixture.configureByText("lib.xdl", "app {}").virtualFile
        assertSame(XdlIcons.GRADLE_XDL, provider.getIcon(build, 0, project))
        assertNull(provider.getIcon(lib, 0, project))
    }

    fun testTheIconFilesAre16x16Svgs() {
        // Deliberate: the test reads the files with JSVG, the SVG renderer of the platform, and not through
        // `IconLoader`. In a headless run, `IconLoader` can return its 1 x 1 placeholder for any icon, depending on
        // what started before the test.
        for (name in listOf("xdl", "xdls", "gradleXdl")) for (suffix in listOf("", "_dark")) {
            val path = "/icons/xdl/files/$name$suffix.svg"
            val url = XdlIcons::class.java.getResource(path) ?: throw AssertionError("$path is not on the classpath")
            val size = SVGLoader().load(url)?.size() ?: throw AssertionError("$path does not parse")
            assertEquals(path, 16f, size.width)
            assertEquals(path, 16f, size.height)
        }
    }
}
