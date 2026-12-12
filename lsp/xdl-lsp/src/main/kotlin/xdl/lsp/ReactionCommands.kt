package xdl.lsp

/**
 * The `xdl.bindReaction` command, which the "Add Reaction" action carries when its edit cannot bind the reaction
 * ([AddReactionAction]). That is when no plugin descriptor exists, and when several do, among which the user picks.
 *
 * The arguments are primitives, `[javaUri, todoLine, classRef, descriptorUri…]`, as for [InlayHintCommands].
 */
internal object ReactionCommands {

    const val BIND = "xdl.bindReaction"

    fun bindArgs(javaUri: String, todoLine: Int, classRef: String, descriptorUris: List<String>): List<Any> =
        listOf<Any>(javaUri, todoLine, classRef) + descriptorUris

    data class BindArgs(
        val javaUri: String,
        val todoLine: Int,
        val classRef: String,
        val descriptorUris: List<String>,
    )

    /** The count of the arguments before the descriptor URIs: the Java URI, the TODO line and the class reference. */
    private const val LEADING_BIND_ARGS = 3

    fun parseBindArgs(arguments: List<Any?>?): BindArgs? {
        if (arguments == null || arguments.size < LEADING_BIND_ARGS) return null
        val javaUri = JsonArgs.readString(arguments[0]) ?: return null
        val todoLine = JsonArgs.readInt(arguments[1]) ?: return null
        val classRef = JsonArgs.readString(arguments[2]) ?: return null
        val descriptorUris = arguments.drop(LEADING_BIND_ARGS).map { JsonArgs.readString(it) ?: return null }
        return BindArgs(javaUri, todoLine, classRef, descriptorUris)
    }
}
