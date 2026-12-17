package dev.homedroid

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * homedroid5.1 port: the subset of java.util.concurrent.CompletableFuture (API 24) the app uses,
 * so the same code runs on Android 5.1. Files that used the JDK class now resolve this one by
 * dropping its import. Callbacks run on the completing thread, or at once if already done.
 */
class CompletableFuture<T> : Future<T> {
    private val done = CountDownLatch(1)
    private val callbacks = ArrayList<(T?, Throwable?) -> Unit>()
    @Volatile private var value: T? = null
    @Volatile private var failure: Throwable? = null
    @Volatile private var completed = false

    /** Completes with [v]; false if already completed. */
    fun complete(v: T): Boolean = finish(v, null)

    /** Completes with [t]; false if already completed. */
    fun completeExceptionally(t: Throwable): Boolean = finish(null, t)

    private fun finish(v: T?, t: Throwable?): Boolean {
        val run: List<(T?, Throwable?) -> Unit>
        synchronized(this) {
            if (completed) return false
            value = v
            failure = t
            completed = true
            run = ArrayList(callbacks)
            callbacks.clear()
        }
        done.countDown()
        for (cb in run) runCatching { cb(v, t) }
        return true
    }

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = finish(null, CancellationException())
    override fun isCancelled(): Boolean = failure is CancellationException
    override fun isDone(): Boolean = completed

    @Suppress("UNCHECKED_CAST")
    private fun result(): T {
        failure?.let { if (it is CancellationException) throw it else throw ExecutionException(it) }
        return value as T
    }

    override fun get(): T {
        done.await()
        return result()
    }

    override fun get(timeout: Long, unit: TimeUnit): T {
        if (!done.await(timeout, unit)) throw TimeoutException()
        return result()
    }

    /** The result if done (rethrowing a failure), else [valueIfAbsent]. */
    fun getNow(valueIfAbsent: T): T = if (completed) result() else valueIfAbsent

    /** Runs [action] with (result, null) or (null, failure) once done; returns this future. */
    fun whenComplete(action: (T?, Throwable?) -> Unit): CompletableFuture<T> {
        synchronized(this) {
            if (!completed) {
                callbacks.add(action)
                return this
            }
        }
        runCatching { action(value, failure) }
        return this
    }

    /** A future of [fn] applied to this result; a failure passes through unchanged. */
    fun <U> thenApply(fn: (T) -> U): CompletableFuture<U> {
        val next = CompletableFuture<U>()
        whenComplete { v, t ->
            if (t != null) next.completeExceptionally(t)
            else try {
                @Suppress("UNCHECKED_CAST")
                next.complete(fn(v as T))
            } catch (e: Throwable) {
                next.completeExceptionally(e)
            }
        }
        return next
    }

    companion object {
        @JvmStatic
        fun <T> completedFuture(v: T): CompletableFuture<T> = CompletableFuture<T>().also { it.complete(v) }

        /** Done when every future is; fails with the first failure seen. */
        @JvmStatic
        fun allOf(vararg futures: CompletableFuture<*>): CompletableFuture<Void?> {
            val all = CompletableFuture<Void?>()
            if (futures.isEmpty()) {
                all.complete(null)
                return all
            }
            val left = java.util.concurrent.atomic.AtomicInteger(futures.size)
            for (f in futures) f.whenComplete { _, t ->
                if (t != null) all.completeExceptionally(t)
                else if (left.decrementAndGet() == 0) all.complete(null)
            }
            return all
        }
    }
}
