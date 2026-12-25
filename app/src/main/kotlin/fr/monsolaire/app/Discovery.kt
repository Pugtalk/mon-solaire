package fr.monsolaire.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

data class FoundDevice(val name: String, val host: String, val port: Int)

const val SHELLY_SERVICE = "_shelly._tcp"
const val SUNOLOGY_SERVICE = "_solarhome._tcp"

/** Recherche mDNS sur le Wi-Fi. Émet chaque appareil trouvé tant que le flux est écouté. */
fun discover(context: Context, type: String): Flow<FoundDevice> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) { found.trySend(info) }
        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) { close() }
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
    }
    nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
    // Android refuse deux résolutions simultanées : elles passent l'une après l'autre.
    launch {
        for (info in found) withTimeoutOrNull(5_000) { resolve(nsd, info) }?.let { trySend(it) }
    }
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}

@Suppress("DEPRECATION") // Le remplaçant n'existe qu'à partir d'Android 14.
private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): FoundDevice? = suspendCancellableCoroutine { cont ->
    val done = AtomicBoolean()
    fun finish(d: FoundDevice?) { if (done.compareAndSet(false, true)) cont.resume(d) }
    nsd.resolveService(info, object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, code: Int) = finish(null)
        override fun onServiceResolved(info: NsdServiceInfo) =
            finish((info.host as? Inet4Address)?.hostAddress?.let { FoundDevice(info.serviceName, it, info.port) })
    })
}
