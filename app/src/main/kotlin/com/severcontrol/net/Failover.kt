package com.severcontrol.net

import java.io.IOException

/**
 * Tries addresses in order and uses the first that works. The working address is
 * remembered for [stickyMs] so each call doesn't pay for a dead primary, then the
 * list is re-probed from the top so the primary is used again once it recovers.
 */
class Failover(private val urls: List<String>, private val stickyMs: Long = 30_000,
               private val now: () -> Long = System::currentTimeMillis) {
    @Volatile private var good = -1
    @Volatile private var goodSince = 0L
    val current: String? get() = urls.getOrNull(good)

    suspend fun <T> run(op: suspend (String) -> T): T {
        require(urls.isNotEmpty()) { "No server addresses configured" }
        val sticky = good >= 0 && now() - goodSince < stickyMs
        val order = if (sticky) listOf(good) + urls.indices.filter { it != good } else urls.indices.toList()
        var last: Exception? = null
        for (i in order) {
            try {
                val r = op(urls[i])
                if (i != good || !sticky) { good = i; goodSince = now() }
                return r
            } catch (e: ApiException) {
                // The server answered. 4xx (bad credentials, not found) would be the same everywhere, so don't mask it; 5xx may be a sick node.
                if (e.code < 500) throw e
                last = e; if (good == i) good = -1
            } catch (e: IOException) {
                last = e
                if (good == i) good = -1
            }
        }
        throw IOException("All ${urls.size} address(es) failed: ${last?.message}", last)
    }
}

/** Reachability problem (as opposed to an HTTP-level error such as 401), so we try the next address. */
class ConnectionFailure(msg: String, cause: Throwable? = null) : IOException(msg, cause)
