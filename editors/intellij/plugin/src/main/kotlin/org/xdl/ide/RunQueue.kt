package org.xdl.ide

import java.util.concurrent.CompletableFuture

/**
 * The order of the runs of one program for each key of a set, by the rule of
 * `docs/specs/intellij-agent-integration.md` §5.2. It starts no run. Its caller starts a run when [request] or
 * [finished] gives one to start.
 */
class RunQueue<K : Any, R> {

    /** A request: the future of the run that covers it, and whether the caller must start that run now. */
    class Request<R>(val result: CompletableFuture<R>, val start: Boolean)

    private val active = HashMap<K, CompletableFuture<R>>()

    private val next = HashMap<K, CompletableFuture<R>>()

    /**
     * A request of a run for [key]. Its run is a new run when none is active for [key]. Otherwise it is the run that
     * follows the active run, which the requests during the active run share.
     */
    @Synchronized
    fun request(key: K): Request<R> {
        if (key !in active) {
            return Request(CompletableFuture<R>().also { active[key] = it }, true)
        }
        return Request(next.getOrPut(key) { CompletableFuture() }, false)
    }

    /**
     * The future of the run for [key] that the caller must start now, or null when no request came during the active
     * run. Records the end of the active run.
     */
    @Synchronized
    fun finished(key: K): CompletableFuture<R>? {
        val following = next.remove(key)
        if (following == null) active.remove(key) else active[key] = following
        return following
    }
}
