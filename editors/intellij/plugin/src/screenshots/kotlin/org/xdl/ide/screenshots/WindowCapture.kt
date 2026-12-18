package org.xdl.ide.screenshots

import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.mac.foundation.Foundation
import com.intellij.ui.mac.foundation.ID
import com.intellij.ui.mac.foundation.MacUtil
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.awt.Robot
import java.awt.Window
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * The capture of a window of this IDE process into PNG files.
 *
 * Deliberate: the IDE process takes the picture of its window, and not another process. macOS gives a process the
 * content of its own windows without the Screen Recording permission. A workflow cannot grant that permission on a
 * runner that GitHub hosts.
 */
internal object WindowCapture {

    /**
     * Writes the picture of [window] to the file `<name>.png` of [directory].
     *
     * On macOS, that picture has the size of the window, without its shadow. A second file, `<name>-shadow.png`, holds
     * the picture with the shadow.
     *
     * On another system, [Robot] copies the rectangle of the window from the screen. That branch is for a trial of the
     * `captureScreenshots` task on Linux.
     */
    fun capture(window: Window, directory: Path, name: String) {
        if (SystemInfo.isMac) {
            captureMacWindow(window, directory.resolve("$name.png"), shadow = false)
            captureMacWindow(window, directory.resolve("$name-shadow.png"), shadow = true)
        } else {
            val image = Robot(window.graphicsConfiguration.device).createScreenCapture(window.bounds)
            Files.newOutputStream(directory.resolve("$name.png")).use { ImageIO.write(image, "png", it) }
        }
    }

    private fun captureMacWindow(window: Window, file: Path, shadow: Boolean) {
        val pool = Foundation.NSAutoreleasePool()
        try {
            val number = Foundation.invoke(MacUtil.getWindowFromJavaWindow(window), "windowNumber").toInt()
            val options = BEST_RESOLUTION or (if (shadow) 0 else BOUNDS_IGNORE_FRAMING)
            val image = CORE_GRAPHICS.CGWindowListCreateImage(CGRect.ByValue.NULL, INCLUDING_WINDOW, number, options)
                ?: error("macOS gave no image of the window $number.")
            try {
                val bitmap = Foundation.invoke(Foundation.invoke("NSBitmapImageRep", "alloc"), "initWithCGImage:", image)
                check(bitmap != ID.NIL) { "macOS gave no bitmap of the window $number." }
                val properties = Foundation.invoke("NSDictionary", "dictionary")
                val png = Foundation.invoke(bitmap, "representationUsingType:properties:", PNG_FILE_TYPE, properties)
                check(png != ID.NIL) { "macOS gave no PNG of the window $number." }
                val written = Foundation.invoke(png, "writeToFile:atomically:", Foundation.nsString(file.toString()), true)
                // `writeToFile:atomically:` returns a `BOOL`, which is only the low byte of the result of
                // `Foundation.invoke`.
                check(written.toInt() and 0xff != 0) { "The picture was not written to $file." }
                Foundation.invoke(bitmap, "release")
            } finally {
                CORE_GRAPHICS.CGImageRelease(image)
            }
        } finally {
            pool.drain()
        }
    }

    // JNA binds each function of the interface to the C function of the same name.
    @Suppress("FunctionName")
    private interface CoreGraphics : Library {
        fun CGWindowListCreateImage(bounds: CGRect.ByValue, listOption: Int, windowId: Int, imageOption: Int): Pointer?
        fun CGImageRelease(image: Pointer)
    }

    @Structure.FieldOrder("x", "y", "width", "height")
    open class CGRect : Structure() {
        @JvmField var x: Double = 0.0
        @JvmField var y: Double = 0.0
        @JvmField var width: Double = 0.0
        @JvmField var height: Double = 0.0

        class ByValue : CGRect(), Structure.ByValue {
            companion object {
                /** `CGRectNull`, with which `CGWindowListCreateImage` takes the bounds of the windows that it lists. */
                val NULL: ByValue
                    get() = ByValue().apply {
                        x = Double.POSITIVE_INFINITY
                        y = Double.POSITIVE_INFINITY
                    }
            }
        }
    }

    private val CORE_GRAPHICS: CoreGraphics by lazy { Native.load("CoreGraphics", CoreGraphics::class.java) }

    /** The list option `kCGWindowListOptionIncludingWindow`, which lists only the window of the given number. */
    private const val INCLUDING_WINDOW = 1 shl 3
    /** The image option `kCGWindowImageBoundsIgnoreFraming`, for the bounds of the window without its shadow. */
    private const val BOUNDS_IGNORE_FRAMING = 1 shl 0
    /** The image option `kCGWindowImageBestResolution`, for a picture at the resolution of the display. */
    private const val BEST_RESOLUTION = 1 shl 3
    /** `NSBitmapImageFileTypePNG` of AppKit. */
    private const val PNG_FILE_TYPE = 4L
}
