package com.molidx.overlay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Take the mutex on the calling dispatcher before hopping to IO: rapid taps stay in order. */
internal class SkinCommands {
    private val queue = Mutex()
    suspend fun <T> run(block: () -> T): T = queue.withLock { withContext(Dispatchers.IO) { block() } }
}

/** Each view owns its generation. Even A → B → A invalidates the first A. */
internal class SkinLoad {
    private var generation = 0L
    fun invalidate() { generation++ }
    fun ticket(): Long = generation
    fun accepts(ticket: Long) = ticket == generation

    companion object {
        // Core construction and bitmap decoding may outlive cancellation; bound simultaneous loads.
        private val lock = Mutex()
        suspend fun <T> serialized(block: () -> T): T = lock.withLock { block() }
    }
}
