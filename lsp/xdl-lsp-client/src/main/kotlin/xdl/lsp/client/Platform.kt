package xdl.lsp.client

internal val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")
