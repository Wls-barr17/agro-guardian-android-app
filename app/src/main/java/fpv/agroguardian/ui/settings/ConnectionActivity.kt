package fpv.agroguardian.ui.settings

import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.lifecycle.lifecycleScope
import fpv.agroguardian.BuildConfig
import fpv.agroguardian.R
import fpv.agroguardian.analyzer.AnalyzerClient
import fpv.agroguardian.analyzer.AnalyzerHttp
import fpv.agroguardian.data.AnalyzerConfig
import fpv.agroguardian.data.VideoSource
import fpv.agroguardian.databinding.ActivityConnectionBinding
import fpv.agroguardian.security.Hex
import fpv.agroguardian.security.LanAddressValidator
import fpv.agroguardian.ui.auth.PasswordVisibility
import fpv.agroguardian.ui.base.SecureActivity
import fpv.agroguardian.util.applySystemBarPadding
import fpv.agroguardian.util.toast
import kotlinx.coroutines.launch

/** Chooses the video source and configures (and tests) the link to the PC analyzer. */
class ConnectionActivity : SecureActivity() {
    private lateinit var binding: ActivityConnectionBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isReady) return
        binding = ActivityConnectionBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()

        val settings = container.settings
        binding.sourceOptions.check(
            when (settings.videoSource) {
                VideoSource.USB_RECEIVER -> R.id.radioUsb
                VideoSource.ANALYZER_ANNOTATED -> R.id.radioAnnotated
                VideoSource.ANALYZER_RAW -> R.id.radioRaw
            },
        )
        val config = settings.analyzer
        binding.edtHost.setText(config.host)
        binding.edtPort.setText(config.port.toString())
        binding.edtToken.setText(config.token)
        binding.switchTls.isChecked = config.useTls
        binding.edtFingerprint.setText(config.certSha256)
        updateTlsViews()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnToggleToken.setOnClickListener { PasswordVisibility.toggle(binding.edtToken, binding.btnToggleToken) }
        binding.switchTls.setOnCheckedChangeListener { _, _ -> updateTlsViews() }
        binding.btnTest.setOnClickListener { withLocalNetwork(::test) }
        binding.btnSave.setOnClickListener { save() }
    }

    private fun updateTlsViews() {
        val tls = binding.switchTls.isChecked
        binding.tlsPanel.visibility = if (tls) View.VISIBLE else View.GONE
        binding.tvTlsWarning.visibility = if (tls) View.GONE else View.VISIBLE
        if (binding.edtPort.text.toString() == "8443" && !tls) binding.edtPort.setText("8080")
        if (binding.edtPort.text.toString() == "8080" && tls) binding.edtPort.setText("8443")
    }

    /** Reads and validates the form. Returns null (and marks the field) when something is wrong. */
    private fun readForm(): AnalyzerConfig? {
        val host = binding.edtHost.text.toString().trim()
        val port = binding.edtPort.text.toString().toIntOrNull()
        val token = binding.edtToken.text.toString().trim()
        val tls = binding.switchTls.isChecked
        val pin = binding.edtFingerprint.text.toString().trim()

        // Empty host and token: the user wants the analyzer off.
        if (host.isEmpty() && token.isEmpty()) return AnalyzerConfig(port = port ?: AnalyzerConfig.DEFAULT_PORT, useTls = tls)

        (LanAddressValidator.validate(host) as? LanAddressValidator.Result.Invalid)?.let {
            binding.edtHost.error = it.reason
            return null
        }
        if (port == null || port !in 1..65535) {
            binding.edtPort.error = "1 a 65535"
            return null
        }
        if (token.length < AnalyzerHttp.MIN_TOKEN_LENGTH) {
            binding.edtToken.error = "Mínimo ${AnalyzerHttp.MIN_TOKEN_LENGTH} caracteres"
            return null
        }
        val normalizedPin = if (tls) {
            try {
                Hex.encode(AnalyzerHttp.parsePin(pin))
            } catch (error: AnalyzerHttp.ConfigException) {
                binding.edtFingerprint.error = error.message
                return null
            }
        } else ""
        return AnalyzerConfig(host = host, port = port, token = token, useTls = tls, certSha256 = normalizedPin)
    }

    private fun selectedSource(): VideoSource = when (binding.sourceOptions.checkedRadioButtonId) {
        R.id.radioAnnotated -> VideoSource.ANALYZER_ANNOTATED
        R.id.radioRaw -> VideoSource.ANALYZER_RAW
        else -> VideoSource.USB_RECEIVER
    }

    private fun test() {
        val config = readForm() ?: return
        if (!config.isConfigured) {
            showResult("Completa la IP y el token para probar", ok = false)
            return
        }
        binding.btnTest.isEnabled = false
        showResult("Probando conexión…", ok = null)
        lifecycleScope.launch {
            try {
                val health = container.analyzer.health(config)
                showResult(
                    "✓ Conectado a ${health.name} ${health.version}\nModelo ${health.model} · fuente ${health.source} · " +
                        "%.1f fps · %d ms".format(health.fps, health.roundTripMs),
                    ok = true,
                )
            } catch (error: Exception) {
                // Debug builds log the full error; release builds never log network details.
                if (BuildConfig.DEBUG) Log.w("AgroGuardian", "Analyzer test failed", error)
                showResult("✕ " + AnalyzerClient.describe(error), ok = false)
            } finally {
                binding.btnTest.isEnabled = true
            }
        }
    }

    private fun save() {
        val config = readForm() ?: return
        val source = selectedSource()
        if (source.usesAnalyzerStream && !config.isConfigured) {
            toast("Para usar el vídeo del analizador configura su IP y token", long = true)
            return
        }
        container.settings.analyzer = config
        container.settings.videoSource = source
        container.audit.record(userId, "CONNECTION_UPDATED", "${source.name} ${if (config.useTls) "https" else "http"}")
        toast(if (container.live.flight.value != null) "Guardado. Se aplicará en el próximo vuelo." else "Configuración guardada")
        finish()
    }

    /** @param ok true = green, false = red, null = neutral. */
    private fun showResult(message: String, ok: Boolean?) {
        binding.tvTestResult.visibility = View.VISIBLE
        binding.tvTestResult.text = message
        binding.tvTestResult.setTextColor(
            getColor(when (ok) { true -> R.color.accent_green; false -> R.color.alert_red; null -> R.color.text_secondary }),
        )
    }
}
