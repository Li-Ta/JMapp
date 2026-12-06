package io.jmapp.reader

import kotlinx.coroutines.CancellationException

internal suspend fun <Connection, T> requestWithSessionRecovery(
    connection: Connection,
    recover: suspend (Connection, Exception) -> Connection,
    request: (Connection) -> T,
): T = try {
    request(connection)
} catch (error: Exception) {
    if (error is CancellationException || !error.requiresLogin()) throw error
    val refreshed = recover(connection, error)
    try {
        request(refreshed)
    } catch (retryError: Exception) {
        if (retryError is CancellationException || !retryError.requiresLogin()) throw retryError
        throw SourceException("JM 暂时无法确认登录状态，请稍后重试")
    }
}
