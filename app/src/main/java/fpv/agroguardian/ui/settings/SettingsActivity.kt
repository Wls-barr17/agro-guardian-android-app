package fpv.agroguardian.ui.settings

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Patterns
import android.view.View
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import fpv.agroguardian.BuildConfig
import fpv.agroguardian.R
import fpv.agroguardian.data.DemoData
import fpv.agroguardian.data.ThemeMode
import fpv.agroguardian.databinding.ActivitySettingsBinding
import fpv.agroguardian.databinding.DialogChangePasswordBinding
import fpv.agroguardian.flight.FlightService
import fpv.agroguardian.security.PasswordPolicy
import fpv.agroguardian.ui.auth.RegisterActivity
import fpv.agroguardian.ui.base.SecureActivity
import fpv.agroguardian.util.Formats
import fpv.agroguardian.util.applySystemBarPadding
import fpv.agroguardian.util.decodeJpeg
import fpv.agroguardian.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Profile, password, appearance, privacy, connection shortcut, demo data and logout. */
class SettingsActivity : SecureActivity() {
    private lateinit var binding: ActivitySettingsBinding

    /** The system photo picker: no storage permission, and the app only sees the one image chosen. */
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(::savePhoto)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isReady) return
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnChoosePhoto.setOnClickListener {
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.btnSaveProfile.setOnClickListener { saveProfile() }
        binding.btnChangePassword.setOnClickListener { changePassword() }
        binding.rowConnection.setOnClickListener { startActivity(Intent(this, ConnectionActivity::class.java)) }
        binding.btnLoadDemo.setOnClickListener { loadDemo() }
        binding.btnClearDemo.setOnClickListener { clearDemo() }
        binding.btnLogout.setOnClickListener { logout() }
        binding.tvAppVersion.text = "Agro Guardian ${BuildConfig.VERSION_NAME} · datos locales cifrados"

        setupTheme()
        setupSwitches()
        loadProfile()
        addOperatorLink()
    }

    override fun onResume() {
        super.onResume()
        if (!isReady) return
        val settings = container.settings
        binding.tvConnectionSummary.text = settings.videoSource.label + " · " +
            if (settings.analyzer.isConfigured) "Analizador ${settings.analyzer.host}" else "Analizador sin configurar"
        loadAudit()
    }

    private fun loadProfile() {
        lifecycleScope.launch {
            val profile = withContext(Dispatchers.IO) { container.users.profile(userId) } ?: return@launch
            binding.edtProfileName.setText(profile.fullName)
            binding.edtProfileUsername.setText(profile.username)
            binding.edtProfileEmail.setText(profile.email)
            binding.tvProfileName.text = profile.fullName
            binding.tvProfileEmail.text = profile.email
            binding.tvAvatarInitial.text = profile.fullName.trim().take(1).uppercase()
            val photo = profile.photo?.let { withContext(Dispatchers.Default) { decodeJpeg(it, 256) } }
            showPhoto(photo)
        }
    }

    private fun showPhoto(photo: Bitmap?) {
        binding.ivProfilePhoto.setImageBitmap(photo)
        binding.ivProfilePhoto.visibility = if (photo != null) View.VISIBLE else View.GONE
        binding.tvAvatarInitial.visibility = if (photo != null) View.GONE else View.VISIBLE
        binding.avatar.clipToOutline = true
    }

    /** Downscales the picked image to 256 px and stores it as JPEG inside the encrypted database. */
    private fun savePhoto(uri: Uri) {
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val full = if (Build.VERSION.SDK_INT >= 28) {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                            val scale = 512f / maxOf(info.size.width, info.size.height)
                            if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        MediaStore.Images.Media.getBitmap(contentResolver, uri)
                    }
                    val side = minOf(full.width, full.height)
                    val square = Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side)
                    val small = Bitmap.createScaledBitmap(square, 256, 256, true)
                    val jpeg = ByteArrayOutputStream().use { out ->
                        small.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        out.toByteArray()
                    }
                    container.users.updatePhoto(userId, jpeg)
                    small
                }.getOrNull()
            }
            if (bitmap == null) toast("No se pudo usar esa imagen") else showPhoto(bitmap)
        }
    }

    private fun saveProfile() {
        val name = binding.edtProfileName.text.toString().trim()
        val username = binding.edtProfileUsername.text.toString().trim()
        val email = binding.edtProfileEmail.text.toString().trim()
        when {
            name.length !in 2..80 -> return run { binding.edtProfileName.error = "Escribe tu nombre (2 a 80 caracteres)" }
            !Regex("^[A-Za-z0-9._-]{3,32}$").matches(username) -> return run { binding.edtProfileUsername.error = "3 a 32 caracteres: letras, números, . _ -" }
            !Patterns.EMAIL_ADDRESS.matcher(email).matches() -> return run { binding.edtProfileEmail.error = "Correo no válido" }
        }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { container.users.updateProfile(userId, name, username, email) }
            if (ok) {
                binding.tvProfileName.text = name
                binding.tvProfileEmail.text = email
                binding.tvAvatarInitial.text = name.take(1).uppercase()
                toast("Perfil actualizado")
                loadAudit()
            } else {
                toast("Ese usuario o correo ya está en uso", long = true)
            }
        }
    }

    private fun changePassword() {
        val form = DialogChangePasswordBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Cambiar contraseña")
            .setView(form.root)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Cambiar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val current = form.edtCurrent.text.toString().toCharArray()
                val next = form.edtNew.text.toString().toCharArray()
                val confirm = form.edtConfirm.text.toString().toCharArray()
                val problem = PasswordPolicy.validate(next, binding.edtProfileUsername.text.toString())
                    ?: if (!next.contentEquals(confirm)) "Las contraseñas no coinciden" else null
                confirm.fill('\u0000')
                if (problem != null) {
                    current.fill('\u0000')
                    next.fill('\u0000')
                    form.tvError.text = problem
                    form.tvError.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                it.isEnabled = false
                lifecycleScope.launch {
                    val changed = withContext(Dispatchers.IO) {
                        try {
                            container.users.changePassword(userId, current, next).also { ok ->
                                if (ok) container.sessions.revokeOtherSessions(userId)
                            }
                        } finally {
                            current.fill('\u0000')
                            next.fill('\u0000')
                        }
                    }
                    if (changed) {
                        toast("Contraseña actualizada")
                        dialog.dismiss()
                        loadAudit()
                    } else {
                        it.isEnabled = true
                        form.tvError.text = "La contraseña actual no es correcta"
                        form.tvError.visibility = View.VISIBLE
                    }
                }
            }
        }
        dialog.show()
    }

    private fun setupTheme() {
        val current = container.settings.theme
        binding.themeOptions.check(
            when (current) {
                ThemeMode.LIGHT -> R.id.radioThemeLight
                ThemeMode.DARK -> R.id.radioThemeDark
                ThemeMode.SYSTEM -> R.id.radioThemeSystem
            },
        )
        binding.themeOptions.setOnCheckedChangeListener { _, checked ->
            val mode = when (checked) {
                R.id.radioThemeLight -> ThemeMode.LIGHT
                R.id.radioThemeSystem -> ThemeMode.SYSTEM
                else -> ThemeMode.DARK
            }
            if (mode != container.settings.theme) {
                container.settings.theme = mode
                app.applyTheme(mode)
            }
        }
    }

    private fun setupSwitches() {
        val settings = container.settings
        binding.switchBlockScreenshots.isChecked = settings.blockScreenshots
        binding.switchNotifications.isChecked = settings.alertNotifications
        binding.switchBlockScreenshots.setOnCheckedChangeListener { _, checked ->
            settings.blockScreenshots = checked
            container.audit.record(userId, if (checked) "SCREENSHOTS_BLOCKED" else "SCREENSHOTS_ALLOWED", null)
            recreate()
        }
        binding.switchNotifications.setOnCheckedChangeListener { _, checked -> settings.alertNotifications = checked }
    }

    private fun loadAudit() {
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { container.audit.recent(userId, 6) }
            binding.tvAudit.text = if (entries.isEmpty()) "Sin actividad registrada"
            else entries.joinToString("\n") { "${Formats.dateTime(it.createdAt)}  ${describe(it.action)}" }
        }
    }

    private fun describe(action: String) = when (action) {
        "ACCOUNT_CREATED" -> "Cuenta creada"
        "LOGIN_OK" -> "Inicio de sesión"
        "LOGIN_FAILED" -> "Contraseña incorrecta"
        "LOGIN_BLOCKED", "ACCOUNT_LOCKED" -> "Cuenta bloqueada temporalmente"
        "LOGOUT" -> "Cierre de sesión"
        "PASSWORD_CHANGED" -> "Contraseña cambiada"
        "PASSWORD_CHANGE_FAILED" -> "Intento de cambio de contraseña fallido"
        "PROFILE_UPDATED" -> "Perfil actualizado"
        "REPORT_EXPORTED" -> "Reporte exportado"
        "DEMO_LOADED" -> "Datos de ejemplo cargados"
        "DEMO_CLEARED" -> "Datos de ejemplo eliminados"
        "SCREENSHOTS_BLOCKED" -> "Capturas bloqueadas"
        "SCREENSHOTS_ALLOWED" -> "Capturas permitidas"
        else -> action
    }

    private fun loadDemo() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                DemoData(container.events, container.flights).load(userId)
                container.audit.record(userId, "DEMO_LOADED", null)
            }
            toast("Datos de ejemplo cargados")
            loadAudit()
        }
    }

    private fun clearDemo() {
        AlertDialog.Builder(this)
            .setMessage("Se eliminarán solo los vuelos y eventos de ejemplo (marcados como DEMO).")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Limpiar") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        DemoData(container.events, container.flights).clear()
                        container.audit.record(userId, "DEMO_CLEARED", null)
                    }
                    toast("Datos de ejemplo eliminados")
                    loadAudit()
                }
            }
            .show()
    }

    private fun logout() {
        AlertDialog.Builder(this)
            .setMessage(if (container.live.flight.value != null) "Hay un vuelo en curso. Se finalizará al cerrar sesión." else "¿Cerrar sesión?")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Cerrar sesión") { _, _ ->
                if (container.live.flight.value != null) FlightService.stop(this)
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { container.sessions.logout() }
                    goToLogin()
                }
            }
            .show()
    }

    /** Lets the logged-in user add another operator account (see RegisterActivity). */
    private fun addOperatorLink() {
        val link = TextView(this).apply {
            text = "＋  Añadir otro operador"
            setTextColor(getColor(R.color.accent_green))
            textSize = 13f
            setPadding(0, 24, 0, 0)
            setOnClickListener { startActivity(Intent(this@SettingsActivity, RegisterActivity::class.java)) }
        }
        val parent = binding.btnChangePassword.parent as android.view.ViewGroup
        parent.addView(link)
    }
}
