package io.manyu.reader

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.SocketException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class DownloadWait(val label: String) { Network("等待网络"), Wifi("等待 Wi-Fi") }

internal enum class DownloadConnection {
    Unavailable, Wifi, Other;

    fun waitReason(wifiOnly: Boolean): DownloadWait? = when {
        this == Unavailable -> DownloadWait.Network
        this != Wifi && wifiOnly -> DownloadWait.Wifi
        else -> null
    }
}

internal class DownloadConnectionChanged : IOException()

internal class DownloadNetwork(context: Context) {
    private val settings = context.extras
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val initial = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
    private val _connection = MutableStateFlow(connectionFor(initial))
    val connection = _connection.asStateFlow()
    private val _allowsPrefetch = MutableStateFlow(allowsPrefetch(initial))
    val allowsPrefetch = _allowsPrefetch.asStateFlow()

    init {
        // https://developer.android.com/develop/connectivity/network-ops/reading-network-state
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                _connection.value = DownloadConnection.Unavailable
                _allowsPrefetch.value = false
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                _connection.value = connectionFor(capabilities)
                _allowsPrefetch.value = allowsPrefetch(capabilities)
            }
        })
    }

    suspend fun <T> get(wifiOnly: () -> Boolean, onRetry: () -> Unit, request: suspend () -> T): T {
        var attempts = 0
        while (true) {
            if (connection.value.waitReason(wifiOnly()) != null) throw DownloadConnectionChanged()
            try {
                return request()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (connection.value.waitReason(wifiOnly()) != null) throw DownloadConnectionChanged()
                if (attempts >= settings.getInt("download.retries", 2).coerceIn(0, 5) || !error.canRetryDownload()) throw error
                attempts++
                onRetry()
                delay(attempts * 900L)
            }
        }
    }

    private fun connectionFor(capabilities: NetworkCapabilities?): DownloadConnection = when {
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true -> DownloadConnection.Unavailable
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> DownloadConnection.Wifi
        else -> DownloadConnection.Other
    }

    // https://developer.android.com/reference/android/net/NetworkCapabilities#NET_CAPABILITY_NOT_METERED
    private fun allowsPrefetch(capabilities: NetworkCapabilities?): Boolean =
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

    private fun Exception.canRetryDownload(): Boolean = isPageTimeout() ||
        generateSequence<Throwable>(this) { it.cause }.take(8).any {
            it is SocketException || it is UnknownHostException || it is io.github.jukomu.jmcomic.api.exception.NetworkException ||
                (it is ImageHttpError && (it.status == 429 || it.status in 500..599))
        }
}
