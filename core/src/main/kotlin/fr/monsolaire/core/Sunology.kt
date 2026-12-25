package fr.monsolaire.core

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/*
 * Protocole local du boîtier STREAM Connect, tel que publié par Sunology dans son
 * intégration Home Assistant : https://github.com/sunology-tech/sunology-ha
 * Le boîtier pousse des messages {"event": …, "data": …} sur ws://<ip>:20199/ws.
 * Cette application ne fait que lire : elle n'envoie aucune commande au boîtier.
 */

data class SunologyConfig(val host: String, val port: Int = DEFAULT_PORT) {
    companion object { const val DEFAULT_PORT = 20199 }
}

enum class SunologyKind { HUB, SOLAR, BATTERY, METER, OTHER }

data class SunologyDevice(
    val id: String,
    val name: String,
    val kind: SunologyKind,
    /** Puissance alternative délivrée par le micro-onduleur, en W. */
    val outputW: Double? = null,
    /** Puissance captée par le panneau, en W. */
    val panelW: Double? = null,
    /** Batterie : positive en décharge, négative en charge. */
    val batteryW: Double? = null,
    val batteryPct: Double? = null,
    val lastMeasureMs: Long? = null,
) {
    fun isFresh(nowMs: Long) = lastMeasureMs != null && nowMs - lastMeasureMs < FRESH_MS

    companion object { const val FRESH_MS = 10 * 60_000L }
}

data class SunologyState(
    val connected: Boolean = false,
    val devices: Map<String, SunologyDevice> = emptyMap(),
    val error: String? = null,
) {
    val solar get() = devices.values.filter { it.kind == SunologyKind.SOLAR }
    val batteries get() = devices.values.filter { it.kind == SunologyKind.BATTERY }

    /** Applique un message du boîtier. Un message inconnu ou illisible est ignoré. */
    fun reduce(message: String, nowMs: Long): SunologyState {
        val root = runCatching { json.parseToJsonElement(message) }.getOrNull() ?: return this
        val data = root.obj("data") ?: return this
        return when (root.str("event")) {
            "productInfo", "justPaired" -> addProduct(data)
            "solarEvent" -> update(data, SunologyKind.SOLAR) {
                it.copy(
                    outputW = data.num("miP") ?: it.outputW,
                    panelW = data.num("pvP") ?: it.panelW,
                    batteryW = data.num("batP").toDischarge() ?: it.batteryW,
                    batteryPct = data.num("batPct") ?: it.batteryPct,
                    lastMeasureMs = nowMs,
                )
            }
            "batteryEvent" -> update(data, SunologyKind.BATTERY) {
                // La STOREY range ses mesures dans « battery », la KYP les envoie à plat.
                val b = data.obj("battery") ?: data
                it.copy(
                    batteryW = (b.num("batPow") ?: b.num("batP")).toDischarge() ?: it.batteryW,
                    batteryPct = b.num("batPct") ?: it.batteryPct,
                    lastMeasureMs = nowMs,
                )
            }
            else -> this
        }
    }

    private fun addProduct(data: JsonObject): SunologyState {
        val id = data.str("id") ?: return this
        val product = data.str("productName").orEmpty()
        val old = devices[id]
        val kind = kindOf(product)
        val device = (old ?: SunologyDevice(id, "", kind))
            .copy(name = data.str("name") ?: labelOf(product), kind = kind)
        var next = copy(devices = devices + (id to device))
        data.arr("devices").orEmpty().forEach { child: JsonElement ->
            (child as? JsonObject)?.let { next = next.addProduct(it) }
        }
        return next
    }

    private fun update(data: JsonObject, kind: SunologyKind, change: (SunologyDevice) -> SunologyDevice): SunologyState {
        val id = data.str("id") ?: return this
        val known = devices[id] ?: SunologyDevice(id, labelOf(data.str("productName").orEmpty()), kind)
        return copy(devices = devices + (id to change(known)))
    }

    private companion object {
        /** Le boîtier compte la charge en positif ; l'application compte la décharge en positif. */
        fun Double?.toDischarge() = this?.let { if (it == 0.0) 0.0 else -it }

        fun kindOf(product: String) = when (product) {
            "PLAY", "PLAY2", "PLAY_MAX", "CITY", "HOME_PV" -> SunologyKind.SOLAR
            "STOREY", "KYP" -> SunologyKind.BATTERY
            "STREAM_METER", "ERL_GEN2" -> SunologyKind.METER
            "STREAM_CONNECT" -> SunologyKind.HUB
            else -> SunologyKind.OTHER
        }

        fun labelOf(product: String) = when (product) {
            "PLAY" -> "PLAY"
            "PLAY2" -> "PLAY 2"
            "PLAY_MAX" -> "PLAY Max"
            "CITY" -> "CITY"
            "HOME_PV" -> "Onduleur HOME"
            "STOREY" -> "Batterie STOREY"
            "STREAM_CONNECT" -> "STREAM Connect"
            "STREAM_METER" -> "STREAM Meter"
            "ERL_GEN2" -> "Lecteur Linky"
            "" -> "Appareil Sunology"
            else -> product
        }
    }
}

class SunologyClient(
    private val config: SunologyConfig,
    base: OkHttpClient = ShellyClient.defaultClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val firstRetryMs: Long = 5_000,
) {
    private val http = base.newBuilder()
        .callTimeout(0, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private sealed interface Signal {
        data object Open : Signal
        data class Text(val body: String) : Signal
        data class Closed(val reason: String) : Signal
    }

    /** État du boîtier, reconnecté automatiquement tant que le flux est écouté. */
    fun states(): Flow<SunologyState> = flow {
        var state = SunologyState()
        var retry = firstRetryMs
        while (true) {
            session().collect { signal ->
                state = when (signal) {
                    Signal.Open -> { retry = firstRetryMs; state.copy(connected = true, error = null) }
                    is Signal.Text -> state.reduce(signal.body, clock())
                    is Signal.Closed -> state.copy(connected = false, error = signal.reason)
                }
                emit(state)
            }
            delay(retry)
            retry = (retry * 2).coerceAtMost(60_000)
        }
    }

    private fun session(): Flow<Signal> = callbackFlow {
        val root = ShellyClient.parseHost(config.host)
        if (root == null || config.port !in 1..65535) {
            trySendBlocking(Signal.Closed("Adresse invalide"))
            close()
            awaitClose()
            return@callbackFlow
        }
        val url = root.newBuilder().port(config.port).addPathSegment("ws").build()
        val socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { trySendBlocking(Signal.Open) }
            override fun onMessage(webSocket: WebSocket, text: String) { trySendBlocking(Signal.Text(text)) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                trySendBlocking(Signal.Closed("Connexion fermée par le STREAM Connect"))
                close()
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                trySendBlocking(Signal.Closed("STREAM Connect injoignable sur le Wi-Fi"))
                close()
            }
        })
        awaitClose { socket.cancel() }
    }
}
