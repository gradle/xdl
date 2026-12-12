/**
 * The Java version of every module's toolchain. With one constant, the bytecode of a plain-JVM module cannot differ
 * from a multiplatform module's. The version that a module advertises to a build that includes this one is a
 * different fact (`applyXdlCoordinates`).
 */
const val JVM_TOOLCHAIN_VERSION = 17
