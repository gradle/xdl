package xdl.lsp

import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.services.LanguageClient

/**
 * The log of the server. It sends each message to the client as `window/logMessage`, and writes it to [fileLog]
 * when the user asked for a log file ([FileLog]). A message reaches no client while none is connected, and still
 * reaches [fileLog].
 */
internal class LogPublisher(
    private val fileLog: FileLog? = null,
    private val client: () -> LanguageClient?,
) {

    fun info(message: String) {
        client()?.logMessage(MessageParams(MessageType.Info, message))
        fileLog?.info(message)
    }

    fun warn(message: String) {
        client()?.logMessage(MessageParams(MessageType.Warning, message))
        fileLog?.warn(message)
    }
}
