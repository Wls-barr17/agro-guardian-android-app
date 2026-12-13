package fpv.agroguardian.analyzer

import fpv.agroguardian.data.AnalyzerConfig
import fpv.agroguardian.security.Hex
import fpv.agroguardian.security.LanAddressValidator
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Builds the HTTP client used to talk to the PC analyzer, with every safety check in one place:
 *
 *  - the host must be a local-network IP literal ([LanAddressValidator]);
 *  - over HTTPS, the server certificate must match the SHA-256 fingerprint the user pasted from
 *    the analyzer console (certificate pinning; no CA can vouch for a home PC, so the pin *is* the trust);
 *  - the bearer token is attached only to requests for that exact host and port;
 *  - redirects are never followed, so the token cannot be bounced to another server.
 */
object AnalyzerHttp {

    class ConfigException(message: String) : Exception(message)

    fun baseUrl(config: AnalyzerConfig): HttpUrl {
        val host = when (val result = LanAddressValidator.validate(config.host)) {
            is LanAddressValidator.Result.Valid -> result.host
            is LanAddressValidator.Result.Invalid -> throw ConfigException(result.reason)
        }
        if (config.port !in 1..65535) throw ConfigException("Puerto no válido")
        return HttpUrl.Builder()
            .scheme(if (config.useTls) "https" else "http")
            .host(host)
            .port(config.port)
            .build()
    }

    fun url(config: AnalyzerConfig, path: String): HttpUrl {
        val base = baseUrl(config)
        return base.newBuilder().encodedPath(path).build()
    }

    /**
     * @param readTimeoutSeconds keep short for API calls; the MJPEG reader uses a longer one so a
     * brief stall in the video does not drop the stream.
     */
    fun client(config: AnalyzerConfig, readTimeoutSeconds: Long = 10): OkHttpClient {
        if (config.token.length < MIN_TOKEN_LENGTH) throw ConfigException("El token debe tener al menos $MIN_TOKEN_LENGTH caracteres")
        val base = baseUrl(config)
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val sameOrigin = request.url.host == base.host && request.url.port == base.port &&
                    request.url.scheme == base.scheme
                if (!sameOrigin) throw ConfigException("Solicitud bloqueada a un origen distinto del analizador")
                chain.proceed(
                    request.newBuilder()
                        .header("Authorization", "Bearer ${config.token}")
                        .header("User-Agent", "AgroGuardian-Android")
                        .build(),
                )
            }

        if (config.useTls) {
            val pin = parsePin(config.certSha256)
            val trustManager = PinnedTrustManager(pin)
            val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), SecureRandom()) }
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            // The certificate was already pinned byte for byte; its subject names do not add trust
            // and a home PC addressed by IP rarely has a matching one. Still require the expected host.
            builder.hostnameVerifier { hostname, _ -> hostname == base.host }
        }
        return builder.build()
    }

    fun parsePin(text: String): ByteArray {
        val bytes = try {
            Hex.decode(text)
        } catch (error: IllegalArgumentException) {
            throw ConfigException("La huella SHA-256 no es hexadecimal")
        }
        if (bytes.size != 32) throw ConfigException("La huella SHA-256 debe tener 64 caracteres hexadecimales")
        return bytes
    }

    const val MIN_TOKEN_LENGTH = 24

    /** Trusts exactly one certificate: the one whose SHA-256 equals the pin. */
    private class PinnedTrustManager(private val pin: ByteArray) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("Empty certificate chain")
            val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
            if (!MessageDigest.isEqual(actual, pin)) {
                throw CertificateException("Certificate fingerprint does not match the configured pin")
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("Client certificates are not used")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
