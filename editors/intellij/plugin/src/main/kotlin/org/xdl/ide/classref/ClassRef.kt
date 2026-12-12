package org.xdl.ide.classref

/**
 * What a `ClassRef` slot takes, as the marker of the server gives it (`docs/specs/intellij-lsp4ij-plugin.md` §4.9).
 * It takes a class that extends [supertype], or any class when [supertype] is null, and a nested class unless
 * [nestedAllowed] is false. The server has the same type, `xdl.lsp.gradle.ClassRef`.
 */
data class ClassRef(val supertype: String? = null, val nestedAllowed: Boolean = true)
