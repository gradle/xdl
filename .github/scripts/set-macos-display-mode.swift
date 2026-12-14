// Switches the main display of a Mac to the mode of a width and a height in points, for the login session. A macOS
// runner that GitHub hosts starts with a display of 1024x768.
import CoreGraphics
import Foundation

let arguments = CommandLine.arguments
guard arguments.count == 3, let width = Int(arguments[1]), let height = Int(arguments[2]) else {
    print("usage: set-macos-display-mode <width> <height>")
    exit(2)
}
let display = CGMainDisplayID()
let modes = CGDisplayCopyAllDisplayModes(display, nil) as? [CGDisplayMode] ?? []
guard let mode = modes.first(where: { $0.width == width && $0.height == height }) else {
    let sizes = modes.map { "\($0.width)x\($0.height)" }.joined(separator: ", ")
    print("The display has no mode of \(width)x\(height) points. Its modes are: \(sizes).")
    exit(1)
}
var configuration: CGDisplayConfigRef?
var error = CGBeginDisplayConfiguration(&configuration)
if error == .success { error = CGConfigureDisplayWithDisplayMode(configuration, display, mode, nil) }
if error == .success { error = CGCompleteDisplayConfiguration(configuration, .forSession) }
guard error == .success else {
    print("The display did not take the mode of \(width)x\(height) points: error \(error.rawValue).")
    exit(1)
}
print("The display is at \(mode.width)x\(mode.height) points, \(mode.pixelWidth)x\(mode.pixelHeight) pixels.")
