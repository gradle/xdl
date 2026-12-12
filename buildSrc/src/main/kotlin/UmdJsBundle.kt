import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JsModuleKind
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrLink

/**
 * Configures the `js()` target of the module to emit one self-contained Universal Module Definition (UMD)
 * bundle named [name]. The bundle loads as a browser global and through Node's `require()`. The
 * granularity that makes it one file is `kotlin.js.ir.output.granularity` in `gradle.properties`.
 *
 * The browser global of the UMD wrapper is the intermediate representation (IR) module name. A page reads
 * `window['<name>']`.
 *
 * `outputModuleName` names only the bundle file.
 *
 * Deliberate: sets the IR module name with `-Xir-module-name`, since `compilerOptions.moduleName` does
 * not set it at any level. Its default, `<root>:<project>`, is unusable as a global because of the colon.
 * The Kotlin plugin supplies that default only when the flag is absent. The compile task of each
 * compilation takes the flag for the klib's `unique_name`, and the [KotlinJsIrLink] tasks for the wrapper
 * they emit.
 *
 * Deliberate: configures nothing under an IDE sync, because Kotlin/JS does not support isolated projects
 * there.
 *
 * TODO: Configure the bundle under an IDE sync too, when Kotlin/JS supports isolated projects there.
 */
fun Project.umdJsBundle(name: String) {
    val isIdeaSync = System.getProperty("idea.sync.active").toBoolean()
    if (isIdeaSync) {
        return
    }
    val irModuleNameFlag = "-Xir-module-name=$name"
    extensions.getByType(KotlinMultiplatformExtension::class.java).js {
        outputModuleName.set(name)
        binaries.executable()
        compilerOptions {
            moduleKind.set(JsModuleKind.MODULE_UMD)
        }
        compilations.configureEach {
            compileTaskProvider.configure {
                compilerOptions.freeCompilerArgs.add(irModuleNameFlag)
            }
        }
    }
    tasks.withType(KotlinJsIrLink::class.java).configureEach {
        compilerOptions.freeCompilerArgs.add(irModuleNameFlag)
    }
}
