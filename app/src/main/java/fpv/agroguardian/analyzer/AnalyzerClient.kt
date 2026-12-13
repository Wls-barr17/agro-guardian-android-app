package fpv.agroguardian.analyzer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import fpv.agroguardian.data.AnalyzerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException

/** Information returned by `GET /api/v1/health`. */
data class AnalyzerHealth(
    val name: String,
    val version: String,
    val model: String,
    val source: String,
    val fps: Double,
    val inferenceMs: Double,
    val roundTripMs: Long,
)

/** Events of a WebSocket connection, in order. */
sealed interface LinkEvent {
    data object Open : LinkEvent
    data class Message(val message: AnalyzerMessage) : LinkEvent
    data class Closed(val reason: String) : LinkEvent
}

/** Talks to the PC analyzer. Every call validates the configuration first (see [AnalyzerHttp]). */
class AnalyzerClient {

    /** Checks address, certificate pin and token in one request. Used by "Probar conexión". */
    suspend fun health(config: AnalyzerConfig): AnalyzerHealth = withContext(Dispatchers.IO) {
        val client = AnalyzerHttp.client(config)
        val started = System.currentTimeMillis()
        client.newCall(Request.Builder().url(AnalyzerHttp.url(config, "/api/v1/health")).build()).execute().use { response ->
            checkResponse(response)
            val source = response.body?.source() ?: throw IOException("Respuesta vacía")
            source.request(MAX_JSON_BYTES + 1L)
            if (source.buffer.size > MAX_JSON_BYTES) throw IOException("Respuesta demasiado grande")
            val json = JSONObject(source.readUtf8())
            AnalyzerHealth(
                name = json.optString("name").take(64),
                version = json.optString("version").take(32),
                model = json.optString("model").take(64),
                source = json.optString("source").take(64),
                fps = json.optDouble("fps", 0.0).takeIf { it.isFinite() } ?: 0.0,
                inferenceMs = json.optDouble("inference_ms", 0.0).takeIf { it.isFinite() } ?: 0.0,
                roundTripMs = System.currentTimeMillis() - started,
            )
        }
    }

    /** Downloads the JPEG of an alert. Returns null on any error or if it is not a sane JPEG. */
    suspend fun snapshot(config: AnalyzerConfig, path: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val client = AnalyzerHttp.client(config)
            client.newCall(Request.Builder().url(AnalyzerHttp.url(config, path)).build()).execute().use { response ->
                checkResponse(response)
                val body = response.body ?: return@use null
                if (body.contentLength() > MAX_SNAPSHOT_BYTES) return@use null
                val source = body.source()
                // Read at most one byte past the limit to detect oversized bodies without buffering them.
                source.request(MAX_SNAPSHOT_BYTES + 1L)
                if (source.buffer.size > MAX_SNAPSHOT_BYTES) return@use null
                val bytes = source.readByteArray()
                bytes.takeIf { it.size > 4 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() }
            }
        }.getOrNull()
    }

    /**
     * Opens the events WebSocket and emits its traffic until the collector cancels. The flow ends
     * with [LinkEvent.Closed]; reconnecting is the caller's job.
     */
    fun events(config: AnalyzerConfig): Flow<LinkEvent> = callbackFlow {
        val client = AnalyzerHttp.client(config, readTimeoutSeconds = 30)
        val url = AnalyzerHttp.url(config, "/api/v1/events")
        val request = Request.Builder().url(url).build()
        val socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    trySendBlocking(LinkEvent.Open)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    AnalyzerProtocol.parse(text)?.let { trySendBlocking(LinkEvent.Message(it)) }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    trySendBlocking(LinkEvent.Closed("Conexión cerrada ($code)"))
                    channel.close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val reason = when (response?.code) {
                        401, 403 -> "Token rechazado por el analizador"
                        null -> describe(t)
                        else -> "HTTP ${response.code}"
                    }
                    trySendBlocking(LinkEvent.Closed(reason))
                    channel.close()
                }
            },
        )
        val pinger = launchPinger(socket)
        awaitClose {
            pinger.cancel()
            socket.close(1000, "bye")
            client.dispatcher.executorService.shutdown()
        }
    }

    /**
     * Streams decoded frames from `/api/v1/stream/{annotated|raw}` until cancelled or the
     * connection fails (the flow then throws; the caller retries).
     */
    fun frames(config: AnalyzerConfig, annotated: Boolean): Flow<Bitmap> = flow {
        val client = AnalyzerHttp.client(config, readTimeoutSeconds = 15)
        val path = if (annotated) "/api/v1/stream/annotated" else "/api/v1/stream/raw"
        val call = client.newCall(Request.Builder().url(AnalyzerHttp.url(config, path)).build())
        try {
            call.execute().use { response ->
                checkResponse(response)
                val type = response.header("Content-Type").orEmpty()
                if (!type.startsWith("multipart/x-mixed-replace")) throw IOException("El servidor no envía MJPEG")
                val parser = MjpegParser(response.body!!.source())
                val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                while (currentCoroutineContext().isActive) {
                    val jpeg = parser.nextFrame() ?: break
                    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: continue
                    // Refuse absurd resolutions that would exhaust memory when drawn.
                    if (bitmap.width > 4096 || bitmap.height > 4096) {
                        bitmap.recycle()
                        throw IOException("Resolución de vídeo no soportada")
                    }
                    emit(bitmap)
                }
            }
        } catch (cancelled: CancellationException) {
            call.cancel()
            throw cancelled
        } finally {
            client.dispatcher.executorService.shutdown()
        }
    }.flowOn(Dispatchers.IO)

    /** Sends a ping every few seconds; the analyzer echoes it so the app can show the round-trip latency. */
    private fun ProducerScope<LinkEvent>.launchPinger(socket: WebSocket) = launch {
        while (isActive) {
            delay(PING_INTERVAL_MS)
            socket.send(AnalyzerProtocol.ping(System.currentTimeMillis()))
        }
    }

    private fun checkResponse(response: Response) {
        when {
            response.code == 401 || response.code == 403 -> throw IOException("Token rechazado por el analizador")
            !response.isSuccessful -> throw IOException("El analizador respondió HTTP ${response.code}")
        }
    }

    companion object {
        private const val MAX_JSON_BYTES = 64 * 1024
        private const val MAX_SNAPSHOT_BYTES = 2 * 1024 * 1024
        private const val PING_INTERVAL_MS = 3_000L

        /** Turns low-level network errors into short Spanish messages for the UI. */
        fun describe(error: Throwable): String = when (error) {
            is AnalyzerHttp.ConfigException -> error.message ?: "Configuración no válida"
            is javax.net.ssl.SSLPeerUnverifiedException,
            is javax.net.ssl.SSLHandshakeException -> "Certificado del analizador no coincide con la huella"
            is java.net.ConnectException -> "No se pudo conectar: ¿el analizador está encendido?"
            is java.net.SocketTimeoutException -> "Tiempo de espera agotado"
            is java.net.NoRouteToHostException -> "Sin ruta al PC: revisa la red WiFi"
            is IOException -> error.message ?: "Error de red"
            else -> error.message ?: error.javaClass.simpleName
        }
    }
}
