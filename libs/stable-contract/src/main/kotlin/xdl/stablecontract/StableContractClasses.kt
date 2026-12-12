package xdl.stablecontract

import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.Metadata
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipFile

/**
 * The descriptor of `StableContract` of `:xdl-annotations` in a class file.
 *
 * Deliberate: the checks name the annotation by its qualified name, and do not take its class, which the runtime
 * classpath of this module does not hold (`docs/specs/stable-contract.md` §2.1).
 */
internal const val STABLE_CONTRACT_DESCRIPTOR = "Lxdl/annotations/StableContract;"

/** The class name of the annotation as the Kotlin metadata spells it in the annotations of a type alias. */
internal const val STABLE_CONTRACT_CLASS = "xdl/annotations/StableContract"

/**
 * A method of a [JvmClass], with the descriptors of its annotations. [firstLine] is the smallest line number of its
 * code, null for a method with no code or no line numbers.
 */
internal class JvmMethod(
    val name: String,
    val descriptor: String,
    val access: Int,
    val annotations: Set<String>,
    val firstLine: Int?,
)

/** A field of a [JvmClass], with the descriptors of its annotations. [value] is its `ConstantValue`, or null. */
internal class JvmField(
    val name: String,
    val descriptor: String,
    val access: Int,
    val annotations: Set<String>,
    val value: Any?,
)

/**
 * A class file as the two checks read it, with its methods by name and descriptor, its fields by
 * `<name>:<descriptor>`, and its Kotlin metadata. [ClassFiles] reads it.
 *
 * [outerName] and [innerName] are those of the entry of the class itself in its `InnerClasses` attribute, null for a
 * top-level class. [smapClasses] are the classes that its `SourceDebugExtension` source map lists, among them the
 * classes whose inline functions the compiler inlined into it. [bytes] are the bytes of the class file, for a second
 * pass that visits the code of its methods.
 *
 * [metadata] is null when the class has no `kotlin.Metadata`.
 */
internal class JvmClass(
    val name: String,
    val access: Int,
    val superName: String?,
    val interfaces: List<String>,
    val sourceFile: String?,
    val annotations: Set<String>,
    val methods: Map<String, JvmMethod>,
    val fields: Map<String, JvmField>,
    val outerName: String?,
    val innerName: String?,
    val smapClasses: List<String>,
    val metadata: KotlinClassMetadata?,
    val bytes: ByteArray,
) {
    val packageName: String get() = name.substringBeforeLast('/', "").replace('/', '.')
    /**
     * The path of the source file under its source root, from the package and the `SourceFile` attribute, which names
     * no directory.
     */
    val sourcePath: String?
        get() = sourceFile?.let { file -> name.substringBeforeLast('/', "").let { if (it.isEmpty()) file else "$it/$file" } }

    fun method(name: String, descriptor: String): JvmMethod? = methods[name + descriptor]
    fun field(name: String, descriptor: String): JvmField? = fields["$name:$descriptor"]
}

/** The reader of the class files of class directories and jars. */
internal object ClassFiles {

