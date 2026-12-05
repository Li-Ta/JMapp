package io.jmapp.reader

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select

internal class ImageRequestPriority {
    private val visibleRequests = MutableStateFlow(0)

    suspend fun <T> visible(request: suspend () -> T): T {
        visibleRequests.update { it + 1 }
        try {
            return request()
        } finally {
            visibleRequests.update { it - 1 }
        }
    }

    suspend fun <T : Any> background(request: suspend () -> T): T {
        while (true) {
            visibleRequests.first { it == 0 }
            val result = coroutineScope {
                val visible = async(start = CoroutineStart.UNDISPATCHED) { visibleRequests.first { it > 0 } }
                val transfer = async(start = CoroutineStart.LAZY) { request() }
                try {
                    select<T?> {
                        visible.onAwait { null }
                        transfer.onAwait { it }
                    }
                } finally {
                    visible.cancel()
                    // Restart only the interrupted image after any visible requests finish.
                    transfer.cancel()
                }
            }
            if (result != null) return result
        }
    }
}
