package xdl.lsp.internal

import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumSet

/** The walk of a directory for the files of a workspace, which skips version control and build output directories. */
internal object Glob {

    /** The names of the version control and build output directories, which no walk enters below its root. */
    internal val EXCLUDED_DIR_NAMES = setOf(
        ".git", ".gradle", "build", "node_modules", "out", "target",
    )

    /** The regular `.xdls` files under [rootPath], found as [findFiles] walks. */
    fun findXdlsFiles(rootPath: Path): List<Path> =
        findFiles(rootPath) { file, attrs -> attrs.isRegularFile && file.fileName.toString().endsWith(".xdls") }

    /**
     * The files under [rootPath] that [accept] takes, given the attributes that the walk reads, a symbolic link's own.
     * The walk follows no symbolic link below [rootPath], and enters no directory below it whose name is in
     * [EXCLUDED_DIR_NAMES]. It walks [rootPath] whatever its name. A [rootPath] that is a symbolic link is walked at
     * its target, and a file found there is named under [rootPath]. The walk skips a file or a directory that it
     * cannot read, and keeps what it finds elsewhere.
     */
    fun findFiles(rootPath: Path, accept: (Path, BasicFileAttributes) -> Boolean): List<Path> {
        if (!Files.exists(rootPath) || !Files.isDirectory(rootPath)) return emptyList()
        val start = if (!Files.isSymbolicLink(rootPath)) {
            rootPath
        } else {
            runCatching { rootPath.toRealPath() }.getOrNull() ?: return emptyList()
        }
        val results = mutableListOf<Path>()
        Files.walkFileTree(
            start,
            EnumSet.noneOf(FileVisitOption::class.java),
            Integer.MAX_VALUE,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != start && dir.fileName?.toString() in EXCLUDED_DIR_NAMES) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val named = if (start === rootPath) file else rootPath.resolve(start.relativize(file))
                    if (accept(named, attrs)) results.add(named)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return results
    }
}