    /** The classes of [files], each a class directory or a jar, in the order of their paths within each file. */
    fun read(files: Iterable<File>): List<JvmClass> = files.flatMap { file ->
        when {
            file.isDirectory -> file.walkTopDown().filter { it.isFile && isClassFile(it.relativeTo(file).invariantSeparatorsPath) }
                .sortedBy { it.relativeTo(file).invariantSeparatorsPath }.map { parse(it.readBytes()) }.toList()
            file.isFile && file.name.endsWith(".jar") -> ZipFile(file).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory && isClassFile(it.name) }.sortedBy { it.name }
                    .map { entry -> zip.getInputStream(entry).use { parse(it.readBytes()) } }.toList()
            }
            else -> emptyList()
        }
    }

    /** The internal names of the classes of [files], read from the paths of their class files with no parse. */
    fun classNames(files: Iterable<File>): Set<String> = files.flatMapTo(mutableSetOf()) { file ->
        when {
            file.isDirectory -> file.walkTopDown().map { it.relativeTo(file).invariantSeparatorsPath }.filter(::isClassFile)
                .map { it.removeSuffix(".class") }.toList()
            file.isFile && file.name.endsWith(".jar") -> ZipFile(file).use { zip ->
                zip.entries().asSequence().map { it.name }.filter(::isClassFile).map { it.removeSuffix(".class") }.toList()
            }
            else -> emptyList()
        }
    }

    private fun isClassFile(path: String) =
        path.endsWith(".class") && !path.endsWith("module-info.class") && !path.startsWith("META-INF/")

    fun parse(bytes: ByteArray): JvmClass {
        val collector = Collector()
        ClassReader(bytes).accept(collector, ClassReader.SKIP_FRAMES)
        return collector.build(bytes)
    }

    /** The visitor that collects one class file into a [JvmClass]. */
    private class Collector : ClassVisitor(Opcodes.ASM9) {
        var name = ""
        var access = 0
        var superName: String? = null
        var interfaces = emptyList<String>()
        var sourceFile: String? = null
        var smap: String? = null
        val annotations = mutableSetOf<String>()
        val methods = LinkedHashMap<String, JvmMethod>()
        val fields = LinkedHashMap<String, JvmField>()
        var outerName: String? = null
        var innerName: String? = null
        var metadata: MetadataCollector? = null

        override fun visit(
            version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?,
        ) {
            this.name = name
            this.access = access
            this.superName = superName
            this.interfaces = interfaces?.toList() ?: emptyList()
        }

        override fun visitSource(source: String?, debug: String?) {
            sourceFile = source
            smap = debug
        }

        override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
            if (name == this.name) {
                this.outerName = outerName
                this.innerName = innerName
            }
        }

        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
            annotations += descriptor
            if (descriptor == "Lkotlin/Metadata;") return MetadataCollector().also { metadata = it }
            return null
        }

        override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor {
            val fieldAnnotations = mutableSetOf<String>()
            return object : FieldVisitor(Opcodes.ASM9) {
                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                    fieldAnnotations += descriptor
                    return null
                }

                override fun visitEnd() {
                    fields["$name:$descriptor"] = JvmField(name, descriptor, access, fieldAnnotations, value)
                }
            }
        }

        override fun visitMethod(
            access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
        ): MethodVisitor {
            val methodAnnotations = mutableSetOf<String>()
            return object : MethodVisitor(Opcodes.ASM9) {
                var line: Int? = null

                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                    methodAnnotations += descriptor
                    return null
                }

                override fun visitLineNumber(line: Int, start: Label) {
                    if (this.line == null || line < this.line!!) this.line = line
                }

                override fun visitEnd() {
                    methods[name + descriptor] = JvmMethod(name, descriptor, access, methodAnnotations, line)
                }
            }
        }

        fun build(bytes: ByteArray): JvmClass {
            val parsed = metadata?.let {
                try {
                    KotlinClassMetadata.readLenient(
                        Metadata(it.kind, it.version, it.data1.toTypedArray(), it.data2.toTypedArray(), it.extraString, it.packageName, it.extraInt)
                    )
                } catch (e: Exception) {
                    throw IllegalStateException("Cannot read the Kotlin metadata of the class ${name.replace('/', '.')}: ${e.message}", e)
                }
            }
            return JvmClass(
                name, access, superName, interfaces, sourceFile, annotations, methods, fields, outerName, innerName,
                smapClasses(smap), parsed, bytes,
            )
        }
    }

    /**
     * The internal names of the classes in the file section of the source map [smap], each on the line after a
     * `+ <id> <file>` line (JSR 45).
     */
    private fun smapClasses(smap: String?): List<String> {
        if (smap == null) return emptyList()
        return Regex("(?m)^\\+ \\d+ [^\\n]+\\n([^\\n*+][^\\n]*)$").findAll(smap).map { it.groupValues[1].trim() }.toList()
    }

    /** The visitor that collects the fields of a `kotlin.Metadata` annotation, by their names in the class file. */
    private class MetadataCollector : AnnotationVisitor(Opcodes.ASM9) {
        var kind: Int? = null
        var version: IntArray? = null
        val data1 = mutableListOf<String>()
        val data2 = mutableListOf<String>()
        var extraString: String? = null
        var packageName: String? = null
        var extraInt: Int? = null

        override fun visit(name: String?, value: Any?) {
            when (name) {
                "k" -> kind = value as Int
                "mv" -> version = value as IntArray
                "xs" -> extraString = value as String
                "pn" -> packageName = value as String
                "xi" -> extraInt = value as Int
            }
        }

        override fun visitArray(name: String?): AnnotationVisitor {
            val ints = mutableListOf<Int>()
            return object : AnnotationVisitor(Opcodes.ASM9) {
                override fun visit(unused: String?, value: Any?) {
                    when (name) {
                        "d1" -> data1 += value as String
                        "d2" -> data2 += value as String
                        "mv" -> ints += value as Int
                    }
                }

                override fun visitEnd() {
                    if (name == "mv") version = ints.toIntArray()
                }
            }
        }
    }
}
